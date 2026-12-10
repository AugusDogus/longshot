package dev.longshot.pixel;

/** Scroll events from the selected node between two captures. Android uses -1 for an absent delta. */
final class ScrollMotion {
    private long sum;
    private boolean received, complete = true, horizontal;
    private Integer startOffset, endOffset, captured;
    private boolean atReportedBottom;
    private int reportedY = -1, reportedMax;
    /**
     * Chrome reports a WebView's offset in whole CSS pixels, so at a fractional density it can be
     * up to one CSS pixel from the on-screen shift of its children.
     */
    private final int slack;
    int revision;

    ScrollMotion() { this(1); }

    ScrollMotion(float density) { slack = Math.max(1, (int) Math.ceil(density)); }

    void record(int dx, int dy, int y, int maxY) {
        revision++;
        received = true;
        if (dx != 0 && dx != -1) horizontal = true;
        if (dy == -1) complete = false;
        else sum += dy;
        endOffset = y >= 0 ? Integer.valueOf(y) : null;
        // Both fields default to zero when a view omits its range.
        atReportedBottom = maxY > 0 && y == maxY;
        report(y, maxY);
    }

    boolean atReportedBottom() { return atReportedBottom; }

    private void report(int y, int maxY) { reportedY = y; reportedMax = maxY; }

    /** Pixels left to scroll by the latest report, or null when the view omits its range. */
    Integer remaining() { return reportedMax > 0 && reportedY >= 0 ? Integer.valueOf(Math.max(0, reportedMax - reportedY)) : null; }

    Integer distance(Viewport.Evidence geometry, boolean movedOrigin) {
        if (horizontal || geometry == Viewport.Conflict.INSTANCE) return null;
        Integer children = geometry instanceof Viewport.Distance d ? Integer.valueOf(d.pixels()) : null;
        // When the viewport itself moves, content offsets and shifts on screen use different origins.
        if (movedOrigin) return children;
        // RecyclerView can expose a constant scrollY while reporting consumed pixel deltas.
        Long measured = received && complete ? Long.valueOf(sum) : null;
        if (startOffset != null && endOffset != null && !startOffset.equals(endOffset)) {
            long absolute = (long) endOffset - startOffset;
            if (measured != null && measured != absolute &&
                    (children == null || Math.abs(children.longValue() - absolute) > slack)) return null;
            measured = absolute;
        }
        if (measured == null) return children;
        if (measured < 0 || measured > Integer.MAX_VALUE) return null;
        if (children != null) {
            // Chrome rounds its scroll offset and on-screen child positions separately.
            return Math.abs(children.longValue() - measured) <= slack ? children : null;
        }
        return measured.intValue();
    }

    /**
     * Chrome can report a WebView's final offset, without a delta, after the frame was captured.
     * Before the next swipe, such a report locates that frame. It must match the frame's measured
     * offset when one is known, so a scroll by hand still counts as motion.
     */
    boolean rebase(int y, int maxY) {
        if (received || y < 0 || (captured != null && Math.abs(captured - y) > slack)) return false;
        startOffset = y;
        captured = y;
        report(y, maxY);
        return true;
    }

    void checkpoint() { checkpoint(null); }

    /** Starts the next frame's motion. {@code distance} is the measured shift of the frame just taken. */
    void checkpoint(Integer distance) {
        captured = startOffset != null && distance != null ? Integer.valueOf(startOffset + distance) : null;
        if (received) startOffset = endOffset;
        sum = 0;
        received = false;
        atReportedBottom = false;
        complete = true;
        horizontal = false;
    }
}
