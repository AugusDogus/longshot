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

    Integer measure(Bitmap frame, Rect window, Rect area, ScrollMotion.Estimate estimate) {
        FrameOverlap.Sample sample = null;
        if (area != null && !area.isEmpty() && window.contains(area) &&
                window.height() == frame.getHeight() && window.width() == frame.getWidth()) {
            sample = FrameOverlap.sample((into, x, y, width, height) ->
                    frame.getPixels(into, 0, width, x, y, width, height),
                    area.left, area.top, area.right, area.bottom, window.left, window.top);
        }
        if (estimate != null && !estimate.checkPixels() && estimate.low() > 0 && previousArea != null &&
                area != null && area.bottom - previousArea.bottom != area.top - previousArea.top)
            estimate = ScrollMotion.Estimate.between(estimate.low(), estimate.low());
        Integer distance = FrameOverlap.distance(estimate, previousSample, sample);
        previousSample = sample;
        return distance;
    }

    Result add(Bitmap frame, Rect window, Rect area, Integer distance, File directory) throws IOException {
        Bitmap image = frame;
        if (window.height() != frame.getHeight() || window.width() != frame.getWidth()) {
            // The initial screenshot can still be saved. A scaled window cannot use screen-pixel offsets.
            if (output != null) return Result.RESIZED;
            image = trimPadding(frame, window.width(), window.height());
            area = null;
        }
        try {
            return append(image, window, area, distance, directory);
        } finally {
            if (image != frame) image.recycle();
        }
    }

    private Result append(Bitmap frame, Rect window, Rect area, Integer distance, File directory) throws IOException {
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
            seam = top + (bottom - top) / 2 - window.top;
            keep = output.height - height + seam + distance;
        }
        if (output == null) output = new CaptureFile(directory, frame.getWidth());
        output.append(frame, seam, keep);
        previousWindow = window;
        previousArea = area;
        return Result.ADDED;
    }

    private static Bitmap trimPadding(Bitmap frame, int width, int height) {
        int extraX = frame.getWidth() - width, extraY = frame.getHeight() - height;
        if (!frame.hasAlpha() || width <= 0 || height <= 0 ||
                extraX < 0 || extraY < 0 || extraX % 2 != 0 || extraY % 2 != 0) return frame;
        int left = extraX / 2, top = extraY / 2;
        int[] pixels = new int[frame.getWidth()];
        for (int y = 0; y < frame.getHeight(); y++) {
            frame.getPixels(pixels, 0, pixels.length, 0, y, pixels.length, 1);
            for (int x = 0; x < pixels.length; x++) {
                boolean inside = x >= left && x < left + width && y >= top && y < top + height;
                if (pixels[x] >>> 24 != (inside ? 255 : 0)) return frame;
            }
        }
        return Bitmap.createBitmap(frame, left, top, width, height);
    }

    boolean hasScrollArea() { return previousArea != null; }

    @Override public void close() {
        previousSample = null;
        if (output != null) output.close();
    }
}
