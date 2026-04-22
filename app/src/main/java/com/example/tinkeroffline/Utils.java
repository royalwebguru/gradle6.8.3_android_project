package com.example.tinkeroffline;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import androidx.camera.core.ImageProxy;

import com.google.mlkit.vision.face.Face;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.tensorflow.lite.Interpreter;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class Utils {

    private static final String TAG = "Utils";

    // Change this after checking your model output logs.
    // If the real class is not index 0, update this value.
    private static final int REAL_CLASS_INDEX = 0;

    // Load TFLite model from assets
    public static MappedByteBuffer loadModelFile(Context context, String modelFile) throws IOException {
        FileInputStream inputStream = context.getAssets().openFd(modelFile).createInputStream();
        FileChannel fileChannel = inputStream.getChannel();
        long startOffset = context.getAssets().openFd(modelFile).getStartOffset();
        long declaredLength = context.getAssets().openFd(modelFile).getLength();
        return fileChannel.map(FileChannel.MapMode.READ_ONLY, startOffset, declaredLength);
    }

    // Preprocess face bitmap for anti-spoofing: 256x256, normalized to [-1, 1]
    public static float[][][][] preprocessFaceForSpoofing(Bitmap faceBitmap) {
        Bitmap resized = Bitmap.createScaledBitmap(faceBitmap, 256, 256, true);

        float[][][][] input = new float[1][256][256][3];

        int[] pixels = new int[256 * 256];
        resized.getPixels(pixels, 0, 256, 0, 0, 256, 256);

        for (int y = 0; y < 256; y++) {
            for (int x = 0; x < 256; x++) {
                int px = pixels[y * 256 + x];

                float r = ((px >> 16) & 0xFF);
                float g = ((px >> 8) & 0xFF);
                float b = (px & 0xFF);

                input[0][y][x][0] = (r - 127.5f) / 127.5f;
                input[0][y][x][1] = (g - 127.5f) / 127.5f;
                input[0][y][x][2] = (b - 127.5f) / 127.5f;
            }
        }

        return input;
    }

    // Run anti-spoof model
    public static boolean isRealFace(Interpreter tflite, Bitmap faceBitmap, float threshold, Context context){
        float[][][][] input = preprocessFaceForSpoofing(faceBitmap);

        // Keep your current output shape
        float[][] output = new float[1][8];

        tflite.run(input, output);

        Log.d("SpoofRawOutput", Arrays.toString(output[0]));

        // Softmax over 8 classes
        float maxLogit = Float.NEGATIVE_INFINITY;
        for (float v : output[0]) {
            if (v > maxLogit) maxLogit = v;
        }

        float sum = 0f;
        float[] probs = new float[output[0].length];
        for (int i = 0; i < output[0].length; i++) {
            probs[i] = (float) Math.exp(output[0][i] - maxLogit);
            sum += probs[i];
        }

        for (int i = 0; i < probs.length; i++) {
            probs[i] /= sum;
        }

        Log.d("SpoofSoftmax", Arrays.toString(probs));

        float realProb = probs[REAL_CLASS_INDEX];

        Log.d("isRealFace realProb", "isRealFace realProb: " + realProb);
        Log.d("isRealFace threshold", "isRealFace threshold: " + threshold);
        // 👇 SHOW TOAST
        String message = "RealProb: " + realProb + " | Th: " + threshold;
        showToast(context, message);
        return realProb > threshold;
    }

    // Crop and resize face to target size with padding
    public static Bitmap cropAndResizeFace(Bitmap bitmap, Face face, int sizeW, int sizeH) {
        Rect box = face.getBoundingBox();

        int paddingX = (int) (box.width() * 0.20f);
        int paddingY = (int) (box.height() * 0.20f);

        int left = Math.max(box.left - paddingX, 0);
        int top = Math.max(box.top - paddingY, 0);
        int right = Math.min(box.right + paddingX, bitmap.getWidth());
        int bottom = Math.min(box.bottom + paddingY, bitmap.getHeight());

        int width = right - left;
        int height = bottom - top;

        if (width <= 0 || height <= 0) {
            Log.e("FaceCrop", "Invalid crop size");
            return Bitmap.createScaledBitmap(bitmap, sizeW, sizeH, true);
        }

        Bitmap faceBitmap = Bitmap.createBitmap(bitmap, left, top, width, height);
        return Bitmap.createScaledBitmap(faceBitmap, sizeW, sizeH, true);
    }

    // Convert ImageProxy → Bitmap
    public static Bitmap imageProxyToBitmap(ImageProxy image) {
        ImageProxy.PlaneProxy[] planes = image.getPlanes();
        ByteBuffer yBuffer = planes[0].getBuffer();
        ByteBuffer uBuffer = planes[1].getBuffer();
        ByteBuffer vBuffer = planes[2].getBuffer();

        int ySize = yBuffer.remaining();
        int uSize = uBuffer.remaining();
        int vSize = vBuffer.remaining();

        byte[] nv21 = new byte[ySize + uSize + vSize];
        yBuffer.get(nv21, 0, ySize);
        vBuffer.get(nv21, ySize, vSize);
        uBuffer.get(nv21, ySize + vSize, uSize);

        YuvImage yuvImage = new YuvImage(nv21, ImageFormat.NV21, image.getWidth(), image.getHeight(), null);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        yuvImage.compressToJpeg(new Rect(0, 0, image.getWidth(), image.getHeight()), 100, out);
        byte[] imageBytes = out.toByteArray();
        return BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.length);
    }

    // Generate 192-d embedding
    public static float[] getFaceEmbedding(Interpreter tfLite, Bitmap bitmap) {
        Bitmap resized = Bitmap.createScaledBitmap(bitmap, 112, 112, true);

        int inputSize = 112;
        ByteBuffer imgData = ByteBuffer.allocateDirect(1 * inputSize * inputSize * 3 * 4);
        imgData.order(ByteOrder.nativeOrder());

        int[] intValues = new int[inputSize * inputSize];
        resized.getPixels(intValues, 0, inputSize, 0, 0, inputSize, inputSize);

        int pixel = 0;

        for (int i = 0; i < inputSize; ++i) {
            for (int j = 0; j < inputSize; ++j) {
                int val = intValues[pixel++];

                float r = ((val >> 16) & 0xFF);
                float g = ((val >> 8) & 0xFF);
                float b = (val & 0xFF);

                imgData.putFloat((r - 127.5f) / 127.5f);
                imgData.putFloat((g - 127.5f) / 127.5f);
                imgData.putFloat((b - 127.5f) / 127.5f);
            }
        }

        float[][] embeddings = new float[1][192];
        tfLite.run(imgData, embeddings);
        Log.d("FaceEmbedding", Arrays.toString(embeddings[0]));

        return embeddings[0];
    }

    // Send embedding to backend
    public static void sendEmbeddingToBackend(float[] embedding, String userId, boolean isRegister, Context context) {
        OkHttpClient client = new OkHttpClient();
        JSONObject json = new JSONObject();

        try {
            json.put("user_id", userId);
            JSONArray arr = new JSONArray();
            for (float f : embedding) {
                arr.put(f);
            }
            json.put("face_vector", arr);
        } catch (JSONException e) {
            e.printStackTrace();
        }

        String url = isRegister
                ? "http://192.168.189.162:8000/api/face/register"
                : "http://192.168.189.162:8000/api/face/verify";

        RequestBody body = RequestBody.create(
                json.toString(),
                MediaType.parse("application/json; charset=utf-8")
        );

        Request request = new Request.Builder()
                .url(url)
                .post(body)
                .build();

        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                e.printStackTrace();
                showToast(context, "Network error: " + e.getMessage());
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                if (response.isSuccessful()) {
                    String resp = response.body() != null ? response.body().string() : "";
                    showToast(context, isRegister ? "Registered successfully" : "Verification: " + resp);
                } else {
                    showToast(context, "Server error: " + response.code());
                }
            }
        });
    }

    public static Bitmap flipBitmap(Bitmap bitmap) {
        Matrix matrix = new Matrix();
//        matrix.preScale(-1.0f, 1.0f); // horizontal flip

        return Bitmap.createBitmap(
                bitmap,
                0,
                0,
                bitmap.getWidth(),
                bitmap.getHeight(),
                matrix,
                true
        );
    }

    private static void showToast(Context context, String message) {
        new Handler(Looper.getMainLooper()).post(
                () -> Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        );
    }
}