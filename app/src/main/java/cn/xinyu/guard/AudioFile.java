package cn.xinyu.guard;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.SystemClock;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;

/** File import uses the picked content grant only. No microphone, network or PCM files. */
final class AudioFile {
    private final BooleanSupplier cancelled;
    private final Consumer<String> progress;
    private final StringBuilder text = new StringBuilder();
    private long durationUs, samples, lastUpdate;

    AudioFile(BooleanSupplier cancelled, Consumer<String> progress) {
        this.cancelled = cancelled;
        this.progress = progress;
    }

    private void check() {
        if (cancelled.getAsBoolean()) throw new CancellationException();
    }

    private static String time(long seconds) {
        return (seconds / 60) + ":" + (seconds % 60 < 10 ? "0" : "") + seconds % 60;
    }

    private void append(String result) throws IOException {
        try {
            String words = new JSONObject(result).optString("text", "").replace(" ", "").trim();
            if (!words.isEmpty()) {
                if (text.length() != 0) text.append('\n');
                text.append(words);
            }
        } catch (JSONException e) {
            throw new IOException("未能读取转写结果，请重试", e);
        }
    }

    String transcribe(Context context, Uri uri, Model model) throws IOException {
        check();
        MediaExtractor extractor = new MediaExtractor();
        try {
            try (AssetFileDescriptor fd = context.getContentResolver().openAssetFileDescriptor(uri, "r")) {
                if (fd == null) throw new IOException();
                extractor.setDataSource(fd);
            } catch (IOException | SecurityException e) {
                throw new IOException("无法打开音频，请先保存到手机，再选择 MP3、M4A 或 WAV 文件", e);
            }
            int track = 0;
            while (track < extractor.getTrackCount()) {
                String type = extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME);
                if (type != null && type.startsWith("audio/")) break;
                track++;
            }
            if (track == extractor.getTrackCount()) throw new IOException("文件中没有可读取的音轨");
            extractor.selectTrack(track);
            MediaFormat f = extractor.getTrackFormat(track);
            durationUs = f.containsKey(MediaFormat.KEY_DURATION) ? f.getLong(MediaFormat.KEY_DURATION) : 0;
            check();
            try (Recognizer decoder = new Recognizer(model, SpeechPcm.RATE)) {
                SpeechPcm pcm = new SpeechPcm((data, n) -> {
                    check();
                    if (decoder.acceptWaveForm(data, n)) append(decoder.getResult());
                    samples += n;
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastUpdate >= 500) {
                        long seconds = samples / SpeechPcm.RATE;
                        long total = durationUs / 1000000;
                        progress.accept("正在转写 " + time(seconds) + (total > 0 ? " / " + time(total) : ""));
                        lastUpdate = now;
                    }
                });
                progress.accept("正在转写音频…");
                if (MediaFormat.MIMETYPE_AUDIO_RAW.equals(f.getString(MediaFormat.KEY_MIME)))
                    readRaw(extractor, f, pcm);
                else decode(extractor, f, pcm);
                pcm.flush();
                check();
                append(decoder.getFinalResult());
            }
        } finally {
            extractor.release();
        }
        if (samples == 0) throw new IOException("未读取到音频，请检查文件是否完整");
        if (text.length() == 0) throw new IOException("未识别到普通话，请选择人声更清晰的录音");
        return text.toString();
    }

    private static void configure(SpeechPcm pcm, MediaFormat f) throws IOException {
        int encoding = f.containsKey(MediaFormat.KEY_PCM_ENCODING)
                ? f.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
        SpeechPcm.Format format = switch (encoding) {
            case AudioFormat.ENCODING_PCM_8BIT -> SpeechPcm.Format.U8;
            case AudioFormat.ENCODING_DEFAULT, AudioFormat.ENCODING_PCM_16BIT -> SpeechPcm.Format.S16;
            case AudioFormat.ENCODING_PCM_FLOAT -> SpeechPcm.Format.FLOAT;
            case AudioFormat.ENCODING_PCM_24BIT_PACKED -> SpeechPcm.Format.S24;
            case AudioFormat.ENCODING_PCM_32BIT -> SpeechPcm.Format.S32;
            default -> throw new IOException("暂不支持此音频编码，请转为 MP3 或 16 位 WAV");
        };
        pcm.configure(f.getInteger(MediaFormat.KEY_SAMPLE_RATE), f.getInteger(MediaFormat.KEY_CHANNEL_COUNT), format);
    }

    private void readRaw(MediaExtractor extractor, MediaFormat f, SpeechPcm pcm) throws IOException {
        configure(pcm, f);
        ByteBuffer buffer = ByteBuffer.allocateDirect(1024 * 1024);
        while (true) {
            check();
            buffer.clear();
            int size = extractor.readSampleData(buffer, 0);
            if (size < 0) break;
            buffer.position(0);
            buffer.limit(size);
            pcm.accept(buffer);
            if (!extractor.advance()) break;
        }
    }

    private void decode(MediaExtractor extractor, MediaFormat f, SpeechPcm pcm) throws IOException {
        MediaCodec codec;
        try {
            codec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME));
        } catch (IOException | IllegalArgumentException e) {
            throw new IOException("手机不支持此音频编码，请转为 MP3 或 WAV 后重试", e);
        }
        try {
            codec.configure(f, null, null, 0);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean sentEnd = false, configured = false;
            long lastActivity = SystemClock.elapsedRealtime();
            while (true) {
                check();
                if (!sentEnd) {
                    int index = codec.dequeueInputBuffer(5000);
                    if (index >= 0) {
                        ByteBuffer in = codec.getInputBuffer(index);
                        if (in == null) throw new IOException("无法读取音频数据");
                        in.clear();
                        int size = extractor.readSampleData(in, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            sentEnd = true;
                        } else {
                            codec.queueInputBuffer(index, 0, size, extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                        lastActivity = SystemClock.elapsedRealtime();
                    }
                }
                int index = codec.dequeueOutputBuffer(info, sentEnd ? 10000 : 1000);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    configure(pcm, codec.getOutputFormat());
                    configured = true;
                } else if (index >= 0) {
                    try {
                        if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            if (!configured) {
                                configure(pcm, codec.getOutputFormat(index));
                                configured = true;
                            }
                            ByteBuffer out = codec.getOutputBuffer(index);
                            if (out == null) throw new IOException("无法解码音频");
                            out.limit(info.offset + info.size);
                            out.position(info.offset);
                            pcm.accept(out);
                        }
                    } finally {
                        codec.releaseOutputBuffer(index, false);
                    }
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                    lastActivity = SystemClock.elapsedRealtime();
                } else if (SystemClock.elapsedRealtime() - lastActivity > 20000) {
                    throw new IOException("音频解码超时，请重新导出录音后重试");
                }
            }
        } finally {
            codec.release();
        }
    }
}
