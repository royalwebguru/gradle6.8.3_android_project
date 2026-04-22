package com.example.tinkeroffline;

import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ExperimentalGetImage;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.face.Face;
import com.google.mlkit.vision.face.FaceDetection;
import com.google.mlkit.vision.face.FaceDetector;
import com.google.mlkit.vision.face.FaceDetectorOptions;
import com.google.mlkit.vision.face.FaceLandmark;

import org.tensorflow.lite.Interpreter;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;



// 🔥 ADD THESE IMPORTS
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import org.rajawali3d.view.SurfaceView;


public class MainActivity extends AppCompatActivity {

    private static final String TAG = "MainActivity";

    private PreviewView previewView;
    private ExecutorService cameraExecutor;
    private FaceDetector detector;
    private Button btnRegister, btnVerify;

    private boolean doRegister = false;
    private boolean doVerify = false;

    private boolean blinkDetected = false;
    private boolean headTurnLeft = false;
    private boolean smileDetected = false;
    private boolean depthPassed = false;
    private boolean faceMovementPassed = false;

    private float prevNoseX = -1;
    private float prevEyeX = -1;

    private float prevFaceX = -1;
    private float prevFaceY = -1;
    private int stableFrameCount = 0;

    private String userId = "1001";

    private Interpreter tfLiteFace;
    private Interpreter tfLiteSpoof;

    private ImageView imgCaptured;
    private Button btnReset;

    private boolean isCaptured = false; // freeze after success

    // 🔒 Inactivity lock
    private static final long INACTIVITY_TIMEOUT = 2 * 5 * 1000; // 2 min
    private Handler inactivityHandler = new Handler(Looper.getMainLooper());

    private SurfaceView rajawaliSurfaceView;
    private MyRenderer renderer;



    private static final int CAMERA_PERMISSION_CODE = 100;
    private float previousX, previousY;

    private SensorManager sensorManager;
    private Sensor gyroscope;

    private ScaleGestureDetector scaleDetector;

    private Runnable inactivityRunnable = new Runnable() {
        @Override
        public void run() {
            onUserInactive();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            requestPermissions(
                    new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},
                    1
            );
        }

        scaleDetector = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {

                        float scaleFactor = detector.getScaleFactor();

                        // Convert scale to zoom delta
                        float zoomDelta = (1 - scaleFactor) * 20;

                        renderer.zoom(zoomDelta);

                        return true;
                    }
                });

        sensorManager = (SensorManager) getSystemService(SENSOR_SERVICE);
        gyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);

        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        imgCaptured = findViewById(R.id.imgCaptured);
        btnReset = findViewById(R.id.btnReset);

        previewView = findViewById(R.id.previewView);
        btnRegister = findViewById(R.id.btnRegister);
        btnVerify = findViewById(R.id.btnVerify);

        rajawaliSurfaceView = findViewById(R.id.rajawali_surface);

        // Create renderer


        renderer = new MyRenderer(this);

        // Attach renderer to surface
        rajawaliSurfaceView.setSurfaceRenderer(renderer);
        // 👇 PUT YOUR TOUCH CODE HERE
        rajawaliSurfaceView.setOnTouchListener((v, event) -> {

            scaleDetector.onTouchEvent(event); // 👈 ADD THIS

            float x = event.getX();
            float y = event.getY();

            switch (event.getAction()) {
                case MotionEvent.ACTION_MOVE:
                    float dx = x - previousX;
                    float dy = y - previousY;

                    renderer.rotate(dx * 0.1f, dy * 0.1f);
                    break;
            }

            previousX = x;
            previousY = y;

            return true;
        });

        cameraExecutor = Executors.newSingleThreadExecutor();

        startInactivityTimer();

        FaceDetectorOptions options =
                new FaceDetectorOptions.Builder()
                        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                        .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                        .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                        .enableTracking()
                        .build();

        detector = FaceDetection.getClient(options);

        try {
            tfLiteFace = new Interpreter(
                    Utils.loadModelFile(this, "MobileFaceNet.tflite")
            );

            tfLiteSpoof = new Interpreter(
                    Utils.loadModelFile(this, "FaceAntiSpoofing.tflite")
            );

        } catch (IOException e) {
            e.printStackTrace();
        }

        btnRegister.setOnClickListener(v -> {
            doRegister = true;
            doVerify = false;
            resetLiveness();
        });

        btnVerify.setOnClickListener(v -> {
            doVerify = true;
            doRegister = false;
            resetLiveness();
        });

        // ✅ ADD THIS PART (permission check)
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {

            startCamera();

        } else {

            ActivityCompat.requestPermissions(
                    this,
                    new String[]{android.Manifest.permission.CAMERA},
                    CAMERA_PERMISSION_CODE
            );
        }
    }

    private void startCamera() {

        ListenableFuture<ProcessCameraProvider> cameraProviderFuture =
                ProcessCameraProvider.getInstance(this);

        cameraProviderFuture.addListener(() -> {

            try {
                ProcessCameraProvider cameraProvider = cameraProviderFuture.get();

                ImageAnalysis analysis =
                        new ImageAnalysis.Builder()
                                .setBackpressureStrategy(
                                        ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
                                )
                                .build();

                analysis.setAnalyzer(cameraExecutor, this::analyzeFrame);

                CameraSelector cameraSelector =
                        new CameraSelector.Builder()
                                .requireLensFacing(CameraSelector.LENS_FACING_FRONT)
                                .build();

                cameraProvider.unbindAll();

                // 👇 NO PREVIEW HERE
                cameraProvider.bindToLifecycle(
                        this,
                        cameraSelector,
                        analysis
                );

            } catch (Exception e) {
                e.printStackTrace();
            }

        }, ContextCompat.getMainExecutor(this));
    }

    @OptIn(markerClass = ExperimentalGetImage.class)
    private void analyzeFrame(@NonNull ImageProxy imageProxy) {
        if (imageProxy.getImage() == null) {
            imageProxy.close();
            return;
        }

        InputImage image = InputImage.fromMediaImage(
                imageProxy.getImage(),
                imageProxy.getImageInfo().getRotationDegrees()
        );

        detector.process(image)
                .addOnSuccessListener(faces -> {
                    if (!faces.isEmpty()) {
                        Face face = faces.get(0);

                        Bitmap bitmap = Utils.imageProxyToBitmap(imageProxy);

                        if (bitmap == null) {
                            Log.e(TAG, "Bitmap conversion failed");
                            return;
                        }

                        // 256x256 for spoof model
                        Bitmap spoofFaceBitmap = Utils.cropAndResizeFace(bitmap, face, 256, 256);

                        // 112x112 for embedding model
                        Bitmap embeddingFaceBitmap = Utils.cropAndResizeFace(bitmap, face, 112, 112);

                        if (spoofFaceBitmap == null || embeddingFaceBitmap == null) {
                            Log.e(TAG, "Face crop failed");
                            return;
                        }

                        checkFaceMovement(face);
                        detectLiveness(face);
                        detectDepth(face);

                        Log.d(TAG, "blinkDetected=" + blinkDetected
                                + ", headTurnLeft=" + headTurnLeft
                                + ", smileDetected=" + smileDetected
                                + ", depthPassed=" + depthPassed
                                + ", faceMovementPassed=" + faceMovementPassed);

                        if (blinkDetected &&
                                headTurnLeft &&
//                                smileDetected &&
                                depthPassed &&
                                faceMovementPassed) {

                            Log.d("Liveness", "User passed liveness");

//                            if (!isCaptured && Utils.isRealFace(tfLiteSpoof, spoofFaceBitmap, 0.5f, this)) {
                            if (!isCaptured) {
                                float[] embedding = Utils.getFaceEmbedding(tfLiteFace, embeddingFaceBitmap);
                                isCaptured = true;
                                Log.d("DEBUG", "Bitmap size: " +
                                        spoofFaceBitmap.getWidth() + "x" +
                                        spoofFaceBitmap.getHeight());

                                Bitmap fixedBitmap = Utils.flipBitmap(bitmap);

                                runOnUiThread(() -> {
                                    imgCaptured.setImageBitmap(fixedBitmap);
                                    imgCaptured.setVisibility(View.VISIBLE);
                                });
                                Log.d("Capture", "Real face captured");

//                                if (doRegister) {
//                                    Utils.sendEmbeddingToBackend(
//                                            embedding,
//                                            userId,
//                                            true,
//                                            this
//                                    );
//
//                                    doRegister = false;
//                                    resetLiveness();
//                                }
//
//                                if (doVerify) {
//                                    Utils.sendEmbeddingToBackend(
//                                            embedding,
//                                            userId,
//                                            false,
//                                            this
//                                    );
//
//                                    doVerify = false;
//                                    resetLiveness();
//                                }

                            } else {
                                Log.d("Spoof", "Fake face detected");
                            }
                        }
                    }
                })
                .addOnFailureListener(e -> Log.e(TAG, "Face detection failed", e))
                .addOnCompleteListener(task -> imageProxy.close());
    }

    private void detectLiveness(Face face) {
        Float leftEye = face.getLeftEyeOpenProbability();
        Float rightEye = face.getRightEyeOpenProbability();

        Log.d("Liveness", "leftEye=" + leftEye + ", rightEye=" + rightEye);

        if (leftEye != null && rightEye != null) {
            if (leftEye < 0.4f && rightEye < 0.4f) {
                blinkDetected = true;
                Log.d("Liveness", "Blink detected");
            }
        }

        float yaw = face.getHeadEulerAngleY();
        if (yaw < -15f) {
            headTurnLeft = true;
            Log.d("Liveness", "Head turn left detected");
        }

        Float smile = face.getSmilingProbability();
        if (smile != null && smile > 0.7f) {
            smileDetected = true;
            Log.d("Liveness", "Smile detected");
        }
    }

    private void detectDepth(Face face) {
        FaceLandmark nose = face.getLandmark(FaceLandmark.NOSE_BASE);
        FaceLandmark eye = face.getLandmark(FaceLandmark.LEFT_EYE);

        if (nose == null || eye == null) return;

        float noseX = nose.getPosition().x;
        float eyeX = eye.getPosition().x;

        if (prevNoseX != -1 && prevEyeX != -1) {
            float noseMove = Math.abs(noseX - prevNoseX);
            float eyeMove = Math.abs(eyeX - prevEyeX);
            float depthScore = Math.abs(noseMove - eyeMove);

            Log.d("DepthScore", String.valueOf(depthScore));

            if (depthScore > 3.5f) {
                depthPassed = true;
                Log.d("Depth", "3D face detected");
            }
        }

        prevNoseX = noseX;
        prevEyeX = eyeX;
    }

    private void checkFaceMovement(Face face) {
        float currentX = face.getBoundingBox().centerX();
        float currentY = face.getBoundingBox().centerY();

        if (prevFaceX != -1 && prevFaceY != -1) {
            float movement =
                    Math.abs(currentX - prevFaceX) +
                            Math.abs(currentY - prevFaceY);

            Log.d("FaceMovement", "Movement: " + movement);

            if (movement < 2f) {
                stableFrameCount++;
            } else {
                stableFrameCount = 0;
            }

            if (stableFrameCount > 15) {
                Log.d("Spoof", "Face too stable -> possible screen attack");
                faceMovementPassed = false;
            } else {
                faceMovementPassed = true;
            }
        } else {
            faceMovementPassed = true;
        }

        prevFaceX = currentX;
        prevFaceY = currentY;
    }

    private void resetLiveness() {
        blinkDetected = false;
        headTurnLeft = false;
        smileDetected = false;
        depthPassed = false;
        faceMovementPassed = false;

        prevNoseX = -1;
        prevEyeX = -1;

        prevFaceX = -1;
        prevFaceY = -1;
        stableFrameCount = 0;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();

        cameraExecutor.shutdown();
        detector.close();

        if (tfLiteFace != null) tfLiteFace.close();
        if (tfLiteSpoof != null) tfLiteSpoof.close();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);

        if (requestCode == CAMERA_PERMISSION_CODE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startCamera();
            } else {
                Log.e("Camera", "Permission denied");
            }
        }
    }

    private void startInactivityTimer() {
        inactivityHandler.postDelayed(inactivityRunnable, INACTIVITY_TIMEOUT);
    }

    private void stopInactivityTimer() {
        inactivityHandler.removeCallbacks(inactivityRunnable);
    }

    private void resetInactivityTimer() {
        stopInactivityTimer();
        startInactivityTimer();
    }

    private void onUserInactive() {
        Intent intent = new Intent(MainActivity.this, LockActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        resetInactivityTimer(); // reset on any touch
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        resetInactivityTimer();
    }

    @Override
    protected void onResume() {
        super.onResume();
        startInactivityTimer();

        rajawaliSurfaceView.onResume();

        sensorManager.registerListener(gyroListener, gyroscope, SensorManager.SENSOR_DELAY_GAME);
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopInactivityTimer();

        rajawaliSurfaceView.onPause();

        sensorManager.unregisterListener(gyroListener);
    }


    private SensorEventListener gyroListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {

            float rotX = event.values[0]; // up/down
            float rotY = event.values[1]; // left/right

            renderer.rotate(-rotY * 5, -rotX * 5);
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    };



}