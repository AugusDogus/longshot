package dev.longshot.pixel;

import java.util.Arrays;
import java.util.HashSet;

/** Checks the overlap within the range supported by the scroll measurements or gesture. */
final class FrameOverlap {
    private static final int COLUMNS = 96, ROW_BLOCK = 16, ROW_STRIDE = 3, MIN_ROWS = 16;
    private static final int MAX_WINDOW = 8;
    private static final int HALF_EXACT_BAND = 192, EXACT_BAND = 2 * HALF_EXACT_BAND;
    private static final int GESTURE_SEAM_RADIUS = 128, MAX_GESTURE_BAND_DIFFERENCES = 8;
    private static final int SHORT_WEB_BAND = 128;
    private static final double MAX_ERROR = 3.0, MIN_MARGIN = 0.3, MAX_ERROR_RATIO = 0.6;

    interface Pixels {
        void read(int[] into, int x, int y, int width, int height);
    }

    record Sample(int left, int top, int right, int bottom, int columns, int[] rgb,
                  long[] rowHashes, boolean[] detailedRows) {
        int row(int y) { return (y - top) * columns; }
    }

    record Alignment(int distance, Integer seamY) {}

    static Sample sample(Pixels image, int left, int top, int right, int bottom, int windowX, int windowY) {
        int width = right - left, height = bottom - top;
        int columns = Math.min(width, COLUMNS);
        int[] rgb = new int[height * columns], block = new int[ROW_BLOCK * width];
        long[] rowHashes = new long[height];
        boolean[] detailedRows = new boolean[height];
        for (int y = 0; y < height; y += ROW_BLOCK) {
            int rows = Math.min(ROW_BLOCK, height - y);
            image.read(block, left - windowX, top - windowY + y, width, rows);
            for (int row = 0; row < rows; row++) {
                int source = row * width, destination = (y + row) * columns;
                long hash = 0xcbf29ce484222325L;
                boolean detail = false;
                int first = block[source];
                for (int col = 0; col < width; col++) {
                    int pixel = block[source + col];
                    hash = (hash ^ pixel) * 0x100000001b3L;
                    detail |= pixel != first;
                }
                rowHashes[y + row] = hash;
                detailedRows[y + row] = detail;
                for (int col = 0; col < columns; col++)
                    rgb[destination + col] = block[source + (2 * col + 1) * width / (2 * columns)];
            }
        }
        return new Sample(left, top, right, bottom, columns, rgb, rowHashes, detailedRows);
    }

    static Sample sampleWeb(Pixels image, int left, int top, int right, int bottom, int windowX, int windowY) {
        // The scrollbar fades over the seam in short WebViews.
        int gutter = shortWebViewport(right - left, bottom - top) ? (right - left) / 50 : 0;
        return sample(image, left + gutter, top, right - gutter, bottom, windowX, windowY);
    }

    static Integer distance(ScrollMotion.Estimate estimate, Sample before, Sample after) {
        var alignment = align(estimate, before, after);
        return alignment == null ? null : alignment.distance();
    }

    static Alignment align(ScrollMotion.Estimate estimate, Sample before, Sample after) {
        if (estimate != null && estimate.exactOverlap() && estimate.low() == 0)
            return gestureAlignment(estimate.high(), before, after);
        Integer distance = reportedDistance(estimate, before, after);
        return distance == null ? null : new Alignment(distance, null);
    }

    private static Integer reportedDistance(ScrollMotion.Estimate estimate, Sample before, Sample after) {
        if (estimate == null) return null;
        if (!estimate.checkPixels()) return estimate.low();
        if (before == null || after == null || before.left != after.left || before.right != after.right ||
                estimate.low() <= 0 || estimate.high() > Integer.MAX_VALUE - 1) return null;
        if (estimate.exactOverlap()) return exactDistance(estimate, before, after);
        if (estimate.high() - estimate.low() > MAX_WINDOW) return null;

        // Test one neighbor outside each end for uniqueness. Only candidates within the
        // accessibility interval can be returned.
        int low = estimate.low() - 1, high = estimate.high() + 1;
        int top = Math.max(after.top, before.top - low), bottom = Math.min(after.bottom, before.bottom - high);
        // Frames joins in the middle of the overlap. Focus there to avoid occlusion near
        // viewport edges, and omit the side gutters where lists draw scroll indicators.
        int inset = Math.max(0, (bottom - top) / 4);
        top += inset;
        bottom -= inset;
        if (bottom - top < MIN_ROWS * ROW_STRIDE) return null;
        int sharedTop = Math.max(before.top, after.top), sharedBottom = Math.min(before.bottom, after.bottom);
        boolean[] pinned = new boolean[Math.max(0, sharedBottom - sharedTop)];
        int columns = after.columns;
        int first = columns / 10, last = columns - first;
        for (int y = sharedTop; y < sharedBottom; y++) {
            int a = before.row(y), b = after.row(y);
            pinned[y - sharedTop] = Arrays.equals(before.rgb, a + first, a + last, after.rgb, b + first, b + last);
        }

        // Compare all shifts on the same rows so a candidate cannot win by dropping a
        // hard-to-match part of the overlap. Fully stationary rows also include blank space.
        long[] errors = new long[high - low + 1];
        int rows = 0;
        for (int y = top; y < bottom; y += ROW_STRIDE) {
            if (pinned(pinned, y - sharedTop)) continue;
            boolean stationary = false;
            for (int d = low; d <= high && !stationary; d++)
                stationary = pinned(pinned, y + d - sharedTop);
            if (stationary) continue;
            rows++;
            int b = after.row(y);
            for (int d = low; d <= high; d++) {
                int a = before.row(y + d);
                for (int x = first; x < last; x++) errors[d - low] += rgbDifference(before.rgb[a + x], after.rgb[b + x]);
            }
        }
        if (rows < MIN_ROWS) return null;
        double best = Double.POSITIVE_INFINITY, second = best;
        int winner = -1;
        for (int d = low; d <= high; d++) {
            double error = errors[d - low] / (3.0 * rows * (last - first));
            if (error < best) {
                second = best;
                best = error;
                winner = d;
            } else {
                second = Math.min(second, error);
            }
        }
        return winner >= estimate.low() && winner <= estimate.high() && best <= MAX_ERROR
                && second - best >= MIN_MARGIN && best <= second * MAX_ERROR_RATIO ? winner : null;
    }

    static int maxGestureTravel(int height) { return height - EXACT_BAND; }

    static int maxWebTravel(int width, int height) {
        return height - (shortWebViewport(width, height) ? SHORT_WEB_BAND : EXACT_BAND);
    }

    private static boolean shortWebViewport(int width, int height) {
        return width > height && height < 2 * EXACT_BAND;
    }

    private static Alignment gestureAlignment(int maxTravel, Sample before, Sample after) {
        return findBand(0, maxTravel, EXACT_BAND, before, after);
    }

    static Alignment alignWeb(ScrollMotion.Estimate estimate, Sample before, Sample after) {
        if (estimate == null || before == null || after == null ||
                !shortWebViewport(after.right - after.left, after.bottom - after.top))
            return align(estimate, before, after);
        if (estimate.high() == 0) return new Alignment(0, null);
        // Web offsets and accessible row positions are independently rounded.
        int low = estimate.low() == 0 ? 0 : Math.max(1, estimate.low() - 3);
        int high = estimate.high() + Math.min(3, Integer.MAX_VALUE - estimate.high());
        return findBand(low, high, SHORT_WEB_BAND, before, after);
    }

    private static Alignment findBand(int low, int high, int band, Sample before, Sample after) {
        if (high <= 0 || before == null || after == null || before.left != after.left ||
                before.right != after.right) return null;
        int beforeLimit = before.rowHashes.length - band;
        int afterLimit = after.rowHashes.length - band;
        if (beforeLimit < 0 || afterLimit < 0) return null;
        // An unchanged viewport cannot extend the image. The existing capture is still valid.
        int sharedTop = Math.max(before.top, after.top), sharedBottom = Math.min(before.bottom, after.bottom);
        int inset = (sharedBottom - sharedTop) / 4;
        if (low == 0 && sharedBottom - sharedTop >= band &&
                Arrays.equals(before.rowHashes, sharedTop + inset - before.top, sharedBottom - inset - before.top,
                        after.rowHashes, sharedTop + inset - after.top, sharedBottom - inset - after.top))
            return new Alignment(0, null);

        int height = after.rowHashes.length;
        int detailLength = band == EXACT_BAND ? HALF_EXACT_BAND : band;
        boolean[] detail = new boolean[height - detailLength + 1];
        for (int row = 0; row < detail.length; row++) detail[row] = detailed(after, row, detailLength);
        int[] differences = new int[height + 1];
        Alignment winner = null;
        // Search for competing matches even outside the gesture range, but only accept
        // one forward displacement within it. Fixed content can persist at zero shift.
        for (int shift = -afterLimit; shift <= beforeLimit; shift++) {
            // The row arrays can have different screen origins when browser controls settle.
            int distance = shift + before.top - after.top;
            if (distance == 0) continue;
            int start = matchingBand(before, after, shift, detail, differences, band);
            if (start < 0) continue;
            int center = start + band / 2;
            int radius = Math.min(band / 2, GESTURE_SEAM_RADIUS);
            if (winner != null || distance < Math.max(1, low) || distance > high ||
                    repeated(before, start + shift, band) || repeated(after, start, band) ||
                    !exactPixels(before, center - radius + shift, after, center - radius, 2 * radius)) return null;
            winner = new Alignment(distance, after.top + center);
        }
        return winner;
    }

    /** Finds a stable band with an exact join and at most a few changed rows away from it. */
    private static int matchingBand(Sample before, Sample after, int shift, boolean[] detail, int[] differences, int band) {
        int top = Math.max(0, -shift), bottom = Math.min(after.rowHashes.length, before.rowHashes.length - shift);
        int middle = top + (bottom - top) / 2;
        boolean longBand = band == EXACT_BAND;
        int radius = Math.min(band / 2, GESTURE_SEAM_RADIUS);
        int bestStart = -1, bestDifference = longBand ? MAX_GESTURE_BAND_DIFFERENCES : 0;
        int bestDistance = Integer.MAX_VALUE;
        differences[top] = 0;
        for (int row = top; row < bottom; row++) {
            differences[row + 1] = differences[row] + (before.rowHashes[row + shift] == after.rowHashes[row] ? 0 : 1);
            int start = row + 1 - band;
            if (start < top) continue;
            int changed = differences[row + 1] - differences[start];
            if (changed > bestDifference) continue;
            int center = start + band / 2;
            int distance = Math.abs(center - middle);
            if ((changed == bestDifference && distance >= bestDistance) || !detail[start] ||
                    (longBand && !detail[center]) ||
                    differences[center - radius] != differences[center + radius]) continue;
            if (changed == 0 && distance == 0) return start;
            bestStart = start;
            bestDifference = changed;
            bestDistance = distance;
        }
        return bestStart;
    }

    private static Integer exactDistance(ScrollMotion.Estimate estimate, Sample before, Sample after) {
        if (before.top != after.top || before.bottom != after.bottom) return null;
        int limit = maxGestureTravel(before.bottom - before.top);
        if (limit < 0) return null;
        int winner = 0, oldStart = 0, newStart = 0;
        // Look for competing matches in either direction, including outside the swipe's travel.
        for (int shift = -limit; shift <= limit; shift++) {
            int start = (limit - Math.abs(shift)) / 2;
            int oldRow = start + Math.max(shift, 0), newRow = start + Math.max(-shift, 0);
            if (!matchingRows(before, oldRow, after, newRow, EXACT_BAND) ||
                    !detailed(after, newRow, HALF_EXACT_BAND) ||
                    !detailed(after, newRow + HALF_EXACT_BAND, HALF_EXACT_BAND)) continue;
            if (winner != 0 || shift < estimate.low() || shift > estimate.high()) return null;
            winner = shift;
            oldStart = oldRow;
            newStart = newRow;
        }
        if (winner == 0 || repeated(before, oldStart, EXACT_BAND) || repeated(after, newStart, EXACT_BAND)) return null;
        return exactPixels(before, oldStart, after, newStart, EXACT_BAND) ? winner : null;
    }

    private static boolean exactPixels(Sample before, int oldStart, Sample after, int newStart, int rows) {
        int columns = before.columns;
        return Arrays.equals(before.rgb, oldStart * columns, (oldStart + rows) * columns,
                after.rgb, newStart * columns, (newStart + rows) * columns);
    }

    private static boolean matchingRows(Sample a, int first, Sample b, int second, int rows) {
        return Arrays.equals(a.rowHashes, first, first + rows, b.rowHashes, second, second + rows);
    }

    private static boolean repeated(Sample sample, int start, int rows) {
        for (int row = 0; row <= sample.rowHashes.length - rows; row++) {
            if (row != start && matchingRows(sample, start, sample, row, rows)) return true;
        }
        return false;
    }

    private static boolean detailed(Sample sample, int start, int rows) {
        var distinct = new HashSet<Long>();
        for (int row = start; row < start + rows; row++) {
            if (sample.detailedRows[row] && distinct.add(sample.rowHashes[row]) && distinct.size() >= 16) return true;
        }
        return false;
    }

    private static boolean pinned(boolean[] rows, int y) { return y >= 0 && y < rows.length && rows[y]; }

    private static int rgbDifference(int a, int b) {
        return Math.abs((a & 255) - (b & 255))
                + Math.abs(((a >>> 8) & 255) - ((b >>> 8) & 255))
                + Math.abs(((a >>> 16) & 255) - ((b >>> 16) & 255));
    }
}
