package app.fayles;

import org.json.JSONObject;

import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Status "Mendengarkan Fayles" di Discord (lewat IPC lokal aplikasi Discord di komputer). */
final class Discord {
    private static RandomAccessFile pipe;
    private static String connectedId = "";
    private static long lastTry;

    private Discord() { }

    static synchronized String update(String body) {
        try {
            String id = Config.DISCORD_ID;
            if (id == null || id.isEmpty()) return "{\"ok\":false,\"reason\":\"noid\"}";
            JSONObject in = new JSONObject(body);
            if (!ensure(id)) return "{\"ok\":false,\"reason\":\"nodiscord\"}";
            JSONObject args = new JSONObject().put("pid", ProcessHandle.current().pid());
            if (in.optBoolean("clear") || !in.optBoolean("playing")) {
                args.put("activity", JSONObject.NULL);
            } else {
                JSONObject act = new JSONObject().put("type", 2)
                        .put("details", cut(in.optString("title"), 120))
                        .put("state", cut("oleh " + in.optString("artist", "Fayles"), 120));
                long start = in.optLong("start", 0), end = in.optLong("end", 0);
                if (start > 0) { JSONObject ts = new JSONObject().put("start", start); if (end > start) ts.put("end", end); act.put("timestamps", ts); }
                JSONObject as = new JSONObject().put("large_text", "Fayles — musik tanpa iklan");
                String th = in.optString("thumb");
                as.put("large_image", th.startsWith("https://") ? th : "fayles");
                act.put("assets", as);
                args.put("activity", act);
            }
            send(1, new JSONObject().put("cmd", "SET_ACTIVITY").put("args", args).put("nonce", UUID.randomUUID().toString()));
            return "{\"ok\":true}";
        } catch (Exception e) {
            close();
            return "{\"ok\":false}";
        }
    }

    private static String cut(String s, int n) { s = s == null ? "" : s; if (s.length() < 2) s = s + "  "; return s.length() > n ? s.substring(0, n) : s; }

    private static boolean ensure(String id) {
        if (pipe != null && id.equals(connectedId)) return true;
        close();
        if (System.currentTimeMillis() - lastTry < 15000) return false;
        lastTry = System.currentTimeMillis();
        for (int i = 0; i < 10; i++) {
            try {
                pipe = new RandomAccessFile("\\\\.\\pipe\\discord-ipc-" + i, "rw");
                send(0, new JSONObject().put("v", 1).put("client_id", id));
                read();
                connectedId = id;
                return true;
            } catch (Exception e) {
                close();
            }
        }
        return false;
    }

    private static void send(int op, JSONObject o) throws Exception {
        byte[] d = o.toString().getBytes(StandardCharsets.UTF_8);
        ByteBuffer b = ByteBuffer.allocate(8 + d.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(op).putInt(d.length).put(d);
        pipe.write(b.array());
    }

    private static void read() throws Exception {
        byte[] h = new byte[8];
        pipe.readFully(h);
        int len = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN).getInt(4);
        if (len > 0 && len < 1_000_000) { byte[] d = new byte[len]; pipe.readFully(d); }
    }

    private static void close() {
        try { if (pipe != null) pipe.close(); } catch (Exception ignored) { }
        pipe = null;
        connectedId = "";
    }
}
