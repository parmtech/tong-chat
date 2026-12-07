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

    private static boolean validRequest(String method, String path) {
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
                    deliver(id, router.request(method, path, body));
                } catch (DirectRouter.Failure error) {
                    failure(id, error.getMessage());
                } catch (Exception error) {
                    failure(id, "Could not complete this request. Try again.");
                }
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
