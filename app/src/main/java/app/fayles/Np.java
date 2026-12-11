package app.fayles;

import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.localization.ContentCountry;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.StreamInfo;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Mengambil alamat audio langsung dari YouTube dengan NewPipeExtractor (open-source, tanpa iklan). */
final class Np {
    private Np() { }

    static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0";
    private static volatile boolean ready;

    static synchronized void init() {
        if (ready) return;
        NewPipe.init(new Dl(), new Localization("id", "ID"), new ContentCountry("ID"));
        ready = true;
    }

    static final class Audio { String url; long exp; }
    private static final Map<String, Audio> cache = new ConcurrentHashMap<>();

    static volatile String quality = "high";

    static void forget(String id) { cache.remove(id + "|high"); cache.remove(id + "|data"); }

    /** URL video musik (mp4 berisi gambar + suara), maks 720p; hemat data → 360p. */
    static String videoUrl(String id) throws IOException {
        String key = "v|" + id + "|" + quality;
        Audio c = cache.get(key);
        if (c != null && c.exp > System.currentTimeMillis()) return c.url;
        init();
        try {
            StreamInfo info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=" + id);
            int cap = "data".equals(quality) ? 360 : 720;
            // Utamakan resolusi tertinggi yang ≤ cap; kalau tidak ada yang muat, ambil progressive apa pun
            // (resolusi terendah) supaya sebanyak mungkin lagu tetap bisa diputar sebagai video.
            org.schabi.newpipe.extractor.stream.VideoStream best = null, anyLow = null;
            int bh = 0, lowH = Integer.MAX_VALUE;
            for (org.schabi.newpipe.extractor.stream.VideoStream v : info.getVideoStreams()) {
                if (!v.isUrl() || v.getDeliveryMethod() != DeliveryMethod.PROGRESSIVE_HTTP) continue;
                int h = 0;
                try { h = Integer.parseInt(v.getResolution().replaceAll("p.*", "").replaceAll("\\D", "")); } catch (Exception ignored) { }
                if (anyLow == null || h < lowH) { anyLow = v; lowH = h; }
                if (h <= cap && (best == null || h > bh)) { best = v; bh = h; }
            }
            if (best == null) best = anyLow;
            if (best == null) throw new IOException("Lagu ini hanya tersedia sebagai audio (tidak ada versi videonya).");
            Audio r = new Audio();
            r.url = best.getContent();
            r.exp = System.currentTimeMillis() + 3 * 3600_000L;
            cache.put(key, r);
            return r.url;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("YouTube: " + e.getMessage(), e);
        }
    }

    static String audioUrl(String id) throws IOException {
        String key = id + "|" + quality;
        Audio c = cache.get(key);
        if (c != null && c.exp > System.currentTimeMillis()) return c.url;
        init();
        try {
            StreamInfo info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=" + id);
            boolean high = !"data".equals(quality);
            AudioStream best = null;
            for (AudioStream a : info.getAudioStreams()) {
                if (!a.isUrl() || a.getDeliveryMethod() != DeliveryMethod.PROGRESSIVE_HTTP) continue;
                if (best == null) { best = a; continue; }
                int br = a.getAverageBitrate(), cur = best.getAverageBitrate();
                if (high ? br > cur : (br > 0 && (cur <= 0 || br < cur))) best = a;
            }
            if (best == null) throw new IOException("tidak ada audio untuk lagu ini");
            Audio r = new Audio();
            r.url = best.getContent();
            r.exp = System.currentTimeMillis() + 3 * 3600_000L;
            cache.put(key, r);
            return r.url;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("YouTube: " + e.getMessage(), e);
        }
    }

    /** Downloader HTTP untuk NewPipeExtractor. */
    static final class Dl extends Downloader {
        @Override
        public Response execute(Request request) throws IOException, ReCaptchaException {
            HttpURLConnection c = (HttpURLConnection) new URL(request.url()).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestMethod(request.httpMethod());
            c.setRequestProperty("User-Agent", UA);
            for (Map.Entry<String, List<String>> e : request.headers().entrySet()) {
                boolean first = true;
                for (String v : e.getValue()) {
                    if (first) c.setRequestProperty(e.getKey(), v); else c.addRequestProperty(e.getKey(), v);
                    first = false;
                }
            }
            byte[] data = request.dataToSend();
            if (data != null) {
                c.setDoOutput(true);
                try (OutputStream o = c.getOutputStream()) { o.write(data); }
            }
            int code = c.getResponseCode();
            if (code == 429) {
                c.disconnect();
                throw new ReCaptchaException("YouTube meminta verifikasi (terlalu banyak permintaan)", request.url());
            }
            InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
            String body = in == null ? "" : new String(Yt.readAll(in), StandardCharsets.UTF_8);
            Map<String, List<String>> headers = new HashMap<>();
            for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
                if (e.getKey() != null) headers.put(e.getKey(), e.getValue());
            }
            String latest = c.getURL().toString();
            String msg = c.getResponseMessage();
            c.disconnect();
            return new Response(code, msg == null ? "" : msg, headers, body, latest);
        }
    }
}
