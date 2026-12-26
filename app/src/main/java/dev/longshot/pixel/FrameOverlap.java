package dev.longshot.pixel;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Picks a distance within the narrow range the scroll measurements allow by comparing frame pixels. */
final class FrameOverlap {
    private static final int COLUMNS = 96, ROW_BLOCK = 16, ROW_STRIDE = 3, MIN_ROWS = 16;
    /**
     * The widest range worth checking: a report trailing the page by up to 16 pixels plus a CSS
     * pixel of rounding below it, up to 8 pixels at density 8.
     */
    private static final int MAX_WINDOW = 24;
    private static final int SEAM_MARGIN = 80;
    private static final double MAX_ERROR = 3.0, MIN_MARGIN = 0.3, MAX_ERROR_RATIO = 0.6;

    interface Pixels {
        void read(int[] into, int x, int y, int width, int height);
    }

    /** Evenly spaced columns of one frame's scroll area, in screen rows from {@code top}. */
    record Sample(int left, int top, int right, int bottom, int columns, int[] rgb) {
        int row(int y) { return (y - top) * columns; }

        boolean sameRow(int a, int b) {
            int inset = columns / 10;
            return Arrays.equals(rgb, a + inset, a + columns - inset, rgb, b + inset, b + columns - inset);
        }
    }

    static Sample sample(Pixels image, int left, int top, int right, int bottom, int windowX, int windowY) {
        int width = right - left, height = bottom - top;
        int columns = Math.min(width, COLUMNS);
        int[] rgb = new int[height * columns], block = new int[ROW_BLOCK * width];
        for (int y = 0; y < height; y += ROW_BLOCK) {
            int rows = Math.min(ROW_BLOCK, height - y);
            image.read(block, left - windowX, top - windowY + y, width, rows);
            for (int row = 0; row < rows; row++) {
                int source = row * width, destination = (y + row) * columns;
                for (int col = 0; col < columns; col++)
                    rgb[destination + col] = block[source + (2 * col + 1) * width / (2 * columns)];
            }
        }
        return new Sample(left, top, right, bottom, columns, rgb);
    }

    /** The distance the frames agree on, or the estimate's own distance when it needs no check. */
    static Integer distance(ScrollMotion.Estimate estimate, Sample before, Sample after) {
        if (estimate == null) return null;
        if (!estimate.checkPixels()) return estimate.low();
        Integer matched = matchingDistance(estimate, before, after);
        return matched != null ? matched : estimate.fallback();
    }

    private static Integer matchingDistance(ScrollMotion.Estimate estimate, Sample before, Sample after) {
        if (before == null || after == null || before.left != after.left || before.right != after.right ||
                estimate.low() <= 0 || estimate.high() > Integer.MAX_VALUE - 1 ||
                estimate.high() - estimate.low() > MAX_WINDOW) return null;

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

    // A tall message can leave fewer than two complete child nodes in the overlap.
    // Use only rows unique in both frames. The caller verifies the actual pixels at the seam.
    static Integer reverseDistance(Sample before, Sample after, int maxTravel) {
        if (before == null || after == null || before.left != after.left || before.right != after.right
                || before.top != after.top || before.bottom != after.bottom) return null;
        Map<Integer, Integer> previous = uniqueRows(before);
        Map<Integer, Integer> current = uniqueRows(after);
        int[] votes = new int[Math.min(maxTravel, before.bottom - before.top) + 1];
        Integer distance = null;
        for (var row : current.entrySet()) {
            Integer oldY = previous.get(row.getKey());
            if (oldY == null || oldY < 0 || row.getValue() < 0) continue;
            int shift = oldY - row.getValue();
            if (shift > 0 && shift < votes.length && ++votes[shift] == MIN_ROWS) {
                if (distance != null) return null;
                distance = shift;
            }
        }
        return distance;
    }

    private static Map<Integer, Integer> uniqueRows(Sample sample) {
        Map<Integer, Integer> rows = new HashMap<>();
        int inset = sample.columns / 50;
        for (int y = sample.top; y < sample.bottom; y++) {
            int start = sample.row(y);
            int hash = 1;
            for (int x = inset; x < sample.columns - inset; x++)
                hash = 31 * hash + sample.rgb[start + x];
            rows.merge(hash, y, (first, duplicate) -> -1);
        }
        return rows;
    }

    /** Moving media can cover the midpoint. Find a stable join for a single proposed distance. */
    static Integer stableSeam(Sample before, Sample after, int shift) {
        if (before == null || after == null || shift <= 0 || before.left != after.left ||
                before.right != after.right || shift >= before.bottom - before.top) return null;
        int top = Math.max(after.top, before.top - shift);
        int bottom = Math.min(after.bottom, before.bottom - shift);
        int middle = top + (bottom - top) / 2;
        int columns = after.columns;
        int first = columns / 50, last = columns - first;
        int start = top, detail = 0;
        Integer best = null;
        // Require a continuous band of matching rows, including moving detail that
        // distinguishes this shift from both neighbors. Blank backgrounds don't count.
        for (int y = top; y < bottom; y++) {
            int a = before.row(y + shift), b = after.row(y);
            if (!Arrays.equals(before.rgb, a + first, a + last, after.rgb, b + first, b + last)) {
                start = y + 1;
                detail = 0;
                continue;
            }
            if (y > top && y + 1 < bottom && y >= before.top &&
                    !before.sameRow(a, before.row(y)) &&
                    !before.sameRow(a, a - columns) && !before.sameRow(a, a + columns)) detail++;
            if (detail >= MIN_ROWS && y - start + 1 >= 2 * SEAM_MARGIN) {
                int seam = Math.max(start + SEAM_MARGIN, Math.min(middle, y + 1 - SEAM_MARGIN));
                if (best == null || Math.abs(seam - middle) < Math.abs(best - middle)) best = seam;
            }
        }
        return best;
    }

    private static boolean pinned(boolean[] rows, int y) { return y >= 0 && y < rows.length && rows[y]; }

    private static int rgbDifference(int a, int b) {
        return Math.abs((a & 255) - (b & 255))
                + Math.abs(((a >>> 8) & 255) - ((b >>> 8) & 255))
                + Math.abs(((a >>> 16) & 255) - ((b >>> 16) & 255));
    }
}
