package dev.longshot.pixel;

import java.util.Arrays;
import java.util.HashSet;

/** Checks the overlap within the range supported by the scroll measurements or gesture. */
final class FrameOverlap {
    private static final int COLUMNS = 96, ROW_BLOCK = 16, ROW_STRIDE = 3, MIN_ROWS = 16;
    private static final int MAX_WINDOW = 8;
    private static final int HALF_EXACT_BAND = 192, EXACT_BAND = 2 * HALF_EXACT_BAND;
    private static final double MAX_ERROR = 3.0, MIN_MARGIN = 0.3, MAX_ERROR_RATIO = 0.6;

    interface Pixels {
        void read(int[] into, int x, int y, int width, int height);
    }

    record Sample(int left, int top, int right, int bottom, int columns, int[] rgb,
                  long[] rowHashes, boolean[] detailedRows) {
        int row(int y) { return (y - top) * columns; }
    }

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

    static Integer distance(ScrollMotion.Estimate estimate, Sample before, Sample after) {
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

    private static Integer exactDistance(ScrollMotion.Estimate estimate, Sample before, Sample after) {
        if (before.top != after.top || before.bottom != after.bottom) return null;
        int limit = before.bottom - before.top - EXACT_BAND;
        int winner = 0, oldStart = 0, newStart = 0;
        // Look for competing matches in either direction, including outside the swipe's travel.
        for (int shift = -limit; shift <= limit; shift++) {
            int start = (limit - Math.abs(shift)) / 2;
            int oldRow = start + Math.max(shift, 0), newRow = start + Math.max(-shift, 0);
            if (!matchingRows(before, oldRow, after, newRow) || !detailed(after, newRow) ||
                    !detailed(after, newRow + HALF_EXACT_BAND)) continue;
            if (winner != 0 || shift < estimate.low() || shift > estimate.high()) return null;
            winner = shift;
            oldStart = oldRow;
            newStart = newRow;
        }
        if (winner == 0 || repeated(before, oldStart) || repeated(after, newStart)) return null;
        int columns = before.columns;
        return Arrays.equals(before.rgb, oldStart * columns, (oldStart + EXACT_BAND) * columns,
                after.rgb, newStart * columns, (newStart + EXACT_BAND) * columns) ? winner : null;
    }

    private static boolean matchingRows(Sample a, int first, Sample b, int second) {
        return Arrays.equals(a.rowHashes, first, first + EXACT_BAND, b.rowHashes, second, second + EXACT_BAND);
    }

    private static boolean repeated(Sample sample, int start) {
        for (int row = 0; row <= sample.rowHashes.length - EXACT_BAND; row++) {
            if (row != start && matchingRows(sample, start, sample, row)) return true;
        }
        return false;
    }

    private static boolean detailed(Sample sample, int start) {
        var distinct = new HashSet<Long>();
        for (int row = start; row < start + HALF_EXACT_BAND; row++) {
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
