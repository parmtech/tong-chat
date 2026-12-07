package com.parmtech.tongchat;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.graphics.Color;
import android.graphics.Insets;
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
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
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
    private static final String SESSION_KEY = "tong-chat-gateway-session";
    private static final int DICTATE_REQUEST = 102;
    private static final int MAX_RESPONSE = 3 * 1024 * 1024;
    private static final Map<String, String> ASSET_TYPES = headers(
            "/index.html", "text/html", "/app.css", "text/css", "/app.js", "application/javascript");

    private final ExecutorService requests = Executors.newFixedThreadPool(3);
    private SharedPreferences preferences;
    private WebView web;
    private FrameLayout frame;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        preferences = getSharedPreferences("gateway", MODE_PRIVATE);
        frame = new FrameLayout(this);
        web = new WebView(this);
        frame.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(frame);
        applyTheme((getResources().getConfiguration().uiMode & 0x30) == 0x20 ? "dark" : "light");
        setupInsets();
        web.getSettings().setJavaScriptEnabled(true);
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
                            "Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
                            "X-Content-Type-Options", "nosniff"), getAssets().open(file.substring(1)));
                } catch (IOException error) {
                    return blocked();
                }
            }
        });
        web.addJavascriptInterface(new Bridge(), "Tom");
        web.loadUrl(ASSET_ORIGIN + "/index.html");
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

    private String validatedEndpoint(String value) throws IllegalArgumentException {
        URI address = URI.create(value.trim());
        if (address.getHost() == null || address.getUserInfo() != null || address.getQuery() != null ||
                address.getFragment() != null || !address.getPath().matches("/?")) {
            throw new IllegalArgumentException("Use a gateway origin, such as https://router.example.com.");
        }
        boolean debug = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        boolean localDebug = debug && "http".equals(address.getScheme())
                && ("10.0.2.2".equals(address.getHost()) || "127.0.0.1".equals(address.getHost()));
        if (!"https".equals(address.getScheme()) && !localDebug) {
            throw new IllegalArgumentException("The gateway must use HTTPS.");
        }
        return address.getScheme() + "://" + address.getRawAuthority();
    }

    private static boolean validRequest(String method, String path) {
        return ("GET".equals(method) && ("/v1/providers".equals(path) || "/v1/models".equals(path)))
                || ("POST".equals(method) && ("/v1/keys".equals(path) || "/v1/chat".equals(path)))
                || ("PUT".equals(method) && path.matches("/v1/providers/[a-z]+"))
                || ("DELETE".equals(method) && path.matches("/v1/keys/[a-f0-9-]+"));
    }

    private JSONObject perform(String endpoint, String token, String method, String path, String body) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) URI.create(endpoint + path).toURL().openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod(method);
            connection.setConnectTimeout(12_000);
            connection.setReadTimeout(100_000);
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("Accept", "application/json");
            if ("POST".equals(method) || "PUT".equals(method)) {
                byte[] data = body.getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(data.length);
                connection.setRequestProperty("Content-Type", "application/json");
                try (var output = connection.getOutputStream()) { output.write(data); }
            }
            int status = connection.getResponseCode();
            InputStream response = status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream();
            if (response == null) return json("error", "The gateway returned HTTP " + status + ".");
            try (InputStream stream = response; ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = stream.read(buffer)) != -1) {
                    if (bytes.size() + count > MAX_RESPONSE) return json("error", "The gateway response is too large.");
                    bytes.write(buffer, 0, count);
                }
                JSONObject parsed = new JSONObject(bytes.toString(StandardCharsets.UTF_8.name()));
                if ((status < 200 || status >= 300) && !parsed.has("error")) {
                    return json("error", "The gateway returned HTTP " + status + ".");
                }
                return parsed;
            }
        } finally {
            connection.disconnect();
        }
    }

    private synchronized SecretKey sessionKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(SESSION_KEY)) return (SecretKey) store.getKey(SESSION_KEY, null);
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(SESSION_KEY, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }

    private void storeSession(String address, String token) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, sessionKey());
        cipher.updateAAD(address.getBytes(StandardCharsets.UTF_8));
        byte[] encrypted = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
        boolean saved = preferences.edit().putString("address", address)
                .putString("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                .putString("token", Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit();
        if (!saved) throw new IOException("Session could not be saved.");
    }

    private String loadToken(String address) throws Exception {
        String iv = preferences.getString("iv", "");
        String token = preferences.getString("token", "");
        if (iv.isEmpty() || token.isEmpty()) return "";
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, sessionKey(), new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
        cipher.updateAAD(address.getBytes(StandardCharsets.UTF_8));
        return new String(cipher.doFinal(Base64.decode(token, Base64.NO_WRAP)), StandardCharsets.UTF_8);
    }

    private final class Bridge {
        @JavascriptInterface
        public String address() {
            return preferences.getString("address", "");
        }

        @JavascriptInterface
        public void request(String id, String method, String path, String body) {
            if (!validRequest(method, path) || body == null || body.length() > 256 * 1024) {
                failure(id, "This request is not supported.");
                return;
            }
            requests.execute(() -> {
                try {
                    String address = preferences.getString("address", "");
                    if (address.isEmpty()) { failure(id, "Connect a gateway in Settings."); return; }
                    deliver(id, perform(address, loadToken(address), method, path, body));
                } catch (Exception error) {
                    failure(id, "The gateway is unavailable. Check the connection in Settings.");
                }
            });
        }

        @JavascriptInterface
        public void connect(String id, String site, String token) {
            requests.execute(() -> {
                try {
                    String address = validatedEndpoint(site);
                    if (token.length() < 32 || token.length() > 512 || !token.matches("[A-Za-z0-9._~+/=-]+")) {
                        failure(id, "Enter the gateway access token.");
                        return;
                    }
                    JSONObject result = perform(address, token, "GET", "/v1/providers", "");
                    if (!result.has("error")) storeSession(address, token);
                    deliver(id, result);
                } catch (IllegalArgumentException error) {
                    failure(id, "Enter a valid HTTPS gateway origin.");
                } catch (Exception error) {
                    failure(id, "Could not connect to the gateway.");
                }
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
        web.removeJavascriptInterface("Tom");
        frame.removeView(web);
        web.destroy();
        super.onDestroy();
    }
}
