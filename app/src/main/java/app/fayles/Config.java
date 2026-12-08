package app.fayles;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Menjaga nilai API tetap terbaru tanpa build ulang:
 * 1. config.json dari repo GitHub (diperbarui otomatis oleh workflow update-api.yml),
 * 2. versi klien WEB_REMIX dibaca langsung dari music.youtube.com saat aplikasi dibuka (cara yang sama dengan Auvalys).
 */
final class Config {
    private Config() { }

    /** Application ID Discord (diisi di config.json: "discordAppId"). */
    static volatile String DISCORD_ID = "";

    static void load(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("fayles_config", Context.MODE_PRIVATE);
        apply(sp.getString("json", null));

        String repo = BuildConfig.REPO;
        if (!repo.isEmpty()) {
            for (String branch : new String[]{"main", "master"}) {
                try {
                    String s = Yt.http("GET", "https://raw.githubusercontent.com/" + repo + "/" + branch + "/config.json", null, new HashMap<>());
                    if (s != null && apply(s)) { sp.edit().putString("json", s).apply(); break; }
                } catch (Exception ignored) { }
            }
        }

        try {
            Map<String, String> h = new HashMap<>();
            h.put("User-Agent", Yt.UA);
            h.put("Accept-Language", "id-ID,id;q=0.9");
            String html = Yt.http("GET", "https://music.youtube.com/", null, h);
            if (html == null) return;
            String v = find(html, "\"INNERTUBE_CLIENT_VERSION\":\"([^\"]+)\"");
            if (v.isEmpty()) v = find(html, "\"clientVersion\":\"(1\\.[0-9.]+)\"");
            if (!v.isEmpty()) Yt.WEB_VER = v;
            String vd = find(html, "\"VISITOR_DATA\":\"([^\"]+)\"");
            if (!vd.isEmpty() && Yt.visitor.isEmpty()) Yt.visitor = vd;
        } catch (Exception ignored) { }
    }

    private static String find(String s, String re) {
        Matcher m = Pattern.compile(re).matcher(s);
        return m.find() ? m.group(1) : "";
    }

    static boolean apply(String s) {
        if (s == null) return false;
        try {
            JSONObject j = new JSONObject(s);
            String w = j.optString("webRemixVersion", "");
            if (!w.isEmpty()) Yt.WEB_VER = w;
            String dc = j.optString("discordAppId", "").replaceAll("\\D", "");
            if (!dc.isEmpty()) DISCORD_ID = dc;
            String acc = j.optString("accountApi", "");
            if (acc.startsWith("https://script.google.com/")) Yt.ACCOUNT_API = acc;
            String p = j.optString("searchSongsParams", "");
            if (!p.isEmpty()) Yt.SEARCH_PARAMS = p;
            JSONArray pc = j.optJSONArray("playerClients");
            if (pc != null && pc.length() > 0) {
                String[][] c = new String[pc.length()][];
                for (int i = 0; i < pc.length(); i++) {
                    JSONObject o = pc.getJSONObject(i);
                    c[i] = new String[]{o.getString("name"), String.valueOf(o.get("id")), o.getString("version"), o.getString("userAgent"),
                            o.optString("deviceMake"), o.optString("deviceModel"), o.optString("osName"), o.optString("osVersion"),
                            o.has("androidSdkVersion") ? String.valueOf(o.get("androidSdkVersion")) : ""};
                }
                Yt.CLIENTS = c;
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
