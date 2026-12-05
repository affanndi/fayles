package app.fayles;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation;
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenter;
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.FloatBuffer;

/** Memisahkan objek utama (orang, hewan, benda) dari latarnya. Hanya dipanggil di Android 7.0+. */
final class BgRemover {
    interface Cb { void done(String json); }

    private BgRemover() { }

    static String err(String m) {
        try { return new JSONObject().put("error", m).toString(); } catch (Exception e) { return "{\"error\":\"Gagal\"}"; }
    }

    static void run(String dataUrl, Cb cb) {
        final Bitmap bmp;
        try {
            String b64 = dataUrl.substring(dataUrl.indexOf(',') + 1);
            byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
            Bitmap src = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (src == null) { cb.done(err("Foto tidak bisa dibaca")); return; }
            int max = Math.max(src.getWidth(), src.getHeight());
            if (max > 1600) {
                float s = 1600f / max;
                src = Bitmap.createScaledBitmap(src, Math.round(src.getWidth() * s), Math.round(src.getHeight() * s), true);
            }
            bmp = src.getConfig() == Bitmap.Config.ARGB_8888 ? src : src.copy(Bitmap.Config.ARGB_8888, false);
        } catch (Throwable t) {
            cb.done(err("Foto terlalu besar atau rusak"));
            return;
        }
        final SubjectSegmenter seg;
        try {
            seg = SubjectSegmentation.getClient(new SubjectSegmenterOptions.Builder().enableForegroundConfidenceMask().build());
        } catch (Throwable t) {
            cb.done(err("Fitur hapus latar belum tersedia di HP ini"));
            return;
        }
        try {
            seg.process(InputImage.fromBitmap(bmp, 0))
                    .addOnSuccessListener(r -> {
                        final FloatBuffer mask = r.getForegroundConfidenceMask();
                        new Thread(() -> {
                            try { cb.done(cut(bmp, mask)); }
                            catch (Throwable t) { cb.done(err("Gagal memproses foto")); }
                            finally { try { seg.close(); } catch (Exception ignored) { } }
                        }).start();
                    })
                    .addOnFailureListener(e -> {
                        try { seg.close(); } catch (Exception ignored) { }
                        String m = String.valueOf(e.getMessage()).toLowerCase();
                        cb.done(err(m.contains("download") || m.contains("module") || m.contains("waiting")
                                ? "Model hapus latar sedang diunduh oleh Google Play. Coba lagi sebentar (butuh internet)."
                                : "Objek di foto tidak terdeteksi. Coba foto lain yang objeknya lebih jelas."));
                    });
        } catch (Throwable t) {
            try { seg.close(); } catch (Exception ignored) { }
            cb.done(err("Fitur hapus latar belum tersedia di HP ini"));
        }
    }

    private static String cut(Bitmap bmp, FloatBuffer mask) throws Exception {
        if (mask == null) return err("Objek di foto tidak terdeteksi");
        int w = bmp.getWidth(), h = bmp.getHeight();
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        mask.rewind();
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int i = 0; i < px.length && mask.hasRemaining(); i++) {
            float c = mask.get();
            // tepi halus: smoothstep 0.3..0.7
            float t = (c - 0.3f) / 0.4f;
            t = t < 0 ? 0 : (t > 1 ? 1 : t);
            int a = Math.round(t * t * (3 - 2 * t) * 255);
            px[i] = (a << 24) | (px[i] & 0x00FFFFFF);
            if (a > 12) {
                int x = i % w, y = i / w;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
            }
        }
        if (maxX < 0) return err("Objek di foto tidak terdeteksi. Coba foto lain yang objeknya lebih jelas.");
        int pad = Math.round(Math.max(w, h) * 0.015f);
        minX = Math.max(0, minX - pad); minY = Math.max(0, minY - pad);
        maxX = Math.min(w - 1, maxX + pad); maxY = Math.min(h - 1, maxY + pad);
        int cw = maxX - minX + 1, ch = maxY - minY + 1;
        Bitmap out = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888);
        out.setPixels(px, minY * w + minX, w, 0, 0, cw, ch);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        out.compress(Bitmap.CompressFormat.PNG, 100, bo);
        return new JSONObject()
                .put("url", "data:image/png;base64," + Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP))
                .put("x", minX).put("y", minY).put("w", cw).put("h", ch).put("W", w).put("H", h)
                .toString();
    }
}
