package dev.longshot.pixel;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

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
}
