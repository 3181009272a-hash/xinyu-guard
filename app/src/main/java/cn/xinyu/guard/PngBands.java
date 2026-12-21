package cn.xinyu.guard;

import ar.com.hjg.pngj.ImageLineByte;
import ar.com.hjg.pngj.PngReaderByte;
import ar.com.hjg.pngj.chunks.ChunkLoadBehaviour;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Non-interlaced phone PNGs can be read in one pass. Keep only the last band
 * so a new band can reuse its overlapping rows without re-inflating the image. */
final class PngBands implements AutoCloseable {
    private final PngReaderByte reader;
    final int width, height;
    private final int channels;
    private int[] pixels = new int[0];
    private int first, end, step;

    static boolean supports(BufferedInputStream input) throws IOException {
        byte[] header = new byte[33];
        input.mark(64);
        try {
            new DataInputStream(input).readFully(header);
        } finally {
            input.reset();
        }
        ByteBuffer head = ByteBuffer.wrap(header);
        if (head.getLong(0) != 0x89504e470d0a1a0aL || head.getInt(8) != 13 ||
            head.getInt(12) != 0x49484452 || header[24] != 8 ||
            (header[25] != 2 && header[25] != 6) || header[28] != 0) return false;
        int w = head.getInt(16), h = head.getInt(20);
        Screenshot.checkSize(w, h);
        return Screenshot.isTall(w, h);
    }

    PngBands(BufferedInputStream input) {
        reader = new PngReaderByte(input);
        reader.setChunkLoadBehaviour(ChunkLoadBehaviour.LOAD_CHUNK_NEVER);
        width = reader.imgInfo.cols;
        height = reader.imgInfo.rows;
        channels = reader.imgInfo.channels;
    }

    int[] read(int top, int bottom, int sample) throws IOException {
        if (top < 0 || bottom > height || top >= bottom || top % sample != 0 ||
                (step != 0 && step != sample)) throw new IOException("无效的分段范围");
        step = sample;
        int start = top / sample, limit = (bottom + sample - 1) / sample;
        if (start < first || limit < end) throw new IOException("分段顺序错误");
        int stride = (width + sample - 1) / sample;
        int size = stride * (limit - start);
        int[] dst = pixels.length >= size ? pixels : new int[size];
        if (start < end)
            System.arraycopy(pixels, (start - first) * stride, dst, 0, (end - start) * stride);
        for (int y = Math.max(end, start); y < limit; y++) {
            byte[] row = ((ImageLineByte)reader.readRow(y * step)).getScanlineByte();
            int index = (y - start) * stride;
            for (int x = 0; x < row.length; x += channels * step) {
                int color = (row[x] & 255) << 16 | (row[x+1] & 255) << 8 | (row[x+2] & 255);
                dst[index++] = color | (channels == 4 ? row[x+3] << 24 : 0xff000000);
            }
        }
        first = start;
        end = limit;
        pixels = dst;
        return dst;
    }

    @Override public void close() { reader.close(); }
}
