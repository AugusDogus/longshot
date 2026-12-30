package dev.longshot.pixel;

import android.graphics.Rect;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class CaptureServiceTest {
    @Test public void waitsForStretchAfterAnUnboundedSwipeReachesTheEnd() {
        long deadline = CaptureService.overscrollSettleDeadline(true, 1000);
        assertEquals(418, CaptureService.overscrollSettleDelay(true, deadline, 1032));
        assertEquals(250, CaptureService.overscrollSettleDelay(true, deadline, 1200));
        assertEquals(0, CaptureService.overscrollSettleDelay(true, deadline, 1450));
        assertEquals(0, CaptureService.overscrollSettleDelay(true, deadline, 1500));
    }

    @Test public void skipsStretchWaitWhileTheListCanStillScroll() {
        long deadline = CaptureService.overscrollSettleDeadline(true, 1000);
        assertEquals(0, CaptureService.overscrollSettleDelay(false, deadline, 1032));
    }

    @Test public void skipsStretchWaitWhenTheSwipeCannotReachTheReportedEnd() {
        long deadline = CaptureService.overscrollSettleDeadline(false, 1000);
        assertEquals(0, CaptureService.overscrollSettleDelay(true, deadline, 1032));
    }

    @Test public void skipsStretchWaitBeforeAnySwipe() {
        assertEquals(0, CaptureService.overscrollSettleDelay(true, 0, 1000));
    }

    @Test public void measuresAgainWhenACreepingListsChildrenDisagree() {
        // X's post screen, read while its list crept its last few pixels.
        var bounds = new Rect(0, 0, 1344, 2992);
        var before = new Viewport(bounds, Map.of(row("a"), 1500, row("b"), 1700, row("c"), 1900, row("d"), 2100, row("e"), 2300, row("f"), 2500));
        var creeping = new Viewport(bounds, Map.of(row("a"), 405, row("b"), 605, row("c"), 802, row("d"), 1002, row("e"), 1200, row("f"), 1400));
        var settled = new Viewport(bounds, Map.of(row("a"), 400, row("b"), 600, row("c"), 800, row("d"), 1000, row("e"), 1200, row("f"), 1400));
        var motion = new ScrollMotion(3);
        motion.record(-1, -1, 384, 484);
        motion.record(-1, -1, 757, 857);

        var smeared = before.childDistance(creeping);
        assertEquals(Viewport.Conflict.INSTANCE, smeared);
        assertEquals(50, CaptureService.remeasureDelay(smeared, motion.distance(smeared, 0, 1140), false, false));

        var agreed = before.childDistance(settled);
        var estimate = motion.distance(agreed, 0, 1140);
        assertEquals(Integer.valueOf(1100), estimate.fallback());
        assertEquals(0, CaptureService.remeasureDelay(agreed, estimate, false, false));
    }

    @Test public void aSwipeIsLostOnlyWhenMostChildrenStayedExactlyInPlace() {
        var bounds = new Rect(0, 0, 1344, 2992);
        var before = new Viewport(bounds, Map.of(row("a"), 500, row("b"), 700, row("c"), 900));
        assertTrue(before.unmoved(before));
        assertTrue(before.unmoved(new Viewport(bounds, Map.of(row("a"), 500, row("b"), 700))));
        assertFalse(before.unmoved(new Viewport(bounds, Map.of(row("a"), 500, row("b"), 699, row("c"), 899))));
        // A pinned header alone says nothing about the list below it.
        assertFalse(before.unmoved(new Viewport(bounds, Map.of(row("a"), 500))));
        assertFalse(before.unmoved(new Viewport(new Rect(0, 90, 1344, 2992), before.tops())));
    }

    @Test public void waitsLongerForReportsThanForChildren() {
        var children = new Viewport.Distance(900, 4, 900);
        assertEquals(200, CaptureService.remeasureDelay(Viewport.Missing.INSTANCE, null, false, false));
        assertEquals(200, CaptureService.remeasureDelay(children, null, false, false));
        assertEquals(200, CaptureService.remeasureDelay(Viewport.Conflict.INSTANCE, null, true, false));
        var pixelCheck = ScrollMotion.Estimate.between(900, 900);
        assertEquals(200, CaptureService.remeasureDelay(children, pixelCheck, true, false));
        assertEquals(0, CaptureService.remeasureDelay(children, pixelCheck, false, false));
        assertEquals(0, CaptureService.remeasureDelay(children, ScrollMotion.Estimate.exact(900), true, false));
    }

    @Test public void swipesSlowDownBeforeTheyStopAndCoverTheirWholeLength() {
        for (int length : new int[] {1, 40, 300, 1137}) {
            var legs = CaptureService.swipeLegs(length);
            assertEquals(length + 1, legs.stream().mapToInt(CaptureService.Leg::pixels).sum());
            for (int i = 1; i < legs.size(); i++) {
                var faster = legs.get(i - 1);
                var slower = legs.get(i);
                if (length >= 300) assertTrue(slower.pixels() * faster.millis() < faster.pixels() * slower.millis());
            }
        }
    }

    @Test public void leavesAReverseListsTallMessagesToThePixels() {
        assertEquals(0, CaptureService.remeasureDelay(Viewport.Missing.INSTANCE, null, false, true));
        assertEquals(50, CaptureService.remeasureDelay(Viewport.Conflict.INSTANCE, null, false, true));
    }

    private static Viewport.Anchor row(String label) {
        return new Viewport.Anchor(null, label, null, 0, 1344, 100);
    }
}
