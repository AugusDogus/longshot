package dev.longshot.pixel;

import org.junit.Test;
import static org.junit.Assert.*;

public class FrameOverlapTest {
    @Test public void shortWebViewportFindsTheMovingBandBelowPinnedChromeAndBesideTheScrollbar() {
        var before = shortWebFrame(0);
        var after = shortWebFrame(224);
        var result = FrameOverlap.alignWeb(ScrollMotion.Estimate.between(219, 224), before, after);
        assertEquals(new FrameOverlap.Alignment(224, 212), result);
        assertNull(FrameOverlap.alignWeb(ScrollMotion.Estimate.between(216, 220), before, after));
    }

    private static FrameOverlap.Sample shortWebFrame(int offset) {
        return FrameOverlap.sampleWeb((out, x, y, width, height) -> {
            for (int row = 0; row < height; row++) {
                int screenRow = y + row;
                int contentRow = screenRow < 144 ? -screenRow : screenRow + offset;
                for (int col = 0; col < width; col++) {
                    int screenCol = x + col;
                    out[row * width + col] = screenCol >= 995 ? offset :
                            0xff000000 | ((contentRow * 512287 + screenCol * 136289) & 0xffffff);
                }
            }
        }, 0, 0, 1000, 649, 0, 0);
    }
    @Test public void closeDisagreementCanResolveToEitherSourceWithPinnedRows() {
        var estimate = ScrollMotion.Estimate.between(69, 71);
        var first = frame(0, 300, 0, false);
        assertEquals(Integer.valueOf(69), FrameOverlap.distance(estimate, first, frame(69, 300, 0, false)));
        assertEquals(Integer.valueOf(71), FrameOverlap.distance(estimate, first, frame(71, 300, 0, false)));
        assertNull(FrameOverlap.distance(estimate, first, frame(72, 300, 0, false)));
        assertNull(FrameOverlap.distance(estimate, first, frame(100, 300, 0, false)));
    }

    @Test public void confirmsOnlyTheChildDistanceAndHandlesViewportGrowth() {
        var before = frame(0, 270, 0, false);
        var after = frame(70, 300, 0, false);
        assertEquals(Integer.valueOf(70), FrameOverlap.distance(ScrollMotion.Estimate.between(70, 70), before, after));
        assertNull(FrameOverlap.distance(ScrollMotion.Estimate.between(69, 69), before, after));
        assertNull(FrameOverlap.distance(ScrollMotion.Estimate.between(70, 70), before, frame(70, 300, 3, false)));
    }

    @Test public void stillAndRepeatingContentCannotResolveTheDisagreement() {
        var estimate = ScrollMotion.Estimate.between(69, 71);
        var still = frame(0, 300, 0, false);
        assertNull(FrameOverlap.distance(estimate, still, still));
        assertNull(FrameOverlap.distance(estimate, frame(0, 300, 0, true), frame(69, 300, 0, true)));
    }

    @Test public void virtualOffsetRequiresUniqueForwardMovementWithinTheSwipe() {
        var before = detailedFrame(0, false);
        var after = detailedFrame(180, false);
        var estimate = ScrollMotion.Estimate.estimated(1, 200);
        assertEquals(Integer.valueOf(180), FrameOverlap.distance(estimate, before, after));
        assertNull(FrameOverlap.distance(ScrollMotion.Estimate.estimated(1, 179), before, after));
        assertNull(FrameOverlap.distance(estimate, after, before));
        assertNull(FrameOverlap.distance(estimate, before, before));
        assertNull(FrameOverlap.distance(estimate, detailedFrame(0, true), detailedFrame(180, true)));
    }

    @Test public void gestureOnlyCaptureStopsOnStillContentAndVerifiesForwardMovement() {
        var oldFrame = detailedFrame(0, false);
        var newFrame = detailedFrame(180, false);
        var estimate = ScrollMotion.Estimate.gesture(200);
        assertEquals(Integer.valueOf(180), FrameOverlap.distance(estimate, oldFrame, newFrame));
        assertEquals(Integer.valueOf(0), FrameOverlap.distance(estimate, newFrame, newFrame));
        assertNull(FrameOverlap.distance(estimate, newFrame, oldFrame));
        assertNull(FrameOverlap.distance(ScrollMotion.Estimate.gesture(179), oldFrame, newFrame));
        assertNull(FrameOverlap.distance(estimate, detailedFrame(0, true), detailedFrame(181, true)));
    }

    @Test public void gestureOnlyCaptureCanJoinBelowChangingContent() {
        var before = detailedFrame(0, false);
        var after = detailedFrame(180, false, 0, 200);
        assertNull(FrameOverlap.distance(ScrollMotion.Estimate.estimated(1, 200), before, after));
        var alignment = FrameOverlap.align(ScrollMotion.Estimate.gesture(200), before, after);
        assertEquals(new FrameOverlap.Alignment(180, 392), alignment);
    }

    @Test public void gestureOnlyCaptureCanJoinWithAnIsolatedChangeAwayFromTheSeam() {
        var before = detailedFrame(0, false);
        var gesture = ScrollMotion.Estimate.gesture(200);
        assertEquals(new FrameOverlap.Alignment(180, 379),
                FrameOverlap.align(gesture, before, detailedFrame(180, false, 250, 251)));
        assertNull(FrameOverlap.align(gesture, before, detailedFrame(180, false, 250, 259)));
        assertNull(FrameOverlap.align(gesture, before, detailedFrame(180, false, 317, 318)));
    }

    @Test public void pixelOverlapMeasuresAgainstScreenCoordinatesAsTheViewportMoves() {
        var before = detailedFrame(0, false, 0, 0, 0, 800);
        var after = detailedFrame(180, false, 0, 0, 2, 790);
        var estimate = ScrollMotion.Estimate.gesture(200);
        assertEquals(new FrameOverlap.Alignment(180, 311), FrameOverlap.align(estimate, before, after));
        assertEquals(Integer.valueOf(0), FrameOverlap.distance(estimate, before, detailedFrame(0, false, 0, 0, 2, 790)));
        assertNull(FrameOverlap.distance(ScrollMotion.Estimate.gesture(179), before, after));
    }

    private static FrameOverlap.Sample detailedFrame(int shift, boolean repeating) {
        return detailedFrame(shift, repeating, 0, 0);
    }

    private static FrameOverlap.Sample detailedFrame(int shift, boolean repeating, int changeStart, int changeEnd) {
        return detailedFrame(shift, repeating, changeStart, changeEnd, 0, 800);
    }

    private static FrameOverlap.Sample detailedFrame(int shift, boolean repeating, int changeStart, int changeEnd,
                                                     int top, int bottom) {
        return FrameOverlap.sample((into, x, y, width, height) -> {
            for (int row = 0; row < height; row++) {
                int contentRow = y + row + shift;
                if (y + row >= changeStart && y + row < changeEnd) contentRow += 1000;
                if (repeating) contentRow %= 30;
                for (int column = 0; column < width; column++)
                    into[row * width + column] = 0xff000000 | ((contentRow * 512287 + column * 136289) & 0xffffff);
            }
        }, 0, top, 180, bottom, 0, 0);
    }

    private static FrameOverlap.Sample frame(int shift, int bottom, int left, boolean repeating) {
        return FrameOverlap.sample((into, x, y, width, height) -> {
            for (int row = 0; row < height; row++) {
                int screenY = y + row;
                int textY = screenY < 24 || screenY >= 250 ? screenY : screenY + shift;
                if (repeating) textY %= 2;
                for (int col = 0; col < width; col++)
                    into[row * width + col] = 0xff000000 | ((textY * 512287 + col * 136289) & 0xffffff);
            }
        }, left, 0, left + 180, bottom, 0, 0);
    }
}
