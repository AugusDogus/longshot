package dev.longshot.pixel;

import android.graphics.Bitmap;
import android.graphics.Rect;
import java.io.File;
import java.io.IOException;

final class Frames implements AutoCloseable {
    enum Result {
        ADDED(null),
        STILL("The page stopped moving. Tap Save to finish."),
        UNMEASURED("The app didn’t expose a reliable scroll distance. Save the captured portion."),
        GAP("The page moved beyond the captured area. Save the captured portion."),
        RESIZED("The captured window changed size. Save the captured portion.");
        final String message;
        Result(String message) { this.message = message; }
    }
    CaptureFile output;
    private Rect previousArea, previousWindow;
    private FrameOverlap.Sample previousSample;
    private Integer verifiedSeam;

    /** Resolves the estimate against this frame's pixels and keeps them to check the next one. */
    Integer measure(Bitmap frame, Rect window, Rect area, ScrollMotion.Estimate estimate,
                    Viewport.Evidence shift, int reverseTravel) {
        FrameOverlap.Sample sample = null;
        if (area != null && !area.isEmpty() && window.contains(area) &&
                window.height() == frame.getHeight() && window.width() == frame.getWidth()) {
            sample = FrameOverlap.sample((into, x, y, width, height) -> frame.getPixels(into, 0, width, x, y, width, height),
                    area.left, area.top, area.right, area.bottom, window.left, window.top);
        }
        // A resized scroll area moves rows on screen independently of the reported distance.
        if (estimate != null && !estimate.checkPixels() && estimate.low() > 0 && previousArea != null &&
                area != null && area.bottom - previousArea.bottom != area.top - previousArea.top)
            estimate = ScrollMotion.Estimate.between(estimate.low(), estimate.low());
        Integer distance = FrameOverlap.distance(estimate, previousSample, sample);
        verifiedSeam = null;
        if (distance == null && reverseTravel > 0 && shift != Viewport.Conflict.INSTANCE) {
            Integer movement = FrameOverlap.reverseDistance(previousSample, sample, reverseTravel);
            if (movement != null && (!(shift instanceof Viewport.Distance children)
                    || movement == children.pixels() || movement == children.otherShift()
                    || (estimate != null && movement >= estimate.low() && movement <= estimate.high()))) {
                verifiedSeam = FrameOverlap.stableSeam(previousSample, sample, movement);
                if (verifiedSeam != null) distance = movement;
            }
        }
        if (distance == null && estimate != null
                && shift instanceof Viewport.Distance children && children.exactPositions() >= 4
                && children.otherShift() == children.pixels()
                && children.pixels() >= estimate.low() && children.pixels() <= estimate.high()) {
            // The range allows for a list that drifted after its children were read. Only one
            // distance in it may have a stable join.
            for (int candidate = estimate.low(); candidate <= estimate.high(); candidate++) {
                Integer seam = FrameOverlap.stableSeam(previousSample, sample, candidate);
                if (seam == null) continue;
                if (distance != null) {
                    distance = null;
                    verifiedSeam = null;
                    break;
                }
                distance = candidate;
                verifiedSeam = seam;
            }
        }
        previousSample = sample;
        return distance;
    }

    Result add(Bitmap frame, Rect window, Rect area, Integer distance, File directory) throws IOException {
        if (window.height() != frame.getHeight() || window.width() != frame.getWidth()) {
            // The initial screenshot can still be saved. A scaled window cannot use screen-pixel offsets.
            if (output != null) return Result.RESIZED;
            area = null;
        }
        int height = frame.getHeight();
        int seam = 0, keep = 0;
        if (output != null) {
            if (!window.equals(previousWindow) || frame.getWidth() != output.width || height != previousWindow.height())
                return Result.RESIZED;
            if (distance == null || distance < 0 || area == null || previousArea == null) return Result.UNMEASURED;
            if (distance == 0) return Result.STILL;
            if (distance >= height) return Result.GAP;
            if (area.left != previousArea.left || area.right != previousArea.right) return Result.RESIZED;
            // A row at y in the new frame was at y + distance in the previous one.
            int top = Math.max(area.top, previousArea.top - distance);
            int bottom = Math.min(area.bottom, previousArea.bottom - distance);
            if (top >= bottom) return Result.GAP;
            seam = (verifiedSeam != null ? verifiedSeam : top + (bottom - top) / 2) - window.top;
            verifiedSeam = null;
            keep = output.height - height + seam + distance;
        }
        if (output == null) output = new CaptureFile(directory, frame.getWidth());
        output.append(frame, seam, keep);
        previousWindow = window;
        previousArea = area;
        return Result.ADDED;
    }

    /** Aligns a window surface whose balanced, translucent shadow extends beyond its bounds. */
    static Bitmap alignWindow(Bitmap frame, Rect window) {
        int width = window.width(), height = window.height();
        int extraX = frame.getWidth() - width, extraY = frame.getHeight() - height;
        if (extraX == 0 && extraY == 0) return frame;
        if (!frame.hasAlpha() || width <= 0 || height <= 0 ||
                extraX < 0 || extraY < 0 || extraX % 2 != 0 || extraY % 2 != 0) return frame;
        int left = extraX / 2, top = extraY / 2;
        Rect opaque = new Rect();
        int[] pixels = new int[frame.getWidth()];
        long opaquePixels = 0;
        for (int y = 0; y < frame.getHeight(); y++) {
            frame.getPixels(pixels, 0, pixels.length, 0, y, pixels.length, 1);
            int firstOpaque = -1, lastOpaque = -1;
            for (int x = 0; x < pixels.length; x++) {
                int alpha = pixels[x] >>> 24;
                if (alpha > 64 && (x < left || x >= left + width || y < top || y >= top + height)) return frame;
                if (alpha == 255) {
                    if (firstOpaque < 0) firstOpaque = x;
                    lastOpaque = x;
                    opaquePixels++;
                }
            }
            if (firstOpaque >= 0) opaque.union(firstOpaque, y, lastOpaque + 1, y + 1);
        }
        if (opaquePixels <= (long) width * height / 2 ||
                Math.abs(opaque.left + opaque.right - frame.getWidth()) > 2 ||
                Math.abs(opaque.top + opaque.bottom - frame.getHeight()) > 2) return frame;
        return Bitmap.createBitmap(frame, left, top, width, height);
    }

    boolean hasScrollArea() { return previousArea != null; }

    @Override public void close() {
        previousSample = null;
        if (output != null) output.close();
    }
}
