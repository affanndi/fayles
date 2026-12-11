package app.fayles;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.security.MessageDigest;
import android.webkit.CookieManager;

/** YouTube Music (InnerTube WEB_REMIX) + LRCLIB, sama seperti server.js. */
final class Yt {
    static final String HL = "id", GL = "ID";
    static volatile String WEB_VER = "1.20260707.12.00";
    static volatile String SEARCH_PARAMS = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D";
    static volatile String ACCOUNT_API = "";
    static final Map<String, String> FILTERS = new HashMap<>();
    static {
        FILTERS.put("videos", "EgWKAQIQAWoKEAkQChAFEAMQBA%3D%3D");
        FILTERS.put("albums", "EgWKAQIYAWoKEAkQChAFEAMQBA%3D%3D");
        FILTERS.put("artists", "EgWKAQIgAWoKEAkQChAFEAMQBA%3D%3D");
        FILTERS.put("playlists", "EgeKAQQoAEABagoQCRAKEAUQAxAE");
    }
    static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    static volatile String visitor = "";

    // ---------- HTTP ----------
    static byte[] readAll(InputStream in) throws IOException {
        if (in == null) return new byte[0];
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        in.close();
        return b.toByteArray();
    }

    static String http(String method, String url, String body, Map<String, String> headers) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(15000);
        c.setReadTimeout(25000);
        for (Map.Entry<String, String> e : headers.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
        }
        int code = c.getResponseCode();
        byte[] data = readAll(code < 400 ? c.getInputStream() : c.getErrorStream());
        c.disconnect();
        if (code == 404) return null;
        if (code >= 400) throw new IOException("HTTP " + code);
        return new String(data, StandardCharsets.UTF_8);
    }

    static JSONObject yt(String ep, JSONObject body) throws Exception {
        JSONObject client = new JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", WEB_VER).put("hl", HL).put("gl", GL);
        if (!visitor.isEmpty()) client.put("visitorData", visitor);
        body.put("context", new JSONObject().put("client", client));
        Map<String, String> h = new HashMap<>();
        h.put("User-Agent", UA);
        h.put("Origin", "https://music.youtube.com");
        h.put("Referer", "https://music.youtube.com/");
        h.put("X-YouTube-Client-Name", "67");
        h.put("X-YouTube-Client-Version", WEB_VER);
        if (!visitor.isEmpty()) h.put("X-Goog-Visitor-Id", visitor);
        addAuth(h);
        String s = http("POST", "https://music.youtube.com/youtubei/v1/" + ep + "?prettyPrint=false", body.toString(), h);
        if (s == null) throw new IOException(ep + " HTTP 404");
        JSONObject j = new JSONObject(s);
        if (visitor.isEmpty()) {
            JSONObject rc = j.optJSONObject("responseContext");
            if (rc != null) visitor = rc.optString("visitorData", "");
        }
        return j;
    }

    // ---------- helper parsing ----------
    static List<Object> all(Object o, String key) { List<Object> out = new ArrayList<>(); all(o, key, out); return out; }

    static void all(Object o, String key, List<Object> out) {
        if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) all(a.opt(i), key, out);
        } else if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            Iterator<String> it = j.keys();
            while (it.hasNext()) {
                String k = it.next();
                Object v = j.opt(k);
                if (k.equals(key)) out.add(v); else all(v, key, out);
            }
        }
    }

    static Object first(Object o, String key) { List<Object> l = all(o, key); return l.isEmpty() ? null : l.get(0); }
    static String str(Object o) { return o instanceof String ? (String) o : ""; }

    static String txt(Object t) {
        if (!(t instanceof JSONObject)) return "";
        JSONObject j = (JSONObject) t;
        JSONArray r = j.optJSONArray("runs");
        if (r != null) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < r.length(); i++) { JSONObject x = r.optJSONObject(i); if (x != null) b.append(x.optString("text")); }
            return b.toString();
        }
        return j.optString("simpleText", "");
    }

    static int sec(String s) {
        if (s == null || s.isEmpty()) return 0;
        int t = 0;
        for (String p : s.split(":")) { int v = 0; try { v = Integer.parseInt(p.trim()); } catch (NumberFormatException ignored) { } t = t * 60 + v; }
        return t;
    }

    static boolean isDur(String s) { return s != null && s.matches("\\d{1,2}(:\\d{2}){1,2}"); }

    static String hiRes(String u) {
        if (u == null) return "";
        if (u.startsWith("//")) u = "https:" + u;
        return u.replaceAll("=w\\d+-h\\d+[^/]*$", "=w544-h544-l90-rj");
    }

    static String thumb(Object o) {
        Object t = first(o, "thumbnails");
        if (t instanceof JSONArray && ((JSONArray) t).length() > 0) {
            JSONArray a = (JSONArray) t;
            JSONObject last = a.optJSONObject(a.length() - 1);
            return last == null ? "" : hiRes(last.optString("url"));
        }
        return "";
    }

    static String ptype(Object r) { return str(first(r, "pageType")); }

    static final Pattern SKIP = Pattern.compile("^(Lagu|Song|Video|Episode|Single|EP|Album)$|diputar|views|penayangan|plays", Pattern.CASE_INSENSITIVE);

    static JSONObject song(JSONObject r) throws JSONException {
        List<JSONObject> cols = new ArrayList<>();
        JSONArray fc = r.optJSONArray("flexColumns");
        if (fc != null) for (int i = 0; i < fc.length(); i++) {
            JSONObject c = fc.optJSONObject(i);
            JSONObject rr = c == null ? null : c.optJSONObject("musicResponsiveListItemFlexColumnRenderer");
            JSONObject t = rr == null ? null : rr.optJSONObject("text");
            cols.add(t == null ? new JSONObject() : t);
        }
        String id = "";
        JSONObject pid = r.optJSONObject("playlistItemData");
        if (pid != null) id = pid.optString("videoId", "");
        if (id.isEmpty()) id = str(first(r.opt("overlay"), "videoId"));
        if (id.isEmpty() && !cols.isEmpty()) id = str(first(cols.get(0), "videoId"));

        List<String> artists = new ArrayList<>(), plain = new ArrayList<>();
        String album = "";
        for (int i = 1; i < cols.size(); i++) {
            JSONArray runs = cols.get(i).optJSONArray("runs");
            if (runs == null) continue;
            for (int k = 0; k < runs.length(); k++) {
                JSONObject x = runs.optJSONObject(k);
                if (x == null) continue;
                String t = x.optString("text"), pt = ptype(x);
                if (pt.contains("ARTIST") || pt.contains("USER_CHANNEL")) artists.add(t);
                if (album.isEmpty() && pt.contains("ALBUM")) album = t;
                String tt = t.trim();
                if (!tt.isEmpty() && !tt.equals("•") && !tt.equals("&") && !tt.equals(",")) plain.add(tt);
            }
        }
        String fixed = txt(first(r.opt("fixedColumns"), "text"));
        String dur = "";
        for (String p : plain) if (isDur(p)) { dur = p; break; }
        if (dur.isEmpty() && isDur(fixed)) dur = fixed;
        String artist = String.join(", ", artists);
        if (artist.isEmpty()) for (String p : plain) if (!isDur(p) && !SKIP.matcher(p).find() && !p.equals(album)) { artist = p; break; }
        return new JSONObject().put("id", id).put("title", cols.isEmpty() ? "" : txt(cols.get(0)))
                .put("artist", artist).put("album", album).put("dur", sec(dur)).put("thumb", thumb(r.opt("thumbnail")));
    }


    // ---------- login (cookie dari WebView, sama seperti web YouTube Music) ----------
    static String cookies() {
        try { String c = CookieManager.getInstance().getCookie("https://music.youtube.com"); return c == null ? "" : c; }
        catch (Throwable t) { return ""; }
    }

    static String cookie(String all, String name) {
        for (String part : all.split(";")) {
            String p = part.trim();
            if (p.startsWith(name + "=")) return p.substring(name.length() + 1);
        }
        return "";
    }

    static boolean loggedIn() {
        String c = cookies();
        return !cookie(c, "SAPISID").isEmpty() || !cookie(c, "__Secure-3PAPISID").isEmpty();
    }

    static void addAuth(Map<String, String> h) {
        String c = cookies();
        String sap = cookie(c, "SAPISID");
        if (sap.isEmpty()) sap = cookie(c, "__Secure-3PAPISID");
        if (sap.isEmpty()) return;
        try {
            long ts = System.currentTimeMillis() / 1000;
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest((ts + " " + sap + " https://music.youtube.com").getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : d) hex.append(String.format("%02x", b));
            h.put("Cookie", c);
            h.put("Authorization", "SAPISIDHASH " + ts + "_" + hex);
            h.put("X-Goog-AuthUser", "0");
            h.put("X-Origin", "https://music.youtube.com");
        } catch (Exception ignored) { }
    }

    static JSONObject account() throws Exception {
        if (!loggedIn()) return new JSONObject().put("loggedIn", false);
        JSONObject j = yt("account/account_menu", new JSONObject());
        Object h = first(j, "activeAccountHeaderRenderer");
        JSONObject hh = h instanceof JSONObject ? (JSONObject) h : new JSONObject();
        return new JSONObject().put("loggedIn", true).put("name", txt(hh.opt("accountName")))
                .put("handle", txt(hh.opt("channelHandle"))).put("photo", thumb(hh.opt("accountPhoto")));
    }

    static JSONArray cards(Object root) throws JSONException {
        JSONArray out = new JSONArray();
        for (Object o : all(root, "musicTwoRowItemRenderer")) {
            if (!(o instanceof JSONObject)) continue;
            JSONObject c = card((JSONObject) o);
            if (!c.optString("browse").isEmpty()) out.put(c);
        }
        return out;
    }

    static JSONObject like(String id, boolean on) throws Exception {
        if (!loggedIn()) return new JSONObject().put("ok", false).put("reason", "belum masuk");
        yt(on ? "like/like" : "like/removelike", new JSONObject().put("target", new JSONObject().put("videoId", id)));
        return new JSONObject().put("ok", true);
    }

    static JSONObject card(JSONObject r) throws JSONException {
        JSONObject ne = r.optJSONObject("navigationEndpoint");
        if (ne == null) ne = new JSONObject();
        JSONObject we = ne.optJSONObject("watchEndpoint"), be = ne.optJSONObject("browseEndpoint");
        String vid = we == null ? "" : we.optString("videoId", ""), bid = be == null ? "" : be.optString("browseId", "");
        String pt = ptype(ne);
        JSONObject o = new JSONObject();
        if (!vid.isEmpty()) o.put("id", vid); else if (!bid.isEmpty()) o.put("browse", bid);
        o.put("kind", !vid.isEmpty() ? "song" : pt.contains("ARTIST") ? "artist" : pt.contains("ALBUM") ? "album" : "playlist");
        o.put("title", txt(r.opt("title"))).put("artist", txt(r.opt("subtitle"))).put("thumb", thumb(r.opt("thumbnailRenderer")));
        return o;
    }

    /** Item daftar: lagu (punya videoId) atau koleksi (album/artis/playlist). */
    static JSONObject item(JSONObject r) throws JSONException {
        JSONObject s = song(r);
        if (!s.optString("id").isEmpty()) return s;
        JSONObject ne = r.optJSONObject("navigationEndpoint");
        JSONObject be = ne == null ? null : ne.optJSONObject("browseEndpoint");
        if (be == null) return null;
        String pt = ptype(ne);
        JSONObject o = new JSONObject().put("browse", be.optString("browseId"))
                .put("kind", pt.contains("ARTIST") ? "artist" : pt.contains("ALBUM") ? "album" : "playlist")
                .put("title", s.optString("title")).put("thumb", s.optString("thumb"));
        JSONArray fc = r.optJSONArray("flexColumns");
        StringBuilder sub = new StringBuilder();
        if (fc != null) for (int i = 1; i < fc.length(); i++) {
            String t = txt(first(fc.opt(i), "text"));
            if (!t.isEmpty()) { if (sub.length() > 0) sub.append(" • "); sub.append(t); }
        }
        return o.put("artist", sub.toString());
    }

    static JSONArray search(String q, String f) throws Exception {
        String params = f == null || f.isEmpty() || f.equals("songs") ? SEARCH_PARAMS : Yt.dflt(FILTERS, f, SEARCH_PARAMS);
        JSONObject j = yt("search", new JSONObject().put("query", q).put("params", params));
        JSONArray out = new JSONArray();
        for (Object o : all(j, "musicResponsiveListItemRenderer")) {
            if (!(o instanceof JSONObject)) continue;
            JSONObject x = item((JSONObject) o);
            if (x != null && (!x.optString("id").isEmpty() || !x.optString("browse").isEmpty())) out.put(x);
        }
        return out;
    }

    static JSONArray songs(Object root) throws JSONException {
        JSONArray out = new JSONArray();
        for (Object o : all(root, "musicResponsiveListItemRenderer")) {
            if (!(o instanceof JSONObject)) continue;
            JSONObject s = song((JSONObject) o);
            if (!s.optString("id").isEmpty()) out.put(s);
        }
        return out;
    }

    // ---------- rute ----------
    static Object route(String ep, Map<String, String> q) throws Exception {
        switch (ep) {
            case "ping": return new JSONObject().put("app", "fayles").put("ok", true);
            case "home": return home(Yt.dflt(q, "params", ""));
            case "search": return search(Yt.dflt(q, "q", ""), q.get("f"));
            case "suggest": {
                JSONArray out = new JSONArray();
                for (Object o : all(yt("music/get_search_suggestions", new JSONObject().put("input", Yt.dflt(q, "q", ""))), "searchSuggestionRenderer")) {
                    if (o instanceof JSONObject && out.length() < 8) out.put(txt(((JSONObject) o).opt("suggestion")));
                }
                return out;
            }
            case "browse": return browse(Yt.dflt(q, "id", ""));
            case "next": return next(Yt.dflt(q, "id", ""));
            case "account": return account();
            case "history": return loggedIn() ? songs(yt("browse", new JSONObject().put("browseId", "FEmusic_history"))) : new JSONArray();
            case "liked": return loggedIn() ? songs(yt("browse", new JSONObject().put("browseId", "VLLM"))) : new JSONArray();
            case "playlists": return loggedIn() ? cards(yt("browse", new JSONObject().put("browseId", "FEmusic_liked_playlists"))) : new JSONArray();
            case "like": return like(Yt.dflt(q, "id", ""), !"0".equals(q.get("on")));
            case "newreleases": {
                JSONObject j = yt("browse", new JSONObject().put("browseId", "FEmusic_new_releases_albums"));
                return cards(j);
            }
            case "spotify": return spotify(Yt.dflt(q, "url", ""));
            case "qr": return qr(Yt.dflt(q, "t", ""));
            case "lyrics": return lyrics(Yt.dflt(q, "title", ""), Yt.dflt(q, "artist", ""), Yt.dflt(q, "dur", "0"), Yt.dflt(q, "id", ""));
            default: return null;
        }
    }

    static JSONObject home(String params) throws Exception {
        JSONObject body = new JSONObject().put("browseId", "FEmusic_home");
        if (params != null && !params.isEmpty()) body.put("params", params);
        JSONObject j = yt("browse", body);
        JSONArray chips = new JSONArray();
        for (Object o : all(j, "chipCloudChipRenderer")) {
            if (!(o instanceof JSONObject)) continue;
            JSONObject c = (JSONObject) o;
            Object pe = first(c.opt("navigationEndpoint"), "params");
            String t = txt(c.opt("text"));
            if (!t.isEmpty()) chips.put(new JSONObject().put("title", t).put("params", pe instanceof String ? pe : "").put("on", c.optBoolean("isSelected")));
        }
        JSONArray out = new JSONArray();
        for (Object o : all(j, "musicCarouselShelfRenderer")) {
            if (!(o instanceof JSONObject)) continue;
            JSONObject s = (JSONObject) o;
            JSONArray items = new JSONArray(), contents = s.optJSONArray("contents");
            if (contents != null) for (int i = 0; i < contents.length(); i++) {
                JSONObject c = contents.optJSONObject(i);
                if (c == null) continue;
                JSONObject x = null;
                if (c.optJSONObject("musicTwoRowItemRenderer") != null) x = card(c.getJSONObject("musicTwoRowItemRenderer"));
                else if (c.optJSONObject("musicResponsiveListItemRenderer") != null) x = song(c.getJSONObject("musicResponsiveListItemRenderer"));
                if (x != null && (!x.optString("id").isEmpty() || !x.optString("browse").isEmpty())) items.put(x);
            }
            if (items.length() > 0) out.put(new JSONObject().put("title", txt(first(s.opt("header"), "title"))).put("items", items));
        }
        return new JSONObject().put("chips", chips).put("shelves", out);
    }

    // ---------- server akun (Google Apps Script milik pengembang) ----------
    /** Kunci rahasia aplikasi disimpan tersamar (XOR) dan hanya dipakai untuk menandatangani permintaan. */
    static String secret() {
        String enc = BuildConfig.APP_KEY;
        if (enc == null || enc.isEmpty()) return "";
        byte[] mask = "fayles-affandi-ahnaf-bahtiar".getBytes(StandardCharsets.UTF_8);
        byte[] raw = android.util.Base64.decode(enc, android.util.Base64.NO_WRAP);
        for (int i = 0; i < raw.length; i++) raw[i] ^= mask[i % mask.length];
        return new String(raw, StandardCharsets.UTF_8);
    }

    static String signed(String body) throws Exception {
        long ts = System.currentTimeMillis();
        JSONObject o = new JSONObject().put("p", body).put("ts", ts);
        String key = secret();
        if (!key.isEmpty()) {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] d = mac.doFinal((ts + "." + body).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : d) hex.append(String.format("%02x", b));
            o.put("sig", hex.toString());
        }
        return o.toString();
    }
    static String account(String body) throws Exception {
        String url = ACCOUNT_API;
        if (url == null || url.isEmpty()) url = BuildConfig.ACCOUNT_API;
        if (url == null || url.isEmpty()) return "{\"ok\":false,\"code\":\"NO_SERVER\",\"message\":\"Server akun belum dipasang\"}";
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setRequestMethod("POST");
        c.setConnectTimeout(20000);
        c.setReadTimeout(40000);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "text/plain;charset=utf-8");
        try (OutputStream o = c.getOutputStream()) { o.write(signed(body).getBytes(StandardCharsets.UTF_8)); }
        int code = c.getResponseCode();
        if (code >= 300 && code < 400) {
            String loc = c.getHeaderField("Location");
            c.disconnect();
            String r = http("GET", loc, null, new HashMap<>());
            return r == null ? "{\"ok\":false,\"message\":\"Server akun tidak menjawab\"}" : r;
        }
        byte[] data = readAll(code < 400 ? c.getInputStream() : c.getErrorStream());
        c.disconnect();
        return new String(data, StandardCharsets.UTF_8);
    }

    static JSONObject browse(String id) throws Exception {
        JSONObject j = yt("browse", new JSONObject().put("browseId", id));
        Object h = null;
        for (String k : new String[]{"musicResponsiveHeaderRenderer", "musicDetailHeaderRenderer", "musicImmersiveHeaderRenderer", "musicVisualHeaderRenderer"}) {
            h = first(j, k);
            if (h != null) break;
        }
        JSONObject hh = h instanceof JSONObject ? (JSONObject) h : new JSONObject();
        String ht = thumb(hh), sub = txt(hh.opt("straplineTextOne"));
        if (sub.isEmpty()) sub = txt(hh.opt("subtitle"));
        JSONArray tracks = songs(j);
        for (int i = 0; i < tracks.length(); i++) {
            JSONObject t = tracks.getJSONObject(i);
            if (t.optString("thumb").isEmpty()) t.put("thumb", ht);
            if (t.optString("artist").isEmpty()) t.put("artist", sub);
        }
        return new JSONObject().put("title", txt(hh.opt("title"))).put("sub", sub).put("thumb", ht).put("tracks", tracks);
    }

    static JSONArray next(String id) throws Exception {
        JSONObject j = yt("next", new JSONObject().put("videoId", id).put("playlistId", "RDAMVM" + id)
                .put("isAudioOnly", true).put("enablePersistentPlaylistPanel", true));
        JSONArray out = new JSONArray();
        for (Object o : all(j, "playlistPanelVideoRenderer")) {
            if (!(o instanceof JSONObject)) continue;
            JSONObject p = (JSONObject) o;
            String vid = p.optString("videoId", "");
            if (vid.isEmpty()) continue;
            out.put(new JSONObject().put("id", vid).put("title", txt(p.opt("title"))).put("artist", txt(p.opt("shortBylineText")))
                    .put("dur", sec(txt(p.opt("lengthText")))).put("thumb", thumb(p.opt("thumbnail"))));
        }
        return out;
    }

    /** Kode QR sebagai kotak-kotak 0/1 (digambar di tampilan dengan canvas). */
    static JSONObject qr(String text) throws Exception {
        if (text.isEmpty() || text.length() > 300) throw new IOException("teks QR tidak valid");
        java.util.Map<com.google.zxing.EncodeHintType, Object> hints = new java.util.HashMap<>();
        hints.put(com.google.zxing.EncodeHintType.MARGIN, 0);
        hints.put(com.google.zxing.EncodeHintType.ERROR_CORRECTION, com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.M);
        com.google.zxing.common.BitMatrix m = new com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, 0, 0, hints);
        StringBuilder b = new StringBuilder(m.getWidth() * m.getHeight());
        for (int y = 0; y < m.getHeight(); y++) for (int x = 0; x < m.getWidth(); x++) b.append(m.get(x, y) ? '1' : '0');
        return new JSONObject().put("n", m.getWidth()).put("bits", b.toString());
    }

    /** Baca kode QR dari gambar (piksel abu-abu dari tampilan). Dipakai untuk "scan QR dari galeri". */
    /** Terjemahan lirik per baris (Google Translate gtx). Lirik berbahasa Indonesia diterjemahkan ke Inggris. */
    static JSONObject translate(String body) {
        JSONObject res = new JSONObject();
        try {
            JSONObject in = new JSONObject(body);
            JSONArray src = in.getJSONArray("lines");
            String tl = in.optString("tl", "id");
            java.util.List<String> lines = new java.util.ArrayList<>();
            for (int i = 0; i < src.length() && i < 400; i++) lines.add(src.optString(i, "").replace("\n", " "));
            String[] first = gtx(lines, tl);
            if (first == null) return res.put("ok", false);
            String lang = first[0];
            String[] tr = first;
            if (lang.equalsIgnoreCase(tl)) { tl = tl.equals("en") ? "id" : "en"; tr = gtx(lines, tl); if (tr == null) return res.put("ok", false); }
            JSONArray outArr = new JSONArray();
            for (int i = 1; i < tr.length; i++) outArr.put(tr[i]);
            return res.put("ok", true).put("src", lang).put("tl", tl).put("lines", outArr);
        } catch (Exception e) {
            try { return res.put("ok", false); } catch (Exception ignored) { return res; }
        }
    }

    /** Hasil: [bahasa sumber, baris1, baris2, ...] */
    private static String[] gtx(java.util.List<String> lines, String tl) throws Exception {
        String[] out = new String[lines.size() + 1];
        out[0] = "";
        int i = 0;
        while (i < lines.size()) {
            StringBuilder sb = new StringBuilder();
            int start = i;
            while (i < lines.size() && (sb.length() == 0 || sb.length() + lines.get(i).length() < 1400)) { if (i > start) sb.append('\n'); sb.append(lines.get(i)); i++; }
            Map<String, String> h = new HashMap<>();
            h.put("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36");
            String s = http("GET", "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&dt=t&ie=UTF-8&oe=UTF-8&tl=" + java.net.URLEncoder.encode(tl, "UTF-8")
                    + "&q=" + java.net.URLEncoder.encode(sb.toString(), "UTF-8"), null, h);
            if (s == null) return null;
            JSONArray a = new JSONArray(s);
            StringBuilder t = new StringBuilder();
            JSONArray segs = a.optJSONArray(0);
            if (segs != null) for (int k = 0; k < segs.length(); k++) { JSONArray g = segs.optJSONArray(k); if (g != null && !g.isNull(0)) t.append(g.optString(0, "")); }
            if (out[0].isEmpty()) out[0] = a.optString(2, "");
            String[] parts = t.toString().split("\n", -1);
            for (int k = 0; k < i - start; k++) out[start + k + 1] = k < parts.length ? parts[k].trim() : "";
        }
        return out;
    }

    static JSONObject qrDecode(String body) {
        try {
            JSONObject j = new JSONObject(body);
            int w = j.getInt("w"), h = j.getInt("h");
            byte[] g = android.util.Base64.decode(j.getString("g"), android.util.Base64.DEFAULT);
            if (w <= 0 || h <= 0 || g.length < w * h) throw new IOException("ukuran salah");
            int[] px = new int[w * h];
            for (int i = 0; i < px.length; i++) { int v = g[i] & 0xff; px[i] = 0xFF000000 | (v << 16) | (v << 8) | v; }
            com.google.zxing.LuminanceSource src = new com.google.zxing.RGBLuminanceSource(w, h, px);
            java.util.Map<com.google.zxing.DecodeHintType, Object> hints = new java.util.HashMap<>();
            hints.put(com.google.zxing.DecodeHintType.TRY_HARDER, Boolean.TRUE);
            hints.put(com.google.zxing.DecodeHintType.POSSIBLE_FORMATS, java.util.Collections.singletonList(com.google.zxing.BarcodeFormat.QR_CODE));
            com.google.zxing.Result r;
            try { r = new com.google.zxing.qrcode.QRCodeReader().decode(new com.google.zxing.BinaryBitmap(new com.google.zxing.common.HybridBinarizer(src)), hints); }
            catch (Exception e) { r = new com.google.zxing.qrcode.QRCodeReader().decode(new com.google.zxing.BinaryBitmap(new com.google.zxing.common.HybridBinarizer(src.invert())), hints); }
            return new JSONObject().put("ok", true).put("text", r.getText());
        } catch (Exception e) {
            try { return new JSONObject().put("ok", false).put("message", "Kode QR tidak terbaca. Pastikan gambarnya jelas."); } catch (Exception x) { return new JSONObject(); }
        }
    }

    /** Pengganti Map.getOrDefault yang aman untuk Android 5–6. */
    static <K, V> V dflt(java.util.Map<K, V> m, K k, V d) { V v = m.get(k); return v != null ? v : d; }

    static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return ""; }
    }

    static JSONObject lyrics(String title, String artist, String dur, String id) throws Exception {
        Map<String, String> h = new HashMap<>();
        h.put("User-Agent", "Fayles/1.0");
        String t = title.replaceAll("(?i)\\s*[(\\[](official|lyric|video|audio|mv|feat|ft\\.)[^)\\]]*[)\\]]", "").trim();
        String a = artist.split(",|&")[0].trim();
        int d = 0;
        try { d = (int) Math.round(Double.parseDouble(dur)); } catch (Exception ignored) { }
        String url = "https://lrclib.net/api/get?track_name=" + enc(t) + "&artist_name=" + enc(a) + (d > 0 ? "&duration=" + d : "");
        JSONObject j = null;
        try { String s = http("GET", url, null, h); if (s != null) j = new JSONObject(s); } catch (Exception ignored) { }
        if (j == null || (j.optString("syncedLyrics").isEmpty() && j.optString("plainLyrics").isEmpty())) {
            String s = http("GET", "https://lrclib.net/api/search?q=" + enc(t + " " + artist), null, h);
            JSONArray arr = s == null ? new JSONArray() : new JSONArray(s);
            j = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject x = arr.optJSONObject(i);
                if (x != null && !x.optString("syncedLyrics").isEmpty() && !"null".equals(x.optString("syncedLyrics"))) { j = x; break; }
            }
            if (j == null && arr.length() > 0) j = arr.optJSONObject(0);
        }
        String synced = j == null || j.isNull("syncedLyrics") ? "" : j.optString("syncedLyrics", "");
        String plain = j == null || j.isNull("plainLyrics") ? "" : j.optString("plainLyrics", "");
        // Cadangan 1: cari di LRCLIB hanya dengan judul (tanpa artis) — menolong lagu yang nama artisnya beda penulisan.
        if (synced.isEmpty() && plain.isEmpty()) {
            try {
                String s = http("GET", "https://lrclib.net/api/search?q=" + enc(t), null, h);
                JSONArray arr = s == null ? new JSONArray() : new JSONArray(s);
                JSONObject bestSync = null, bestPlain = null; int bestDd = Integer.MAX_VALUE;
                for (int i = 0; i < arr.length() && i < 20; i++) {
                    JSONObject x = arr.optJSONObject(i);
                    if (x == null) continue;
                    int dd = d > 0 ? Math.abs((int) Math.round(x.optDouble("duration", 0)) - d) : 0;
                    boolean hasSync = !x.optString("syncedLyrics").isEmpty() && !"null".equals(x.optString("syncedLyrics"));
                    if (hasSync && dd < bestDd) { bestSync = x; bestDd = dd; }
                    if (bestPlain == null && !x.optString("plainLyrics").isEmpty()) bestPlain = x;
                }
                JSONObject pick = bestSync != null ? bestSync : bestPlain;
                if (pick != null) {
                    synced = pick.isNull("syncedLyrics") ? "" : pick.optString("syncedLyrics", "");
                    plain = pick.isNull("plainLyrics") ? "" : pick.optString("plainLyrics", "");
                }
            } catch (Exception ignored) { }
        }
        // Cadangan 2: kalau LRCLIB tetap kosong, ambil lirik dari YouTube Music (banyak lagu tercakup di sini).
        if (synced.isEmpty() && plain.isEmpty() && id != null && id.matches("[\\w-]{11}")) {
            try { plain = ytmusicLyrics(id); } catch (Exception ignored) { }
        }
        return new JSONObject().put("synced", synced).put("plain", plain);
    }

    /** Lirik teks dari YouTube Music: next -> cari tab Lirik -> browse id lirik -> ambil deskripsi. */
    static String ytmusicLyrics(String id) throws Exception {
        JSONObject nx = yt("next", new JSONObject().put("videoId", id).put("playlistId", "RDAMVM" + id).put("isAudioOnly", true));
        String browseId = "";
        for (Object o : all(nx, "tabRenderer")) {
            if (!(o instanceof JSONObject)) continue;
            JSONObject tab = (JSONObject) o;
            String label = txt(tab.opt("title"));
            Object be = first(tab.opt("endpoint"), "browseId");
            String bid = be instanceof String ? (String) be : "";
            if (bid.startsWith("MPLYt")) { browseId = bid; break; }
            if (browseId.isEmpty() && (label.equalsIgnoreCase("Lirik") || label.equalsIgnoreCase("Lyrics")) && !bid.isEmpty()) browseId = bid;
        }
        if (browseId.isEmpty()) return "";
        JSONObject lj = yt("browse", new JSONObject().put("browseId", browseId));
        Object shelf = first(lj, "musicDescriptionShelfRenderer");
        if (shelf instanceof JSONObject) {
            String text = txt(((JSONObject) shelf).opt("description"));
            if (!text.isEmpty()) return text;
        }
        // sebagian memakai struktur baris bertimbang (timed) — gabungkan teksnya saja
        StringBuilder sb = new StringBuilder();
        for (Object o : all(lj, "lyricLineRenderer")) {
            if (!(o instanceof JSONObject)) continue;
            String line = txt(((JSONObject) o).opt("line"));
            if (!line.isEmpty()) { if (sb.length() > 0) sb.append('\n'); sb.append(line); }
        }
        return sb.toString();
    }


    // ---------- impor Spotify lewat link (tanpa login) ----------
    static JSONObject spotify(String link) throws Exception {
        Map<String, String> h = new HashMap<>();
        h.put("User-Agent", UA);
        Pattern idp = Pattern.compile("(playlist|album|track|artist|show|episode)[/:]([A-Za-z0-9]{10,})");
        java.util.regex.Matcher m = idp.matcher(link);
        if (!m.find() && (link.contains("spotify.link") || link.contains("spoti.fi") || link.contains("spotify.app.link"))) {
            // link pendek: ambil halaman tujuan lalu cari id-nya
            String sh = http("GET", link.trim(), null, h);
            m = idp.matcher(sh == null ? "" : sh.replace("\\/", "/"));
            if (!m.find()) throw new IOException("Link pendek Spotify tidak bisa dibuka");
        } else { m = idp.matcher(link); if (!m.find()) throw new IOException("Link Spotify tidak dikenali"); }
        h.put("Accept-Language", "id-ID,id;q=0.9,en;q=0.8");
        String html = http("GET", "https://open.spotify.com/embed/" + m.group(1) + "/" + m.group(2), null, h);
        if (html == null) throw new IOException("Playlist tidak ditemukan atau privat");
        java.util.regex.Matcher d = Pattern.compile("<script id=\"__NEXT_DATA__\" type=\"application/json\">(.+?)</script>", Pattern.DOTALL).matcher(html);
        if (!d.find()) throw new IOException("Format halaman Spotify berubah");
        JSONObject j = new JSONObject(d.group(1));
        Object ent = first(j, "entity");
        JSONObject e = ent instanceof JSONObject ? (JSONObject) ent : new JSONObject();
        JSONArray tracks = new JSONArray();
        Object tl = first(j, "trackList");
        if (tl instanceof JSONArray) {
            JSONArray a = (JSONArray) tl;
            for (int i = 0; i < a.length(); i++) {
                JSONObject t = a.optJSONObject(i);
                if (t == null) continue;
                tracks.put(new JSONObject().put("title", t.optString("title")).put("artist", t.optString("subtitle"))
                        .put("dur", t.optLong("duration") / 1000));
            }
        } else if (m.group(1).equals("track")) {
            tracks.put(new JSONObject().put("title", e.optString("name", e.optString("title")))
                    .put("artist", txtArtists(e)).put("dur", e.optLong("duration") / 1000));
        }
        String cover = "";
        Object src = first(e, "sources");
        if (src instanceof JSONArray && ((JSONArray) src).length() > 0) cover = ((JSONArray) src).optJSONObject(0).optString("url");
        return new JSONObject().put("name", e.optString("name", e.optString("title", "Playlist Spotify")))
                .put("cover", cover).put("tracks", tracks);
    }

    private static String txtArtists(JSONObject e) {
        JSONArray a = e.optJSONArray("artists");
        if (a == null) return e.optString("subtitle");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < a.length(); i++) { JSONObject x = a.optJSONObject(i); if (x != null) { if (b.length() > 0) b.append(", "); b.append(x.optString("name")); } }
        return b.toString();
    }

    // ---------- stream ----------
    static final class Stream { String url, mime, ua; long exp; }
    static final Map<String, Stream> cache = new ConcurrentHashMap<>();

    static volatile String[][] CLIENTS = {
        {"ANDROID_VR", "28", "1.62.27", "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                "Oculus", "Quest 3", "Android", "12L", "32"},
        {"IOS", "5", "20.10.4", "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                "Apple", "iPhone16,2", "iPhone", "18.3.2.22D82", ""}
    };

    static Stream resolve(String id) throws Exception {
        Stream c = cache.get(id);
        if (c != null && c.exp > System.currentTimeMillis()) return c;
        String why = "tidak ada format audio";
        for (String[] cl : CLIENTS.clone()) {
            try {
                JSONObject client = new JSONObject().put("clientName", cl[0]).put("clientVersion", cl[2]).put("hl", HL).put("gl", GL);
                String[] keys = {"deviceMake", "deviceModel", "osName", "osVersion"};
                for (int k = 0; k < keys.length; k++) if (cl.length > 4 + k && !cl[4 + k].isEmpty()) client.put(keys[k], cl[4 + k]);
                if (cl.length > 8 && !cl[8].isEmpty()) client.put("androidSdkVersion", Integer.parseInt(cl[8]));
                if (!visitor.isEmpty()) client.put("visitorData", visitor);
                JSONObject body = new JSONObject().put("context", new JSONObject().put("client", client))
                        .put("videoId", id).put("contentCheckOk", true).put("racyCheckOk", true);
                Map<String, String> h = new HashMap<>();
                h.put("User-Agent", cl[3]);
                h.put("X-YouTube-Client-Name", cl[1]);
                h.put("X-YouTube-Client-Version", cl[2]);
                if (!visitor.isEmpty()) h.put("X-Goog-Visitor-Id", visitor);
                String s = http("POST", "https://www.youtube.com/youtubei/v1/player?prettyPrint=false", body.toString(), h);
                if (s == null) continue;
                JSONObject j = new JSONObject(s);
                JSONObject st = j.optJSONObject("playabilityStatus");
                String status = st == null ? "" : st.optString("status");
                if (!"OK".equals(status)) { why = cl[0] + ": " + status + " " + (st == null ? "" : st.optString("reason")); continue; }
                JSONObject sd = j.optJSONObject("streamingData");
                JSONArray fm = sd == null ? null : sd.optJSONArray("adaptiveFormats");
                JSONObject best = null;
                if (fm != null) for (int i = 0; i < fm.length(); i++) {
                    JSONObject f = fm.optJSONObject(i);
                    if (f == null || !f.has("url") || !f.optString("mimeType").startsWith("audio/")) continue;
                    if (best == null || f.optInt("bitrate") > best.optInt("bitrate")) best = f;
                }
                if (best == null) continue;
                Stream r = new Stream();
                r.url = best.getString("url");
                r.mime = best.optString("mimeType", "audio/webm");
                r.ua = cl[3];
                long exp = 0;
                try { exp = Long.parseLong(android.net.Uri.parse(r.url).getQueryParameter("expire")) * 1000 - 60000; } catch (Exception ignored) { }
                r.exp = exp > System.currentTimeMillis() ? exp : System.currentTimeMillis() + 3600_000L;
                cache.put(id, r);
                return r;
            } catch (Exception e) { why = cl[0] + ": " + e.getMessage(); }
        }
        throw new IOException("Tidak bisa mengambil stream (" + why + ")");
    }
}
