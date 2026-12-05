package android.util;

/** Pengganti android.util.Base64 untuk versi PC. */
public final class Base64 {
    public static final int DEFAULT = 0, NO_WRAP = 2;
    private Base64() { }
    public static byte[] decode(String s, int flags) { return java.util.Base64.getMimeDecoder().decode(s); }
    public static String encodeToString(byte[] b, int flags) { return java.util.Base64.getEncoder().encodeToString(b); }
}
