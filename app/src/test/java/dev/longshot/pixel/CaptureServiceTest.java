package dev.longshot.pixel;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class CaptureServiceTest {
    @Test public void waitsForStretchAfterAnUnboundedSwipeReachesTheEnd() {
        long deadline = CaptureService.overscrollSettleDeadline(null, 1000);
        assertEquals(418, CaptureService.overscrollSettleDelay(true, deadline, 1032));
        assertEquals(250, CaptureService.overscrollSettleDelay(true, deadline, 1200));
        assertEquals(0, CaptureService.overscrollSettleDelay(true, deadline, 1450));
        assertEquals(0, CaptureService.overscrollSettleDelay(true, deadline, 1500));
    }

    @Test public void skipsStretchWaitWhileTheListCanStillScroll() {
        long deadline = CaptureService.overscrollSettleDeadline(null, 1000);
        assertEquals(0, CaptureService.overscrollSettleDelay(false, deadline, 1032));
    }

    @Test public void skipsStretchWaitWhenTheSwipeUsesAReportedRange() {
        long deadline = CaptureService.overscrollSettleDeadline(170, 1000);
        assertEquals(0, CaptureService.overscrollSettleDelay(true, deadline, 1032));
    }

    @Test public void skipsStretchWaitBeforeAnySwipe() {
        assertEquals(0, CaptureService.overscrollSettleDelay(true, 0, 1000));
    }
}
