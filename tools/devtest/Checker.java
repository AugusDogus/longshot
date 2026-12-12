import java.awt.color.ICC_ColorSpace;
import java.awt.color.ICC_Profile;
import java.awt.image.BufferedImage;
import java.awt.image.ColorConvertOp;
import java.awt.image.ComponentColorModel;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.InflaterInputStream;
import javax.imageio.ImageIO;
import javax.imageio.metadata.IIOMetadataNode;

class Checker {
    private static final int SEARCH = 8;
    private static final double SEAM_LIMIT = 3.0;
    private static final double END_LIMIT = 1.0;
    private static final double BETTER_OFFSET = 0.01;
    private static final int END_ROWS = 384;

    record Box(int left, int top, int right, int bottom) {
        static Box from(Object value) {
            if (value == null) return null;
            var a = (List<?>) value;
            return new Box(integer(a.get(0)), integer(a.get(1)), integer(a.get(2)), integer(a.get(3)));
        }
    }

    record Image(int width, int height, int[] pixels) {
        static Image read(Path file) throws IOException {
            try (var input = ImageIO.createImageInputStream(file.toFile())) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) throw new IOException("Invalid image " + file);
                var reader = readers.next();
                try {
                    reader.setInput(input);
                    var image = reader.read(0);
                    var model = image.getColorModel();
                    // The PNG reader can leave Display P3 pixels tagged as sRGB. Android returns
                    // sRGB from Bitmap.getPixels, which is what Longshot writes in the saved PNG.
                    if (model instanceof ComponentColorModel && model.getColorSpace().isCS_sRGB() &&
                            model.getNumColorComponents() == 3 && "png".equalsIgnoreCase(reader.getFormatName())) {
                        var metadata = (IIOMetadataNode) reader.getImageMetadata(0).getAsTree("javax_imageio_png_1.0");
                        if (metadata.getElementsByTagName("iCCP").item(0) instanceof IIOMetadataNode profile &&
                                profile.getUserObject() instanceof byte[] compressed) {
                            try (var inflated = new InflaterInputStream(new ByteArrayInputStream(compressed))) {
                                var space = new ICC_ColorSpace(ICC_Profile.getInstance(inflated));
                                var tagged = new ComponentColorModel(space, model.hasAlpha(), model.isAlphaPremultiplied(),
                                        model.getTransparency(), model.getTransferType());
                                var source = new BufferedImage(tagged, image.getRaster(), model.isAlphaPremultiplied(), null);
                                var dest = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_ARGB);
                                image = new ColorConvertOp(null).filter(source, dest);
                            }
                        }
                    }
                    int w = image.getWidth(), h = image.getHeight();
                    return new Image(w, h, image.getRGB(0, 0, w, h, null, 0, w));
                } finally { reader.dispose(); }
            }
        }

        int index(int x, int y) { return y * width + x; }
    }

    record Frame(Image image, Box window, Box target, Integer seamY) {
        static Frame read(Path folder, Map<?, ?> row) throws IOException {
            if (!Boolean.TRUE.equals(row.get("written"))) throw new IOException("Raw frame missing: " + row.get("file"));
            return new Frame(Image.read(folder.resolve((String) row.get("file"))),
                    Box.from(row.get("window")), Box.from(row.get("target")),
                    row.get("seamY") == null ? null : integer(row.get("seamY")));
        }

        int index(int x, int y) { return image.index(x - window.left, y - window.top); }

        boolean unscaled() {
            return image.width == window.right - window.left && image.height == window.bottom - window.top;
        }
    }

    record Score(long difference, long pixels) {
        double mean() { return pixels == 0 ? Double.POSITIVE_INFINITY : difference / (3.0 * pixels); }
    }

    record Seam(int used, int best, Score actual, Score optimal) {
        boolean pass() {
            return actual.pixels > 0 && actual.mean() <= SEAM_LIMIT && actual.mean() - optimal.mean() <= BETTER_OFFSET;
        }

        Map<String, Object> report(int frame) {
            return fields("frame", frame, "used", used, "best", best, "mean", finite(actual.mean()),
                    "bestMean", finite(optimal.mean()), "pixels", actual.pixels, "pass", pass());
        }
    }

    private static int rgbDifference(int a, int b) {
        return Math.abs((a & 255) - (b & 255))
                + Math.abs(((a >>> 8) & 255) - ((b >>> 8) & 255))
                + Math.abs(((a >>> 16) & 255) - ((b >>> 16) & 255));
    }

    static Seam seam(Frame previous, Frame next, int used) {
        return seam(previous, next, used, false);
    }

    static Seam seam(Frame previous, Frame next, int used, boolean spliceBand) {
        return seam(previous, next, used, spliceBand, false);
    }

    static Seam seam(Frame previous, Frame next, int used, boolean spliceBand, boolean webView) {
        Score missing = new Score(0, 0);
        if (previous.target == null || next.target == null || !previous.unscaled() || !next.unscaled()
                || used <= 0 || used >= previous.image.height) return new Seam(used, used, missing, missing);
        Box p = previous.target, n = next.target, pw = previous.window, nw = next.window;
        int left = Math.max(Math.max(p.left, n.left), Math.max(pw.left, nw.left));
        int right = Math.min(Math.min(p.right, n.right), Math.min(pw.right, nw.right));
        int pTop = Math.max(p.top, pw.top), pBottom = Math.min(p.bottom, pw.bottom);
        int nTop = Math.max(n.top, nw.top), nBottom = Math.min(n.bottom, nw.bottom);
        boolean shortWebSplice = spliceBand && next.seamY != null && webView &&
                n.bottom - n.top < 768 && n.right - n.left > n.bottom - n.top;
        if (shortWebSplice) {
            int gutter = (n.right - n.left) / 50;
            left = Math.max(left, n.left + gutter);
            right = Math.min(right, n.right - gutter);
        }
        if (left >= right) return new Seam(used, used, missing, missing);

        // Same-position rows carry no motion evidence. Mark them before evaluating any offsets.
        int sharedTop = Math.max(pTop, nTop), sharedBottom = Math.min(pBottom, nBottom);
        boolean[] fixed = new boolean[Math.max(0, sharedBottom - sharedTop)];
        for (int y = sharedTop; y < sharedBottom; y++) {
            int a = previous.index(left, y), b = next.index(left, y);
            fixed[y - sharedTop] = Arrays.equals(previous.image.pixels, a, a + right - left,
                    next.image.pixels, b, b + right - left);
        }
        int low = Math.max(0, used - SEARCH), high = used + SEARCH;
        // Score the same geometric overlap for all candidates. Omitting the extreme edges
        // keeps candidates from winning just by comparing fewer rows at a viewport boundary.
        int top = Math.max(nTop, pTop - low), bottom = Math.min(nBottom, pBottom - high);
        if (spliceBand) {
            int seamTop = Math.max(nTop, pTop - used), seamBottom = Math.min(nBottom, pBottom - used);
            int center = next.seamY == null ? seamTop + (seamBottom - seamTop) / 2 : next.seamY;
            if (center < seamTop || center >= seamBottom) return new Seam(used, used, missing, missing);
            int radius = Math.min(shortWebSplice ? 64 : 128, (seamBottom - seamTop) / 4);
            top = Math.max(top, center - radius);
            bottom = Math.min(bottom, center + radius);
        }
        Score actual = score(previous, next, used, left, right, top, bottom, fixed, sharedTop);
        Score optimal = actual;
        int best = used;
        for (int d = low; d <= high; d++) {
            Score candidate = score(previous, next, d, left, right, top, bottom, fixed, sharedTop);
            if (candidate.pixels < actual.pixels * 0.8) continue;
            if (candidate.mean() < optimal.mean() ||
                    (candidate.mean() == optimal.mean() && Math.abs(d - used) < Math.abs(best - used))) {
                best = d;
                optimal = candidate;
            }
        }
        return new Seam(used, best, actual, optimal);
    }

    private static Score score(Frame previous, Frame next, int distance, int left, int right,
                               int top, int bottom, boolean[] fixed, int fixedTop) {
        long difference = 0, pixels = 0;
        for (int y = top; y < bottom; y++) {
            if (fixed(fixed, y - fixedTop) || fixed(fixed, y + distance - fixedTop)) continue;
            int a = previous.index(left, y + distance), b = next.index(left, y);
            for (int x = left; x < right; x++) difference += rgbDifference(previous.image.pixels[a++], next.image.pixels[b++]);
            pixels += right - left;
        }
        return new Score(difference, pixels);
    }

    private static boolean fixed(boolean[] rows, int y) { return y >= 0 && y < rows.length && rows[y]; }

    private static Score end(Frame last, Image saved, Image bottom, int bottomInset) {
        if (last.target == null || !last.unscaled() || saved.width != last.image.width || saved.height < last.image.height)
            return new Score(0, 0);
        Box window = last.window, target = last.target;
        int left = Math.max(0, Math.max(window.left, target.left));
        int right = Math.min(bottom.width, Math.min(window.right, target.right));
        // A platform scrollbar can fade between the captured frame and the reference.
        int gutter = Math.max(0, (right - left) / 50);
        left += gutter;
        right -= gutter;
        int endY = Math.min(bottom.height, Math.min(window.bottom, target.bottom));
        if (endY == bottom.height) endY -= bottomInset;
        int startY = Math.max(0, Math.max(Math.max(window.top, target.top), endY - END_ROWS));
        long diff = 0, pixels = 0;
        int tail = saved.height - last.image.height;
        for (int y = startY; y < endY; y++) {
            int a = saved.index(left - window.left, tail + y - window.top), b = bottom.index(left, y);
            for (int x = left; x < right; x++) {
                diff += rgbDifference(saved.pixels[a++], bottom.pixels[b++]);
                pixels++;
            }
        }
        return new Score(diff, pixels);
    }

    private static Map<String, Object> check(Path dir, Path savedPath, Path bottomPath, boolean spliceBand,
                                             int bottomInset) throws IOException {
        var trace = (Map<?, ?>) new Json(Files.readString(dir.resolve("trace.json"))).parse();
        boolean webView = ((List<?>) trace.get("events")).stream().map(item -> (Map<?, ?>) item)
                .anyMatch(event -> "window".equals(event.get("type")) &&
                        "android.webkit.WebView".equals(event.get("targetClass")));
        var frames = (List<?>) trace.get("frames");
        var seams = new ArrayList<Map<String, Object>>();
        var overlap = new ArrayList<Map<String, Object>>();
        Frame last = null;
        int width = 0, count = 0;
        long height = 0;
        boolean seamsPass = true, rawPass = true;
        for (Object item : frames) {
            var row = (Map<?, ?>) item;
            rawPass &= Boolean.TRUE.equals(row.get("written")) && Files.isRegularFile(dir.resolve((String) row.get("file")));
            if (!"ADDED".equals(row.get("result"))) continue;
            Frame next = Frame.read(dir, row);
            count++;
            if (last == null) {
                width = next.image.width;
                height = next.image.height;
            } else {
                int d = integer(row.get("distance"));
                height += d;
                boolean checkSplice = spliceBand || next.seamY != null;
                if (checkSplice) overlap.add(seam(last, next, d).report(count));
                Seam seam = seam(last, next, d, checkSplice, webView);
                seams.add(seam.report(count));
                seamsPass &= seam.pass();
            }
            last = next;
        }
        if (savedPath == null && Files.isRegularFile(dir.resolve("saved.png"))) savedPath = dir.resolve("saved.png");
        Image saved = savedPath == null ? null : Image.read(savedPath);
        var output = (Map<?, ?>) trace.get("output");
        boolean sizePass = saved != null && count > 0 && saved.width == width && saved.height == height
                && (last == null || saved.width == last.window.right - last.window.left)
                && output != null && integer(output.get("width")) == width && integer(output.get("height")) == height;
        Score end = bottomPath == null || saved == null || last == null ? new Score(0, 0)
                : end(last, saved, Image.read(bottomPath), bottomInset);
        String endResult = bottomPath == null ? "skipped" : end.mean() <= END_LIMIT ? "pass" : "fail";
        String stop = (String) trace.get("stopReason");
        String seamResult = seams.isEmpty() ? "skipped" : seamsPass ? "pass" : "fail";
        boolean pass = rawPass && count > 0 && (saved == null || sizePass) && seamsPass && !"fail".equals(endResult);
        return fields("pass", pass, "frames", count, "rawFrames", frames.size(), "rawPass", rawPass,
                "stopReason", stop, "message", trace.get("message"), "seamResult", seamResult, "seams", seams,
                "spliceBand", spliceBand || !overlap.isEmpty(), "fullOverlap", overlap, "bottomInset", bottomInset,
                "size", fields("pass", saved == null ? null : sizePass, "expectedWidth", width, "expectedHeight", height,
                        "width", saved == null ? null : saved.width, "height", saved == null ? null : saved.height),
                "endResult", endResult, "endMean", finite(end.mean()), "endPixels", end.pixels);
    }

    private static Number finite(double value) { return Double.isFinite(value) ? Math.round(value * 1e6) / 1e6 : null; }

    private static Map<String, Object> fields(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) result.put((String) pairs[i], pairs[i + 1]);
        return result;
    }

    private static int integer(Object value) {
        if (value instanceof Long n) return Math.toIntExact(n);
        throw new IllegalArgumentException("Expected integer, got " + value);
    }

    private static Frame synthetic(int offset) {
        int width = 31, height = 140;
        int[] pixels = new int[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int row = y < 10 || y >= 130 ? y : y + offset; // fixed header and footer
                pixels[y * width + x] = 0xff000000 | ((row * 263867 + x * 103) & 0xffffff);
            }
        }
        Box window = new Box(23, 48, 23 + width, 48 + height);
        return new Frame(new Image(width, height, pixels), window, window, null);
    }

    private static void selftest() {
        Frame first = synthetic(0), next = synthetic(42);
        Seam correct = seam(first, next, 42), wrong = seam(first, next, 43);
        if (!correct.pass() || correct.actual.mean() != 0 || wrong.pass() || wrong.best != 42)
            throw new AssertionError("Synthetic seam results: " + correct + ", " + wrong);
        if (!seam(first, next, 42, true).pass() || seam(first, next, 43, true).pass())
            throw new AssertionError("The splice check must also reject a one-pixel offset");
        Frame flat = new Frame(new Image(31, 140, new int[31 * 140]), first.window, first.target, null);
        if (seam(flat, flat, 42).pass()) throw new AssertionError("A fixed viewport supplied motion evidence");
        System.out.println(Json.write(fields("pass", true, "correct", correct.report(2), "wrong", wrong.report(2))));
        System.out.println("PASS self-test: correct seam passed, used 43 best 42 failed, fixed rows supplied no evidence.");
    }

    private static void summary(Map<String, Object> result) {
        System.out.println(Json.write(result));
        if (result.containsKey("error")) {
            System.out.println("FAIL " + result.get("error"));
            return;
        }
        StringBuilder line = new StringBuilder(Boolean.TRUE.equals(result.get("pass")) ? "PASS" : "FAIL");
        line.append(' ').append(result.get("frames")).append(" frame(s), stop ").append(result.get("stopReason"))
                .append(", seams ").append(result.get("seamResult")).append(", end ").append(result.get("endResult"));
        for (Object item : (List<?>) result.get("seams")) {
            Map<?, ?> seam = (Map<?, ?>) item;
            if (!Boolean.TRUE.equals(seam.get("pass"))) {
                line.append(" [frame ").append(seam.get("frame")).append(": used ").append(seam.get("used"))
                        .append(", best ").append(seam.get("best")).append(", mean ").append(seam.get("mean")).append(']');
            }
        }
        System.out.println(line);
    }

    public static void main(String[] args) {
        if (args.length == 1 && "--selftest".equals(args[0])) { selftest(); return; }
        Map<String, Object> result;
        try {
            var paths = new ArrayList<Path>();
            boolean spliceBand = false;
            int bottomInset = 0;
            for (String arg : args) {
                if ("--splice-band".equals(arg)) spliceBand = true;
                else if (arg.startsWith("--bottom-inset=")) bottomInset = Integer.parseInt(arg.substring(15));
                else paths.add(Path.of(arg));
            }
            if (paths.isEmpty() || paths.size() > 3 || bottomInset < 0 || bottomInset > 256)
                throw new IllegalArgumentException("Usage: java Checker.java <traceDir> [savedPng] [bottomScreenshot] "
                        + "[--splice-band] [--bottom-inset=0..256]");
            result = check(paths.get(0), paths.size() >= 2 ? paths.get(1) : null,
                    paths.size() == 3 ? paths.get(2) : null, spliceBand, bottomInset);
        } catch (IOException | RuntimeException e) {
            result = fields("pass", false, "error", e.getMessage());
        }
        summary(result);
        if (!Boolean.TRUE.equals(result.get("pass"))) System.exit(1);
    }

    // Minimal JSON reader for Android's trace schema, which uses integers for geometry.
    static final class Json {
        private final String source;
        private int position;

        Json(String source) { this.source = source; }

        Object parse() {
            Object result = value();
            space();
            if (position != source.length()) throw invalid();
            return result;
        }

        private Object value() {
            space();
            return switch (source.charAt(position)) {
                case '{' -> object();
                case '[' -> array();
                case '"' -> string();
                case 't' -> token("true", true);
                case 'f' -> token("false", false);
                case 'n' -> token("null", null);
                default -> number();
            };
        }

        private Map<String, Object> object() {
            expect('{');
            var map = new LinkedHashMap<String, Object>();
            if (!take('}')) {
                do {
                    String key = string();
                    expect(':');
                    map.put(key, value());
                } while (take(','));
                expect('}');
            }
            return map;
        }

        private List<Object> array() {
            expect('[');
            var values = new ArrayList<>();
            if (!take(']')) {
                do { values.add(value()); } while (take(','));
                expect(']');
            }
            return values;
        }

        private String string() {
            expect('"');
            var value = new StringBuilder();
            while (position < source.length()) {
                char c = source.charAt(position++);
                if (c == '"') return value.toString();
                if (c != '\\') { value.append(c); continue; }
                char escape = source.charAt(position++);
                switch (escape) {
                    case '"', '/', '\\' -> value.append(escape);
                    case 'b' -> value.append('\b');
                    case 'f' -> value.append('\f');
                    case 'n' -> value.append('\n');
                    case 'r' -> value.append('\r');
                    case 't' -> value.append('\t');
                    case 'u' -> {
                        value.append((char) Integer.parseInt(source.substring(position, position + 4), 16));
                        position += 4;
                    }
                    default -> throw invalid();
                }
            }
            throw invalid();
        }

        private Number number() {
            int start = position;
            while (position < source.length() && "-+0123456789.eE".indexOf(source.charAt(position)) >= 0) position++;
            String number = source.substring(start, position);
            if (number.indexOf('.') >= 0 || number.indexOf('e') >= 0 || number.indexOf('E') >= 0)
                return Double.valueOf(number);
            return Long.valueOf(number);
        }

        private Object token(String text, Object value) {
            if (!source.startsWith(text, position)) throw invalid();
            position += text.length();
            return value;
        }

        private boolean take(char c) {
            space();
            if (position == source.length() || source.charAt(position) != c) return false;
            position++;
            return true;
        }

        private void expect(char c) { if (!take(c)) throw invalid(); }

        private void space() {
            while (position < source.length() && Character.isWhitespace(source.charAt(position))) position++;
        }

        private IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid JSON at " + position); }

        static String write(Object value) {
            if (value instanceof Map<?, ?> map) {
                var parts = new ArrayList<String>();
                map.forEach((k, v) -> parts.add(write(k) + ":" + write(v)));
                return "{" + String.join(",", parts) + "}";
            }
            if (value instanceof List<?> list) return "[" + String.join(",", list.stream().map(Json::write).toList()) + "]";
            if (value instanceof String s) {
                StringBuilder out = new StringBuilder("\"");
                for (int i = 0; i < s.length(); i++) {
                    char c = s.charAt(i);
                    switch (c) {
                        case '"', '\\' -> out.append('\\').append(c);
                        default -> {
                            if (c < 32) out.append(String.format("\\u%04x", (int) c));
                            else out.append(c);
                        }
                    }
                }
                return out.append('"').toString();
            }
            return String.valueOf(value);
        }
    }
}
