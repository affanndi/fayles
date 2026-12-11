package app.fayles;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import java.io.IOException;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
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

import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;

import com.google.common.util.concurrent.ListenableFuture;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class MainActivity extends Activity {
    private static final int REQ_FILE = 7;
    static final String YTM = "https://music.youtube.com";
    static final String YTM_LOGIN = "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com%2F";

    static WeakReference<MainActivity> current = new WeakReference<>(null);
    static LocalServer server;
    private static final Handler main = new Handler(Looper.getMainLooper());

    private FrameLayout root;
    private WebView ui, ytLogin;

    static long dirSize(java.io.File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long n = 0;
        java.io.File[] fs = f.listFiles();
        if (fs != null) for (java.io.File x : fs) n += dirSize(x);
        return n;
    }

    static void delTree(java.io.File f, boolean self) {
        if (f == null || !f.exists()) return;
        java.io.File[] fs = f.listFiles();
        if (fs != null) for (java.io.File x : fs) delTree(x, true);
        if (self) f.delete();
    }
    private LinearLayout ytBox;
    private ValueCallback<Uri[]> fileCb;
    private MediaController controller;
    private ListenableFuture<MediaController> controllerFuture;
    private boolean dark = true;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        current = new WeakReference<>(this);
        Notifier.schedule(getApplicationContext());
        takeIntent(getIntent());
        SharedPreferences sp = getSharedPreferences("fayles_ui", MODE_PRIVATE);
        dark = sp.getBoolean("dark", true);

        root = new FrameLayout(this);
        ui = new WebView(this);
        root.addView(ui, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        applyTheme(dark);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                // Keyboard: geser tampilan ke atas supaya kolom ketik chat tidak tertutup.
                Insets k = insets.getInsets(WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, Math.max(i.bottom, k.bottom));
            } else {
                v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });

        setupUi();
        connectPlayer();

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }

        new Thread(() -> {
            try {
                synchronized (MainActivity.class) {
                    if (server == null) server = new LocalServer(getApplicationContext());
                }
                String u = server.base();
                int wv = webViewMajor();
                if (wv > 0 && wv < 80) runOnUiThread(this::oldWebView);
                else runOnUiThread(() -> ui.loadUrl(u));
                Np.init();
                checkUpdate();
            } catch (Exception e) {
                runOnUiThread(() -> ui.loadData("<body style='background:#05060b;color:#fff;font-family:sans-serif;padding:24px'>Fayles gagal memulai: "
                        + e.getMessage() + "</body>", "text/html", "utf-8"));
            }
        }).start();
    }

    /** Versi mesin tampilan (Android System WebView / Chrome). */
    private int webViewMajor() {
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("Chrome/(\\d+)").matcher(android.webkit.WebSettings.getDefaultUserAgent(this));
            return m.find() ? Integer.parseInt(m.group(1)) : 0;
        } catch (Throwable t) { return 0; }
    }

    private void oldWebView() {
        String pkg = "com.google.android.webview";
        ui.getSettings().setJavaScriptEnabled(true);
        ui.loadDataWithBaseURL(null, "<meta name=viewport content='width=device-width,initial-scale=1'><body style='margin:0;background:#0a0a0a;color:#fff;font-family:sans-serif;padding:32px 24px;line-height:1.5'>"
                + "<h2 style='margin:0 0 8px'>Satu langkah lagi</h2><p>Fayles butuh <b>Android System WebView</b> versi terbaru agar tampilannya bisa jalan di HP ini.</p>"
                + "<p>Perbarui lewat Play Store (gratis), lalu buka Fayles lagi.</p>"
                + "<a href='market://details?id=" + pkg + "' style='display:block;text-align:center;background:#fff;color:#000;padding:14px;border-radius:14px;text-decoration:none;font-weight:bold;margin-top:20px'>Perbarui Android System WebView</a>"
                + "<a href='https://play.google.com/store/apps/details?id=com.android.chrome' style='display:block;text-align:center;color:#fff;padding:14px;margin-top:8px'>atau perbarui Google Chrome</a></body>", "text/html", "utf-8", null);
    }

    @SuppressWarnings("deprecation")
    private void applyTheme(boolean d) {
        dark = d;
        int bg = d ? 0xFF05060B : 0xFFEEF0F7;
        root.setBackgroundColor(bg);
        ui.setBackgroundColor(bg);
        getWindow().setStatusBarColor(bg);
        getWindow().setNavigationBarColor(bg);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                int f = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(d ? 0 : f, f);
            }
        } else if (Build.VERSION.SDK_INT >= 23) {
            View dv = getWindow().getDecorView();
            int flags = dv.getSystemUiVisibility();
            flags = d ? flags & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR : flags | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) flags = d ? flags & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : flags | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            else if (!d) getWindow().setNavigationBarColor(0xFF4A4D57);
            dv.setSystemUiVisibility(flags);
        } else if (!d) {
            // Android 5: ikon status bar selalu putih, jadi bilah atas dibuat gelap agar tetap terbaca.
            getWindow().setStatusBarColor(0xFF4A4D57);
            getWindow().setNavigationBarColor(0xFF4A4D57);
        }
        getSharedPreferences("fayles_ui", MODE_PRIVATE).edit().putBoolean("dark", d).apply();
    }

    // ---------- pemutar native ----------
    private void connectPlayer() {
        SessionToken token = new SessionToken(this, new ComponentName(this, PlaybackService.class));
        controllerFuture = new MediaController.Builder(this, token).buildAsync();
        controllerFuture.addListener(() -> {
            try {
                controller = controllerFuture.get();
                controller.addListener(new Player.Listener() {
                    @Override
                    public void onEvents(Player player, Player.Events events) { pushState(); }
                });
                pushState();
            } catch (Exception ignored) { }
        }, ContextCompat.getMainExecutor(this));
    }

    static void pushState() {
        MainActivity a = current.get();
        if (a == null || a.ui == null) return;
        a.ui.evaluateJavascript("window.faylesPlayer&&faylesPlayer(" + PlaybackService.state() + ")", null);
    }

    static void toUi(String fn, String arg) {
        MainActivity a = current.get();
        if (a == null || a.ui == null) return;
        main.post(() -> a.ui.evaluateJavascript("window." + fn + "&&" + fn + "(" + arg + ")", null));
    }

    static MediaItem item(JSONObject o) {
        String id = o.optString("id");
        MediaMetadata.Builder m = new MediaMetadata.Builder()
                .setTitle(o.optString("title"))
                .setArtist(o.optString("artist"))
                .setAlbumTitle(o.optString("album"));
        String th = o.optString("thumb");
        if (!th.isEmpty()) m.setArtworkUri(Uri.parse(th));
        return new MediaItem.Builder().setMediaId(id).setUri("fayles://yt/" + id).setMediaMetadata(m.build()).build();
    }

    private static List<MediaItem> items(String json) {
        List<MediaItem> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && o.optString("id").matches("[\\w-]{11}")) out.add(item(o));
            }
        } catch (Exception ignored) { }
        return out;
    }

    static String queueJson = "[]";

    static synchronized void appendQueueJson(JSONArray add) {
        try {
            JSONArray q = new JSONArray(queueJson);
            for (int i = 0; i < add.length(); i++) q.put(add.get(i));
            queueJson = q.toString();
        } catch (Exception ignored) { }
    }

    // ---------- koneksi YouTube Music (opsional, untuk pustaka) ----------
    private void ytConnect() {
        if (ytBox != null) return;
        ytBox = new LinearLayout(this);
        ytBox.setOrientation(LinearLayout.VERTICAL);
        ytBox.setBackgroundColor(dark ? 0xFF05060B : Color.WHITE);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        int p = Math.round(12 * getResources().getDisplayMetrics().density);
        bar.setPadding(p, p / 2, p, p / 2);
        TextView t = new TextView(this);
        t.setText("Hubungkan YouTube Music");
        t.setTextColor(dark ? Color.WHITE : Color.BLACK);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        Button b = new Button(this);
        b.setText("Selesai");
        b.setOnClickListener(v -> closeYt());
        bar.addView(b);
        ytBox.addView(bar);
        ytLogin = new WebView(this);
        WebSettings s = ytLogin.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setUserAgentString(Yt.UA);
        CookieManager.getInstance().setAcceptThirdPartyCookies(ytLogin, true);
        ytLogin.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView v, String url) {
                if (url != null && url.startsWith(YTM) && Yt.loggedIn()) closeYt();
            }
        });
        ytBox.addView(ytLogin, new LinearLayout.LayoutParams(-1, 0, 1f));
        root.addView(ytBox, new FrameLayout.LayoutParams(-1, -1));
        ytLogin.loadUrl(YTM_LOGIN);
    }

    private void closeYt() {
        if (ytBox == null) return;
        CookieManager.getInstance().flush();
        root.removeView(ytBox);
        ytLogin.destroy();
        ytLogin = null;
        ytBox = null;
        toUi("faylesYtChanged", "true");
    }

    // ---------- tampilan ----------
    private void setupUi() {
        WebSettings s = ui.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUserAgentString(s.getUserAgentString() + " Fayles/" + BuildConfig.VERSION_NAME);
        ui.addJavascriptInterface(new Bridge(), "FaylesNative");
        ui.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if ("127.0.0.1".equals(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
                return true;
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                // Android 5–6 memanggil versi lama ini.
                Uri u = Uri.parse(url);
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
    private void checkUpdate() { checkUpdate(false); }

    private void checkUpdate(boolean manual) {
        String repo = BuildConfig.REPO;
        if (repo.isEmpty()) return;
        SharedPreferences sp = getSharedPreferences("fayles_update", MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (!manual && now - sp.getLong("last", 0) < 20 * 3600_000L) return;
        sp.edit().putLong("last", now).apply();
        try {
            Map<String, String> h = new HashMap<>();
            h.put("Accept", "application/vnd.github+json");
            h.put("User-Agent", "Fayles");
            String s = Yt.http("GET", "https://api.github.com/repos/" + repo + "/releases?per_page=20", null, h);
            if (s == null) return;
            // Ambil rilis Android terbaru (tag v2.x), lewati rilis versi PC.
            JSONArray rels = new JSONArray(s);
            JSONObject j = null;
            for (int k = 0; k < rels.length() && j == null; k++) {
                JSONObject r = rels.optJSONObject(k);
                if (r != null && !r.optBoolean("draft") && !r.optBoolean("prerelease") && r.optString("tag_name").startsWith("v")) j = r;
            }
            if (j == null) return;
            String tag = j.optString("tag_name", "");
            int build;
            try { build = Integer.parseInt(tag.replaceAll(".*\\.", "")); } catch (Exception e) { return; }
            if (build <= BuildConfig.VERSION_CODE) {
                if (manual) toUi("faylesToast", JSONObject.quote("Fayles sudah versi terbaru (" + BuildConfig.VERSION_NAME + ")"));
                return;
            }
            String url = j.optString("html_url", "https://github.com/" + repo + "/releases/latest");
            JSONArray assets = j.optJSONArray("assets");
            if (assets != null) for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a != null && a.optString("name").endsWith(".apk")) { url = a.optString("browser_download_url", url); break; }
            }
            final String dl = url;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                new AlertDialog.Builder(this, dark ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert)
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
        if (ytBox != null) {
            if (ytLogin != null && ytLogin.canGoBack()) ytLogin.goBack(); else closeYt();
            return;
        }
        ui.evaluateJavascript("window.faylesBack?faylesBack():false", v -> {
            if (!"true".equals(v)) moveTaskToBack(true);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        Notifier.appVisible = true;
        toUi("faylesResume", "true");
        if (pendingOpen != null) { toUi("faylesOpen", JSONObject.quote(pendingOpen)); }
    }

    @Override
    protected void onPause() {
        Notifier.appVisible = false;
        super.onPause();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        takeIntent(intent);
        if (pendingOpen != null) toUi("faylesOpen", JSONObject.quote(pendingOpen));
    }

    static volatile String pendingOpen;
    private void takeIntent(Intent i) {
        String o = i == null ? null : i.getStringExtra("open");
        if (o != null && !o.isEmpty()) { pendingOpen = o; i.removeExtra("open"); }
    }

    @Override
    protected void onDestroy() {
        if (controllerFuture != null) MediaController.releaseFuture(controllerFuture);
        if (isFinishing()) ui.destroy();
        super.onDestroy();
    }

    private void cb(String fn, String json) { toUi(fn, json); }

    // ---------- kenali lagu ----------
    private static final int REQ_MIC = 9;
    private boolean recBusy;

    private void startRecognize() {
        if (recBusy) return;
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        recBusy = true;
        Recognizer.cancel = false;
        new Thread(() -> {
            String out;
            try {
                final long[] last = {0};
                short[] pcm = Recognizer.record(10, p -> {
                    long now = System.currentTimeMillis();
                    if (now - last[0] > 200) { last[0] = now; toUi("faylesRec", "{\"state\":\"rec\",\"p\":" + p + "}"); }
                });
                toUi("faylesRec", "{\"state\":\"match\"}");
                out = Recognizer.identify(pcm).put("state", "done").toString();
            } catch (Exception e) {
                try { out = new JSONObject().put("state", "done").put("ok", false).put("message", String.valueOf(e.getMessage())).toString(); }
                catch (Exception x) { out = "{\"state\":\"done\",\"ok\":false}"; }
            }
            recBusy = false;
            toUi("faylesRec", out);
        }).start();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_MIC) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) startRecognize();
            else toUi("faylesRec", "{\"state\":\"done\",\"ok\":false,\"message\":\"Izin mikrofon diperlukan untuk mengenali lagu.\"}");
        }
    }

    private File kvFile(String key) {
        if (key == null || !key.matches("[\\w.-]{1,60}")) return null;
        File dir = new File(getFilesDir(), "kv");
        if (!dir.exists() && !dir.mkdirs()) return null;
        return new File(dir, key + ".json");
    }

    final class Bridge {
        // --- pemutar ---
        @JavascriptInterface public void setQueue(String json, int index, double startSec) {
            main.post(() -> {
                if (controller == null) return;
                List<MediaItem> list = items(json);
                if (list.isEmpty()) return;
                queueJson = json;
                controller.setMediaItems(list, Math.max(0, Math.min(index, list.size() - 1)), (long) (startSec * 1000));
                controller.prepare();
                controller.play();
            });
        }
        @JavascriptInterface public void addQueue(String json) {
            main.post(() -> {
                if (controller == null) return;
                List<MediaItem> list = items(json);
                controller.addMediaItems(list);
                try { appendQueueJson(new JSONArray(json)); } catch (Exception ignored) { }
            });
        }
        @JavascriptInterface public String getQueue() { return queueJson; }
        @JavascriptInterface public void insertQueue(String json, int index) {
            main.post(() -> {
                if (controller == null) return;
                List<MediaItem> list = items(json);
                if (list.isEmpty()) return;
                int at = Math.max(0, Math.min(index, controller.getMediaItemCount()));
                controller.addMediaItems(at, list);
                try {
                    JSONArray q = new JSONArray(queueJson), add = new JSONArray(json), nq = new JSONArray();
                    for (int i = 0; i < q.length(); i++) { if (i == at) for (int k = 0; k < add.length(); k++) nq.put(add.get(k)); nq.put(q.get(i)); }
                    if (at >= q.length()) for (int k = 0; k < add.length(); k++) nq.put(add.get(k));
                    queueJson = nq.toString();
                } catch (Exception ignored) { }
            });
        }
        @JavascriptInterface public void removeQueue(int index) {
            main.post(() -> {
                if (controller == null || index < 0 || index >= controller.getMediaItemCount() || index == controller.getCurrentMediaItemIndex()) return;
                controller.removeMediaItem(index);
                try { JSONArray q = new JSONArray(queueJson); q.remove(index); queueJson = q.toString(); } catch (Exception ignored) { }
            });
        }
        @JavascriptInterface public void moveQueue(int from, int to) {
            main.post(() -> {
                if (controller == null) return;
                int n = controller.getMediaItemCount();
                if (from < 0 || from >= n || to < 0 || to >= n || from == to) return;
                controller.moveMediaItem(from, to);
                try {
                    JSONArray q = new JSONArray(queueJson); Object it = q.get(from); q.remove(from);
                    JSONArray nq = new JSONArray();
                    for (int i = 0; i < q.length(); i++) { if (i == to) nq.put(it); nq.put(q.get(i)); }
                    if (to >= q.length()) nq.put(it);
                    queueJson = nq.toString();
                } catch (Exception ignored) { }
            });
        }
        @JavascriptInterface public void setAutoplay(boolean on) { PlaybackService.autoplay = on; }
        @JavascriptInterface public void setRecent(String json) { try { PlaybackService.setRecent(new JSONArray(json)); } catch (Exception ignored) { } }
        @JavascriptInterface public String getState() { return PlaybackService.state(); }
        @JavascriptInterface public void play() { main.post(() -> { if (controller != null) { if (controller.getPlaybackState() == Player.STATE_IDLE) controller.prepare(); controller.play(); } }); }
        @JavascriptInterface public void pause() { main.post(() -> { if (controller != null) controller.pause(); }); }
        @JavascriptInterface public void seek(double sec) { main.post(() -> { if (controller != null) controller.seekTo((long) (sec * 1000)); }); }
        @JavascriptInterface public void next() { main.post(() -> { if (controller != null && controller.hasNextMediaItem()) controller.seekToNextMediaItem(); }); }
        @JavascriptInterface public void prev() { main.post(() -> { if (controller != null) controller.seekToPrevious(); }); }
        @JavascriptInterface public void skipTo(int i) { main.post(() -> { if (controller != null && i >= 0 && i < controller.getMediaItemCount()) { controller.seekTo(i, 0); controller.play(); } }); }
        // --- sambungkan perangkat (Bluetooth / Cast ke layar) ---
        @JavascriptInterface public void openBluetooth() {
            main.post(() -> {
                // Pemilih output media (speaker/earphone/Bluetooth) — Android 10+; jika tak ada, buka setelan Bluetooth.
                try { startActivity(new Intent("android.settings.panel.action.MEDIA_OUTPUT").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
                catch (Exception e) {
                    try { startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
                    catch (Exception e2) { try { startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) { } }
                }
            });
        }
        @JavascriptInterface public void openCast() {
            main.post(() -> {
                try { startActivity(new Intent(android.provider.Settings.ACTION_CAST_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
                catch (Exception e) {
                    try { startActivity(new Intent("android.settings.WIFI_DISPLAY_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
                    catch (Exception e2) { try { startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) { } }
                }
            });
        }
        @JavascriptInterface public void setRepeat(int mode) { main.post(() -> { if (controller != null) controller.setRepeatMode(mode == 2 ? Player.REPEAT_MODE_ONE : mode == 1 ? Player.REPEAT_MODE_ALL : Player.REPEAT_MODE_OFF); }); }
        @JavascriptInterface public void setShuffle(boolean on) { main.post(() -> { if (controller != null) controller.setShuffleModeEnabled(on); }); }
        @JavascriptInterface public void setSleep(double ms) { main.post(() -> PlaybackService.setSleep((long) ms)); }
        @JavascriptInterface public String drainListen() { return PlaybackService.drainListen(); }
        @JavascriptInterface public void setQuality(String q) { Np.quality = "data".equals(q) ? "data" : "high"; }
        @JavascriptInterface public void setEq(int preset) { main.post(() -> PlaybackService.setEq(preset)); }
        @JavascriptInterface public void setAudio(String json) { main.post(() -> { try { PlaybackService.setAudio(new JSONObject(json)); } catch (Exception ignored) { } }); }

        // --- akun Fayles (server Apps Script) ---
        @JavascriptInterface public void acct(String reqId, String body) {
            new Thread(() -> {
                String res;
                try { res = Yt.account(body); new JSONObject(res); }
                catch (Exception e) { res = "{\"ok\":false,\"message\":" + JSONObject.quote("Tidak bisa terhubung: " + e.getMessage()) + "}"; }
                try { toUi("faylesAcct", new JSONObject().put("id", reqId).put("res", new JSONObject(res)).toString()); } catch (Exception ignored) { }
            }).start();
        }
        @JavascriptInterface public boolean acctReady() { return !Yt.ACCOUNT_API.isEmpty(); }
        @JavascriptInterface public String device() { return Build.MANUFACTURER + " " + Build.MODEL + " • Android " + Build.VERSION.RELEASE; }

        // --- koneksi YouTube Music ---
        @JavascriptInterface public void ytConnect() { main.post(MainActivity.this::ytConnect); }
        @JavascriptInterface public void ytDisconnect() {
            main.post(() -> CookieManager.getInstance().removeAllCookies(ok -> { CookieManager.getInstance().flush(); toUi("faylesYtChanged", "false"); }));
        }

        // --- penyimpanan permanen (tidak hilang saat aplikasi ditutup) ---
        @JavascriptInterface public String kvGet(String key) {
            File f = kvFile(key);
            if (f == null || !f.exists()) return null;
            try { return new String(Yt.readAll(new java.io.FileInputStream(f)), java.nio.charset.StandardCharsets.UTF_8); } catch (Exception e) { return null; }
        }
        @JavascriptInterface public void kvSet(String key, String value) {
            File f = kvFile(key);
            if (f == null) return;
            try {
                File tmp = new File(f.getPath() + ".tmp");
                try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
                if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f); }
            } catch (Exception ignored) { }
        }
        @JavascriptInterface public void setSpeed(float s) { main.post(() -> { if (controller != null) controller.setPlaybackSpeed(Math.max(0.5f, Math.min(2f, s))); }); }
        @JavascriptInterface public String takeOpen() { String o = pendingOpen; pendingOpen = null; return o; }
        @JavascriptInterface public String cacheInfo() {
            long c = dirSize(getCacheDir());
            java.io.File wv = new java.io.File(getApplicationInfo().dataDir, "app_webview");
            android.os.StatFs fs = new android.os.StatFs(getFilesDir().getAbsolutePath());
            long tot = (long) fs.getBlockCount() * fs.getBlockSize(), free = (long) fs.getAvailableBlocks() * fs.getBlockSize();
            try { org.json.JSONObject o = new org.json.JSONObject();
                o.put("cache", c).put("web", dirSize(new java.io.File(wv, "Default/HTTP Cache"))).put("total", tot).put("free", free)
                 .put("app", dirSize(new java.io.File(getApplicationInfo().dataDir))).put("model", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
                 .put("android", android.os.Build.VERSION.RELEASE).put("sdk", android.os.Build.VERSION.SDK_INT);
                return o.toString(); } catch (Exception e) { return "{\"cache\":" + c + "}"; }
        }

        @JavascriptInterface public void clearCache() {
            Yt.cache.clear();
            delTree(getCacheDir(), false);
            main.post(() -> { try { if (ui != null) ui.clearCache(true); } catch (Exception ignored) { } });
        }

        @JavascriptInterface public boolean canRemoveBg() { return android.os.Build.VERSION.SDK_INT >= 24; }

        @JavascriptInterface public void removeBg(String id, String dataUrl) {
            final String q = JSONObject.quote(String.valueOf(id));
            if (android.os.Build.VERSION.SDK_INT < 24) {
                toUi("faylesBgDone", q + "," + BgRemover.err("Hapus latar butuh Android 7.0 atau lebih baru"));
                return;
            }
            main.post(() -> BgRemover.run(dataUrl, json -> toUi("faylesBgDone", q + "," + json)));
        }

        @JavascriptInterface public void scanQr() {
            main.post(() -> {
                try {
                    com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions opt = new com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
                            .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE).build();
                    com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(MainActivity.this, opt).startScan()
                            .addOnSuccessListener(bc -> toUi("faylesScan", JSONObject.quote(String.valueOf(bc.getRawValue()))))
                            .addOnCanceledListener(() -> toUi("faylesScan", "null"))
                            .addOnFailureListener(e -> toUi("faylesScanError", JSONObject.quote("Pemindai QR tidak tersedia di HP ini. Masukkan kode teman secara manual.")));
                } catch (Throwable t) {
                    toUi("faylesScanError", JSONObject.quote("Pemindai QR tidak tersedia di HP ini. Masukkan kode teman secara manual."));
                }
            });
        }
        @JavascriptInterface public void recognize() { main.post(MainActivity.this::startRecognize); }
        @JavascriptInterface public void cancelRecognize() { Recognizer.cancel = true; }
        @JavascriptInterface public void checkUpdateNow() { new Thread(() -> checkUpdate(true)).start(); }

        // --- lain-lain ---
        @JavascriptInterface public String version() { return BuildConfig.VERSION_NAME; }
        @JavascriptInterface public void setDark(boolean d) { main.post(() -> applyTheme(d)); }
        @JavascriptInterface public void share(String text) {
            main.post(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
                    startActivity(Intent.createChooser(i, "Bagikan"));
                } catch (Exception ignored) { }
            });
        }
        /** Simpan atau bagikan file buatan tampilan (poster PNG / video). mode: "save" atau "share". */
        @JavascriptInterface public void saveFile(String dataUrl, String mime, String name, String text, String mode) {
            new Thread(() -> {
                try {
                    byte[] data = Base64.decode(dataUrl.substring(dataUrl.indexOf(',') + 1), Base64.DEFAULT);
                    String safe = name.replaceAll("[^\\w.-]", "_");
                    boolean video = mime.startsWith("video/");
                    if ("save".equals(mode)) {
                        if (Build.VERSION.SDK_INT >= 29) {
                            android.content.ContentValues v = new android.content.ContentValues();
                            v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, safe);
                            v.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime);
                            v.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, (video ? "Movies" : "Pictures") + "/Fayles");
                            Uri col = video ? android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI : android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                            Uri u = getContentResolver().insert(col, v);
                            if (u == null) throw new IOException("gagal");
                            try (java.io.OutputStream o = getContentResolver().openOutputStream(u)) { if (o == null) throw new IOException("gagal"); o.write(data); }
                            toUi("faylesToast", JSONObject.quote("Tersimpan di Galeri (" + (video ? "Movies" : "Pictures") + "/Fayles)"));
                            return;
                        }
                        // Android 9 ke bawah: pakai lembar bagikan supaya bisa disimpan tanpa izin penyimpanan.
                    }
                    File dir = new File(getCacheDir(), "share");
                    dir.mkdirs();
                    File f = new File(dir, safe);
                    try (FileOutputStream o = new FileOutputStream(f)) { o.write(data); }
                    Uri uri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".files", f);
                    Intent i = new Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                            .putExtra(Intent.EXTRA_TEXT, text).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    main.post(() -> { try { startActivity(Intent.createChooser(i, "Bagikan")); } catch (Exception ignored) { } });
                } catch (Exception e) {
                    toUi("faylesToast", JSONObject.quote("Gagal menyimpan file"));
                }
            }).start();
        }
        @JavascriptInterface public void shareImage(String dataUrl, String text) {
            new Thread(() -> {
                try {
                    String b64 = dataUrl.substring(dataUrl.indexOf(',') + 1);
                    byte[] png = Base64.decode(b64, Base64.DEFAULT);
                    File dir = new File(getCacheDir(), "share");
                    dir.mkdirs();
                    File f = new File(dir, "fayles-recap.png");
                    try (FileOutputStream o = new FileOutputStream(f)) { o.write(png); }
                    Uri uri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".files", f);
                    Intent i = new Intent(Intent.ACTION_SEND).setType("image/png")
                            .putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_TEXT, text)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    main.post(() -> {
                        try { startActivity(Intent.createChooser(i, "Bagikan recap")); } catch (Exception ignored) { }
                    });
                } catch (Exception e) {
                    toUi("faylesToast", JSONObject.quote("Gagal menyiapkan gambar"));
                }
            }).start();
        }
    }
}
