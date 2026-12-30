package dev.longshot.pixel;

/** Scroll events from the selected node between two captures. Android uses -1 for an absent delta. */
final class ScrollMotion {
    private long sum;
    private long hostDelta;
    private boolean received, complete = true, horizontal, backwardsOffset, reverseDelta, rangeChanged;
    private boolean otherScroller, parentScrolled, parentHasOffset, hostDeltaComplete = true;
    private Integer startOffset, firstOffset, endOffset, captured, checkpointStart;
    private int firstDelta;
    private boolean atReportedBottom;
    private int reportedY = -1, reportedMax;
    /** Compose lazy lists estimate their range a fixed distance past the offset, so it never marks an end. */
    private boolean rangeFollowsOffset;
    /** A frame was taken and its distance is still being measured. */
    private boolean measuring;
    /** A late report that arrived while {@link #measuring}. */
    private Integer pendingY;
    private int pendingDy, pendingMax;
    /** The start offset came from a late report that no measured frame could confirm. */
    private boolean guessedStart;
    /**
     * Chrome reports a WebView's offset in whole CSS pixels, so at a fractional density it can be
     * up to one CSS pixel from the on-screen shift of its children.
     */
    private final int slack;
    /** How far scroll reports can trail the page when a frame is taken, within a pixel check's range. */
    private static final int LATE_REPORT = 16;
    int revision;

    /**
     * Candidate distances for the next frame. With {@code checkPixels}, the frames' pixels pick one
     * distance in {@code [low, high]}; otherwise {@code low == high} is exact. When the pixels can't
     * decide, a range with a {@code fallback} uses it, as the children's on-screen shift.
     */
    record Estimate(int low, int high, boolean checkPixels, Integer fallback) {
        static Estimate exact(int pixels) { return new Estimate(pixels, pixels, false, null); }
        static Estimate between(int first, int second) { return between(first, second, null); }
        static Estimate between(int first, int second, Integer fallback) {
            return new Estimate(Math.min(first, second), Math.max(first, second), true, fallback);
        }
    }

    ScrollMotion(float density) { slack = Math.max(1, (int) Math.ceil(density)); }

    void record(int dx, int dy, int y, int maxY) {
        revision++;
        if (!received) {
            firstOffset = y >= 0 ? Integer.valueOf(y) : null;
            firstDelta = dy;
        }
        received = true;
        if (dx != 0 && dx != -1) horizontal = true;
        if (dy == -1) complete = false;
        else sum += dy;
        if (dy < -1) reverseDelta = true;
        if (y >= 0 && reportedY >= 0 && (long) reportedY - y > slack) backwardsOffset = true;
        if (maxY > 0 && reportedMax > 0 && Math.abs((long) maxY - reportedMax) > slack)
            rangeChanged = true;
        endOffset = y >= 0 ? Integer.valueOf(y) : null;
        // Both fields default to zero when a view omits its range.
        atReportedBottom = maxY > 0 && y >= maxY;
        report(y, maxY);
    }

    void recordOtherScroller(boolean parent, boolean hasOffset, int dy) {
        revision++;
        if (parent) {
            parentScrolled = true;
            parentHasOffset |= hasOffset;
            if (dy < 0) hostDeltaComplete = false;
            else hostDelta += dy;
        } else otherScroller = true;
    }

    boolean otherScroller() { return otherScroller; }

    /** Anything scrolled since the last frame, as far as the app reported. */
    boolean reported() { return received || otherScroller || parentScrolled; }

    /** The reports since the last frame, for the service's log. */
    @Override public String toString() {
        return "reports " + (received ? (complete ? "deltas " + sum : "offsets") + " " + startOffset + "→" + endOffset
                + " (first " + firstOffset + ", delta " + firstDelta + ")" : "none")
                + (backwardsOffset ? ", backwards" : "") + (reverseDelta ? ", reversed" : "") + (rangeChanged ? ", range changed" : "")
                + (horizontal ? ", horizontal" : "") + (otherScroller ? ", other scroller" : "")
                + (parentScrolled ? ", parent scrolled" + (parentHasOffset ? " with offset" : "") : "") + ", max " + reportedMax;
    }

    boolean atReportedBottom() { return atReportedBottom; }

    /** A frame was taken and its distance is still being measured. */
    boolean measuring() { return measuring; }

    boolean hostReportedOffsetFreeMotion() {
        return parentScrolled && !parentHasOffset;
    }

    private void report(int y, int maxY) {
        // Reverse-layout lists shrink the virtual range as newer messages come into view.
        boolean shrinking = y >= 0 && y < reportedY && maxY > y && maxY < reportedMax;
        if (reportedY >= 0 && (shrinking || (y > reportedY && maxY > reportedMax)) &&
                Math.abs(((long) maxY - y) - ((long) reportedMax - reportedY)) <= slack) rangeFollowsOffset = true;
        reportedY = y;
        reportedMax = maxY;
    }

    /** Pixels left to scroll by the latest report, or null when the view omits its range. */
    Integer remaining() {
        return !rangeFollowsOffset && reportedMax > 0 && reportedY >= 0
                ? Integer.valueOf(Math.max(0, reportedMax - reportedY)) : null;
    }

    /** In a reverse lazy list the offset counts down in virtual units, not screen pixels. */
    boolean reverseListMotion() {
        return rangeFollowsOffset && backwardsOffset && rangeChanged && !complete && !reverseDelta
                && !otherScroller && !parentScrolled && !horizontal && endOffset != null
                && firstOffset != null && endOffset < firstOffset;
    }

    Estimate verifyWebDistance(Viewport.Evidence geometry, int maxTravel) {
        if (!(geometry instanceof Viewport.Distance children) || startOffset == null || endOffset == null || complete ||
                backwardsOffset || reverseDelta || estimate(Viewport.Missing.INSTANCE, 0, maxTravel) == null) return null;
        long offsets = (long) endOffset - startOffset;
        if (offsets <= slack || offsets > maxTravel || Math.abs(children.pixels() - offsets) > slack) return null;
        int low = (int) Math.min(Math.min(children.pixels(), children.otherShift()), offsets);
        int high = (int) Math.max(Math.max(children.pixels(), children.otherShift()), offsets);
        return Estimate.between(low, high);
    }

    Estimate distance(Viewport.Evidence geometry, int originShift, int maxTravel) {
        Estimate estimate = estimate(geometry, originShift, maxTravel);
        // Without children to corroborate it, a guessed start needs the pixels to agree.
        return guessedStart && !(geometry instanceof Viewport.Distance) && estimate != null && !estimate.checkPixels()
                ? Estimate.between(estimate.low(), estimate.high()) : estimate;
    }

    private Estimate estimate(Viewport.Evidence geometry, int originShift, int maxTravel) {
        if (otherScroller || horizontal || geometry == Viewport.Conflict.INSTANCE) return null;
        Viewport.Distance children = geometry instanceof Viewport.Distance d ? d : null;
        // When the viewport itself moves, content offsets and shifts on screen use different origins.
        if (originShift != 0 && children != null) {
            boolean rounding = Math.abs((long) originShift) <= slack && !complete && hostReportedOffsetFreeMotion();
            return childEstimate(children, rounding);
        }
        // The native host can also report a WebView swipe without an offset or range of its own.
        // Only continue if the selected node supplied a range and its own motion can be resolved.
        if (parentScrolled && (parentHasOffset || !received || endOffset == null || reportedMax <= 0)) return null;
        Long absolute = null;
        if (startOffset != null && endOffset != null && !startOffset.equals(endOffset)) {
            absolute = (long) endOffset - startOffset;
        }
        if (originShift != 0) {
            if (Math.abs((long) originShift) > slack || absolute == null || complete || backwardsOffset ||
                    rangeChanged || absolute <= slack * 2L || absolute + slack * 2L > Integer.MAX_VALUE) return null;
            int shift = absolute.intValue();
            return Estimate.between(Math.min(shift, shift + originShift) - slack,
                    Math.max(shift, shift + originShift) + slack);
        }
        // RecyclerView can expose a constant scrollY while reporting consumed pixel deltas.
        Long delta = received && complete ? Long.valueOf(sum) : null;
        Long measured = absolute != null ? absolute : delta;
        if (children == null) {
            // If the first report arrived within a few pixels of the top, the missed initial
            // offset is confined to that interval. The pixels still need to establish the shift.
            if (measured == null && startOffset == null && firstOffset != null && endOffset != null &&
                    endOffset > firstOffset && endOffset <= maxTravel &&
                    !complete && !backwardsOffset && !rangeChanged && !reverseDelta && reportedMax > 0) {
                if (firstOffset <= slack * 2L) return Estimate.between(endOffset - firstOffset, endOffset);
                // Chromium's host can also report consumed pixels, including the motion
                // before the first document-offset event. Use it only to bound an overlap check.
                if (hostReportedOffsetFreeMotion() && hostDeltaComplete && hostDelta > 0 &&
                        Math.abs(hostDelta - endOffset) <= slack)
                    return Estimate.between(Math.max(1, (int) hostDelta - slack),
                            (int) Math.min(maxTravel, hostDelta + slack));
            }
            if (measured == null || measured < 0 || measured > Integer.MAX_VALUE) return null;
            if (absolute != null && delta != null && !absolute.equals(delta)) {
                return absolute > 0 && delta > 0 && delta <= Integer.MAX_VALUE
                        && !reverseDelta && !backwardsOffset && !rangeChanged
                        && Math.abs(absolute - delta) <= slack ? Estimate.between(absolute.intValue(), delta.intValue()) : null;
            }
            // Without children to corroborate them, scroll reports can be a little off when the
            // frame is taken: Chrome's last offset can trail the page, and a native list can spring
            // back before it reports that. The pixels pick the distance within that much.
            // Offsets also round on both ends.
            int m = measured.intValue();
            return complete ? Estimate.between(Math.max(1, m - LATE_REPORT), m)
                    : Estimate.between(Math.max(1, m - slack), m + LATE_REPORT);
        }
        int shift = children.pixels();
        // A Compose list can still move a few pixels between reading its children and the screenshot.
        int drift = rangeFollowsOffset ? slack : 0;
        if (reverseListMotion() && shift > 0 && shift <= maxTravel && children.otherShift() == shift)
            return Estimate.between(Math.max(1, shift - drift), shift + drift);
        if (startOffset == null && firstOffset != null && endOffset != null && firstDelta > 0 &&
                firstDelta <= firstOffset && reportedMax > 0 && !rangeChanged &&
                children.exactPositions() >= 3 && measured != null &&
                (Math.abs(shift - measured) > slack || reverseDelta || backwardsOffset)) {
            // Some native lists duplicate deltas as they settle, including reverse movement.
            // Compare the net offset from the first event with strong child positions and pixels.
            long offsetShift = (long) endOffset - firstOffset + firstDelta;
            if (offsetShift > 0 && offsetShift <= Integer.MAX_VALUE && Math.abs(shift - offsetShift) <= slack)
                return Estimate.between(Math.min(Math.min(shift, children.otherShift()), (int) offsetShift),
                        Math.max(Math.max(shift, children.otherShift()), (int) offsetShift));
            if (reverseDelta || backwardsOffset) return null;
        }
        if (measured == null) return childEstimate(children, received && !complete && reportedMax > 0);
        if (measured > 0 && Math.abs(shift - measured) <= slack) {
            int low = Math.min(Math.min(shift, children.otherShift()), measured.intValue());
            int high = Math.max(Math.max(shift, children.otherShift()), measured.intValue());
            if (absolute != null && delta != null && delta > 0 && delta <= Integer.MAX_VALUE && Math.abs(shift - delta) <= slack
                    && Math.abs(absolute - delta) <= slack) {
                low = Math.min(low, delta.intValue());
                high = Math.max(high, delta.intValue());
            }
            // Offsets and child positions round independently. If the pixels can't tell them
            // apart, the children's shift is what lines up on screen.
            return low == high ? Estimate.exact(shift) : Estimate.between(low, high, shift);
        }

        // A partial stream can undercount forward motion. A jumping absolute offset can
        // instead describe a changing virtual range. Require independent, exact child positions
        // and a pixel confirmation before overriding either one.
        boolean incompleteDeltas = absolute == null && reportedMax <= 0 && !backwardsOffset && measured >= 0 && measured < shift;
        boolean discontinuousOffset = absolute != null && (backwardsOffset || rangeChanged)
                && sum >= 0 && sum <= shift + (long) slack;
        return children.exactPositions() >= 4 && children.otherShift() == shift && !reverseDelta
                && (incompleteDeltas || discontinuousOffset)
                ? Estimate.between(Math.max(1, shift - drift), shift + drift) : null;
    }

    private Estimate childEstimate(Viewport.Distance children, boolean confirmRounding) {
        int shift = children.pixels();
        if (confirmRounding)
            return Estimate.between(Math.max(1, shift - slack), shift + slack, shift);
        return children.otherShift() == shift ? Estimate.exact(shift) : Estimate.between(shift, children.otherShift(), shift);
    }

    /**
     * A view can report where a frame was only after it was captured: Chrome sends a WebView's
     * final offset without a delta, and a native list reports the small spring back after a swipe.
     * Before the next swipe, such a report, with no delta ({@code dy == -1}) or a backward one,
     * locates that frame. When the frame's offset is known from its measured distance, the report
     * must match it; otherwise, as with a scroll by hand, it counts as motion. Returns false when
     * the caller should record the report as motion.
     */
    boolean rebase(int dx, int dy, int y, int maxY) {
        if (received || y < 0 || (dx != 0 && dx != -1) || (dy != -1 && dy >= 0)) return false;
        if (measuring) {
            // The frame's distance isn't known yet. Decide once it is.
            pendingY = y;
            pendingDy = dy;
            pendingMax = maxY;
            return true;
        }
        if (captured != null && Math.abs(captured - y) > slack) return false;
        guessedStart = captured == null;
        startOffset = y;
        report(y, maxY);
        return true;
    }

    /** Starts the next frame's motion when a frame is taken. Its distance follows in {@link #confirm}. */
    void checkpoint() {
        checkpointStart = startOffset;
        captured = null;
        measuring = true;
        guessedStart = false;
        if (received) startOffset = endOffset;
        sum = 0;
        received = false;
        atReportedBottom = false;
        complete = true;
        horizontal = false;
        backwardsOffset = false;
        reverseDelta = false;
        rangeChanged = false;
        otherScroller = false;
        parentScrolled = false;
        parentHasOffset = false;
        hostDelta = 0;
        hostDeltaComplete = true;
    }

    /**
     * Records the measured distance of the frame taken at the last {@link #checkpoint}, or null if
     * it wasn't measured. A late offset report that arrived meanwhile then either locates that
     * frame or counts as motion.
     */
    void confirm(Integer distance) {
        measuring = false;
        captured = checkpointStart != null && distance != null ? Integer.valueOf(checkpointStart + distance) : null;
        Integer late = pendingY;
        pendingY = null;
        if (late != null && !rebase(-1, pendingDy, late, pendingMax)) record(-1, pendingDy, late, pendingMax);
    }
}
