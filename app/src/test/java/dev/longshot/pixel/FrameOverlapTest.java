package dev.longshot.pixel;

import org.junit.Test;
import static org.junit.Assert.*;

public class FrameOverlapTest {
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

    @Test public void usesTheChildrenWhenPixelsCannotDecide() {
        var still = frame(0, 300, 0, false);
        assertEquals(Integer.valueOf(70), FrameOverlap.distance(ScrollMotion.Estimate.between(69, 71, 70), still, still));
        assertEquals(Integer.valueOf(69),
                FrameOverlap.distance(ScrollMotion.Estimate.between(69, 71, 70), still, frame(69, 300, 0, false)));
    }

    @Test public void exactEstimatesNeedNoPixels() {
        assertEquals(Integer.valueOf(42), FrameOverlap.distance(ScrollMotion.Estimate.exact(42), null, null));
        assertNull(FrameOverlap.distance(null, null, null));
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
