package com.bayurmdn.catatemas;

import android.annotation.TargetApi;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final String PREFS = "catatemas";
    private static final String KEY_DATA = "data";
    private static final int BACKGROUND = Color.rgb(0x1D, 0x1F, 0x20);

    private WebView webView;
    private final ExecutorService io = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean firstResume = true;
    private float insetTop, insetBottom; // CSS px

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        webView = new WebView(this);
        webView.setBackgroundColor(BACKGROUND);
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                pushInsets();
            }
        });
        webView.addJavascriptInterface(new Bridge(), "Native");
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BACKGROUND);
        root.addView(webView);
        setContentView(root);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) drawBehindSystemBars(root);
        webView.loadUrl("file:///android_asset/index.html");
    }

    /**
     * Android 15 always draws the app behind the system bars, so do the same from Android 11 on:
     * the page pads itself by the bar heights and the root view makes room for the keyboard.
     */
    @TargetApi(Build.VERSION_CODES.R)
    private void drawBehindSystemBars(FrameLayout root) {
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            int ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
            v.setPadding(bars.left, 0, bars.right, ime);
            float density = getResources().getDisplayMetrics().density;
            insetTop = bars.top / density;
            insetBottom = ime > 0 ? 0 : bars.bottom / density;
            pushInsets();
            return WindowInsets.CONSUMED;
        });
    }

    private void pushInsets() {
        webView.evaluateJavascript(String.format(Locale.US,
                "window.setInsets && window.setInsets(%.2f,%.2f)", insetTop, insetBottom), null);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (firstResume) { firstResume = false; return; }
        // Refresh prices every time the user comes back to the app.
        webView.evaluateJavascript("window.onAppResume && window.onAppResume()", null);
    }

    @Override
    public void onBackPressed() {
        webView.evaluateJavascript("window.handleBack ? window.handleBack() : false", value -> {
            if (!"true".equals(value)) MainActivity.super.onBackPressed();
        });
    }

    @Override
    protected void onDestroy() {
        io.shutdownNow();
        super.onDestroy();
    }

    private class Bridge {
        private SharedPreferences prefs() {
            return getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        }

        @JavascriptInterface
        public String load() {
            return prefs().getString(KEY_DATA, "");
        }

        @JavascriptInterface
        public void save(String json) {
            prefs().edit().putString(KEY_DATA, json).apply();
        }

        /** Async HTTP GET; result delivered to window.__nativeCb(id, ok, body). */
        @JavascriptInterface
        public void httpGet(final String id, final String url) {
            io.execute(() -> {
                boolean ok;
                String body;
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(15000);
                    c.setRequestProperty("Accept", "application/json");
                    c.setRequestProperty("User-Agent", "CatatEmas/1.0 (Android)");
                    int code = c.getResponseCode();
                    InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
                    StringBuilder sb = new StringBuilder();
                    if (in != null) {
                        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                            String line;
                            while ((line = r.readLine()) != null) sb.append(line).append('\n');
                        }
                    }
                    ok = code >= 200 && code < 300;
                    body = ok ? sb.toString() : ("HTTP " + code);
                } catch (Exception e) {
                    ok = false;
                    body = e.getClass().getSimpleName() + ": " + e.getMessage();
                } finally {
                    if (c != null) c.disconnect();
                }
                final String js = "window.__nativeCb(" + JSONObject.quote(id) + "," + ok + "," + JSONObject.quote(body) + ")";
                main.post(() -> webView.evaluateJavascript(js, null));
            });
        }
    }
}
