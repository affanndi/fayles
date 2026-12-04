package app.fayles;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

public class MainActivity extends Activity {
    private static final int BG = 0xFF05060B;
    private static final int REQ_FILE = 7;
    static final String YTM = "https://music.youtube.com";
    static final String LOGIN_URL = "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com%2F";

    static WeakReference<MainActivity> current = new WeakReference<>(null);
    static LocalServer server;

    private WebView ui, yt;
    private LinearLayout ytBox, loginBar;
    private TextView loginTitle;
    private boolean loginMode;
    private String ytScript = "";
    private ValueCallback<Uri[]> fileCb;
    private final Handler main = new Handler(Looper.getMainLooper());

    @SuppressWarnings("deprecation")
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        current = new WeakReference<>(this);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        try { ytScript = new String(Yt.readAll(getAssets().open("yt-player.js")), StandardCharsets.UTF_8); } catch (Exception ignored) { }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        // Lapisan bawah: pemutar YouTube Music (juga dipakai untuk login Google).
        ytBox = new LinearLayout(this);
        ytBox.setOrientation(LinearLayout.VERTICAL);
        ytBox.setBackgroundColor(BG);
        loginBar = new LinearLayout(this);
        loginBar.setOrientation(LinearLayout.HORIZONTAL);
        loginBar.setGravity(Gravity.CENTER_VERTICAL);
        loginBar.setBackgroundColor(0xFF10121C);
        int pad = dp(12);
        loginBar.setPadding(pad, dp(8), pad, dp(8));
        loginTitle = new TextView(this);
        loginTitle.setText("Masuk ke YouTube Music");
        loginTitle.setTextColor(Color.WHITE);
        loginTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        loginBar.addView(loginTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        Button done = new Button(this);
        done.setText("Selesai");
        done.setOnClickListener(v -> endLogin());
        loginBar.addView(done);
        loginBar.setVisibility(View.GONE);
        ytBox.addView(loginBar, new LinearLayout.LayoutParams(-1, -2));
        yt = new WebView(this);
        ytBox.addView(yt, new LinearLayout.LayoutParams(-1, 0, 1f));
        root.addView(ytBox, new FrameLayout.LayoutParams(-1, -1));

        // Lapisan atas: tampilan Fayles.
        ui = new WebView(this);
        ui.setBackgroundColor(BG);
        root.addView(ui, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(i.left, i.top, i.right, i.bottom);
            } else {
                v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });

        setupYt();
        setupUi();

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }

        new Thread(() -> {
            try {
                synchronized (MainActivity.class) {
                    if (server == null) server = new LocalServer(getApplicationContext());
                }
                String u = server.base();
                runOnUiThread(() -> ui.loadUrl(u));
                checkUpdate();
            } catch (Exception e) {
                runOnUiThread(() -> ui.loadData("<body style='background:#05060b;color:#fff;font-family:sans-serif;padding:24px'>Fayles gagal memulai: "
                        + e.getMessage() + "</body>", "text/html", "utf-8"));
            }
        }).start();
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    // ---------- pemutar YouTube Music ----------
    private void setupYt() {
        WebSettings s = yt.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUserAgentString(Yt.UA);
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(yt, true);
        yt.addJavascriptInterface(new YtBridge(), "YtBridge");
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) && !ytScript.isEmpty()) {
            try { WebViewCompat.addDocumentStartJavaScript(yt, ytScript, Collections.singleton(YTM)); } catch (Exception ignored) { }
        }
        yt.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView v, String url) {
                if (url != null && url.startsWith(YTM)) {
                    if (!ytScript.isEmpty()) v.evaluateJavascript(ytScript, null);
                    if (loginMode && Yt.loggedIn()) endLogin();
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                String host = req.getUrl().getHost();
                if (host == null) return true;
                // Hanya domain Google/YouTube yang boleh dibuka di dalam pemutar dan halaman login.
                return !(host.endsWith("youtube.com") || host.endsWith("google.com") || host.endsWith("google.co.id")
                        || host.endsWith("gstatic.com") || host.endsWith("googleusercontent.com") || host.endsWith("youtube-nocookie.com"));
            }
        });
        yt.setWebChromeClient(new WebChromeClient());
        yt.loadUrl(YTM + "/");
    }

    final class YtBridge {
        @JavascriptInterface
        public void state(String json) {
            String safe;
            try { safe = new JSONObject(json).toString(); } catch (Exception e) { return; }
            main.post(() -> {
                if (ui != null) ui.evaluateJavascript("window.faylesPlayer&&faylesPlayer(" + safe + ")", null);
            });
        }
    }

    private void ytLoad(String id) {
        if (!id.matches("[\\w-]{11}")) return;
        yt.evaluateJavascript("window.__fyLoad?__fyLoad('" + id + "'):false", r -> {
            if (!"true".equals(r)) yt.loadUrl(YTM + "/watch?v=" + id);
        });
    }

    private void ytCmd(String cmd, double arg) {
        yt.evaluateJavascript("window.__fyCmd&&__fyCmd('" + cmd + "'," + arg + ")", null);
    }

    // ---------- login ----------
    private void startLogin() {
        loginMode = true;
        ytCmd("pause", 0);
        loginTitle.setText("Masuk ke YouTube Music");
        loginBar.setVisibility(View.VISIBLE);
        ui.setVisibility(View.INVISIBLE);
        yt.loadUrl(LOGIN_URL);
    }

    private void endLogin() {
        if (!loginMode) return;
        loginMode = false;
        loginBar.setVisibility(View.GONE);
        ui.setVisibility(View.VISIBLE);
        CookieManager.getInstance().flush();
        Yt.visitor = "";
        if (!String.valueOf(yt.getUrl()).startsWith(YTM)) yt.loadUrl(YTM + "/");
        ui.evaluateJavascript("window.faylesAccountChanged&&faylesAccountChanged()", null);
    }

    private void logout() {
        CookieManager cm = CookieManager.getInstance();
        cm.removeAllCookies(ok -> {
            cm.flush();
            Yt.visitor = "";
            yt.loadUrl(YTM + "/");
            ui.evaluateJavascript("window.faylesAccountChanged&&faylesAccountChanged()", null);
        });
    }

    // ---------- tampilan Fayles ----------
    private void setupUi() {
        WebSettings s = ui.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUserAgentString(s.getUserAgentString() + " Fayles/" + BuildConfig.VERSION_NAME);
        ui.addJavascriptInterface(new Bridge(getApplicationContext()), "FaylesNative");
        ui.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if ("127.0.0.1".equals(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
                return true;
            }
        });
        ui.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                try {
                    Intent i = params.createIntent();
                    if (params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    startActivityForResult(i, REQ_FILE);
                } catch (Exception e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }
        });
    }

    /** Cek GitHub Releases sekali sehari; kalau ada APK lebih baru, tawarkan unduhan. */
    private void checkUpdate() {
        String repo = BuildConfig.REPO;
        if (repo.isEmpty()) return;
        SharedPreferences sp = getSharedPreferences("fayles_update", MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (now - sp.getLong("last", 0) < 20 * 3600_000L) return;
        sp.edit().putLong("last", now).apply();
        try {
            Map<String, String> h = new HashMap<>();
            h.put("Accept", "application/vnd.github+json");
            h.put("User-Agent", "Fayles");
            String s = Yt.http("GET", "https://api.github.com/repos/" + repo + "/releases/latest", null, h);
            if (s == null) return;
            JSONObject j = new JSONObject(s);
            String tag = j.optString("tag_name", "");
            int build;
            try { build = Integer.parseInt(tag.replaceAll(".*\\.", "")); } catch (Exception e) { return; }
            if (build <= BuildConfig.VERSION_CODE) return;
            String url = j.optString("html_url", "https://github.com/" + repo + "/releases/latest");
            JSONArray assets = j.optJSONArray("assets");
            if (assets != null) for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a != null && a.optString("name").endsWith(".apk")) { url = a.optString("browser_download_url", url); break; }
            }
            final String dl = url;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                        .setTitle("Versi baru tersedia")
                        .setMessage("Fayles " + tag + " sudah ada (kamu memakai " + BuildConfig.VERSION_NAME + "). Unduh dan pasang sekarang?")
                        .setPositiveButton("Unduh", (d, w) -> {
                            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(dl))); } catch (Exception ignored) { }
                        })
                        .setNegativeButton("Nanti", null)
                        .show();
            });
        } catch (Exception ignored) { }
    }

    @SuppressWarnings("deprecation")
    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_FILE || fileCb == null) return;
        Uri[] out = null;
        if (res == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                int n = data.getClipData().getItemCount();
                out = new Uri[n];
                for (int i = 0; i < n; i++) out[i] = data.getClipData().getItemAt(i).getUri();
            } else if (data.getData() != null) out = new Uri[]{data.getData()};
        }
        fileCb.onReceiveValue(out);
        fileCb = null;
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (loginMode) {
            if (yt.canGoBack()) yt.goBack(); else endLogin();
            return;
        }
        ui.evaluateJavascript("window.faylesBack?faylesBack():false", v -> {
            if (!"true".equals(v)) moveTaskToBack(true);
        });
    }

    @Override
    protected void onDestroy() {
        if (isFinishing()) {
            stopService(new Intent(this, PlaybackService.class));
            ui.destroy();
            yt.destroy();
        }
        super.onDestroy();
    }

    /** Kirim perintah dari notifikasi ke tampilan. */
    static void command(String cmd) {
        MainActivity a = current.get();
        if (a == null || a.ui == null) return;
        a.runOnUiThread(() -> a.ui.evaluateJavascript("window.faylesCmd&&faylesCmd('" + cmd + "')", null));
    }

    final class Bridge {
        private final Context ctx;

        Bridge(Context c) { ctx = c; }

        @JavascriptInterface public void ytLoad(String id) { main.post(() -> MainActivity.this.ytLoad(id)); }
        @JavascriptInterface public void ytPlay() { main.post(() -> ytCmd("play", 0)); }
        @JavascriptInterface public void ytPause() { main.post(() -> ytCmd("pause", 0)); }
        @JavascriptInterface public void ytSeek(double t) { main.post(() -> ytCmd("seek", t)); }
        @JavascriptInterface public void login() { main.post(MainActivity.this::startLogin); }
        @JavascriptInterface public void logout() { main.post(MainActivity.this::logout); }
        @JavascriptInterface public boolean loggedIn() { return Yt.loggedIn(); }
        @JavascriptInterface public String version() { return BuildConfig.VERSION_NAME; }

        @JavascriptInterface
        public void share(String text) {
            main.post(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
                    startActivity(Intent.createChooser(i, "Bagikan lagu"));
                } catch (Exception ignored) { }
            });
        }

        @JavascriptInterface
        public void state(boolean playing, String title, String artist) {
            main.post(() -> {
                PlaybackService svc = PlaybackService.inst;
                if (svc != null) { svc.update(playing, title, artist); return; }
                if (!playing) return;
                Intent i = new Intent(ctx, PlaybackService.class).setAction(PlaybackService.ACT_UPDATE)
                        .putExtra("playing", true).putExtra("title", title).putExtra("artist", artist);
                try {
                    if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i); else ctx.startService(i);
                } catch (Exception ignored) { }
            });
        }
    }
}
