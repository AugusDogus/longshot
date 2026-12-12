package dev.longshot.pixel;

import android.graphics.PointF;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class TargetTest {
    private static AccessibilityNodeInfo scrollable(AccessibilityNodeInfo.AccessibilityAction... actions) {
        var node = new AccessibilityNodeInfo();
        node.setScrollable(true);
        for (var action : actions) node.addAction(action);
        return node;
    }

    private static boolean canContinue(AccessibilityNodeInfo node) {
        return Target.verticalScroll(node) == Target.VerticalScroll.MORE;
    }

    @Test public void moreFollowsVerticalDirectionAtTheTopMiddleAndBottom() {
        assertTrue(canContinue(scrollable(ACTION_SCROLL_DOWN)));
        assertTrue(canContinue(scrollable(ACTION_SCROLL_UP, ACTION_SCROLL_DOWN)));
        assertFalse(canContinue(scrollable(ACTION_SCROLL_UP, ACTION_SCROLL_RIGHT, ACTION_SCROLL_FORWARD)));
        assertFalse(canContinue(scrollable(ACTION_SCROLL_BACKWARD)));
    }

    @Test public void handlesHorizontalStaticAndGestureOnlyViews() {
        assertFalse(canContinue(scrollable(ACTION_SCROLL_RIGHT, ACTION_SCROLL_FORWARD)));
        assertFalse(canContinue(null));
        assertFalse(canContinue(new AccessibilityNodeInfo()));
        assertTrue(canContinue(scrollable()));
        assertTrue(canContinue(scrollable(ACTION_SCROLL_FORWARD)));
    }

    @Test public void selectsTheMainNestedListUnderACollapsingHeader() {
        var wrapper = new Target.Area(scrollable(ACTION_SCROLL_BACKWARD), new Rect(0, 150, 1344, 2920), null);
        var list = new Target.Area(scrollable(ACTION_SCROLL_FORWARD), new Rect(0, 688, 1344, 2920), wrapper);
        var widget = new Target.Area(scrollable(), new Rect(100, 900, 500, 1700), list);
        assertSame(list, Target.contentArea(List.of(wrapper, list, widget)));
        var smallPane = new Target.Area(scrollable(), widget.bounds(), wrapper);
        assertSame(wrapper, Target.contentArea(List.of(wrapper, smallPane)));
    }

    @Test public void recognizesExplicitVerticalActionsEvenWithoutScrollableFlag() {
        var node = new AccessibilityNodeInfo();
        node.addAction(ACTION_PAGE_DOWN);
        assertTrue(canContinue(node));
    }

    @Test public void prefersAListDrawnOverAnotherInTheSameWindow() {
        Rect window = new Rect(0, 0, 1080, 2400);
        var root = FakeTree.node(window);
        FakeTree.child(root, FakeTree.node(window, ACTION_SCROLL_FORWARD, ACTION_SCROLL_BACKWARD));
        var sheet = FakeTree.child(root, FakeTree.node(new Rect(0, 1100, 1080, 2300), ACTION_SCROLL_FORWARD, ACTION_SCROLL_BACKWARD));
        assertEquals(sheet, Target.select(FakeTree.window(12, window, root)).node());
    }

    @Test public void usesDrawingOrderAcrossWrappersAheadOfChildIndex() {
        Rect window = new Rect(0, 0, 1080, 2400);
        var root = FakeTree.node(window);
        var sheetHost = FakeTree.child(root, FakeTree.node(window));
        sheetHost.setDrawingOrder(2);
        var sheet = FakeTree.child(sheetHost, FakeTree.node(new Rect(0, 1100, 1080, 2300), ACTION_SCROLL_DOWN));
        var pageHost = FakeTree.child(root, FakeTree.node(window));
        pageHost.setDrawingOrder(1);
        var page = FakeTree.child(pageHost, FakeTree.node(window, ACTION_SCROLL_DOWN));
        assertEquals(sheet, Target.select(FakeTree.window(12, window, root)).node());
        sheetHost.setDrawingOrder(0);
        assertEquals(page, Target.select(FakeTree.window(12, window, root)).node());
    }

    @Test public void followsABottomSheetInsideTheWebPageScroller() {
        Rect window = new Rect(0, 0, 1080, 2400);
        var page = FakeTree.node(new Rect(0, 283, 1080, 2339), ACTION_SCROLL_DOWN);
        var sheet = FakeTree.child(page, FakeTree.node(new Rect(0, 1218, 1080, 2339), ACTION_SCROLL_DOWN));
        Target target = Target.select(FakeTree.window(12, window, page));
        assertEquals(sheet, target.node());
        assertEquals(List.of(page), target.ancestors());
    }

    @Test public void keepsThePageWhenAnInsetScrollBoxCoversTheMiddleAndDefaultSwipe() {
        Rect window = new Rect(0, 0, 1080, 2400);
        var page = FakeTree.node(new Rect(0, 400, 1080, 2300), ACTION_SCROLL_DOWN);
        FakeTree.child(page, FakeTree.node(new Rect(28, 1180, 1050, 2190), ACTION_SCROLL_DOWN));
        assertEquals(page, Target.select(FakeTree.window(12, window, page)).node());
    }

    @Test public void keepsTheLargerAiModePaneAndItsSwipeStart() {
        Rect window = new Rect(0, 0, 1080, 2400);
        var root = FakeTree.node(window);
        FakeTree.child(root, FakeTree.node(new Rect(0, 500, 1080, 2000), ACTION_SCROLL_DOWN));
        Rect overlay = new Rect(0, 283, 1080, 2339);
        var pane = FakeTree.child(root, FakeTree.node(overlay, ACTION_SCROLL_DOWN));
        Target target = Target.select(FakeTree.window(12, window, root));
        assertEquals(pane, target.node());
        assertEquals(new PointF(540, Target.swipeY(overlay)), target.swipeStart(overlay, 30, 42));
    }

    @Test public void startsTheChromeFixtureSwipeOnThePageOutsideTheInnerBox() {
        Rect window = new Rect(0, 0, 1080, 2400);
        Rect pageBounds = new Rect(0, 283, 1080, 2339);
        var page = FakeTree.node(pageBounds, ACTION_SCROLL_DOWN);
        Rect box = new Rect(32, 1163, 1051, 2152);
        FakeTree.child(page, FakeTree.node(box, ACTION_SCROLL_DOWN));
        Target target = Target.select(FakeTree.window(12, window, page));
        assertEquals(page, target.node());
        assertTrue(box.contains(540, Math.round(Target.swipeY(pageBounds))));
        PointF start = target.swipeStart(pageBounds, 781.28f, 42);
        assertEquals(540, start.x, 0);
        assertEquals(2194, start.y, 0);
        assertTrue(start.y - 781.28f - 1 > pageBounds.top);
    }

    @Test public void avoidsWidgetsBelowTheTargetSizeCutoffAndRefusesAFullyBlockedSwipe() {
        Rect bounds = new Rect(0, 0, 1080, 2400);
        var page = FakeTree.node(bounds, ACTION_SCROLL_DOWN);
        var box = FakeTree.child(page, FakeTree.node(new Rect(0, 1450, 1080, 1900), ACTION_SCROLL_DOWN));
        Target target = Target.select(FakeTree.window(12, bounds, page));
        assertEquals(page, target.node());
        assertTrue(target.swipeStart(bounds, 912, 42).y > 1900);
        box.setBoundsInScreen(bounds);
        assertNull(target.swipeStart(bounds, 912, 42));
    }
}
