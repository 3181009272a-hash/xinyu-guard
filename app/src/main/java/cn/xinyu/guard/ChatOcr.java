package cn.xinyu.guard;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.net.Uri;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.function.IntConsumer;

/** Bundled Chinese OCR. The image never has to leave this process. */
public final class ChatOcr {
    private ChatOcr() {}
    // Called on Main's serial worker. A progress callback may cancel between bands.
    static String read(Context app, Uri image, IntConsumer progress) throws Exception {
        try (Screenshot decoder = new Screenshot(app, image)) {
            int w = decoder.width, h = decoder.height;
            int scale = 1;
            while (w / scale > 1800) scale *= 2;
            // A long screenshot should not be shrunk to fit a single inference.
            // Include context above and below each page to avoid bisecting characters.
            int maxBand = Math.min(1800 * scale, Math.max(960 * scale, w * 3 / 2));
            int count = Math.max(1, (h + maxBand - 1) / maxBand);
            int margin = Math.max(w / 7, 72 * scale);
            Lines lines = new Lines(w, h);
            TextRecognizer recognizer = TextRecognition.getClient(
                    new ChineseTextRecognizerOptions.Builder().build());
            try {
                for (int i = 0; i < count; i++) {
                    int lo = (int)((long)i * h / count);
                    int hi = (int)((long)(i + 1) * h / count);
                    int top = Math.max(0, lo - margin) / scale * scale;
                    int bottom = Math.min(h, hi + margin);
                    progress.accept(i * 100 / count);
                    Bitmap frame = decoder.band(top, bottom, scale);
                    try {
                        Text result = Tasks.await(recognizer.process(InputImage.fromBitmap(frame, 0)));
                        for (Text.TextBlock block : result.getTextBlocks()) {
                            for (Text.Line line : block.getLines()) {
                                Rect b = line.getBoundingBox();
                                if (b == null) continue;
                                int y = top + b.centerY() * scale;
                                // Let either tile contribute boundary lines. Resolve
                                // duplicates by coordinates, never by message content.
                                if (y < lo - margin / 3 || y >= hi + margin / 3) continue;
                                lines.add(line.getText(), b.left * scale, y, b.right * scale,
                                        b.height() * scale, Math.min(y - top, bottom - y));
                            }
                        }
                    } finally {
                        frame.recycle();
                    }
                }
            } finally {
                recognizer.close();
            }
            progress.accept(100);
            return lines.finish();
        }
    }

    // Keep punctuation within messages, numbers and links. Avoid inferring speakers
    // from the side of the screen alone, especially with wrapped chat bubbles.
    static final class Lines {
        static final Pattern CONTENT = Pattern.compile("[\\p{L}\\p{N}]");
        static final Pattern TIMESTAMP = Pattern.compile(
                "(?:(?:今天|昨天|前天|周[一二三四五六日]|星期[一二三四五六日]|(?:[0-9]+年)?[0-9]+月[0-9]+日)\\s*)?"
                + "(?:(?:凌晨|早上|上午|下午|中午|晚上)\\s*)?[0-9]{1,2}[:：][0-9]{2}(?::[0-9]{2})?");
        static final Pattern UI = Pattern.compile("按住说话|松开发送|切换键盘|发送|表情|更多功能|输入消息[.…。]*");
        static final Pattern STATUS = Pattern.compile(
                "(?:[0-9]{1,2}[:：][0-9]{2}.*|(?:LTE|HD|[2-5]G|WIFI|VoLTE|[0-9]{1,3}[%％])(?:\\s*\\S{0,6})?)",
                Pattern.CASE_INSENSITIVE);
        static final Pattern GAP = Pattern.compile("(?<=[\u3400-\u9fff，。？！、；]) +(?=[\u3400-\u9fff，。？！、；])");
        static final class Row {
            String text;
            int left, y, right, height, padding;
            Row(String s, int l, int mid, int r, int h, int p) {
                text=s; left=l; y=mid; right=r; height=h; padding=p;
            }
        }
        final List<Row> rows = new ArrayList<>();
        final int width, height;
        Lines(int width, int height) {
            this.width = width;
            this.height = height;
        }
        void add(String raw, int left, int y, int right, int h, int padding) {
            String s = raw.replace("\u200B", "").replace("\uFFFD", "").trim();
            if (s.isEmpty() || !CONTENT.matcher(s).find()) return;
            String compact = s.replace(" ", "");
            if (height > width) {
                if (y < width / 12 && STATUS.matcher(compact).matches()) return;
                if (y > height - width / 5 && UI.matcher(compact).matches()) return;
                if (Math.abs(left + right - width) < width / 5 && TIMESTAMP.matcher(compact).matches()) return;
                // Tiny, isolated labels on avatars and navigation icons.
                if ((right < width / 8 || left > width * 7 / 8) && compact.length() <= 2 && h < width / 24) return;
            }
            if (h < 1 || right <= left) return;
            rows.add(new Row(GAP.matcher(s).replaceAll(""), left, y, right, h, padding));
        }

        String finish() {
            rows.sort(Comparator.comparingInt((Row r) -> r.y).thenComparingInt(r -> r.left));
            StringBuilder text = new StringBuilder();
            List<Row> line = new ArrayList<>();
            for (Row row : rows) {
                if (!line.isEmpty() && row.y - line.get(0).y >
                        Math.min(row.height, line.get(0).height) * 0.46) {
                    emit(text, line);
                    line.clear();
                }
                line.add(row);
            }
            emit(text, line);
            return text.toString();
        }
        static void emit(StringBuilder text, List<Row> line) {
            if (line.isEmpty()) return;
            // Prefer a box farther from a crop boundary for overlapping reads.
            line.sort(Comparator.comparingInt((Row r) -> -r.padding));
            List<Row> selected = new ArrayList<>();
            for (Row cur : line) {
                boolean duplicate = false;
                for (Row other : selected) {
                    int overlap = Math.min(cur.right, other.right) - Math.max(cur.left, other.left);
                    int shorter = Math.min(cur.right - cur.left, other.right - other.left);
                    if (overlap > shorter * 0.58) {
                        duplicate = true;
                        break;
                    }
                }
                if (!duplicate) selected.add(cur);
            }
            selected.sort(Comparator.comparingInt((Row r) -> r.left));
            if (text.length() != 0) text.append('\n');
            Row last = null;
            for (Row cur : selected) {
                if (last != null && cur.left - last.right > cur.height / 2) text.append(' ');
                text.append(cur.text);
                last = cur;
            }
        }
    }
}
