package app.fayles;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.UUID;
import java.util.zip.CRC32;

/**
 * Kenali lagu dari suara di sekitar (seperti Auvalys): rekam ~10 detik, buat sidik jari audio
 * (algoritma open-source SongRec), lalu cocokkan ke layanan pengenal lagu.
 */
final class Recognizer {
    private Recognizer() { }

    static final int RATE = 16000;
    static volatile boolean cancel;

    interface Progress { void at(float p); }

    @SuppressLint("MissingPermission")
    static short[] record(int seconds, Progress prog) throws IOException {
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord rec = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE));
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) { rec.release(); throw new IOException("Mikrofon tidak bisa dipakai"); }
        short[] all = new short[RATE * seconds];
        int got = 0;
        rec.startRecording();
        try {
            short[] buf = new short[2048];
            while (got < all.length && !cancel) {
                int n = rec.read(buf, 0, Math.min(buf.length, all.length - got));
                if (n <= 0) break;
                System.arraycopy(buf, 0, all, got, n);
                got += n;
                if (prog != null) prog.at(got / (float) all.length);
            }
        } finally {
            try { rec.stop(); } catch (Exception ignored) { }
            rec.release();
        }
        if (cancel) throw new IOException("Dibatalkan");
        if (got < RATE * 3) throw new IOException("Rekaman terlalu pendek");
        short[] out = new short[got];
        System.arraycopy(all, 0, out, 0, got);
        return out;
    }

    // ---------- sidik jari ----------
    static final class Peak { int pass, mag, bin; Peak(int p, int m, int b) { pass = p; mag = m; bin = b; } }

    static final class Gen {
        final short[] ring = new short[2048];
        int ringPos = 0;
        final float[][] fft = new float[256][1025];
        int fftPos = 0;
        final float[][] spread = new float[256][1025];
        int spreadPos = 0;
        int spreadDone = 0;
        final TreeMap<Integer, List<Peak>> bands = new TreeMap<>();
        static final float[] HANN = new float[2048];
        static {
            for (int i = 0; i < 2048; i++) HANN[i] = (float) (0.5 * (1 - Math.cos(2 * Math.PI * (i + 1) / 2049.0)));
        }
        final double[] re = new double[2048], im = new double[2048];

        static int w(int i) { return ((i % 256) + 256) % 256; }

        void process(short[] s) {
            for (int off = 0; off + 128 <= s.length; off += 128) {
                doFft(s, off);
                doSpread();
                spreadDone++;
                if (spreadDone >= 46) doPeaks();
            }
        }

        void doFft(short[] s, int off) {
            for (int i = 0; i < 128; i++) { ring[ringPos] = s[off + i]; ringPos = (ringPos + 1) % 2048; }
            for (int i = 0; i < 2048; i++) { re[i] = ring[(ringPos + i) % 2048] * HANN[i]; im[i] = 0; }
            Fft.transform(re, im);
            float[] out = fft[fftPos];
            for (int i = 0; i <= 1024; i++) {
                double v = (re[i] * re[i] + im[i] * im[i]) / (1 << 17);
                out[i] = (float) Math.max(v, 1e-10);
            }
            fftPos = (fftPos + 1) % 256;
        }

        void doSpread() {
            float[] last = fft[w(fftPos - 1)];
            float[] sp = spread[spreadPos];
            System.arraycopy(last, 0, sp, 0, 1025);
            for (int p = 0; p <= 1022; p++) sp[p] = Math.max(sp[p], Math.max(sp[p + 1], sp[p + 2]));
            for (int p = 0; p <= 1024; p++) {
                for (int former : new int[]{1, 3, 6}) {
                    float[] f = spread[w(spreadPos - former)];
                    f[p] = Math.max(f[p], sp[p]);
                }
            }
            spreadPos = (spreadPos + 1) % 256;
        }

        static final int[] NEIGH = {-10, -7, -4, -3, 1, 2, 5, 8};
        static final int[] OTHER = {-53, -45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249};

        void doPeaks() {
            float[] f46 = fft[w(fftPos - 46)];
            float[] s49 = spread[w(spreadPos - 49)];
            for (int bin = 10; bin < 1015; bin++) {
                if (f46[bin] >= 1f / 64 && f46[bin] >= s49[bin - 1]) {
                    float maxN = 0;
                    for (int o : NEIGH) maxN = Math.max(maxN, s49[bin + o]);
                    if (f46[bin] > maxN) {
                        float maxO = maxN;
                        for (int o : OTHER) maxO = Math.max(maxO, spread[w(spreadPos + o)][bin - 1]);
                        if (f46[bin] > maxO) {
                            int pass = spreadDone - 46;
                            double mag = Math.log(Math.max(1f / 64, f46[bin])) * 1477.3 + 6144;
                            double before = Math.log(Math.max(1f / 64, f46[bin - 1])) * 1477.3 + 6144;
                            double after = Math.log(Math.max(1f / 64, f46[bin + 1])) * 1477.3 + 6144;
                            double v1 = mag * 2 - before - after;
                            if (v1 <= 0) continue;
                            double v2 = (after - before) * 32 / v1;
                            double corrected = bin * 64 + v2;
                            double hz = corrected * (16000.0 / 2 / 1024 / 64);
                            int band;
                            if (hz >= 250 && hz < 520) band = 0;
                            else if (hz >= 520 && hz < 1450) band = 1;
                            else if (hz >= 1450 && hz < 3500) band = 2;
                            else if (hz >= 3500 && hz <= 5500) band = 3;
                            else continue;
                            List<Peak> lst = bands.get(band);
                            if (lst == null) { lst = new ArrayList<>(); bands.put(band, lst); }
                            lst.add(new Peak(pass, (int) mag, (int) corrected));
                        }
                    }
                }
            }
        }
    }

    static String signatureUri(short[] samples) throws IOException {
        Gen g = new Gen();
        g.process(samples);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (java.util.Map.Entry<Integer, List<Peak>> e : g.bands.entrySet()) {
            ByteArrayOutputStream pb = new ByteArrayOutputStream();
            int pass = 0;
            for (Peak p : e.getValue()) {
                if (p.pass - pass >= 255) {
                    pb.write(0xff);
                    pb.write(le32(p.pass));
                    pass = p.pass;
                }
                pb.write(p.pass - pass);
                pb.write(le16(p.mag));
                pb.write(le16(p.bin));
                pass = p.pass;
            }
            byte[] pbytes = pb.toByteArray();
            body.write(le32(0x60030040 + e.getKey()));
            body.write(le32(pbytes.length));
            body.write(pbytes);
            for (int i = 0; i < (4 - pbytes.length % 4) % 4; i++) body.write(0);
        }
        byte[] content = body.toByteArray();
        int total = 48 + 8 + content.length;
        ByteBuffer b = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0xcafe2580); b.putInt(0); b.putInt(total - 48); b.putInt(0x94119c00);
        b.putInt(0); b.putInt(0); b.putInt(0);
        b.putInt(3 << 27);
        b.putInt(0); b.putInt(0);
        b.putInt((int) (samples.length + RATE * 0.24f));
        b.putInt((15 << 19) + 0x40000);
        b.putInt(0x40000000);
        b.putInt(total - 48);
        b.put(content);
        byte[] all = b.array();
        CRC32 crc = new CRC32();
        crc.update(all, 8, all.length - 8);
        ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN).putInt(4, (int) crc.getValue());
        return "data:audio/vnd.shazam.sig;base64," + Base64.encodeToString(all, Base64.NO_WRAP);
    }

    private static byte[] le32(int v) { return new byte[]{(byte) v, (byte) (v >> 8), (byte) (v >> 16), (byte) (v >> 24)}; }
    private static byte[] le16(int v) { return new byte[]{(byte) v, (byte) (v >> 8)}; }

    // ---------- pencocokan ----------
    static JSONObject identify(short[] samples) throws Exception {
        // Pakai bagian tengah maksimal 12 detik, seperti SongRec.
        int maxLen = RATE * 12;
        short[] use = samples;
        if (samples.length > maxLen) {
            use = new short[maxLen];
            System.arraycopy(samples, (samples.length - maxLen) / 2, use, 0, maxLen);
        }
        String uri = signatureUri(use);
        long ts = System.currentTimeMillis();
        JSONObject body = new JSONObject()
                .put("geolocation", new JSONObject().put("altitude", 300).put("latitude", -6.2).put("longitude", 106.8))
                .put("signature", new JSONObject().put("samplems", (long) (use.length * 1000L / RATE)).put("timestamp", ts).put("uri", uri))
                .put("timestamp", ts)
                .put("timezone", TimeZone.getDefault().getID());
        String url = "https://amp.shazam.com/discovery/v5/en/US/android/-/tag/" + UUID.randomUUID().toString().toUpperCase(Locale.ROOT)
                + "/" + UUID.randomUUID().toString().toUpperCase(Locale.ROOT)
                + "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&video=v3";
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(15000);
        c.setReadTimeout(25000);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Content-Language", "en_US");
        c.setRequestProperty("User-Agent", "Dalvik/2.1.0 (Linux; U; Android 13; Pixel 7 Build/TQ3A.230805.001)");
        try (OutputStream o = c.getOutputStream()) { o.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
        int code = c.getResponseCode();
        String res = new String(Yt.readAll(code < 400 ? c.getInputStream() : c.getErrorStream()), StandardCharsets.UTF_8);
        c.disconnect();
        if (code >= 400) throw new IOException("Layanan pengenal lagu sedang sibuk (" + code + ")");
        JSONObject j = new JSONObject(res);
        JSONObject track = j.optJSONObject("track");
        JSONArray matches = j.optJSONArray("matches");
        if (track == null || matches == null || matches.length() == 0) return new JSONObject().put("ok", false).put("message", "Lagu tidak dikenali. Dekatkan HP ke sumber suara dan coba lagi.");
        JSONObject img = track.optJSONObject("images");
        return new JSONObject().put("ok", true)
                .put("title", track.optString("title"))
                .put("artist", track.optString("subtitle"))
                .put("cover", img == null ? "" : img.optString("coverarthq", img.optString("coverart", "")));
    }
}
