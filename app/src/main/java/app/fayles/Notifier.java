package app.fayles;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Notifikasi sistem tanpa Firebase: HP menanyakan server akun secara berkala
 * (tiap ±15 menit lewat WorkManager, tiap 1 menit selama musik diputar).
 * Isi: pesan chat baru, notifikasi teman, pengumuman dari pengelola, dan versi baru aplikasi.
 */
final class Notifier {
    private Notifier() { }

    static final String CH_CHAT = "fayles_chat", CH_SOCIAL = "fayles_social", CH_INFO = "fayles_info", CH_UPDATE = "fayles_update";
    static volatile boolean appVisible;
    private static volatile boolean busy;

    static void schedule(Context c) {
        try {
            channels(c);
            PeriodicWorkRequest w = new PeriodicWorkRequest.Builder(Job.class, 15, TimeUnit.MINUTES)
                    .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build();
            WorkManager.getInstance(c).enqueueUniquePeriodicWork("fayles-notif", ExistingPeriodicWorkPolicy.KEEP, w);
        } catch (Throwable ignored) { }
    }

    public static final class Job extends Worker {
        public Job(@NonNull Context c, @NonNull WorkerParameters p) { super(c, p); }
        @NonNull @Override public Result doWork() { check(getApplicationContext()); return Result.success(); }
    }

    static void channels(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(CH_CHAT, "Pesan", NotificationManager.IMPORTANCE_HIGH));
        nm.createNotificationChannel(new NotificationChannel(CH_SOCIAL, "Teman & pengikut", NotificationManager.IMPORTANCE_DEFAULT));
        nm.createNotificationChannel(new NotificationChannel(CH_INFO, "Info dari Fayles", NotificationManager.IMPORTANCE_HIGH));
        nm.createNotificationChannel(new NotificationChannel(CH_UPDATE, "Pembaruan aplikasi", NotificationManager.IMPORTANCE_DEFAULT));
    }

    private static String token(Context c) {
        try {
            File f = new File(new File(c.getFilesDir(), "kv"), "tok.json");
            if (!f.exists()) return "";
            String s = new String(Yt.readAll(new FileInputStream(f)), StandardCharsets.UTF_8).trim();
            if (s.isEmpty() || s.equals("null")) return "";
            return new JSONArray("[" + s + "]").optString(0, "");
        } catch (Exception e) { return ""; }
    }

    /** Satu kali pengecekan. Aman dipanggil dari thread mana pun selain main. */
    static void check(Context c) {
        if (busy) return;
        busy = true;
        try {
            channels(c);
            SharedPreferences sp = c.getSharedPreferences("fayles_notif", Context.MODE_PRIVATE);
            checkUpdate(c, sp);
            String tok = token(c);
            if (tok.isEmpty()) return;
            long since = sp.getLong("since", 0);
            if (since == 0) since = System.currentTimeMillis() - 10 * 60000;
            String res = Yt.account(new JSONObject().put("action", "inbox").put("token", tok).put("since", since).toString());
            JSONObject j = new JSONObject(res);
            if (!j.optBoolean("ok")) return;
            long now = j.optLong("now", System.currentTimeMillis());
            sp.edit().putLong("since", now).apply();
            if (appVisible) return; // aplikasi terbuka: tampilan sudah menunjukkan sendiri

            // Pesan chat: digabung per pengirim.
            JSONArray msgs = j.optJSONArray("msgs");
            if (msgs != null && msgs.length() > 0) {
                Map<String, StringBuilder> per = new HashMap<>();
                Map<String, String> names = new HashMap<>();
                for (int i = 0; i < msgs.length(); i++) {
                    JSONObject m = msgs.getJSONObject(i);
                    String from = m.optString("from");
                    names.put(from, m.optString("name"));
                    StringBuilder b = per.get(from);
                    if (b == null) { b = new StringBuilder(); per.put(from, b); }
                    if (b.length() > 0) b.append('\n');
                    b.append(m.optString("text"));
                }
                for (Map.Entry<String, StringBuilder> e : per.entrySet()) {
                    post(c, CH_CHAT, ("chat:" + e.getKey()).hashCode(), names.get(e.getKey()), e.getValue().toString(), "chat:" + e.getKey(), null);
                }
            }
            JSONArray soc = j.optJSONArray("social");
            if (soc != null) for (int i = 0; i < soc.length(); i++) {
                JSONObject n = soc.getJSONObject(i);
                String what;
                switch (n.optString("kind")) {
                    case "follow": what = "mulai mengikutimu. Ketuk untuk ikuti balik"; break;
                    case "follow_req": what = "ingin mengikutimu"; break;
                    case "follow_ok": what = "menerima permintaan mengikutimu"; break;
                    case "friend_req": what = "mengirim permintaan pertemanan"; break;
                    case "friend_ok": what = "menerima permintaan pertemananmu 🎉"; break;
                    case "react": what = "menanggapi pesanmu"; break;
                    default: what = "ada kabar baru";
                }
                post(c, CH_SOCIAL, (int) (n.optLong("at") % Integer.MAX_VALUE), n.optString("name"), n.optString("name") + " " + what, "notif", null);
            }
            JSONArray info = j.optJSONArray("notices");
            if (info != null) for (int i = 0; i < info.length(); i++) {
                JSONObject n = info.getJSONObject(i);
                String id = n.optString("id");
                if (sp.getBoolean("seen_" + id, false)) continue;
                sp.edit().putBoolean("seen_" + id, true).apply();
                String link = n.optString("link", "");
                post(c, CH_INFO, id.hashCode(), n.optString("title"), n.optString("body"), "home", link.isEmpty() ? null : link);
            }
        } catch (Exception ignored) {
        } finally { busy = false; }
    }

    private static void checkUpdate(Context c, SharedPreferences sp) {
        try {
            long now = System.currentTimeMillis();
            if (now - sp.getLong("updChecked", 0) < 12 * 3600_000L) return;
            sp.edit().putLong("updChecked", now).apply();
            String repo = BuildConfig.REPO;
            if (repo == null || repo.isEmpty()) return;
            Map<String, String> h = new HashMap<>();
            h.put("Accept", "application/vnd.github+json");
            h.put("User-Agent", "Fayles");
            String s = Yt.http("GET", "https://api.github.com/repos/" + repo + "/releases?per_page=20", null, h);
            if (s == null) return;
            JSONArray rels = new JSONArray(s);
            for (int k = 0; k < rels.length(); k++) {
                JSONObject r = rels.getJSONObject(k);
                String tag = r.optString("tag_name");
                if (r.optBoolean("draft") || r.optBoolean("prerelease") || !tag.startsWith("v")) continue;
                int build;
                try { build = Integer.parseInt(tag.replaceAll(".*\\.", "")); } catch (Exception e) { return; }
                if (build <= BuildConfig.VERSION_CODE || sp.getInt("updNotified", 0) >= build) return;
                sp.edit().putInt("updNotified", build).apply();
                String url = r.optString("html_url");
                JSONArray as = r.optJSONArray("assets");
                if (as != null) for (int i = 0; i < as.length(); i++) {
                    JSONObject a = as.getJSONObject(i);
                    if (a.optString("name").endsWith(".apk")) { url = a.optString("browser_download_url", url); break; }
                }
                post(c, CH_UPDATE, 7001, "Fayles " + tag.replace("v", "") + " sudah tersedia", "Ketuk untuk mengunduh versi terbaru.", "update", url);
                return;
            }
        } catch (Exception ignored) { }
    }

    @SuppressWarnings("deprecation")
    static void post(Context c, String ch, int id, String title, String text, String open, String url) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Intent i = url != null ? new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    : new Intent(c, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("open", open);
            PendingIntent pi = PendingIntent.getActivity(c, id, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, ch) : new Notification.Builder(c);
            b.setSmallIcon(R.drawable.ic_note).setContentTitle(title).setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setAutoCancel(true).setContentIntent(pi).setWhen(System.currentTimeMillis()).setShowWhen(true);
            if (Build.VERSION.SDK_INT < 26) b.setPriority(CH_CHAT.equals(ch) || CH_INFO.equals(ch) ? Notification.PRIORITY_HIGH : Notification.PRIORITY_DEFAULT).setDefaults(Notification.DEFAULT_ALL);
            if (Build.VERSION.SDK_INT >= 21) b.setColor(0xFF111111).setCategory(CH_CHAT.equals(ch) ? Notification.CATEGORY_MESSAGE : Notification.CATEGORY_SOCIAL);
            nm.notify(id, b.build());
        } catch (Throwable ignored) { }
    }
}
