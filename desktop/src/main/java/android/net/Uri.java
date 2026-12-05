package android.net;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/** Pengganti kecil android.net.Uri (hanya yang dipakai Fayles). */
public final class Uri {
    private final String s;
    private Uri(String s) { this.s = s; }
    public static Uri parse(String s) { return new Uri(s); }
    public String getQueryParameter(String key) {
        int q = s.indexOf('?');
        if (q < 0) return null;
        for (String p : s.substring(q + 1).split("&")) {
            int i = p.indexOf('=');
            String k = i < 0 ? p : p.substring(0, i);
            if (k.equals(key)) return i < 0 ? "" : URLDecoder.decode(p.substring(i + 1), StandardCharsets.UTF_8);
        }
        return null;
    }
    @Override public String toString() { return s; }
}
