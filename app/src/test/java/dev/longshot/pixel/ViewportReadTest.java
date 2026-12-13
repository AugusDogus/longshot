package dev.longshot.pixel;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.Map;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Reading the visible children of a real node tree, as the service does before each screenshot. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class ViewportReadTest {
    /** Split screen, with the app in the bottom half. */
    private static final Rect WINDOW = new Rect(0, 1300, 1080, 2400);

    private static AccessibilityNodeInfo area(AccessibilityNodeInfo.AccessibilityAction... actions) {
        var area = FakeTree.node(WINDOW, actions);
        shadowOf(area).setRefreshReturnValue(true);
        return area;
    }

    private static AccessibilityNodeInfo row(String text, int top) {
        return FakeTree.label(text, new Rect(40, top, 700, top + 80));
    }

    private static Viewport.Anchor anchor(AccessibilityNodeInfo row, String text) {
        return new Viewport.Anchor(row, text, null, 40, 660, 80);
    }

    private static void place(AccessibilityNodeInfo row, int top) {
        row.setBoundsInScreen(new Rect(40, top, 700, top + 80));
    }

    @Test public void tracksNodesWithoutIdsInsideASplitScreenWindow() {
        var area = area(ACTION_SCROLL_DOWN);
        AccessibilityNodeInfo alice = FakeTree.child(area, row("Alice", 1700)), bob = FakeTree.child(area, row("Bob", 2100));
        var target = new Target(12, WINDOW, area);
        Viewport before = Viewport.read(target, List.of());
        assertEquals(WINDOW, before.bounds());
        assertEquals(Map.of(anchor(alice, "Alice"), 1700, anchor(bob, "Bob"), 2100), before.tops());
        assertNull(alice.getUniqueId());
        place(alice, 1400); place(bob, 1800);
        assertEquals(new Viewport.Distance(300, 2, 300), before.childDistance(Viewport.read(target, List.of())));
    }

    @Test public void keepsIdenticalLabelsApartByTheirNodes() {
        var area = area(ACTION_SCROLL_DOWN);
        var replies = new AccessibilityNodeInfo[] {row("Reply", 1600), row("Reply", 1900), row("Reply", 2200)};
        for (var reply : replies) FakeTree.child(area, reply);
        var target = new Target(12, WINDOW, area);
        Viewport before = Viewport.read(target, List.of());
        assertEquals(3, before.tops().size());
        for (int i = 0; i < replies.length; i++) place(replies[i], 1400 + i * 300);
        assertEquals(new Viewport.Distance(200, 3, 200), before.childDistance(Viewport.read(target, List.of())));
    }

    @Test public void leavesOutPasswordsUntextedScrollableAndEdgeTouchingNodes() {
        var area = area(ACTION_SCROLL_DOWN);
        var password = FakeTree.child(area, row("••••••", 1500));
        password.setPassword(true);
        var blank = FakeTree.child(area, FakeTree.node(new Rect(40, 1700, 700, 1780)));
        var ad = FakeTree.child(area, FakeTree.node(new Rect(40, 1900, 700, 2100), ACTION_SCROLL_DOWN));
        FakeTree.child(ad, row("Sponsored", 1920));
        var flush = FakeTree.child(area, row("Top edge", 1300));
        AccessibilityNodeInfo first = FakeTree.child(area, row("First", 2200)), second = FakeTree.child(area, row("Second", 2300));
        var hidden = FakeTree.child(area, row("Hidden", 2250));
        hidden.setVisibleToUser(false);
        assertEquals(Map.of(anchor(first, "First"), 2200, anchor(second, "Second"), 2300), Viewport.read(new Target(12, WINDOW, area), List.of()).tops());
    }

    @Test public void clipsTheAreaAndItsRowsToTheWindow() {
        // The app is on top in split screen; its list is laid out to the full screen height.
        Rect window = new Rect(0, 0, 1080, 1100);
        var area = FakeTree.node(new Rect(0, 0, 1080, 2400), ACTION_SCROLL_DOWN);
        shadowOf(area).setRefreshReturnValue(true);
        FakeTree.child(area, row("Inside", 400));
        FakeTree.child(area, row("Under the divider", 1500));
        Viewport viewport = Viewport.read(new Target(12, window, area), List.of());
        assertEquals(window, viewport.bounds());
        assertEquals(1, viewport.tops().size());
        assertEquals(400, viewport.tops().values().iterator().next().intValue());
    }

    @Test public void returnsNullWhenTheListCannotBeRefreshedOrLeftTheWindow() {
        var area = area(ACTION_SCROLL_DOWN);
        FakeTree.child(area, row("Alice", 1700));
        var target = new Target(12, WINDOW, area);
        assertNotNull(Viewport.read(target, List.of()));
        shadowOf(area).setRefreshReturnValue(false);
        assertNull(Viewport.read(target, List.of()));
        shadowOf(area).setRefreshReturnValue(true);
        // Rotation moved the app to the upper half of the screen.
        assertNull(Viewport.read(new Target(12, new Rect(0, 0, 1080, 1100), area), List.of()));
    }
}
