package android.webkit;

/** Versi PC belum mendukung sambungan akun YouTube Music, jadi tidak ada cookie. */
public class CookieManager {
    private static final CookieManager I = new CookieManager();
    public static CookieManager getInstance() { return I; }
    public String getCookie(String url) { return null; }
    public void setCookie(String url, String value) { }
    public void removeAllCookies(Object cb) { }
    public void flush() { }
}
