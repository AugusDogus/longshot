package dev.longshot.pixel;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Replays each shot from the recorded history, even if the new policy would have stopped earlier. */
final class DistanceReplay {
    private static final List<Long> sampleTimes = new ArrayList<>(), checkTimes = new ArrayList<>();
    private static int joins, corrected, recovered, saferStops, residuals, regressions;

    public static void main(String[] args) throws IOException {
        System.out.println("run\tstep\told_result\told_px\tnew_px\tpixel_interval\tchecker_center\tchecker_best\tchecker_best_rgb\tseam_center_best\tseam_center_rgb\tchange");
        try (var dirs = Files.list(Path.of(args[0]))) {
            for (Path run : dirs.filter(Files::isDirectory).sorted().toList()) replay(run);
        }
        System.err.printf("Pairs %d, corrected %d, recovered %d, stopped %d, residual differences %d, wrong offsets %d%n",
                joins, corrected, recovered, saferStops, residuals, regressions);
        timing("1080x2400 sampling, one frame", sampleTimes);
        timing("1080x2400 overlap, two prepared samples", checkTimes);
        if (regressions != 0) System.exit(1);
    }

    private static void replay(Path run) throws IOException {
        Path path = run.resolve("trace.json");
        String name = run.getFileName().toString();
        if (!Files.isRegularFile(path)) {
            row(name, "-", "NO_TRACE", "-", "-", "-", "-", "-", "-", "-", "-", "-");
            return;
        }
        var trace = (Map<?, ?>) new Checker.Json(Files.readString(path)).parse();
        var recordedChecks = recordedChecks(run);
        var events = (List<?>) trace.get("events");
        var frames = new TreeMap<Integer, Map<?, ?>>();
        for (Object item : (List<?>) trace.get("frames")) {
            var frame = (Map<?, ?>) item;
            frames.put(number(frame.get("step")), frame);
        }
        Map<Integer, Integer> measurements = new HashMap<>();
        boolean pixelsOnly = false, webView = false;
        float density = 2.625f; // Original Pixel 7 traces omitted density.
        for (int i = 0; i < events.size(); i++) {
            var event = (Map<?, ?>) events.get(i);
            if ("window".equals(event.get("type"))) {
                pixelsOnly = Boolean.TRUE.equals(event.get("pixelsOnly"));
                webView = "android.webkit.WebView".equals(event.get("targetClass"));
                if (event.get("density") instanceof Number value) density = value.floatValue();
            }
            if ("measurement".equals(event.get("type"))) measurements.put(number(event.get("step")), i);
            if ("swipe".equals(event.get("type")) || "reveal_web_content".equals(event.get("type")))
                frames.putIfAbsent(number(event.get("step")), Map.of());
        }

        ScrollMotion motion = new ScrollMotion(density);
        Checker.Frame previous = null;
        FrameOverlap.Sample previousSample = null;
        int eventIndex = 0, selectedDelta = 0, offsetBefore = -1, latestOffset = -1;
        for (var entry : frames.entrySet()) {
            int step = entry.getKey();
            var frame = entry.getValue();
            Object old = frame.get("distance");
            int end = measurements.getOrDefault(step, -1);
            int swipeLength = 0, revealTravel = 0;
            while (eventIndex <= end) {
                var event = (Map<?, ?>) events.get(eventIndex++);
                if ("swipe".equals(event.get("type"))) swipeLength = (int) Math.ceil(((Number) event.get("length")).doubleValue());
                if ("reveal_web_content".equals(event.get("type"))) revealTravel = number(event.get("maxTravel"));
                if (!"scroll".equals(event.get("type"))) continue;
                int y = number(event.get("scrollY")), max = number(event.get("maxScrollY"));
                if ("recorded".equals(event.get("disposition"))) {
                    int dy = number(event.get("dy"));
                    motion.record(number(event.get("dx")), dy, y, max);
                    latestOffset = y;
                    if (dy > 0) selectedDelta += dy;
                } else if ("rebase".equals(event.get("disposition"))) {
                    motion.rebase(y, max);
                    offsetBefore = latestOffset = y;
                } else if ("ancestor".equals(event.get("disposition"))) {
                    motion.recordOtherScroller(true, y > 0 || max > 0, number(event.get("dy")));
                } else if ("other_scroller".equals(event.get("disposition"))) {
                    motion.recordOtherScroller(false, y > 0 || max > 0, number(event.get("dy")));
                }
            }
            var measurement = end < 0 ? Map.of() : (Map<?, ?>) events.get(end);
            Viewport.Evidence evidence = end < 0 ? Viewport.Missing.INSTANCE : children(measurement, 0);
            int originShift = measurement.get("previousTarget") instanceof List<?> previousTarget &&
                    measurement.get("target") instanceof List<?> target
                    ? number(previousTarget.get(1)) - number(target.get(1)) : 0;
            var estimate = revealTravel > 0 ? ScrollMotion.Estimate.gesture(revealTravel)
                    : pixelsOnly && swipeLength > 0 ? ScrollMotion.Estimate.gesture(swipeLength + 1)
                    : webView && evidence == Viewport.Conflict.INSTANCE && originShift == 0
                    ? motion.verifyWebDistance(children(measurement, Math.round(2 * density)), swipeLength + 1)
                    : motion.distance(evidence, originShift, swipeLength + 1);
            String interval = estimate != null && estimate.checkPixels() ? estimate.low() + ".." + estimate.high() : "-";
            motion.checkpoint(old == null ? null : number(old));
            if (!Boolean.TRUE.equals(frame.get("written")) ||
                    !Files.isRegularFile(run.resolve((String) frame.get("file")))) {
                var cached = recordedChecks.getOrDefault(step, Map.of());
                Object predicted = step == 0 || end < 0 || estimate == null ? null
                        : estimate.checkPixels() ? "needs_frames" : estimate.low();
                row(name, step, frame.get("result"), old, predicted, interval, cached.get("used"),
                        cached.get("best"), cached.get("bestMean"), "-", "-", "raw_unavailable");
                if ("ADDED".equals(frame.get("result"))) {
                    previous = null;
                    previousSample = null;
                }
                offsetBefore = latestOffset;
                selectedDelta = 0;
                continue;
            }
            Checker.Frame next = Checker.Frame.read(run, frame);
            boolean portrait = next.image().width() == 1080 && next.image().height() == 2400;
            long start = System.nanoTime();
            var nextSample = sample(next, webView);
            if (portrait && nextSample != null) sampleTimes.add(System.nanoTime() - start);
            start = System.nanoTime();
            var alignment = previous == null ? null : webView ? FrameOverlap.alignWeb(estimate, previousSample, nextSample)
                    : FrameOverlap.align(estimate, previousSample, nextSample);
            Integer chosen = alignment == null ? null : alignment.distance();
            if (portrait && previousSample != null && nextSample != null && estimate != null && estimate.checkPixels())
                checkTimes.add(System.nanoTime() - start);
            int anchor = evidence instanceof Viewport.Distance shift ? shift.pixels() : 0;
            // For old stops, probe only trace-derived centers. These probes are diagnostics
            // and never become inputs to the production matcher.
            Checker.Seam check = previous == null ? null : old != null && number(old) > 0
                    ? best(previous, next, number(old))
                    : best(previous, next, anchor, selectedDelta, offsetBefore >= 0 ? latestOffset - offsetBefore : 0,
                            swipeLength, chosen == null ? 0 : chosen, 1);
            Checker.Seam local = null;
            boolean shortWebSplice = webView && alignment != null && alignment.seamY() != null &&
                    next.target().bottom() - next.target().top() < 768 &&
                    next.target().right() - next.target().left() > next.target().bottom() - next.target().top();
            if (alignment != null && chosen > 0 && estimate != null && (estimate.checkPixels() || shortWebSplice) &&
                    previous != null) {
                var splice = new Checker.Frame(next.image(), next.window(), next.target(), alignment.seamY());
                local = Checker.seam(previous, splice, chosen, true, webView);
            }
            String change = previous == null ? "initial_frame" : "unchanged";
            if (previous != null) {
                joins++;
                if ((chosen == null || chosen == 0) && old != null && number(old) > 0) {
                    change = "stopped";
                    saferStops++;
                } else if (chosen != null && chosen > 0 && (old == null || chosen != number(old))) {
                    // A pinned header can dominate the full overlap in a short WebView.
                    if ((!shortWebSplice && (check == null || chosen != check.best())) ||
                            local == null || chosen != local.best()) {
                        change = "regression";
                        regressions++;
                    } else if (local.optimal().mean() > 3.0) {
                        change = "residual_difference";
                        residuals++;
                    } else if (old == null) {
                        change = "recovered";
                        recovered++;
                    } else {
                        change = "corrected";
                        corrected++;
                    }
                }
            }
            row(name, step, frame.get("result"), old, chosen, interval, check == null ? null : check.used(),
                    check == null ? null : check.best(), mean(check), local == null ? null : local.best(), mean(local), change);
            if ("ADDED".equals(frame.get("result"))) {
                previous = next;
                previousSample = nextSample;
            }
            offsetBefore = latestOffset;
            selectedDelta = 0;
        }
    }

    private static Map<Integer, Map<?, ?>> recordedChecks(Path run) throws IOException {
        Path report = run.resolve("checker.txt");
        if (!Files.isRegularFile(report)) return Map.of();
        byte[] bytes = Files.readAllBytes(report);
        boolean utf16 = bytes.length >= 2 && ((bytes[0] & 255) == 255 || (bytes[0] & 255) == 254);
        String summary = new String(bytes, utf16 ? StandardCharsets.UTF_16 : StandardCharsets.UTF_8)
                .replaceFirst("^\ufeff", "").lines().findFirst().orElse("");
        if (!summary.startsWith("{")) return Map.of();
        var row = (Map<?, ?>) new Checker.Json(summary).parse();
        var cache = new HashMap<Integer, Map<?, ?>>();
        if (row.get("seams") instanceof List<?> seams) {
            for (Object item : seams) {
                var seam = (Map<?, ?>) item;
                cache.put(number(seam.get("frame")) - 1, seam);
            }
        }
        return cache;
    }

    private static Viewport.Evidence children(Map<?, ?> measurement, int stationaryTolerance) {
        Map<Viewport.Anchor, Integer> before = new HashMap<>(), after = new HashMap<>();
        for (Object item : (List<?>) measurement.get("childTopsBeforeAfter")) {
            var pair = (List<?>) item;
            var anchor = new Viewport.Anchor(null, Integer.toString(before.size()), null, 0, 0, 0);
            before.put(anchor, number(pair.get(0)));
            after.put(anchor, number(pair.get(1)));
        }
        var result = new Viewport(null, before).childDistance(new Viewport(null, after), stationaryTolerance);
        if (stationaryTolerance > 0) return result;
        if (result instanceof Viewport.Distance shift) {
            if (measurement.get("childDistance") == null || shift.pixels() != number(measurement.get("childDistance")))
                throw new IllegalArgumentException("Recorded child distance differs from replay: " + measurement);
        } else if (!measurement.get("childEvidence").equals(result == Viewport.Missing.INSTANCE ? "missing" : "conflict")) {
            throw new IllegalArgumentException("Recorded child evidence differs from replay: " + measurement);
        }
        return result;
    }

    private static FrameOverlap.Sample sample(Checker.Frame frame, boolean webView) {
        Checker.Box area = frame.target(), window = frame.window();
        if (!frame.unscaled() || area == null || area.left() >= area.right() || area.top() >= area.bottom()
                || area.left() < window.left() || area.right() > window.right()
                || area.top() < window.top() || area.bottom() > window.bottom()) return null;
        var image = frame.image();
        FrameOverlap.Pixels pixels = (dst, x, y, w, h) -> {
            for (int row = 0; row < h; row++)
                System.arraycopy(image.pixels(), image.index(x, y + row), dst, row * w, w);
        };
        return webView ? FrameOverlap.sampleWeb(pixels, area.left(), area.top(), area.right(), area.bottom(),
                window.left(), window.top()) : FrameOverlap.sample(pixels, area.left(), area.top(), area.right(),
                area.bottom(), window.left(), window.top());
    }

    private static Checker.Seam best(Checker.Frame before, Checker.Frame after, int... centers) {
        Checker.Seam best = null;
        for (int center : centers) {
            if (center <= 0 || center >= before.image().height()) continue;
            Checker.Seam candidate = Checker.seam(before, after, center);
            if (candidate.optimal().pixels() == 0) continue;
            if (best == null || candidate.optimal().mean() < best.optimal().mean()) best = candidate;
        }
        return best;
    }

    private static String mean(Checker.Seam check) {
        return check == null ? null : String.format(Locale.ROOT, "%.6f", check.optimal().mean());
    }

    private static int number(Object value) { return ((Number) value).intValue(); }

    private static void row(Object... fields) {
        var values = new ArrayList<String>();
        for (Object field : fields) values.add(field == null ? "-" : field.toString());
        System.out.println(String.join("\t", values));
    }

    private static void timing(String label, List<Long> times) {
        if (times.isEmpty()) return;
        times.sort(null);
        System.err.printf(Locale.ROOT, "%s over %d calls: median %.3f ms, p95 %.3f ms%n",
                label, times.size(), times.get(times.size() / 2) / 1e6,
                times.get((int) (times.size() * 0.95)) / 1e6);
    }
}
