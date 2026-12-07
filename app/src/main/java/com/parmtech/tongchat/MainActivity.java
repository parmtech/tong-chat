package com.parmtech.tongchat;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.util.Base64;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class MainActivity extends Activity {
    private static final String ASSET_HOST = "appassets.androidplatform.net";
    private static final String ASSET_ORIGIN = "https://" + ASSET_HOST;
    private static final String VAULT_KEY = "tong-chat-direct-provider-vault";
    private static final int DICTATE_REQUEST = 102;
    private static final Map<String, String> ASSET_TYPES = headers(
            "/index.html", "text/html", "/app.css", "text/css", "/app.js", "application/javascript");

    private final ExecutorService requests = Executors.newFixedThreadPool(3);
    private SharedPreferences preferences;
    private DirectRouter router;
    private volatile Uri attachmentUri;
    private volatile byte[] cameraImage;
    private volatile String attachmentType;
    private android.speech.tts.TextToSpeech speech;
    private boolean speechReady;
    private WebView web;
    private FrameLayout frame;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        preferences = getSharedPreferences("provider-vault", MODE_PRIVATE);
        router = new DirectRouter(new DirectRouter.Vault() {
            @Override public String load() throws Exception { return loadVault(); }
            @Override public void save(String value) throws Exception { storeVault(value); }
        }, DirectRouter::https);
        frame = new FrameLayout(this);
        web = new WebView(this);
        frame.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(frame);
        applyTheme((getResources().getConfiguration().uiMode & 0x30) == 0x20 ? "dark" : "light");
        setupInsets();
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setMediaPlaybackRequiresUserGesture(false);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setBuiltInZoomControls(false);
        web.getSettings().setSupportMultipleWindows(false);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !request.getUrl().toString().equals(ASSET_ORIGIN + "/index.html");
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (!"https".equals(request.getUrl().getScheme()) || !ASSET_HOST.equals(request.getUrl().getHost())) {
                    return blocked();
                }
                String file = request.getUrl().getPath();
                String type = file == null ? null : ASSET_TYPES.get(file);
                if (type == null) return blocked();
                try {
                    return new WebResourceResponse(type, "UTF-8", 200, "OK", headers(
                            "Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; media-src data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
                            "X-Content-Type-Options", "nosniff"), getAssets().open(file.substring(1)));
                } catch (IOException error) {
                    return blocked();
                }
            }
        });
        web.addJavascriptInterface(new Bridge(), "Tom");
        web.loadUrl(ASSET_ORIGIN + "/index.html");
        speech = new android.speech.tts.TextToSpeech(this,status -> speechReady = status == android.speech.tts.TextToSpeech.SUCCESS);
    }

    private WebResourceResponse blocked() {
        return new WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", headers(),
                new ByteArrayInputStream(new byte[0]));
    }

    private static Map<String, String> headers(String... pairs) {
        Map<String, String> values = new HashMap<>();
        for (int index = 0; index < pairs.length; index += 2) values.put(pairs[index], pairs[index + 1]);
        return values;
    }

    private void setupInsets() {
        if (Build.VERSION.SDK_INT < 30) return;
        getWindow().setDecorFitsSystemWindows(false);
        frame.setOnApplyWindowInsetsListener((view, windowInsets) -> {
            Insets safe = windowInsets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            Insets keyboard = windowInsets.getInsets(WindowInsets.Type.ime());
            view.setPadding(safe.left, safe.top, safe.right, Math.max(safe.bottom, keyboard.bottom));
            return windowInsets;
        });
        frame.requestApplyInsets();
    }

    private void applyTheme(String theme) {
        boolean dark = "dark".equals(theme);
        int background = Color.parseColor(dark ? "#191A18" : "#FCFBF8");
        frame.setBackgroundColor(background);
        web.setBackgroundColor(background);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = frame.getWindowInsetsController();
            if (controller != null) {
                int masks = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS |
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(dark ? 0 : masks, masks);
            }
        } else {
            getWindow().setStatusBarColor(background);
            getWindow().setNavigationBarColor(background);
            frame.setSystemUiVisibility(dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR |
                    View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
    }

    private JSONObject json(String key, Object value) {
        JSONObject object = new JSONObject();
        try { object.put(key, value); } catch (JSONException error) { throw new IllegalArgumentException(error); }
        return object;
    }

    private void deliver(String id, JSONObject value) {
        runOnUiThread(() -> {
            if (isDestroyed()) return;
            web.evaluateJavascript("window.tomReceive(" + JSONObject.quote(id) + "," + value + ")", null);
        });
    }

    private void failure(String id, String error) {
        deliver(id, json("error", error));
    }

    private static boolean validRequest(String method, String path) {
        if ("GET".equals(method) && ("/v1/voice".equals(path) || "/v1/mcp".equals(path))) return true;
        if ("POST".equals(method) && ("/v1/mcp".equals(path) || path.matches("/v1/mcp/[a-f0-9-]+/(tools|call)"))) return true;
        if ("DELETE".equals(method) && path.matches("/v1/mcp/[a-f0-9-]+")) return true;
        return ("GET".equals(method) && ("/v1/providers".equals(path) || "/v1/models".equals(path)))
                || ("POST".equals(method) && ("/v1/keys".equals(path) || "/v1/chat".equals(path)))
                || ("PUT".equals(method) && path.matches("/v1/providers/[a-z]+"))
                || ("DELETE".equals(method) && path.matches("/v1/keys/[a-f0-9-]+"));
    }

    private synchronized SecretKey vaultKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(VAULT_KEY)) return (SecretKey) store.getKey(VAULT_KEY, null);
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(VAULT_KEY, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }

    private void storeVault(String plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, vaultKey());
        byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        boolean saved = preferences.edit().putString("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                .putString("vault", Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit();
        if (!saved) throw new IOException("Provider keys could not be saved.");
    }

    private String loadVault() throws Exception {
        String iv = preferences.getString("iv", "");
        String data = preferences.getString("vault", "");
        if (iv.isEmpty() && data.isEmpty()) return "";
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, vaultKey(), new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
        return new String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)), StandardCharsets.UTF_8);
    }

    private final class Bridge {
        @JavascriptInterface
        public void request(String id, String method, String path, String body) {
            if (!validRequest(method, path) || body == null || body.length() > 256 * 1024) {
                failure(id, "This request is not supported.");
                return;
            }
            requests.execute(() -> {
                try {
                    if ("/v1/chat".equals(path) && new JSONObject(body).optBoolean("attach")) {
                        JSONObject request = new JSONObject(body);
                        if (attachmentType == null || !request.optString("provider").equals("openai"))
                            throw new DirectRouter.Failure(400,"Choose a supported OpenAI model for this attachment.");
                        byte[] data = cameraImage;
                        if (data == null && attachmentUri != null) try (var input = getContentResolver().openInputStream(attachmentUri);
                                var output = new java.io.ByteArrayOutputStream()) {
                            if (input == null) throw new IOException();
                            byte[] buffer = new byte[8192];
                            int length;
                            while ((length = input.read(buffer)) != -1) {
                                if (output.size() + length > 49_000_000)
                                    throw new DirectRouter.Failure(400,"OpenAI attachment requests in this build accept up to 49 MB.");
                                output.write(buffer,0,length);
                            }
                            data = output.toByteArray();
                        }
                        if (data == null) throw new DirectRouter.Failure(400,"Select the attachment again.");
                        request.put("attachmentType",attachmentType).put("attachmentData",Base64.encodeToString(data,Base64.NO_WRAP));
                        bodyForAttachment(id, method, path, request);
                    } else deliver(id, router.request(method, path, body));
                } catch (DirectRouter.Failure error) {
                    failure(id, error.getMessage());
                } catch (Exception error) {
                    failure(id, "Could not complete this request. Try again.");
                }
            });
        }

        private void bodyForAttachment(String id,String method,String path,JSONObject request) throws Exception {
            deliver(id,router.request(method,path,request.toString()));
        }

        @JavascriptInterface
        public void pick(String kind) {
            runOnUiThread(() -> {
                Intent intent = "camera".equals(kind) ? new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE)
                        : new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("photo".equals(kind) ? "image/*" : "*/*");
                try { startActivityForResult(intent,"camera".equals(kind) ? 104 : 103); }
                catch (ActivityNotFoundException error) { web.evaluateJavascript("window.tomAttachment(null)",null); }
            });
        }

        @JavascriptInterface
        public void speak(String value) {
            runOnUiThread(() -> {
                if (speechReady && speech != null) speech.speak(value.substring(0,Math.min(3900,value.length())),
                        android.speech.tts.TextToSpeech.QUEUE_FLUSH,null,"chat-reply");
            });
        }

        @JavascriptInterface
        public void notifyStatus(String title, String message) {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},109);
                    return;
                }
                android.app.NotificationManager manager = getSystemService(android.app.NotificationManager.class);
                if (manager == null || !manager.areNotificationsEnabled()) return;
                manager.createNotificationChannel(new android.app.NotificationChannel("task-status","Task and API status",
                        android.app.NotificationManager.IMPORTANCE_DEFAULT));
                var launch = android.app.PendingIntent.getActivity(MainActivity.this,0,
                        new Intent(MainActivity.this,MainActivity.class),android.app.PendingIntent.FLAG_IMMUTABLE);
                manager.notify(31,new android.app.Notification.Builder(MainActivity.this,"task-status").setSmallIcon(R.drawable.ic_tom_router)
                        .setContentTitle(title).setContentText(message).setContentIntent(launch).setAutoCancel(true).build());
            });
        }

        @JavascriptInterface
        public void keyPage(String provider) {
            runOnUiThread(() -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(DirectRouter.keyPage(provider))));
                } catch (DirectRouter.Failure | ActivityNotFoundException ignored) { }
            });
        }

        @JavascriptInterface
        public void theme(String value) {
            runOnUiThread(() -> applyTheme(value));
        }

        @JavascriptInterface
        public void dictate() {
            runOnUiThread(() -> {
                Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                try {
                    startActivityForResult(intent, DICTATE_REQUEST);
                } catch (ActivityNotFoundException error) {
                    web.evaluateJavascript("window.tomDictation(null)", null);
                }
            });
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if ((request == 103 || request == 104) && result == RESULT_OK && data != null) {
            try {
                String label;
                if (request == 104) {
                    Object image = data.getExtras() == null ? null : data.getExtras().get("data");
                    if (!(image instanceof android.graphics.Bitmap)) throw new IOException();
                    var bytes = new java.io.ByteArrayOutputStream();
                    ((android.graphics.Bitmap)image).compress(android.graphics.Bitmap.CompressFormat.JPEG,90,bytes);
                    cameraImage = bytes.toByteArray(); attachmentUri = null; attachmentType = "image/jpeg"; label = "Camera photo";
                } else {
                    Uri uri = data.getData();
                    if (uri == null) throw new IOException();
                    label = "Attachment";
                    try (var cursor = getContentResolver().query(uri,null,null,null,null)) {
                        if (cursor != null && cursor.moveToFirst()) {
                            int size = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE);
                            int name = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                            if (size >= 0 && !cursor.isNull(size) && cursor.getLong(size) > 100_000_000)
                                throw new DirectRouter.Failure(400,"Files must be 100 MB or smaller.");
                            if (name >= 0) label = cursor.getString(name);
                        }
                    }
                    attachmentType = getContentResolver().getType(uri);
                    attachmentUri = uri; cameraImage = null;
                }
                web.evaluateJavascript("window.tomAttachment(" + JSONObject.quote(label) + ")",null);
            } catch (Exception error) {
                web.evaluateJavascript("window.tomAttachment(null," + JSONObject.quote(error instanceof DirectRouter.Failure ? error.getMessage() : "Unable to read this file.") + ")",null);
            }
            return;
        }
        if (request != DICTATE_REQUEST || result != RESULT_OK || data == null) return;
        ArrayList<String> matches = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (matches != null && !matches.isEmpty()) {
            web.evaluateJavascript("window.tomDictation(" + JSONObject.quote(matches.get(0)) + ")", null);
        }
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.tomBack && window.tomBack()", (result) -> {
            if (!"true".equals(result)) super.onBackPressed();
        });
    }

    @Override
    protected void onDestroy() {
        requests.shutdownNow();
        if (speech != null) speech.shutdown();
        web.removeJavascriptInterface("Tom");
        frame.removeView(web);
        web.destroy();
        super.onDestroy();
    }
}
