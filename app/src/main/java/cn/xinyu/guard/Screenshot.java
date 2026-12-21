package cn.xinyu.guard;

import android.content.Context;
import android.graphics.*;
import android.net.Uri;
import java.io.*;

/** A forward reader shared by thumbnails and local OCR. */
final class Screenshot implements AutoCloseable {
    private final Context context;
    private final Uri uri;
    private PngBands png;
    private BitmapRegionDecoder decoder;
    final int width, height;

    static boolean isTall(int width, int height) {
        return height > 3L * width || height > 4800;
    }

    static void checkSize(int w, int h) throws IOException {
        if (w < 48 || h < 48) throw new IOException("图片太小，请选择清晰原图");
        if (w > 16384 || h > 400000 || (long)w * h > 320000000L)
            throw new IOException("图片尺寸过大，请分成几段后再添加");
    }

    private BufferedInputStream open() throws IOException {
        InputStream stream = context.getContentResolver().openInputStream(uri);
        if (stream == null) throw new IOException("无法打开截图，请重新选择");
        return new BufferedInputStream(stream, 65536);
    }

    @SuppressWarnings("deprecation")
    Screenshot(Context context, Uri uri) throws IOException {
        this.context = context;
        this.uri = uri;
        BufferedInputStream input = open();
        try {
            if (PngBands.supports(input)) {
                png = new PngBands(input);
                width = png.width;
                height = png.height;
            } else {
                decoder = BitmapRegionDecoder.newInstance(input, false);
                if (decoder == null) throw new IOException("图片格式不支持，请使用 JPG 或 PNG");
                width = decoder.getWidth();
                height = decoder.getHeight();
                checkSize(width, height);
            }
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            close();
            throw e;
        } finally {
            if (png == null) input.close();
        }
    }

    @SuppressWarnings("deprecation")
    Bitmap band(int top, int bottom, int sample) throws IOException {
        if (png != null) {
            try {
                int[] colors = png.read(top, bottom, sample);
                return Bitmap.createBitmap(colors, (width + sample - 1) / sample,
                        (bottom - top + sample - 1) / sample, Bitmap.Config.ARGB_8888);
            } catch (RuntimeException e) {
                // A vendor PNG with nonstandard chunks may still work in Android's decoder.
                png.close();
                png = null;
                try (InputStream in = open()) {
                    decoder = BitmapRegionDecoder.newInstance(in, false);
                }
                if (decoder == null || decoder.getWidth() != width || decoder.getHeight() != height)
                    throw new IOException("无法解码截图", e);
            }
        }
        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inSampleSize = sample;
        opt.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap b = decoder.decodeRegion(new Rect(0, top, width, bottom), opt);
        if (b == null) throw new IOException("截图解码失败，请使用 PNG 或 JPG 原图");
        return b;
    }

    @Override public void close() {
        if (png != null) png.close();
        if (decoder != null) decoder.recycle();
    }
}
