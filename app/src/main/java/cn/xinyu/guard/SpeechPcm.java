package cn.xinyu.guard;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Downmix interleaved PCM and integrate over 16 kHz sample windows.
 * Carry fractional windows between codec buffers, including for 44.1 kHz input. */
final class SpeechPcm {
    interface Sink { void write(short[] samples, int length) throws IOException; }
    enum Format {
        U8(1), S16(2), S24(3), S32(4), FLOAT(4);
        final int bytes;
        Format(int bytes) { this.bytes = bytes; }
    }
    static final int RATE = 16000;
    private final Sink sink;
    private final short[] block = new short[3200];
    private int used, rate, channels, left;
    private int previous, phase;
    private boolean first;
    private long area;
    private Format format;

    SpeechPcm(Sink sink) { this.sink = sink; }

    void configure(int rate, int channels, Format format) throws IOException {
        if (rate < 4000 || rate > 384000 || channels < 1 || channels > 32 || format == null)
            throw new IOException("不支持此采样率或声道格式，请转为普通 WAV 或 MP3");
        if (rate != this.rate) {
            this.rate = rate;
            left = rate;
            area = 0;
            first = true;
            phase = 0;
        }
        this.channels = channels;
        this.format = format;
    }
    private int read(ByteBuffer b) {
        return switch (format) {
            case U8 -> ((b.get() & 255) - 128) << 8;
            case S16 -> b.getShort();
            case S24 -> { b.get(); yield b.getShort(); }
            case S32 -> b.getInt() >> 16;
            case FLOAT -> Math.max(-32768, Math.min(32767, Math.round(b.getFloat() * 32768f)));
        };
    }
    void accept(ByteBuffer b) throws IOException {
        b.order(ByteOrder.LITTLE_ENDIAN);
        if (format == null || b.remaining() % (channels * format.bytes) != 0)
            throw new IOException("音频数据不完整，请重新导出录音");
        while (b.hasRemaining()) {
            int sum = 0;
            for (int c = 0; c < channels; c++) sum += read(b);
            int mono = sum / channels;
            if (rate < RATE) {
                // Interpolate narrow-band recordings instead of repeating samples.
                if (first) { previous = mono; first = false; }
                phase += RATE;
                while (phase >= rate) {
                    phase -= rate;
                    emit(mono + (previous - mono) * phase / RATE);
                }
                previous = mono;
                continue;
            }
            int duration = RATE;
            while (duration > 0) {
                int n = Math.min(left, duration);
                area += (long)mono * n;
                left -= n;
                duration -= n;
                if (left == 0) {
                    emit((int)(area / rate));
                    area = 0;
                    left = rate;
                }
            }
        }
    }
    private void emit(int sample) throws IOException {
        block[used++] = (short)sample;
        if (used == block.length) flush();
    }
    void flush() throws IOException {
        if (used > 0) sink.write(block, used);
        used = 0;
    }
}
