package app.fayles;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;

public class MainActivity extends Activity {
    private static final int BG = 0xFF06070C;
    private static final int REQ_FILE = 7;
    static WeakReference<MainActivity> current = new WeakReference<>(null);
    static LocalServer server;
    private WebView web;
    private ValueCallback<Uri[]> fileCb;

    @SuppressWarnings("deprecation")
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        current = new WeakReference<>(this);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        web = new WebView(this);
        web.setBackgroundColor(BG);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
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

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUserAgentString(s.getUserAgentString() + " Fayles/1.0");
        web.addJavascriptInterface(new Bridge(getApplicationContext()), "FaylesNative");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if ("127.0.0.1".equals(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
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

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }

        new Thread(() -> {
            try {
                synchronized (MainActivity.class) {
                    if (server == null) server = new LocalServer(getApplicationContext());
                }
                String u = server.base();
                runOnUiThread(() -> web.loadUrl(u));
                checkUpdate();
            } catch (Exception e) {
                runOnUiThread(() -> web.loadData("<body style='background:#06070c;color:#fff;font-family:sans-serif;padding:24px'>Fayles gagal memulai: "
                        + e.getMessage() + "</body>", "text/html", "utf-8"));
            }
        }).start();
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
        web.evaluateJavascript("window.faylesBack?faylesBack():false", v -> {
            if (!"true".equals(v)) moveTaskToBack(true);
        });
    }

    @Override
    protected void onDestroy() {
        if (isFinishing()) {
            stopService(new Intent(this, PlaybackService.class));
            web.destroy();
        }
        super.onDestroy();
    }

    /** Kirim perintah dari notifikasi ke tampilan. */
    static void command(String cmd) {
        MainActivity a = current.get();
        if (a == null || a.web == null) return;
        a.runOnUiThread(() -> a.web.evaluateJavascript("window.faylesCmd&&faylesCmd('" + cmd + "')", null));
    }

    static final class Bridge {
        private final Context ctx;
        private final Handler main = new Handler(Looper.getMainLooper());

        Bridge(Context c) { ctx = c; }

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
