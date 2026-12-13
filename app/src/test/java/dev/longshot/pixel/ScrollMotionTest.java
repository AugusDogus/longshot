package dev.longshot.pixel;

import org.junit.Test;
import static org.junit.Assert.*;

public class ScrollMotionTest {
    private static Viewport.Distance children(int shift) { return new Viewport.Distance(shift, 2, shift); }
    private static Viewport.Distance strongChildren(int shift) { return new Viewport.Distance(shift, 4, shift); }

    @Test public void verifiesMovingVirtualRangeWithinTheInjectedSwipe() {
        var motion = new ScrollMotion(2.625f);
        motion.record(-1, -1, 272, 372);
        assertEquals(Integer.valueOf(100), motion.remaining());
        assertNull(motion.distance(Viewport.Missing.INSTANCE, 0, 913));
        motion.record(-1, -1, 898, 998);
        assertNull(motion.remaining());
        assertEquals(ScrollMotion.Estimate.estimated(1, 913),
                motion.distance(Viewport.Missing.INSTANCE, 0, 913));
        assertEquals(ScrollMotion.Estimate.estimated(892, 892),
                motion.distance(children(892), 0, 913));
        assertNull(motion.distance(children(960), 0, 913));
        assertNull(motion.distance(Viewport.Missing.INSTANCE, 2, 913));
        assertNull(motion.distance(children(660), 315, 686));
        assertEquals(ScrollMotion.Estimate.between(660, 660),
                motion.distance(strongChildren(660), 315, 686));
        assertEquals(ScrollMotion.Estimate.between(784, 784),
                motion.distance(strongChildren(784), 0, 805));
        motion.checkpoint();
        motion.record(-1, -1, 1100, 1100);
        assertTrue(motion.atReportedBottom());
        assertEquals(ScrollMotion.Estimate.estimated(1, 913),
                motion.distance(Viewport.Missing.INSTANCE, 0, 913));
        motion.record(5, -1, 1102, 1102);
        assertNull(motion.distance(Viewport.Missing.INSTANCE, 0, 913));
    }

    @Test public void confirmsAFirstNativeSwipeWhenConsumedDeltasWereDuplicated() {
        var motion = new ScrollMotion(2.625f);
        motion.record(0, 263, 263, 4700);
        motion.record(0, 526, 791, 4700);
        motion.record(0, 208, 896, 4700);
        assertEquals(ScrollMotion.Estimate.between(896, 896), motion.distance(strongChildren(896), false));
        assertNull(motion.distance(children(896), false));
        assertNull(motion.distance(strongChildren(850), false));

        var dialog = new ScrollMotion(2.625f);
        dialog.record(0, 253, 253, 3009);
        dialog.record(0, 485, 738, 3009);
        dialog.record(0, -41, 718, 3009);
        assertEquals(ScrollMotion.Estimate.between(718, 718), dialog.distance(strongChildren(718), false));
        assertNull(dialog.distance(strongChildren(697), false));

        var keyboard = new ScrollMotion(2.625f);
        keyboard.record(0, 152, 152, 5645);
        keyboard.record(0, 280, 432, 5645);
        keyboard.record(0, -15, 425, 5645);
        assertEquals(ScrollMotion.Estimate.between(425, 425),
                keyboard.distance(new Viewport.Distance(425, 3, 425), false));
    }

    @Test public void verifiesAWebOffsetWhenTheViewportOriginDriftsByARoundingPixel() {
        var motion = new ScrollMotion(2.625f);
        assertTrue(motion.rebase(1428, 2425));
        motion.record(-1, -1, 2133, 2425);
        assertEquals(ScrollMotion.Estimate.between(702, 710),
                motion.distance(Viewport.Missing.INSTANCE, 2, 724));
        assertNull(motion.distance(Viewport.Missing.INSTANCE, 4, 724));
    }

    @Test public void webConflictRecoveryRequiresTheDocumentOffsetAndAPixelCheck() {
        var motion = new ScrollMotion(2.225f);
        motion.record(-1, -1, 716, 2564);
        motion.checkpoint();
        motion.recordOtherScroller(true, false, 191);
        motion.record(-1, -1, 1422, 2564);
        assertEquals(ScrollMotion.Estimate.between(706, 708),
                motion.verifyWebDistance(new Viewport.Distance(708, 4, 707), 726));
        assertNull(motion.verifyWebDistance(children(690), 726));
        assertNull(motion.verifyWebDistance(children(708), 700));
        motion.recordOtherScroller(false, true, 4);
        assertNull(motion.verifyWebDistance(children(708), 726));
    }

    @Test public void checksRoundedChildPositionsWhenTheWebViewportMovesByTwoPixels() {
        var motion = new ScrollMotion(2.625f);
        motion.recordOtherScroller(true, false, 3);
        motion.record(-1, -1, 3003, 3003);
        assertEquals(ScrollMotion.Estimate.between(1, 6), motion.distance(children(3), -2, 26));
    }

    @Test public void checksTheInitialOffsetWhenOnlyAFewPixelsCouldHaveGoneUnreported() {
        var motion = new ScrollMotion(2.625f);
        motion.record(-1, -1, 4, 3003);
        motion.recordOtherScroller(true, false);
        motion.record(-1, -1, 705, 3003);
        assertEquals(ScrollMotion.Estimate.between(701, 705),
                motion.distance(Viewport.Missing.INSTANCE, 0, 726));
        assertNull(motion.distance(Viewport.Missing.INSTANCE, 0, 700));
        motion.record(-1, -1, 705, 3100);
        assertNull(motion.distance(Viewport.Missing.INSTANCE, 0, 726));
    }

    @Test public void separatesOffsetFreeHostReportsFromAnotherScrollRange() {
        var motion = new ScrollMotion();
        motion.record(-1, -1, 101, 100);
        assertTrue(motion.atReportedBottom());
        assertFalse(motion.hostReportedOffsetFreeMotion());
        motion.recordOtherScroller(true, false);
        assertTrue(motion.hostReportedOffsetFreeMotion());
        motion.recordOtherScroller(true, true);
        assertFalse(motion.hostReportedOffsetFreeMotion());
    }

    @Test public void requiresTheHostDeltaToAgreeBeforeCheckingADocumentWithoutABaseline() {
        var motion = new ScrollMotion(2.625f);
        motion.record(-1, -1, 25, 3003);
        motion.recordOtherScroller(true, false, 208);
        motion.recordOtherScroller(true, false, 489);
        motion.record(-1, -1, 698, 3003);
        assertEquals(ScrollMotion.Estimate.between(694, 700),
                motion.distance(Viewport.Missing.INSTANCE, 0, 726));
        motion.recordOtherScroller(true, true, 12);
        assertNull(motion.distance(Viewport.Missing.INSTANCE, 0, 726));
    }

    @Test public void refusesAnIndependentScrollEvenWhenTheTargetMoves() {
        var motion = new ScrollMotion();
        motion.record(0, 50, 50, 500);
        int revision = motion.revision;
        motion.recordOtherScroller(false, true);
        assertTrue(motion.otherScroller());
        assertEquals(revision + 1, motion.revision);
        assertEquals(Integer.valueOf(450), motion.remaining());
        assertNull(motion.distance(children(50), false));
        assertNull(motion.distance(children(70), true));
        motion.checkpoint();
        assertFalse(motion.otherScroller());
        assertEquals(ScrollMotion.Estimate.exact(50), motion.distance(children(50), false));
    }

    @Test public void collapsingParentRequiresMeasuredChildrenAndAMovingListOrigin() {
        var motion = new ScrollMotion();
        motion.record(0, 50, -1, -1);
        motion.recordOtherScroller(true, true);
        assertFalse(motion.otherScroller());
        assertEquals(ScrollMotion.Estimate.exact(120), motion.distance(children(120), true));
        assertNull(motion.distance(Viewport.Missing.INSTANCE, true));
        assertNull(motion.distance(children(50), false));
    }

    @Test public void preservesTheChromeStickyPageWithOffsetFreeReportsFromItsHost() {
        // Controlled sticky-header trace, first step. Host deltas never enter the distance.
        var motion = new ScrollMotion(2.625f);
        motion.record(-1, -1, 6, 3099);
        motion.recordOtherScroller(true, false);
        motion.record(-1, -1, 395, 3099);
        motion.recordOtherScroller(true, false);
        motion.record(-1, -1, 761, 3099);
        motion.recordOtherScroller(true, false);
        motion.record(-1, -1, 762, 3099);
        motion.recordOtherScroller(true, false);
        assertEquals(ScrollMotion.Estimate.between(758, 764), motion.distance(children(761), false));
        assertNull(motion.distance(Viewport.Missing.INSTANCE, false));
        motion.recordOtherScroller(true, true);
        assertNull(motion.distance(children(761), false));
    }
    @Test public void usesOnlyAReportedPositiveRangeForTheCurrentFrame() {
        ScrollMotion s = new ScrollMotion();
        s.record(0, 2, 0, 0);
        assertFalse(s.atReportedBottom());
        s.record(0, 2, 198, 200);
        assertFalse(s.atReportedBottom());
        s.record(0, 2, 200, 200);
        assertTrue(s.atReportedBottom());
        s.checkpoint();
        assertFalse(s.atReportedBottom());
    }

    @Test public void usesTwoAgreeingPositionsWhenEventsMissPartOfAScroll() {
        ScrollMotion s = new ScrollMotion();
        s.record(0, 0, 300, 0);
        s.checkpoint();
        s.record(0, 48, 400, 0);
        assertEquals(ScrollMotion.Estimate.exact(100), s.distance(children(100), false));
        assertNull(s.distance(children(75), false));
    }

    @Test public void sumsConsumedDistanceWithConstantListOffset() {
        ScrollMotion s = new ScrollMotion();
        s.record(0, 45, 0, 0); s.record(0, 17, 0, 0);
        assertEquals(ScrollMotion.Estimate.exact(62), s.distance(Viewport.Missing.INSTANCE, false));
        s.checkpoint(); s.record(0, 6, 0, 0);
        assertEquals(ScrollMotion.Estimate.exact(6), s.distance(children(6), false));
    }
    @Test public void absoluteOffsetsRequireTwoObservations() {
        ScrollMotion s = new ScrollMotion();
        s.record(-1, -1, 1350, 0);
        assertNull(s.distance(Viewport.Missing.INSTANCE, false));
        s.checkpoint(); s.record(-1, -1, 1550, 0);
        assertEquals(ScrollMotion.Estimate.exact(200), s.distance(Viewport.Missing.INSTANCE, false));
    }
    @Test public void usesChildPositionsWhenEventsLackDistance() {
        ScrollMotion s = new ScrollMotion();
        s.record(-1, -1, 0, 0);
        assertEquals(ScrollMotion.Estimate.exact(158), s.distance(children(158), false));
    }
    @Test public void closeAbsoluteAndChildEvidenceRequiresPixelResolution() {
        ScrollMotion s = new ScrollMotion();
        s.record(-1, -1, 960, 0);
        s.checkpoint();
        s.record(-1, -1, 1621, 0);
        assertEquals(ScrollMotion.Estimate.between(660, 661), s.distance(children(660), false));
        assertEquals(ScrollMotion.Estimate.between(661, 662), s.distance(children(662), false));
        assertNull(s.distance(children(659), false));
    }
    @Test public void fractionalDensityAllowsOneCssPixelBetweenOffsetAndChildren() {
        ScrollMotion s = new ScrollMotion(2.225f);
        s.record(-1, -1, 4768, 0);
        s.checkpoint();
        s.record(-1, -1, 5536, 0);
        assertEquals(ScrollMotion.Estimate.between(768, 770), s.distance(children(770), false));
        assertEquals(ScrollMotion.Estimate.between(768, 771), s.distance(children(771), false));
        assertNull(s.distance(children(772), false));
    }
    @Test public void lateChromeOffsetLocatesTheFrameBeforeTheNextSwipe() {
        ScrollMotion s = new ScrollMotion();
        s.record(-1, -1, 43, 2424);
        assertEquals(ScrollMotion.Estimate.between(758, 760), s.distance(children(759), false));
        s.checkpoint(759);
        assertTrue(s.rebase(760, 2424));
        s.record(-1, -1, 1250, 2424);
        assertEquals(ScrollMotion.Estimate.exact(490), s.distance(children(490), false));
    }
    @Test public void offsetThatContradictsTheMeasuredFrameStillCountsAsMotion() {
        ScrollMotion s = new ScrollMotion();
        s.record(-1, -1, 0, 0);
        s.checkpoint();
        s.record(-1, -1, 700, 0);
        s.checkpoint(700);
        assertTrue(s.rebase(701, 0));
        assertFalse(s.rebase(900, 0));
        s.record(-1, -1, 900, 0);
        assertFalse(s.rebase(1000, 0));
        assertEquals(ScrollMotion.Estimate.exact(199), s.distance(Viewport.Missing.INSTANCE, false));
    }
    @Test public void remainingUsesTheLatestReportedRange() {
        ScrollMotion s = new ScrollMotion();
        assertNull(s.remaining());
        s.record(0, 40, 40, 0);
        assertNull(s.remaining());
        s.record(-1, -1, 1526, 2032);
        assertEquals(Integer.valueOf(506), s.remaining());
        s.checkpoint(506);
        assertEquals(Integer.valueOf(506), s.remaining());
        s.record(-1, -1, 2040, 2032);
        assertEquals(Integer.valueOf(0), s.remaining());
    }
    @Test public void movingViewportRequiresScreenCoordinates() {
        ScrollMotion s = new ScrollMotion();
        s.record(0, 50, 150, 0);
        assertNull(s.distance(Viewport.Missing.INSTANCE, true));
        assertEquals(ScrollMotion.Estimate.exact(80), s.distance(children(80), true));
        assertNull(s.distance(Viewport.Conflict.INSTANCE, false));
    }
    @Test public void declinesConflictingOrHorizontalMotion() {
        ScrollMotion s = new ScrollMotion();
        s.record(0, 45, 350, 0);
        assertNull(s.distance(children(50), false));
        s.checkpoint(); s.record(0, 45, 500, 0);
        assertNull(s.distance(Viewport.Missing.INSTANCE, false));
        s.checkpoint(); s.record(12, 20, 520, 0);
        assertNull(s.distance(children(20), false));
    }

    @Test public void incompleteDeltasNeedStrongExactGeometryAndPixels() {
        ScrollMotion s = new ScrollMotion(2.625f);
        s.record(0, 0, 0, 0);
        assertNull(s.distance(children(620), false));
        assertEquals(ScrollMotion.Estimate.between(620, 620), s.distance(strongChildren(620), false));
        s.checkpoint();
        s.record(0, 287, 0, 0);
        s.record(0, 142, 0, 0);
        s.record(0, 1, 0, 0);
        assertEquals(ScrollMotion.Estimate.between(840, 840), s.distance(strongChildren(840), false));
        assertNull(s.distance(new Viewport.Distance(840, 4, 841), false));
        assertNull(s.distance(strongChildren(400), false));
        s.record(0, -20, 0, 0);
        assertNull(s.distance(strongChildren(840), false));
    }

    @Test public void jumpingOffsetsCanBeOverruledOnlyWithStrongGeometryAndPixels() {
        ScrollMotion s = new ScrollMotion(2.625f);
        assertTrue(s.rebase(2319, 2419));
        s.record(0, 37, 2358, 2458);
        s.record(0, -1, 2030, 2130);
        assertNull(s.distance(children(101), false));
        assertEquals(ScrollMotion.Estimate.between(101, 101), s.distance(strongChildren(101), false));
        s.checkpoint();
        s.record(0, -1, 2131, 2130);
        assertNull(s.distance(strongChildren(500), false));
        s.checkpoint();
        s.record(0, -1, 2525, 2625);
        assertEquals(ScrollMotion.Estimate.between(101, 101), s.distance(strongChildren(101), false));
    }

    @Test public void checkpointCanConfirmTheResolvedDistanceAfterNewEventsArrive() {
        ScrollMotion s = new ScrollMotion();
        assertTrue(s.rebase(200, 1000));
        s.record(0, -1, 398, 1000);
        s.checkpoint();
        s.confirmDistance(200);
        assertFalse(s.rebase(398, 1000));
        assertTrue(s.rebase(401, 1000));
        s.record(0, -1, 700, 1000);
        s.checkpoint();
        s.record(0, 40, 740, 1000);
        s.confirmDistance(299);
        assertEquals(ScrollMotion.Estimate.exact(40), s.distance(Viewport.Missing.INSTANCE, false));
    }

    @Test public void reversedListsNeverProduceAForwardDistance() {
        ScrollMotion s = new ScrollMotion();
        s.record(-1, -1, 2000, 2000);
        s.checkpoint(); s.record(0, -300, 1700, 2000);
        assertNull(s.distance(Viewport.Missing.INSTANCE, false));
        s.checkpoint(); s.record(-1, -1, 1700, 2000);
        assertNull(s.distance(Viewport.Missing.INSTANCE, false));
        s.checkpoint(); s.record(0, -300, 1700, 2000);
        assertNull(s.distance(children(300), false));
        s.checkpoint(); s.record(0, 200, 1900, 2000);
        assertEquals(ScrollMotion.Estimate.exact(200), s.distance(Viewport.Missing.INSTANCE, false));
    }
    @Test public void deltasAndOffsetsThatBothArriveMustAgree() {
        ScrollMotion s = new ScrollMotion();
        s.record(-1, -1, 0, 3000);
        s.checkpoint(); s.record(0, 120, 120, 3000); s.record(0, 80, 200, 3000);
        assertEquals(ScrollMotion.Estimate.exact(200), s.distance(Viewport.Missing.INSTANCE, false));
        ScrollMotion apart = atOffset(0, 3000);
        apart.record(0, 150, 200, 3000);
        assertNull(apart.distance(Viewport.Missing.INSTANCE, false));
        assertEquals(ScrollMotion.Estimate.between(200, 201), apart.distance(children(201), false));
        assertNull(apart.distance(children(150), false));
    }
    /** A motion whose last frame was taken at {@code y}, as after a measured step. */
    private static ScrollMotion atOffset(int y, int maxY) {
        ScrollMotion s = new ScrollMotion();
        s.record(-1, -1, y, maxY);
        s.checkpoint(); s.record(-1, -1, y, maxY);
        s.checkpoint(0);
        return s;
    }
    @Test public void oneEventWithoutADeltaLeavesTheOffsetsToMeasure() {
        ScrollMotion s = new ScrollMotion();
        s.record(-1, -1, 0, 3000);
        s.checkpoint(); s.record(0, 100, 100, 3000); s.record(-1, -1, 200, 3000);
        assertEquals(ScrollMotion.Estimate.exact(200), s.distance(Viewport.Missing.INSTANCE, false));
    }
    @Test public void offsetResetToZeroMidCaptureIsNotReadAsScrolling() {
        ScrollMotion s = atOffset(5000, 9000);
        assertFalse(s.rebase(0, 9000));
        s.record(-1, -1, 0, 9000);
        assertNull(s.distance(Viewport.Missing.INSTANCE, false));
        // The same reset, when the view also reports a delta for it.
        ScrollMotion deltas = atOffset(5000, 9000);
        deltas.record(0, 0, 0, 9000); deltas.record(0, 100, 100, 9000);
        assertNull(deltas.distance(Viewport.Missing.INSTANCE, false));
        assertNull(deltas.distance(children(100), false));
    }
    @Test public void aGrowingRangeEndsTheReportedBottomUntilMoreContentLoads() {
        ScrollMotion s = new ScrollMotion();
        s.record(-1, -1, 2000, 2000);
        assertTrue(s.atReportedBottom());
        assertEquals(Integer.valueOf(0), s.remaining());
        s.record(-1, -1, 2000, 5000);
        assertFalse(s.atReportedBottom());
        assertEquals(Integer.valueOf(3000), s.remaining());
    }
    @Test public void aShrinkingRangeNeverLeavesANegativeDistanceToScroll() {
        ScrollMotion s = new ScrollMotion();
        s.record(-1, -1, 1500, 2000);
        assertEquals(Integer.valueOf(500), s.remaining());
        s.record(-1, -1, 1200, 1200);
        assertEquals(Integer.valueOf(0), s.remaining());
        assertTrue(s.atReportedBottom());
    }
    @Test public void oneCssPixelOfRoundingIsAllowedAtEveryDisplaySize() {
        float[] densities = {1f, 2.225f, 2.625f, 3.5f};
        int[] allowed = {1, 3, 3, 4};
        for (int i = 0; i < densities.length; i++) {
            String size = "density " + densities[i];
            ScrollMotion s = new ScrollMotion(densities[i]);
            s.record(-1, -1, 4768, 0);
            s.checkpoint();
            s.record(-1, -1, 4768 + 768, 0);
            assertEquals(size, ScrollMotion.Estimate.between(768, 768 + allowed[i]), s.distance(children(768 + allowed[i]), false));
            assertNull(size, s.distance(children(768 + allowed[i] + 1), false));
            s.checkpoint(768 + allowed[i]);
            assertTrue(size, s.rebase(4768 + 768, 0));
            assertFalse(size, s.rebase(4768 + 768 + allowed[i] + 1, 0));
        }
    }
    @Test public void childrenThatMoveWhileTheOffsetStaysStillStopTheCapture() {
        ScrollMotion s = new ScrollMotion();
        s.record(-1, -1, 800, 2000);
        s.checkpoint(); s.record(0, 0, 800, 2000); s.record(0, 0, 800, 2000);
        assertNull(s.distance(children(120), false));
        // With no scroll event at all, the children alone give the shift on screen.
        ScrollMotion quiet = new ScrollMotion();
        assertEquals(ScrollMotion.Estimate.exact(120), quiet.distance(children(120), false));
    }
}
