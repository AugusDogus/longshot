package dev.longshot.pixel;

import android.accessibilityservice.AccessibilityService;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.Region;
import android.graphics.RegionIterator;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.*;

record Target(int id, Rect window, AccessibilityNodeInfo node, List<AccessibilityNodeInfo> ancestors,
              boolean pixelsOnly) {
    private static final int NODE_LIMIT = 600;

    Target(int id, Rect window, AccessibilityNodeInfo node) { this(id, window, node, List.of(), false); }

    enum VerticalScroll { NONE, END, MORE }

    static VerticalScroll verticalScroll(AccessibilityNodeInfo node) {
        if (node == null) return VerticalScroll.NONE;
        var actions = node.getActionList();
        if (actions.contains(ACTION_SCROLL_DOWN) || actions.contains(ACTION_PAGE_DOWN)) return VerticalScroll.MORE;
        if (actions.contains(ACTION_SCROLL_UP) || actions.contains(ACTION_PAGE_UP)) return VerticalScroll.END;
        if (actions.contains(ACTION_SCROLL_LEFT) || actions.contains(ACTION_SCROLL_RIGHT) ||
                actions.contains(ACTION_PAGE_LEFT) || actions.contains(ACTION_PAGE_RIGHT)) return VerticalScroll.NONE;
        if (actions.contains(ACTION_SCROLL_FORWARD)) return VerticalScroll.MORE;
        if (actions.contains(ACTION_SCROLL_BACKWARD)) return VerticalScroll.END;
        // Some gesture-driven views expose the scrollable flag without directional actions.
        return node.isScrollable() ? VerticalScroll.MORE : VerticalScroll.NONE;
    }

    static AccessibilityWindowInfo foreground(AccessibilityService service) {
        for (AccessibilityWindowInfo w : service.getWindows()) {
            if (w.isFocused()) return w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION ? w : null;
        }
        return null;
    }

    record Area(AccessibilityNodeInfo node, Rect bounds, Area parent, Visit visit) {
        Area(AccessibilityNodeInfo node, Rect bounds, Area parent) { this(node, bounds, parent, null); }
        long size() { return (long) bounds.width() * bounds.height(); }

        boolean isInside(Area ancestor) {
            for (Area p = parent; p != null; p = p.parent) if (p == ancestor) return true;
            return false;
        }
    }
    private record Visit(AccessibilityNodeInfo node, Area parent, Visit treeParent, long[] drawingPath) {}

    static float swipeY(Rect bounds) { return bounds.top + bounds.height() * 0.71f; }

    static Area contentArea(List<Area> areas) {
        Area largest = null;
        for (Area area : areas) {
            if (largest == null || area.size() > largest.size()) largest = area;
        }
        if (largest == null) return null;
        Area selected = largest;
        Area pane = largest;
        for (int i = areas.indexOf(largest) + 1; i < areas.size(); i++) {
            Area area = areas.get(i);
            Rect r = area.bounds(), behind = selected.bounds();
            boolean coversSwipe = r.contains(behind.centerX(), Math.round(swipeY(behind)));
            boolean fullWidth = r.left <= behind.left + behind.width() / 50 &&
                    r.right >= behind.right - behind.width() / 50;
            boolean nearBottom = r.bottom >= behind.bottom - behind.height() / 10;
            if (area.parent() == selected) {
                // A collapsing header can own the outer scroller while its main list receives the swipe.
                boolean mainList = fullWidth && nearBottom && area.size() > pane.size() / 2 &&
                        r.contains(pane.bounds().centerX(), pane.bounds().centerY());
                // Web pages can expose a bottom sheet as a descendant of the page scroller.
                boolean bottomSheet = coversSwipe && r.top > behind.top && r.bottom == behind.bottom &&
                        r.left == behind.left && r.right == behind.right;
                if (mainList || bottomSheet) selected = area;
            } else if (coversSwipe && fullWidth && nearBottom && r.top > behind.top &&
                    !area.isInside(selected) && !selected.isInside(area)) {
                // A later branch in drawing order can sit over the larger pane in the same window.
                pane = selected = area;
            }
        }
        return selected;
    }

    static Target select(AccessibilityWindowInfo w) {
        Rect window = new Rect();
        w.getBoundsInScreen(window);
        List<Area> areas = new ArrayList<>();
        ArrayDeque<Visit> queue = new ArrayDeque<>();
        AccessibilityNodeInfo root = w.getRoot();
        if (root != null) queue.add(new Visit(root, null, null, new long[0]));
        boolean onlyWindowContainers = true;
        int visibleContainers = 0;
        int seen = 0;
        for (; !queue.isEmpty() && seen < NODE_LIMIT; seen++) {
            Visit visit = queue.remove();
            AccessibilityNodeInfo n = visit.node();
            Area parent = visit.parent();
            if (n.isVisibleToUser()) {
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                VerticalScroll scroll = verticalScroll(n);
                if (onlyWindowContainers) {
                    onlyWindowContainers = scroll == VerticalScroll.NONE && isWindowContainer(n, r, window);
                    if (onlyWindowContainers) visibleContainers++;
                }
                if (scroll != VerticalScroll.NONE && r.intersect(window) && r.height() >= window.height() / 4) {
                    parent = new Area(n, r, parent, visit);
                    areas.add(parent);
                }
            }
            for (int i = 0; i < n.getChildCount() && seen + queue.size() < NODE_LIMIT; i++) {
                AccessibilityNodeInfo child = n.getChild(i);
                if (child != null) {
                    long[] path = Arrays.copyOf(visit.drawingPath(), visit.drawingPath().length + 1);
                    // Drawing order is relative to siblings. Providers can omit it, so use child order for ties.
                    path[path.length - 1] = ((long) child.getDrawingOrder() << 32) + i;
                    queue.add(new Visit(child, parent, visit, path));
                }
            }
        }
        areas.sort((a, b) -> Arrays.compare(a.visit().drawingPath(), b.visit().drawingPath()));
        Area selected = contentArea(areas);
        if (selected == null) {
            // Some apps expose only the window wrappers. An ordinary static page still
            // exposes its content and should offer a single screenshot.
            boolean pixelsOnly = onlyWindowContainers && visibleContainers >= 2 && seen < NODE_LIMIT &&
                    FrameOverlap.maxGestureTravel(pixelViewport(window).height()) >= 32;
            return new Target(w.getId(), window, null, List.of(), pixelsOnly);
        }
        List<AccessibilityNodeInfo> parents = new ArrayList<>();
        for (Visit p = selected.visit().treeParent(); p != null; p = p.treeParent()) parents.add(p.node());
        return new Target(w.getId(), window, selected.node(), List.copyOf(parents), false);
    }

    private static boolean isWindowContainer(AccessibilityNodeInfo node, Rect bounds, Rect window) {
        return bounds.contains(window) && !node.isClickable() && !node.isScrollable() &&
                TextUtils.isEmpty(node.getText()) && TextUtils.isEmpty(node.getContentDescription()) &&
                (TextUtils.equals("android.view.ViewGroup", node.getClassName()) ||
                        TextUtils.equals("android.widget.FrameLayout", node.getClassName()));
    }

    static Rect pixelViewport(Rect window) {
        Rect area = new Rect(window);
        area.inset(area.width() / 50, area.height() / 10);
        return area;
    }

    boolean webView() {
        return node != null && TextUtils.equals("android.webkit.WebView", node.getClassName());
    }

    AccessibilityNodeInfo webContentBelow(Rect viewport, int rounding, int maxTravel) {
        if (!webView()) return null;
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(node);
        Rect bounds = new Rect();
        AccessibilityNodeInfo furthest = null;
        int furthestBottom = viewport.bottom + rounding;
        for (int seen = 0; !queue.isEmpty() && seen < NODE_LIMIT; seen++) {
            AccessibilityNodeInfo child = queue.remove();
            if (child != node) {
                if (child.isScrollable() || verticalScroll(child) != VerticalScroll.NONE ||
                        TextUtils.equals("android.webkit.WebView", child.getClassName())) continue;
                child.getBoundsInScreen(bounds);
                if (bounds.bottom < viewport.bottom || bounds.left >= viewport.right || bounds.right <= viewport.left)
                    continue;
                // Chromium keeps the original lower edge in the extras when clipping to its viewport.
                int bottom = child.getExtras().getInt("AccessibilityNodeInfo.unclippedBottom", bounds.bottom);
                if (bottom > furthestBottom && (long) bottom - viewport.bottom <= maxTravel &&
                        child.getActionList().contains(ACTION_SHOW_ON_SCREEN)) {
                    furthest = child;
                    furthestBottom = bottom;
                }
            }
            for (int i = 0; i < child.getChildCount() && seen + queue.size() < NODE_LIMIT; i++) {
                AccessibilityNodeInfo descendant = child.getChild(i);
                if (descendant != null) queue.add(descendant);
            }
        }
        return furthest;
    }

    static Rect swipeViewport(Rect area, List<Rect> keyboards) {
        Rect visible = new Rect(area);
        for (Rect keyboard : keyboards) {
            if (Rect.intersects(visible, keyboard) && keyboard.left <= visible.left && keyboard.right >= visible.right)
                visible.bottom = Math.max(visible.top, keyboard.top);
        }
        return visible;
    }

    static List<Rect> obstaclesAbove(AccessibilityWindowInfo target, List<AccessibilityWindowInfo> windows,
                                     boolean keyboards) {
        List<Rect> blocked = new ArrayList<>();
        for (AccessibilityWindowInfo window : windows) {
            boolean matches = keyboards ? window.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD :
                    window.isInPictureInPictureMode();
            if (!matches || window.getDisplayId() != target.getDisplayId() ||
                    window.getLayer() <= target.getLayer()) continue;
            Region region = new Region();
            window.getRegionInScreen(region);
            Rect bounds = region.getBounds();
            if (!bounds.isEmpty()) blocked.add(bounds);
        }
        return blocked;
    }

    /** Keeps the swipe length while avoiding other scroll areas and floating windows. */
    PointF swipeStart(Rect bounds, float length, int padding, List<Rect> floatingWindows) {
        PointF preferred = new PointF(bounds.exactCenterX(), swipeY(bounds));
        if (!pixelsOnly && (node == null || !node.refresh())) return null;
        int xPadding = Math.min(padding, bounds.width() / 4);
        int yPadding = Math.min(padding, bounds.height() / 8);
        int travel = (int) Math.ceil(length) + 1; // Include the release at the end of the swipe.
        Region starts = new Region(bounds.left + xPadding,
                bounds.top + yPadding + travel,
                bounds.right - xPadding, bounds.bottom - yPadding);
        for (Rect floating : floatingWindows) {
            Rect blocked = new Rect(floating);
            blocked.inset(-xPadding, -yPadding);
            // A start below the floating window is blocked if the upward path crosses it.
            blocked.bottom += travel;
            starts.op(blocked, Region.Op.DIFFERENCE);
        }
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        if (node != null) queue.add(node);
        for (int seen = 0; !queue.isEmpty() && seen < NODE_LIMIT; seen++) {
            AccessibilityNodeInfo n = queue.remove();
            if (n != node && !n.isVisibleToUser()) continue;
            if (n != node && verticalScroll(n) != VerticalScroll.NONE) {
                Rect blocked = new Rect();
                n.getBoundsInScreen(blocked);
                if (blocked.intersect(bounds)) {
                    blocked.inset(-xPadding, -yPadding);
                    starts.op(blocked, Region.Op.DIFFERENCE);
                }
            }
            for (int i = 0; i < n.getChildCount() && seen + queue.size() < NODE_LIMIT; i++) {
                AccessibilityNodeInfo child = n.getChild(i);
                if (child != null) queue.add(child);
            }
        }
        if (starts.contains(Math.round(preferred.x), Math.round(preferred.y))) return preferred;
        RegionIterator regions = new RegionIterator(starts);
        Rect r = new Rect();
        PointF best = null;
        float closest = Float.POSITIVE_INFINITY;
        while (regions.next(r)) {
            float x = Math.max(r.left, Math.min(r.right - 1, preferred.x));
            float y = Math.max(r.top, Math.min(r.bottom - 1, preferred.y));
            float dx = preferred.x - x, dy = preferred.y - y;
            float distance = dx * dx + dy * dy;
            if (distance < closest) {
                best = new PointF(x, y);
                closest = distance;
            }
        }
        return best;
    }
}
