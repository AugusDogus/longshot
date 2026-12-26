package dev.longshot.pixel;

import org.junit.Test;
import static org.junit.Assert.*;

public class FrameOverlapTest {
    @Test public void sparseReverseListNeedsUniqueRowsWithinTheSwipe() {
        var before = chat(0);
        var after = chat(892);
        assertEquals(Integer.valueOf(892), FrameOverlap.reverseDistance(before, after, 913));
        assertNull(FrameOverlap.reverseDistance(before, after, 891));
        assertNull(FrameOverlap.reverseDistance(before, before, 913));
        assertNull(FrameOverlap.reverseDistance(frame(0, 300, 0, true), frame(69, 300, 0, true), 100));
        var other = chat(500);
        System.arraycopy(other.rgb(), 0, after.rgb(), 0, after.row(400));
        assertNull(FrameOverlap.reverseDistance(before, after, 913));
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

    @Test public void usesTheChildrenWhenPixelsCannotDecide() {
        var still = frame(0, 300, 0, false);
        assertEquals(Integer.valueOf(70), FrameOverlap.distance(ScrollMotion.Estimate.between(69, 71, 70), still, still));
        assertEquals(Integer.valueOf(69),
                FrameOverlap.distance(ScrollMotion.Estimate.between(69, 71, 70), still, frame(69, 300, 0, false)));
    }

    @Test public void changingControlsOutsideAnExactSeamDoNotHideTheLastScroll() {
        var before = chat(0);
        var after = chat(624);
        // The overlap ends at 1776. A moving attachment covers the midpoint at 888.
        java.util.Arrays.fill(after.rgb(), after.row(800), after.row(1776), 0);
        assertNull(FrameOverlap.distance(ScrollMotion.Estimate.between(624, 624), before, after));
        assertEquals(Integer.valueOf(720), FrameOverlap.stableSeam(before, after, 624));
        assertNull(FrameOverlap.stableSeam(before, after, 623));
        assertNull(FrameOverlap.stableSeam(before, after, 625));
        java.util.Arrays.fill(after.rgb(), after.row(150), after.row(800), 0);
        assertNull(FrameOverlap.stableSeam(before, after, 624));
        assertNull(FrameOverlap.stableSeam(chat(0), chat(0), 624));
    }

    private static FrameOverlap.Sample chat(int offset) {
        return FrameOverlap.sample((pixels, x, y, width, height) -> {
            for (int i = 0; i < width * height; i++)
                pixels[i] = (offset + y + i / width) * 512287 + i % width;
        }, 0, 0, 180, 2400, 0, 0);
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
