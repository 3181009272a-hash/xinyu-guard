package cn.xinyu.guard;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Worker-thread utility. Decodes a single region at a time and never stores images on disk. */
public final class ChatImage {
    private ChatImage() {}
    private static final int MAX_PREVIEW = 192;
    private static final int MAX_BYTES = 8 * 1024 * 1024 / 5;
    private static final int MAX_OUTPUT_PIXELS = 1_640_000;
    private static final int MAX_DECODE_PIXELS = 4_400_000;
    private static final String INVALID = "图片读取失败，请重新选择清晰的 PNG 或 JPG 截图";
    private static final String LARGE = "图片过大，请裁剪成较小的截图后再试";
    private static final String LONG = "长截图请先在本机提取文字";

    private static final class Problem extends IOException {
        Problem(String message) { super(message); }
    }

    static final class Preview {
        final String src;
        final boolean tall;
        Preview(String src, boolean tall) { this.src = src; this.tall = tall; }
    }

    static Preview thumbnail(Context context, Uri uri) throws IOException {
        try (Screenshot image = new Screenshot(context, uri)) {
            boolean tall = Screenshot.isTall(image.width, image.height);
            Part p = plan(image.width, image.height, true).get(0);
            byte[] small = render(image, p, MAX_BYTES, true);
            return new Preview("data:image/jpeg;base64," + Base64.encodeToString(small, Base64.NO_WRAP), tall);
        } catch (RuntimeException e) {
            throw new IOException(INVALID, e);
        }
    }

    public static List<byte[]> pages(Context context, Uri uri) throws IOException {
        try (Screenshot image = new Screenshot(context, uri)) {
            List<Part> plan = plan(image.width, image.height, false);
            List<byte[]> images = new ArrayList<>(plan.size());
            int remaining = MAX_BYTES;
            for (Part p : plan) {
                byte[] jpeg = render(image, p, remaining / (plan.size() - images.size()), false);
                images.add(jpeg);
                remaining -= jpeg.length;
            }
            return images;
        } catch (RuntimeException e) {
            throw new IOException(INVALID, e);
        }
    }

    private static byte[] render(Screenshot image, Part p, int cap, boolean preview) throws IOException {
        Bitmap page = image.band(p.top, p.bottom, p.sample);
        try { return encode(page, p, cap, preview); }
        finally { page.recycle(); }
    }

    private static byte[] encode(Bitmap page, Part part, int cap, boolean preview) throws IOException {
        final int[] qualities = preview ? new int[]{82} : new int[]{91, 82, 71};
        ByteArrayOutputStream buf = new ByteArrayOutputStream(preview ? 8192 : 128 * 1024);
        for (double ratio : new double[]{1.0, 0.78, 0.60, 0.52}) {
            int w = Math.min(page.getWidth(), Math.max(1, (int)Math.round(part.outW * ratio)));
            int h = Math.min(page.getHeight(), Math.max(1, (int)Math.round(part.outH * ratio)));
            Bitmap resized = Bitmap.createScaledBitmap(page, w, h, true);
            try {
                for (int quality : qualities) {
                    buf.reset();
                    if (!resized.compress(Bitmap.CompressFormat.JPEG, quality, buf) || buf.size() == 0) {
                        throw new Problem(INVALID);
                    }
                    if (buf.size() <= cap) return buf.toByteArray();
                }
            } finally {
                if (resized != page) resized.recycle();
            }
        }
        throw new Problem(LARGE);
    }

    static final class Part {
        final int top, bottom, sample, outW, outH;

        Part(int width, int from, int to, boolean preview) {
            top = from;
            bottom = to;
            int height = to - from;
            double ratio = preview
                    ? (double) MAX_PREVIEW / Math.max(width, height)
                    : Math.min(1600.0 / width, Math.sqrt(MAX_OUTPUT_PIXELS / ((double) width * height)));
            ratio = Math.min(1.0, ratio);
            int step = 1;
            while (step * 2 * ratio <= 1.0 ||
                    ((long)width * height) > (long)MAX_DECODE_PIXELS * step * step) step *= 2;
            sample = step;
            ratio = Math.min(ratio, 1.0 / step);
            outW = Math.max(1, (int)Math.round(width * ratio));
            outH = Math.max(1, (int)Math.round(height * ratio));
        }
    }

    static List<Part> plan(int width, int height, boolean preview) throws IOException {
        Screenshot.checkSize(width, height);
        List<Part> parts = new ArrayList<>();
        if (preview) {
            // A thumbnail must never be gated by the upload page budget.
            parts.add(new Part(width, 0, Math.min(height, width * 3 / 2), true));
            return parts;
        }
        if (Screenshot.isTall(width, height)) throw new Problem(LONG);
        // Keep ordinary phone screenshots intact. For scroll captures, overlap
        // neighboring pages by about three text lines to preserve cut bubbles.
        int overlap = width * 16 / 100;
        int maxH = width * 24 / 10;
        int stride = maxH - overlap;
        int n = Math.max(1, (height - overlap + stride - 1) / stride);
        for (int i = 0; i < n; i++) {
            int top = i * (height - overlap) / n;
            int bottom = (i + 1) * (height - overlap) / n + overlap;
            parts.add(new Part(width, top, bottom, preview));
        }
        return parts;
    }
}
