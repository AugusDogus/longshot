package dev.longshot.pixel;

import android.graphics.Rect;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import org.robolectric.RuntimeEnvironment;
import static org.robolectric.Shadows.shadowOf;

/** Accessibility nodes and windows for tests. Robolectric copies a node on getChild, so every node has its own View. */
final class FakeTree {
    private FakeTree() {}

    static AccessibilityNodeInfo node(Rect bounds, AccessibilityNodeInfo.AccessibilityAction... actions) {
        AccessibilityNodeInfo node = new View(RuntimeEnvironment.getApplication()).createAccessibilityNodeInfo();
        node.setBoundsInScreen(bounds);
        node.setVisibleToUser(true);
        node.setScrollable(actions.length > 0);
        shadowOf(node).setRefreshReturnValue(true);
        for (var action : actions) node.addAction(action);
        return node;
    }

    static AccessibilityNodeInfo label(String text, Rect bounds) {
        AccessibilityNodeInfo node = node(bounds);
        node.setText(text);
        return node;
    }

    static AccessibilityNodeInfo child(AccessibilityNodeInfo parent, AccessibilityNodeInfo node) {
        shadowOf(parent).addChild(node);
        return node;
    }

    static AccessibilityWindowInfo window(int id, Rect bounds, AccessibilityNodeInfo root) {
        AccessibilityWindowInfo window = new AccessibilityWindowInfo();
        shadowOf(window).setId(id);
        shadowOf(window).setType(AccessibilityWindowInfo.TYPE_APPLICATION);
        shadowOf(window).setBoundsInScreen(bounds);
        shadowOf(window).setRoot(root);
        return window;
    }
}
