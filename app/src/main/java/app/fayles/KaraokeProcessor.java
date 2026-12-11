package app.fayles;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Mode karaoke: menghilangkan vokal yang berada di tengah (kiri−kanan),
 * lalu mengembalikan bass agar musik tetap terasa penuh.
 */
final class KaraokeProcessor extends BaseAudioProcessor {
    static volatile boolean enabled;
    private float lpL, lpR, alpha = 0.02f;

    @Override
    protected AudioFormat onConfigure(AudioFormat in) throws UnhandledAudioFormatException {
        if (in.encoding != C.ENCODING_PCM_16BIT) throw new UnhandledAudioFormatException(in);
        if (in.channelCount != 2) return AudioFormat.NOT_SET;
        // filter bass ±160 Hz
        alpha = (float) (1 - Math.exp(-2 * Math.PI * 160.0 / Math.max(8000, in.sampleRate)));
        return in;
    }

    @Override
    public void queueInput(ByteBuffer input) {
        int len = input.remaining();
        if (len == 0) return;
        ByteBuffer out = replaceOutputBuffer(len);
        input.order(ByteOrder.nativeOrder());
        out.order(ByteOrder.nativeOrder());
        boolean on = enabled;
        while (input.remaining() >= 4) {
            short l = input.getShort(), r = input.getShort();
            if (!on) { out.putShort(l); out.putShort(r); continue; }
            lpL += alpha * (l - lpL);
            lpR += alpha * (r - lpR);
            float side = (l - r) * 0.85f, bass = (lpL + lpR) * 0.5f;
            int v = Math.round(side + bass);
            v = Math.max(-32768, Math.min(32767, v));
            out.putShort((short) v);
            out.putShort((short) v);
        }
        while (input.hasRemaining()) out.put(input.get());
        out.flip();
    }

    @Override
    protected void onReset() { lpL = lpR = 0; }
}
