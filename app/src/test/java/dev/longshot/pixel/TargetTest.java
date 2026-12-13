package dev.longshot.pixel;

import android.graphics.PointF;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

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
        var wrapper = new Target.Area(scrollable(ACTION_SCROLL_BACKWARD), new Rect(0, 150, 1344, 2920), null, null);
        var list = new Target.Area(scrollable(ACTION_SCROLL_FORWARD), new Rect(0, 688, 1344, 2920), wrapper, null);
        var widget = new Target.Area(scrollable(), new Rect(100, 900, 500, 1700), list, null);
        assertSame(list, Target.contentArea(List.of(wrapper, list, widget)));
        assertEquals(new Rect(100, 900, 500, 1700), widget.bounds());
        var smallPane = new Target.Area(scrollable(), widget.bounds(), wrapper, null);
        assertSame(wrapper, Target.contentArea(List.of(wrapper, smallPane)));
    }

    @Test public void recognizesExplicitVerticalActionsEvenWithoutScrollableFlag() {
        var node = new AccessibilityNodeInfo();
        node.addAction(ACTION_PAGE_DOWN);
        assertTrue(canContinue(node));
    }

    private static Target select(AccessibilityNodeInfo root, Rect window) {
        return Target.select(FakeTree.window(12, window, root));
    }

    @Test public void selectsTheListInsideASplitScreenWindowBelowTheScreenOrigin() {
        Rect window = new Rect(0, 1300, 1080, 2400);
        var root = FakeTree.node(window);
        var list = FakeTree.child(root, FakeTree.node(window, ACTION_SCROLL_FORWARD, ACTION_SCROLL_BACKWARD));
        Target target = select(root, window);
        assertEquals(12, target.id());
        assertEquals(window, target.window());
        assertEquals(list, target.node());
    }

    @Test public void selectsAListThatOnlyScrollsForwardInsideADialogAwayFromTheScreenOrigin() {
        Rect window = new Rect(140, 700, 940, 1700);
        var root = FakeTree.node(window);
        FakeTree.child(root, FakeTree.label("Choose an account", new Rect(160, 720, 920, 800)));
        var list = FakeTree.child(root, FakeTree.node(new Rect(160, 900, 920, 1500), ACTION_SCROLL_FORWARD));
        assertEquals(list, select(root, window).node());
    }

    @Test public void requiresAQuarterOfTheWindowToBeInsideIt() {
        Rect window = new Rect(0, 0, 1080, 1100);
        var root = FakeTree.node(window);
        // Split screen: the app is on top and its list continues under the divider.
        var under = FakeTree.child(root, FakeTree.node(new Rect(0, 900, 1080, 2400), ACTION_SCROLL_DOWN));
        assertNull(select(root, window).node());
        under.setBoundsInScreen(new Rect(0, 800, 1080, 2400));
        assertEquals(under, select(root, window).node());
        under.setBoundsInScreen(new Rect(0, 1200, 1080, 2400));
        assertNull(select(root, window).node());
    }

    @Test public void ignoresInvisibleScrollAreas() {
        Rect window = new Rect(0, 0, 1080, 2400);
        var root = FakeTree.node(window);
        var list = FakeTree.child(root, FakeTree.node(window, ACTION_SCROLL_DOWN));
        list.setVisibleToUser(false);
        assertNull(select(root, window).node());
    }

    @Test public void keepsTheLargerOfTwoSideBySidePanesInLandscape() {
        Rect window = new Rect(0, 0, 2400, 1080);
        var root = FakeTree.node(window);
        var list = FakeTree.child(root, FakeTree.node(new Rect(0, 0, 1200, 1080), ACTION_SCROLL_DOWN));
        var detail = FakeTree.child(root, FakeTree.node(new Rect(1200, 0, 2400, 1000), ACTION_SCROLL_DOWN));
        assertEquals(list, select(root, window).node());
        list.setBoundsInScreen(new Rect(0, 80, 1200, 1000));
        assertEquals(detail, select(root, window).node());
    }

    @Test public void selectsTheVerticalListInsideAPagerThatOnlyExposesForwardAndBackward() {
        Rect window = new Rect(0, 0, 1080, 2400);
        var pager = FakeTree.node(window, ACTION_SCROLL_FORWARD, ACTION_SCROLL_BACKWARD);
        var list = FakeTree.child(pager, FakeTree.node(new Rect(0, 200, 1080, 2300), ACTION_SCROLL_DOWN));
        assertEquals(list, select(pager, window).node());
    }

    @Test public void ignoresAHorizontalOnlyScrollerNextToAVerticalList() {
        Rect window = new Rect(0, 0, 1080, 2400);
        var root = FakeTree.node(window);
        var carousel = FakeTree.child(root, FakeTree.node(new Rect(0, 0, 1080, 900), ACTION_SCROLL_LEFT, ACTION_SCROLL_RIGHT, ACTION_SCROLL_FORWARD));
        var list = FakeTree.child(root, FakeTree.node(new Rect(0, 900, 1080, 2300), ACTION_SCROLL_DOWN));
        assertEquals(list, select(root, window).node());
        list.setVisibleToUser(false);
        assertNull(select(root, window).node());
    }

    @Test public void followsNestedScrollAreasToTheInnermostList() {
        var outer = new Target.Area(scrollable(ACTION_SCROLL_BACKWARD), new Rect(0, 100, 1344, 2920), null, null);
        var middle = new Target.Area(scrollable(ACTION_SCROLL_FORWARD), new Rect(0, 400, 1344, 2920), outer, null);
        var inner = new Target.Area(scrollable(ACTION_SCROLL_DOWN), new Rect(0, 800, 1344, 2920), middle, null);
        assertSame(inner, Target.contentArea(List.of(outer, middle, inner)));
        // A long list beside a shorter one is not the content of the shorter one.
        var beside = new Target.Area(scrollable(ACTION_SCROLL_DOWN), new Rect(700, 1200, 1344, 2920), outer, null);
        assertSame(outer, Target.contentArea(List.of(outer, beside)));
    }

    @Test public void foregroundIsTheFocusedApplicationWindow() {
        var controller = Robolectric.buildService(CaptureService.class);
        var service = controller.create().get();
        try {
            var top = FakeTree.node(new Rect(0, 0, 1080, 1100));
            var bottom = FakeTree.node(new Rect(0, 1300, 1080, 2400));
            Rect bounds = new Rect(0, 0, 1080, 2400);
            var upper = FakeTree.window(4, new Rect(0, 0, 1080, 1100), top);
            var lower = FakeTree.window(5, new Rect(0, 1300, 1080, 2400), bottom);
            assertNull(Target.foreground(service));
            shadowOf(service).setWindows(List.of(upper, lower));
            assertNull(Target.foreground(service));
            shadowOf(lower).setFocused(true);
            assertSame(lower, Target.foreground(service));
            shadowOf(lower).setFocused(false);
            var video = FakeTree.window(6, bounds, FakeTree.node(bounds));
            shadowOf(video).setType(AccessibilityWindowInfo.TYPE_SYSTEM);
            shadowOf(video).setFocused(true);
            shadowOf(service).setWindows(List.of(upper, lower, video));
            assertNull(Target.foreground(service));
        } finally { controller.destroy(); }
    }

    @Test public void prefersAListDrawnOverAnotherInTheSameWindow() {
        // A bottom sheet in the activity's window covers the lower half of a page list.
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
        assertEquals(new PointF(540, Target.swipeY(overlay)), target.swipeStart(overlay, 30, 42, List.of()));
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
        PointF start = target.swipeStart(pageBounds, 781.28f, 42, List.of());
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
        assertTrue(target.swipeStart(bounds, 912, 42, List.of()).y > 1900);
        box.setBoundsInScreen(bounds);
        assertNull(target.swipeStart(bounds, 912, 42, List.of()));
    }

    @Test public void avoidsFloatingWindowsAlongTheEntireSwipe() {
        Rect window = new Rect(0, 0, 1080, 2400);
        Rect bounds = new Rect(0, 357, 1080, 2337);
        var target = select(FakeTree.node(bounds, ACTION_SCROLL_DOWN), window);
        Rect pip = new Rect(440, 1483, 1038, 1819);
        assertEquals(397, target.swipeStart(bounds, 752, 42, List.of(pip)).x, 0);

        // The usual touch-down is below this window, but the swipe would cross it.
        pip.set(440, 1280, 1038, 1616);
        assertEquals(397, target.swipeStart(bounds, 752, 42, List.of(pip)).x, 0);

        pip.offset(0, 1000);
        assertEquals(new PointF(540, Target.swipeY(bounds)), target.swipeStart(bounds, 752, 42, List.of(pip)));
    }

    @Test public void setsTheSwipeViewportAboveAFullWidthKeyboard() {
        Rect area = new Rect(0, 272, 1080, 2400);
        Rect keyboard = new Rect(0, 1630, 1080, 2400);
        Rect visible = Target.swipeViewport(area, List.of(keyboard));
        assertEquals(new Rect(0, 272, 1080, 1630), visible);
        assertTrue(Target.swipeY(visible) < keyboard.top);
        assertEquals(2400, area.bottom);
        assertEquals(area, Target.swipeViewport(area, List.of(new Rect(500, 1200, 900, 1600))));
    }

    @Test public void followsAnInsetListThatFillsMostOfItsContainer() {
        // A list with side margins under a container that can only scroll back.
        var outer = new Target.Area(scrollable(ACTION_SCROLL_BACKWARD), new Rect(0, 0, 1080, 2400), null, null);
        var list = new Target.Area(scrollable(ACTION_SCROLL_FORWARD), new Rect(24, 100, 1056, 2400), outer, null);
        assertSame(list, Target.contentArea(List.of(outer, list)));
    }
}
