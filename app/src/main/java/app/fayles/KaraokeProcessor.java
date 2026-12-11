package app.fayles;

import androidx.media3.common.C;
import androidx.media3.common.audio.BaseAudioProcessor;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Mode karaoke spektral (STFT + overlap-add).
 *
 * <p>Metode lama hanya mengurangi kiri−kanan lalu menjadikan suara mono, sehingga vokal
 * yang ber-reverb/stereo tetap terdengar. Prosesor ini bekerja di domain frekuensi:
 * untuk tiap pita frekuensi ia mengukur seberapa "di tengah" (terkorelasi kiri=kanan)
 * energinya — ciri khas vokal — lalu menekan komponen tengah itu HANYA di pita suara
 * manusia. Bass, drum rendah, dan instrumen yang melebar ke stereo tetap dipertahankan,
 * dan keluarannya tetap stereo. Hasilnya vokal jauh lebih bersih hilang dibanding cara lama,
 * walau pada sebagian lagu tidak bisa 100% karena mixing-nya sudah menyatu.
 */
final class KaraokeProcessor extends BaseAudioProcessor {
    static volatile boolean enabled;
    /** 0..1 — seberapa agresif vokal ditekan. */
    static volatile float strength = 1f;

    private static final int N = 4096;      // panjang frame FFT
    private static final int H = 1024;      // lompatan (75% tumpang-tindih)
    private static final double EPS = 1e-9;

    private int rate;
    private double[] win;                   // jendela Hann
    private double[] base;                   // bobot pita frekuensi (0=simpan, 1=buang penuh)
    private double scale;                    // normalisasi overlap-add

    // penyangga masukan per kanal (satu frame penuh)
    private final double[] inL = new double[N], inR = new double[N];
    private int fill;
    // akumulator overlap-add keluaran
    private final double[] olaL = new double[N], olaR = new double[N];
    // tahanan bobot buang per-pita antar-frame: vokal yang berkelanjutan ditekan lebih mantap & tanpa "berbisik"
    private final double[] hold = new double[N];

    // array kerja FFT (dipakai ulang)
    private final double[] reL = new double[N], imL = new double[N], reR = new double[N], imR = new double[N];
    // keluaran siap kirim (FIFO sederhana)
    private float[] out = new float[N * 2];
    private int outLen;

    @Override
    protected AudioFormat onConfigure(AudioFormat in) throws UnhandledAudioFormatException {
        if (in.encoding != C.ENCODING_PCM_16BIT) throw new UnhandledAudioFormatException(in);
        if (in.channelCount != 2) return AudioFormat.NOT_SET;   // hanya stereo
        rate = in.sampleRate;
        if (win == null) {
            win = new double[N];
            for (int n = 0; n < N; n++) win[n] = 0.5 - 0.5 * Math.cos(2 * Math.PI * n / (N - 1));
            // normalisasi WOLA agar pemutaran (saat mati) tetap sama kerasnya
            double s = 0;
            for (int m = -(N / H); m <= N / H; m++) { int idx = N / 2 + m * H; if (idx >= 0 && idx < N) s += win[idx] * win[idx]; }
            scale = s > 0 ? 1.0 / s : 1.0;
        }
        base = new double[N];
        for (int k = 0; k <= N / 2; k++) {
            double f = (double) k * rate / N;
            base[k] = bandWeight(f);
            if (k > 0 && k < N / 2) base[N - k] = base[k];   // cermin spektrum
        }
        clearState();
        return in;
    }

    /** Pita vokal manusia ditekan penuh; bass & "udara" frekuensi tinggi dijaga agar musik tetap utuh. */
    private static double bandWeight(double f) {
        if (f < 90) return 0;                   // sub-bass, kick: biarkan
        if (f < 200) return (f - 90) / 110.0;   // naik
        if (f <= 11000) return 1;               // inti vokal + konsonan (diperlebar)
        if (f < 14000) return 1 - 0.4 * (f - 11000) / 3000.0; // turun landai
        return 0.6;                             // sibilance tinggi: sebagian besar
    }

    @Override
    public void queueInput(ByteBuffer input) {
        int avail = input.remaining();
        if (avail == 0) return;
        input.order(ByteOrder.nativeOrder());
        boolean on = enabled;
        outLen = 0;
        int frames = avail / 4 / H + 2;                 // perkiraan kapasitas keluaran
        ensureOut(frames * H * 2 + N * 2);
        while (input.remaining() >= 4) {
            short l = input.getShort(), r = input.getShort();
            inL[fill] = l; inR[fill] = r; fill++;
            if (fill == N) { processFrame(on); shiftIn(); }
        }
        ByteBuffer buf = replaceOutputBuffer(outLen * 2);
        buf.order(ByteOrder.nativeOrder());
        for (int i = 0; i < outLen; i++) {
            int v = (int) Math.round(out[i]);
            buf.putShort((short) (v < -32768 ? -32768 : v > 32767 ? 32767 : v));
        }
        buf.flip();
    }

    private void processFrame(boolean on) {
        for (int n = 0; n < N; n++) {
            double w = win[n];
            reL[n] = inL[n] * w; imL[n] = 0;
            reR[n] = inR[n] * w; imR[n] = 0;
        }
        if (on) {
            Fft.transform(reL, imL);
            Fft.transform(reR, imR);
            double st = strength < 0 ? 0 : strength > 1 ? 1 : strength;
            for (int k = 0; k < N; k++) {
                double lr = reL[k], li = imL[k], rr = reR[k], ri = imR[k];
                double mr = (lr + rr) * 0.5, mi = (li + ri) * 0.5;            // komponen tengah
                double pL = lr * lr + li * li, pR = rr * rr + ri * ri;
                double dot = lr * rr + li * ri;                               // Re(L·konj R)
                double coh = 2 * dot / (pL + pR + EPS);                        // 1 = persis di tengah
                double c = coh < 0 ? 0 : coh > 1 ? 1 : coh;
                c = c * 2.3; if (c > 1) c = 1;                                 // sangat agresif: hampir semua energi tengah (vokal) dibuang
                c = c * c * (3 - 2 * c);                                       // smoothstep: pertajam
                double m = base[k] * c * st;                                   // bobot buang
                double mh = m > hold[k] ? m : hold[k] * 0.84;                  // tahan: vokal berkelanjutan hilang lebih bersih
                hold[k] = mh; m = mh > 1 ? 1 : mh;
                reL[k] = lr - m * mr; imL[k] = li - m * mi;
                reR[k] = rr - m * mr; imR[k] = ri - m * mi;
            }
            Fft.inverse(reL, imL);
            Fft.inverse(reR, imR);
        } else {
            // mati: rekonstruksi apa adanya (hanya untuk menjaga latensi tetap seragam)
        }
        // makeup gain saat karaoke aktif: mengembalikan kekerasan musik yang turun karena energi tengah dibuang
        double g = on ? 1.45 : 1.0;
        for (int n = 0; n < N; n++) {
            double w = win[n] * scale * g;
            olaL[n] += reL[n] * w;
            olaR[n] += reR[n] * w;
        }
        // H sampel pertama sudah final → kirim, lalu geser akumulator
        for (int n = 0; n < H; n++) { out[outLen++] = (float) olaL[n]; out[outLen++] = (float) olaR[n]; }
        System.arraycopy(olaL, H, olaL, 0, N - H);
        System.arraycopy(olaR, H, olaR, 0, N - H);
        for (int n = N - H; n < N; n++) { olaL[n] = 0; olaR[n] = 0; }
    }

    private void shiftIn() {
        System.arraycopy(inL, H, inL, 0, N - H);
        System.arraycopy(inR, H, inR, 0, N - H);
        fill = N - H;
    }

    private void ensureOut(int need) {
        if (out.length < need) out = new float[need];
    }

    private void clearState() {
        fill = 0; outLen = 0;
        java.util.Arrays.fill(olaL, 0); java.util.Arrays.fill(olaR, 0);
        java.util.Arrays.fill(inL, 0); java.util.Arrays.fill(inR, 0);
        java.util.Arrays.fill(hold, 0);
    }

    @Override
    protected void onReset() { clearState(); }

    @Override
    protected void onFlush() { clearState(); }
}
