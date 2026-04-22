package com.example.tinkeroffline;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONObject;

import java.io.*;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public class SecureApiHelper {

    public interface Callback {
        void onResult(String result);
        void onError(Exception e);
    }

    private static final String SERVER_KEY_URL =
            "http://192.168.189.162/test/api/server-key";
    private static final String SECURE_REQUEST_URL =
            "http://192.168.189.162/test/api/secure-request";

    public static void sendSecureMessage(final String message, final Callback callback) {
        new Thread(() -> {
            try {
                // 1️⃣ Generate ECC key pair (Android default provider)
                KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
                kpg.initialize(new ECGenParameterSpec("secp256r1"));
                KeyPair clientKP = kpg.generateKeyPair();

                // 2️⃣ GET server public key
                JSONObject serverJson = httpGetJson(SERVER_KEY_URL);
                BigInteger serverX = new BigInteger(serverJson.getString("x"), 16);
                BigInteger serverY = new BigInteger(serverJson.getString("y"), 16);

                java.security.spec.ECPoint serverPoint =
                        new java.security.spec.ECPoint(serverX, serverY);
                java.security.spec.ECParameterSpec ecSpec =
                        ((java.security.interfaces.ECPublicKey) clientKP.getPublic()).getParams();
                java.security.spec.ECPublicKeySpec serverKeySpec =
                        new java.security.spec.ECPublicKeySpec(serverPoint, ecSpec);
                KeyFactory kf = KeyFactory.getInstance("EC");
                PublicKey serverPub = kf.generatePublic(serverKeySpec);

                // 3️⃣ Compute shared secret (ECDH)
                KeyAgreement ka = KeyAgreement.getInstance("ECDH");
                ka.init(clientKP.getPrivate());
                ka.doPhase(serverPub, true);
                byte[] sharedSecretBytes = ka.generateSecret();

                // 4️⃣ Convert shared secret to hex string (like PHP GMP -> hex)
                String sharedHex = bytesToHex(sharedSecretBytes);

                // 5️⃣ Derive keys (match PHP)
                MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
                byte[] keyMaterial = sha256.digest(sharedHex.getBytes("UTF-8"));
                byte[] encKey = Arrays.copyOfRange(keyMaterial, 0, 32);
                byte[] macKey = sha256.digest(keyMaterial); // MAC key = SHA256(keyMaterial)

                // 6️⃣ AES-256-CBC encryption
                byte[] iv = new byte[16]; // 16-byte IV
                new SecureRandom().nextBytes(iv);
                Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
                cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(encKey, "AES"), new IvParameterSpec(iv));
                byte[] cipherText = cipher.doFinal(message.getBytes("UTF-8"));

                // 7️⃣ HMAC-SHA256 (IV || ciphertext)
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(macKey, "HmacSHA256"));
                byte[] macBytes = mac.doFinal(concat(iv, cipherText));

                // 8️⃣ Build JSON payload
                JSONObject post = new JSONObject();
                post.put("x", ((java.security.interfaces.ECPublicKey) clientKP.getPublic())
                        .getW().getAffineX().toString(16));
                post.put("y", ((java.security.interfaces.ECPublicKey) clientKP.getPublic())
                        .getW().getAffineY().toString(16));
                post.put("data", Base64.encodeToString(cipherText, Base64.NO_WRAP));
                post.put("iv", Base64.encodeToString(iv, Base64.NO_WRAP));
                post.put("mac", Base64.encodeToString(macBytes, Base64.NO_WRAP));

                // 9️⃣ POST to server
                String response = httpPostJson(SECURE_REQUEST_URL, post.toString());

                // 🔟 Return result to UI thread
                new Handler(Looper.getMainLooper()).post(() -> callback.onResult(response));

            } catch (Exception e) {
                new Handler(Looper.getMainLooper()).post(() -> callback.onError(e));
            }
        }).start();
    }

    // ===== HTTP GET helper =====
    private static JSONObject httpGetJson(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        return new JSONObject(readStream(is));
    }

    // ===== HTTP POST helper =====
    private static String httpPostJson(String urlStr, String json) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setDoOutput(true);
        OutputStream os = conn.getOutputStream();
        os.write(json.getBytes("UTF-8"));
        os.close();
        InputStream is = (conn.getResponseCode() >= 200 && conn.getResponseCode() < 300)
                ? conn.getInputStream() : conn.getErrorStream();
        return readStream(is);
    }

    // ===== Stream to string =====
    private static String readStream(InputStream is) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int r;
        while ((r = is.read(buf)) != -1) baos.write(buf, 0, r);
        return new String(baos.toByteArray(), "UTF-8");
    }

    // ===== Concat byte arrays =====
    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    // ===== Convert bytes to hex string (like PHP gmp_strval) =====
    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }
}
