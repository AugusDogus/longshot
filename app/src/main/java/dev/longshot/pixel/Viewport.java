package dev.longshot.pixel;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Visible child positions in screen coordinates, sampled alongside a window screenshot. */
record Viewport(Rect bounds, Map<Anchor, Integer> tops) {
    record Anchor(AccessibilityNodeInfo node, String label, String uniqueId, int left, int width, int height) {}

    sealed interface Evidence permits Distance, Missing, Conflict {}
    record Distance(int pixels, int exactPositions, int otherShift) implements Evidence {}
    enum Missing implements Evidence { INSTANCE }
    enum Conflict implements Evidence { INSTANCE }

    /** Reads the target's visible children. Keyboards covering the area's lower part are excluded. */
    static Viewport read(Target target, List<Rect> keyboards) {
        AccessibilityNodeInfo root = target.node();
        if (root == null || !root.refresh()) return null;
        Rect bounds = new Rect();
        root.getBoundsInScreen(bounds);
        if (!bounds.intersect(target.window())) return null;
        bounds = Target.swipeViewport(bounds, keyboards);
        if (bounds.isEmpty()) return null;
        Map<Anchor, Integer> tops = new HashMap<>();
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        for (int visited = 0; !queue.isEmpty() && visited < 200; visited++) {
            AccessibilityNodeInfo n = queue.remove();
            if (!n.isVisibleToUser() || (!n.equals(root) && n.isScrollable())) continue;
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (!n.isPassword() && r.top > bounds.top && r.bottom < bounds.bottom && !r.isEmpty()) {
                CharSequence text = n.getText() == null ? n.getContentDescription() : n.getText();
                String id = n.getUniqueId();
                // A recycled list row can keep its node ID while displaying a different item.
                if ((text != null && text.length() > 0) || id != null)
                    tops.put(new Anchor(n, text == null ? "" : text.toString(), id, r.left, r.width(), r.height()), r.top);
            }
            for (int i = 0; i < n.getChildCount() && queue.size() + visited < 200; i++) {
                AccessibilityNodeInfo child = n.getChild(i);
                if (child != null) queue.add(child);
            }
        }
        return new Viewport(bounds, tops);
    }

    /** Most children are still on screen, and none of them moved. */
    boolean unmoved(Viewport next) {
        if (!bounds.equals(next.bounds)) return false;
        int still = 0;
        for (var child : tops.entrySet()) {
            Integer top = next.tops.get(child.getKey());
            if (top == null) continue;
            if (!top.equals(child.getValue())) return false;
            still++;
        }
        return still >= 2 && still * 2 > tops.size();
    }

    /** Two distinct child positions must agree. Pinned children contribute no movement. */
    Evidence childDistance(Viewport next) {
        return childDistance(next, 0);
    }

    Evidence childDistance(Viewport next, int stationaryTolerance) {
        Map<Integer, Set<Integer>> positions = new HashMap<>();
        for (var child : tops.entrySet()) {
            Integer newTop = next.tops.get(child.getKey());
            if (newTop == null) continue;
            int shift = child.getValue() - newTop;
            if (shift > stationaryTolerance) positions.computeIfAbsent(shift, unused -> new HashSet<>()).add(newTop);
        }
        // At a fractional display scale, Chrome rounds each child's screen position on its own,
        // so children that moved together can report shifts one pixel apart.
        Distance distance = null;
        for (int shift : positions.keySet()) {
            if (positions.containsKey(shift - 1)) continue;
            Set<Integer> seen = new HashSet<>(positions.get(shift));
            Set<Integer> above = positions.get(shift + 1);
            if (above != null) seen.addAll(above);
            if (seen.size() < 2) continue;
            if (distance != null || (above != null && positions.containsKey(shift + 2))) return Conflict.INSTANCE;
            int preferred = above != null && above.size() > positions.get(shift).size() ? shift + 1 : shift;
            int other = above == null ? preferred : (preferred == shift ? shift + 1 : shift);
            distance = new Distance(preferred, positions.get(preferred).size(), other);
        }
        return distance == null ? Missing.INSTANCE : distance;
    }
}
