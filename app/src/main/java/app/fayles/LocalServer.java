package app.fayles;

import android.content.Context;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Server HTTP kecil di 127.0.0.1 di dalam aplikasi: menyajikan tampilan (assets/index.html)
 * dan rute /api/* yang sama dengan server.js. Jalur diawali token acak agar aplikasi lain tidak bisa memakainya.
 */
final class LocalServer {
    private final Context ctx;
    private final ServerSocket ss;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    static volatile boolean desktop;
    /** Khusus versi PC: pembaruan otomatis & menutup proses lama (diisi oleh DesktopMain). */
    static volatile java.util.function.Function<String, String> deskHook;
    static volatile java.util.function.Function<String, String> discordHook;
    static volatile long lastHit = System.currentTimeMillis();
    final int port;
    final String token;
    private byte[] index;

    LocalServer(Context c) throws IOException {
        ctx = c.getApplicationContext();
        offDir = new File(ctx.getFilesDir(), "offline");
        offDir.mkdirs();
        // Port tetap supaya penyimpanan halaman tidak hilang setiap aplikasi dibuka.
        ServerSocket s = null;
        for (int p = 47321; p < 47341 && s == null; p++) {
            try { s = new ServerSocket(p, 50, InetAddress.getByName("127.0.0.1")); } catch (IOException ignored) { }
        }
        ss = s != null ? s : new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        port = ss.getLocalPort();
        token = Long.toHexString(new SecureRandom().nextLong() & Long.MAX_VALUE);
        new Thread(() -> Config.load(ctx), "fayles-config").start();
        Thread t = new Thread(this::loop, "fayles-server");
        t.setDaemon(true);
        t.start();
    }

    String base() { return "http://127.0.0.1:" + port + "/" + token + "/"; }

    private void loop() {
        while (!ss.isClosed()) {
            try {
                Socket s = ss.accept();
                pool.execute(() -> handle(s));
            } catch (IOException ignored) { }
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 16384) throw new IOException("header terlalu panjang");
        }
        if (c == -1 && b.size() == 0) return null;
        return new String(b.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static Map<String, String> query(String q) {
        Map<String, String> m = new HashMap<>();
        if (q == null || q.isEmpty()) return m;
        for (String p : q.split("&")) {
            int i = p.indexOf('=');
            try {
                if (i < 0) m.put(URLDecoder.decode(p, "UTF-8"), "");
                else m.put(URLDecoder.decode(p.substring(0, i), "UTF-8"), URLDecoder.decode(p.substring(i + 1), "UTF-8"));
            } catch (Exception ignored) { }
        }
        return m;
    }

    private void handle(Socket sock) {
        try (Socket s = sock) {
            s.setSoTimeout(30000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            String line = readLine(in);
            if (line == null) return;
            Map<String, String> h = new HashMap<>();
            String l;
            while ((l = readLine(in)) != null && !l.isEmpty()) {
                int i = l.indexOf(':');
                if (i > 0) h.put(l.substring(0, i).trim().toLowerCase(Locale.ROOT), l.substring(i + 1).trim());
            }
            String[] parts = line.split(" ");
            if (parts.length < 2) return;
            String target = parts[1], path = target, qs = "";
            int qi = target.indexOf('?');
            if (qi >= 0) { path = target.substring(0, qi); qs = target.substring(qi + 1); }
            String pre = "/" + token + "/";
            if (!path.startsWith(pre)) { send(out, 404, "text/plain", "not found".getBytes(StandardCharsets.UTF_8), null); return; }
            String rest = path.substring(pre.length());
            if (rest.isEmpty() || rest.equals("index.html")) {
                send(out, 200, "text/html; charset=utf-8", index(), "no-cache");
                return;
            }
            if (rest.matches("[\\w-]+\\.(jpg|png|webp)")) {
                try {
                    byte[] b = Yt.readAll(ctx.getAssets().open(rest));
                    send(out, 200, rest.endsWith(".png") ? "image/png" : rest.endsWith(".webp") ? "image/webp" : "image/jpeg", b, "public, max-age=86400");
                } catch (IOException e) { json(out, 404, "{\"error\":\"tidak ditemukan\"}"); }
                return;
            }
            if (!rest.startsWith("api/")) { json(out, 404, "{\"error\":\"tidak ditemukan\"}"); return; }
            String ep = rest.substring(4);
            Map<String, String> q = query(qs);
            lastHit = System.currentTimeMillis();
            try {
                if (desktop && deskHook != null && (ep.equals("deskupd") || ep.equals("quit"))) { json(out, 200, deskHook.apply(ep + "|" + parts[0])); return; }
                if (ep.equals("ping") && desktop) { json(out, 200, "{\"app\":\"fayles\",\"desktop\":true}"); return; }
                if (ep.equals("discord") && parts[0].equals("POST") && desktop && discordHook != null) {
                    int len = 0;
                    try { len = Integer.parseInt(Yt.dflt(h, "content-length", "0")); } catch (Exception ignored) { }
                    if (len <= 0 || len > 20_000) { json(out, 400, "{\"ok\":false}"); return; }
                    byte[] body = new byte[len];
                    int got = 0;
                    while (got < len) { int n = in.read(body, got, len - got); if (n < 0) break; got += n; }
                    json(out, 200, discordHook.apply(new String(body, 0, got, StandardCharsets.UTF_8)));
                    return;
                }
                if (ep.equals("translate") && parts[0].equals("POST")) {
                    int len = 0;
                    try { len = Integer.parseInt(Yt.dflt(h, "content-length", "0")); } catch (Exception ignored) { }
                    if (len <= 0 || len > 200_000) { json(out, 400, "{\"ok\":false}"); return; }
                    byte[] body = new byte[len];
                    int got = 0;
                    while (got < len) { int n = in.read(body, got, len - got); if (n < 0) break; got += n; }
                    json(out, 200, Yt.translate(new String(body, 0, got, StandardCharsets.UTF_8)).toString());
                    return;
                }
                if (ep.equals("qrdecode") && parts[0].equals("POST")) {
                    int len = 0;
                    try { len = Integer.parseInt(Yt.dflt(h, "content-length", "0")); } catch (Exception ignored) { }
                    if (len <= 0 || len > 6_000_000) { json(out, 400, "{\"ok\":false}"); return; }
                    byte[] body = new byte[len];
                    int got = 0;
                    while (got < len) { int n = in.read(body, got, len - got); if (n < 0) break; got += n; }
                    json(out, 200, Yt.qrDecode(new String(body, 0, got, StandardCharsets.UTF_8)).toString());
                    return;
                }
                if (ep.equals("acct") && desktop && parts[0].equals("POST")) {
                    int len = 0;
                    try { len = Integer.parseInt(Yt.dflt(h, "content-length", "0")); } catch (Exception ignored) { }
                    if (len <= 0 || len > 300000) { json(out, 400, "{\"ok\":false,\"message\":\"permintaan tidak valid\"}"); return; }
                    byte[] body = new byte[len];
                    int got = 0;
                    while (got < len) { int n = in.read(body, got, len - got); if (n < 0) break; got += n; }
                    json(out, 200, Yt.account(new String(body, 0, got, StandardCharsets.UTF_8)));
                    return;
                }
                if (ep.equals("stream")) { stream(out, q.get("id"), h.get("range")); return; }
                if (ep.equals("video")) { video(out, q.get("id"), h.get("range")); return; }
                if (ep.equals("dl")) { json(out, 200, dlStart(q.get("id"))); return; }
                if (ep.equals("dlstat")) { json(out, 200, dlStat()); return; }
                if (ep.equals("dldel")) { dlDel(q.get("id"), "1".equals(q.get("all"))); json(out, 200, dlStat()); return; }
                if (ep.equals("img")) { img(out, q.get("u")); return; }
                Object r = Yt.route(ep, q);
                if (r == null) json(out, 404, "{\"error\":\"tidak ditemukan\"}");
                else json(out, 200, r.toString());
            } catch (Exception e) {
                try { json(out, 502, new JSONObject().put("error", String.valueOf(e.getMessage())).toString()); } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
    }

    private synchronized byte[] index() throws IOException {
        if (index == null) index = Yt.readAll(ctx.getAssets().open("index.html"));
        return index;
    }

    private static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 206: return "Partial Content";
            case 400: return "Bad Request";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 416: return "Range Not Satisfiable";
            default: return code < 400 ? "OK" : "Error";
        }
    }

    private static void send(OutputStream out, int code, String type, byte[] body, String cache) throws IOException {
        String head = "HTTP/1.1 " + code + " " + reason(code) + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: " + (cache == null ? "no-store" : cache) + "\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private static void json(OutputStream out, int code, String s) throws IOException {
        send(out, code, "application/json; charset=utf-8", s.getBytes(StandardCharsets.UTF_8), null);
    }

    private static HttpURLConnection open(Yt.Stream st, String range) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(st.url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", st.ua);
        c.setRequestProperty("Accept-Encoding", "identity");
        if (range != null) c.setRequestProperty("Range", range);
        return c;
    }

    /* ---------- Unduhan offline ---------- */
    static volatile File offDir;
    static final Map<String, Integer> dlProg = new java.util.concurrent.ConcurrentHashMap<>();
    static final Map<String, String> dlErr = new java.util.concurrent.ConcurrentHashMap<>();

    static File offFile(String id) {
        if (offDir == null || id == null || !id.matches("[\\w-]{11}")) return null;
        for (String ext : new String[]{"m4a", "webm"}) { File f = new File(offDir, id + "." + ext); if (f.isFile() && f.length() > 0) return f; }
        return null;
    }

    private static String dlStart(String id) throws Exception {
        if (id == null || !id.matches("[\\w-]{11}")) return "{\"ok\":false}";
        if (offFile(id) != null) return "{\"ok\":true,\"done\":true}";
        if (!dlProg.containsKey(id)) {
            dlProg.put(id, 0);
            dlErr.remove(id);
            Thread t = new Thread(() -> download(id), "fayles-dl");
            t.setDaemon(true);
            t.start();
        }
        return "{\"ok\":true,\"pct\":" + (dlProg.get(id) == null ? 0 : dlProg.get(id)) + "}";
    }

    private static void download(String id) {
        File tmp = new File(offDir, id + ".part");
        try {
            Yt.Stream st = resolveAny(id);
            long pos = 0, total = -1;
            final long CH = 1 << 20;
            boolean retried = false;
            try (java.io.FileOutputStream fo = new java.io.FileOutputStream(tmp)) {
                while (total < 0 || pos < total) {
                    HttpURLConnection c = open(st, "bytes=" + pos + "-" + (pos + CH - 1));
                    int code = c.getResponseCode();
                    if (code == 403 && !retried) { c.disconnect(); Yt.cache.remove(id); Np.forget(id); st = resolveAny(id); retried = true; continue; }
                    if (code != 200 && code != 206) { c.disconnect(); throw new IOException("HTTP " + code); }
                    if (code == 206) {
                        String cr = c.getHeaderField("Content-Range");
                        if (cr != null && cr.contains("/")) try { total = Long.parseLong(cr.substring(cr.indexOf('/') + 1).trim()); } catch (Exception ignored) { }
                    } else { try { total = Long.parseLong(c.getHeaderField("Content-Length")); } catch (Exception ignored) { total = -1; } }
                    long got = 0;
                    try (InputStream in = c.getInputStream()) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) { fo.write(buf, 0, n); got += n; pos += n; if (total > 0) dlProg.put(id, (int) Math.min(99, pos * 100 / total)); }
                    }
                    c.disconnect();
                    if (code == 200) { total = pos; break; }
                    if (got == 0) throw new IOException("Unduhan terhenti");
                }
            }
            if (pos < 10_000) throw new IOException("File terlalu kecil");
            String ext = st.mime != null && st.mime.contains("webm") ? "webm" : "m4a";
            File dst = new File(offDir, id + "." + ext);
            if (!tmp.renameTo(dst)) throw new IOException("Gagal menyimpan");
        } catch (Exception e) {
            tmp.delete();
            dlErr.put(id, String.valueOf(e.getMessage()));
        } finally {
            dlProg.remove(id);
        }
    }

    private static String dlStat() throws Exception {
        org.json.JSONObject o = new org.json.JSONObject(), prog = new org.json.JSONObject(), err = new org.json.JSONObject();
        org.json.JSONArray files = new org.json.JSONArray();
        long size = 0;
        for (Map.Entry<String, Integer> e : dlProg.entrySet()) prog.put(e.getKey(), e.getValue());
        for (Map.Entry<String, String> e : dlErr.entrySet()) err.put(e.getKey(), e.getValue());
        File[] fs = offDir == null ? null : offDir.listFiles();
        if (fs != null) for (File f : fs) {
            String n = f.getName();
            if (n.endsWith(".part")) continue;
            int dot = n.lastIndexOf('.');
            if (dot != 11) continue;
            files.put(new org.json.JSONObject().put("id", n.substring(0, dot)).put("size", f.length()));
            size += f.length();
        }
        return o.put("ok", true).put("prog", prog).put("err", err).put("files", files).put("size", size).toString();
    }

    private static void dlDel(String id, boolean all) {
        File[] fs = offDir == null ? null : offDir.listFiles();
        if (fs == null) return;
        for (File f : fs) if (all || (id != null && f.getName().startsWith(id + "."))) f.delete();
        if (all) dlErr.clear(); else if (id != null) dlErr.remove(id);
    }

    /** Kirim file offline dengan dukungan Range (untuk pemutar web, PC & Tebak Lagu). */
    private static void serveFile(OutputStream out, File f, String range) throws IOException {
        long len = f.length(), a = 0, b = len - 1;
        boolean part = false;
        if (range != null && range.startsWith("bytes=")) {
            try {
                String[] r = range.substring(6).split("-", 2);
                if (!r[0].isEmpty()) a = Long.parseLong(r[0].trim());
                if (r.length > 1 && !r[1].trim().isEmpty()) b = Math.min(len - 1, Long.parseLong(r[1].trim()));
                part = true;
            } catch (Exception ignored) { a = 0; b = len - 1; }
        }
        if (a > b || a >= len) { a = 0; b = len - 1; part = false; }
        String mime = f.getName().endsWith(".webm") ? "audio/webm" : "audio/mp4";
        String head = "HTTP/1.1 " + (part ? "206 Partial Content" : "200 OK") + "\r\nContent-Type: " + mime + "\r\nAccept-Ranges: bytes\r\nCache-Control: no-store\r\nConnection: close\r\nContent-Length: " + (b - a + 1)
                + (part ? "\r\nContent-Range: bytes " + a + "-" + b + "/" + len : "") + "\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            raf.seek(a);
            byte[] buf = new byte[65536];
            long left = b - a + 1;
            while (left > 0) { int n = raf.read(buf, 0, (int) Math.min(buf.length, left)); if (n < 0) break; out.write(buf, 0, n); left -= n; }
        }
        out.flush();
    }

    private static void video(OutputStream out, String id, String range) throws Exception {
        if (id == null || !id.matches("[\\w-]{11}")) { json(out, 400, "{\"error\":\"id tidak valid\"}"); return; }
        Yt.Stream st = new Yt.Stream();
        st.url = Np.videoUrl(id);
        st.ua = Np.UA;
        st.mime = "video/mp4";
        HttpURLConnection c = open(st, range);
        int code = c.getResponseCode();
        StringBuilder head = new StringBuilder("HTTP/1.1 ").append(code).append(' ').append(reason(code))
                .append("\r\nContent-Type: video/mp4\r\nAccept-Ranges: bytes\r\nCache-Control: no-store\r\nConnection: close\r\n");
        String cl = c.getHeaderField("Content-Length"), cr = c.getHeaderField("Content-Range");
        if (cl != null) head.append("Content-Length: ").append(cl).append("\r\n");
        if (cr != null) head.append("Content-Range: ").append(cr).append("\r\n");
        head.append("\r\n");
        out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        if (in != null) { byte[] buf = new byte[65536]; int n; try { while ((n = in.read(buf)) > 0) out.write(buf, 0, n); } finally { in.close(); } }
        out.flush();
        c.disconnect();
    }

    private static void stream(OutputStream out, String id, String range) throws Exception {
        if (id == null || !id.matches("[\\w-]{11}")) { json(out, 400, "{\"error\":\"id tidak valid\"}"); return; }
        { File off = offFile(id); if (off != null) { serveFile(out, off, range); return; } }
        Yt.Stream st = resolveAny(id);
        HttpURLConnection c = open(st, range);
        int code = c.getResponseCode();
        if (code == 403) {
            c.disconnect();
            Yt.cache.remove(id);
            Np.forget(id);
            st = resolveAny(id);
            c = open(st, range);
            code = c.getResponseCode();
        }
        StringBuilder head = new StringBuilder("HTTP/1.1 ").append(code).append(' ').append(reason(code))
                .append("\r\nContent-Type: ").append(st.mime.split(";")[0])
                .append("\r\nAccept-Ranges: bytes\r\nCache-Control: no-store\r\nConnection: close\r\n");
        String cl = c.getHeaderField("Content-Length"), cr = c.getHeaderField("Content-Range");
        if (cl != null) head.append("Content-Length: ").append(cl).append("\r\n");
        if (cr != null) head.append("Content-Range: ").append(cr).append("\r\n");
        head.append("\r\n");
        out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        if (in != null) {
            byte[] buf = new byte[65536];
            int n;
            try {
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } finally { in.close(); }
        }
        out.flush();
        c.disconnect();
    }

    /** Utamakan NewPipe (paling andal), lalu cara lama sebagai cadangan. */
    private static Yt.Stream resolveAny(String id) throws Exception {
        try {
            String u = Np.audioUrl(id);
            Yt.Stream st = new Yt.Stream();
            st.url = u;
            st.mime = u.contains("mime=audio%2Fwebm") || u.contains("mime=audio/webm") ? "audio/webm" : "audio/mp4";
            st.ua = Np.UA;
            return st;
        } catch (Exception e) {
            return Yt.resolve(id);
        }
    }

    private static void img(OutputStream out, String u) throws Exception {
        URL url;
        try { url = new URL(u); } catch (Exception e) { json(out, 400, "{\"error\":\"url\"}"); return; }
        String host = url.getHost();
        if (!host.matches("(.*\\.)?(ytimg\\.com|googleusercontent\\.com|ggpht\\.com|scdn\\.co|spotifycdn\\.com)")) { json(out, 403, "{\"error\":\"host\"}"); return; }
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", Yt.UA);
        int code = c.getResponseCode();
        byte[] b = Yt.readAll(code < 400 ? c.getInputStream() : c.getErrorStream());
        String type = c.getContentType();
        c.disconnect();
        send(out, code, type == null ? "image/jpeg" : type, b, "public, max-age=86400");
    }
}
