package dev.longshot.pixel;

/** Scroll events from the selected node between two captures. Android uses -1 for an absent delta. */
final class ScrollMotion {
    private long sum;
    private long hostDelta;
    private boolean received, complete = true, horizontal, backwardsOffset, reverseDelta, rangeChanged;
    private boolean otherScroller, parentScrolled, parentHasOffset, hostDeltaComplete = true;
    private Integer startOffset, firstOffset, endOffset, captured, checkpointStart;
    private int firstDelta;
    private boolean atReportedBottom, estimatedOffsets;
    private int reportedY = -1, reportedMax;
    /**
     * Chrome reports a WebView's offset in whole CSS pixels, so at a fractional density it can be
     * up to one CSS pixel from the on-screen shift of its children.
     */
    private final int slack;
    int revision;

    record Estimate(int low, int high, boolean checkPixels, boolean exactOverlap) {
        static Estimate exact(int pixels) { return new Estimate(pixels, pixels, false, false); }
        static Estimate between(int first, int second) {
            return new Estimate(Math.min(first, second), Math.max(first, second), true, false);
        }
        static Estimate estimated(int low, int high) { return new Estimate(low, high, true, true); }
        static Estimate gesture(int maxTravel) { return estimated(0, maxTravel); }
    }

    ScrollMotion() { this(1); }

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

    void recordOtherScroller(boolean parent, boolean hasOffset) {
        recordOtherScroller(parent, hasOffset, -1);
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

    boolean atReportedBottom() { return atReportedBottom; }

    boolean hostReportedOffsetFreeMotion() {
        return parentScrolled && !parentHasOffset;
    }

    private void report(int y, int maxY) {
        // Compose lazy lists report a moving maximum 100 units above the current estimate.
        if (received && !complete && y > reportedY && reportedY >= 0 &&
                (long) maxY - y == 100 && (long) reportedMax - reportedY == 100) estimatedOffsets = true;
        reportedY = y;
        reportedMax = maxY;
    }

    /** Pixels left to scroll by the latest report, or null when the view omits its range. */
    Integer remaining() {
        return !estimatedOffsets && reportedMax > 0 && reportedY >= 0
                ? Integer.valueOf(Math.max(0, reportedMax - reportedY)) : null;
    }

    Estimate distance(Viewport.Evidence geometry, boolean movedOrigin) {
        return distance(geometry, movedOrigin ? Integer.MAX_VALUE : 0, 0);
    }

    Estimate verifyWebDistance(Viewport.Evidence geometry, int maxTravel) {
        if (!(geometry instanceof Viewport.Distance children) || startOffset == null || complete ||
                backwardsOffset || reverseDelta) return null;
        Estimate reported = distance(Viewport.Missing.INSTANCE, 0, maxTravel);
        if (reported == null || reported.low() <= slack || reported.high() > maxTravel ||
                Math.abs((long) children.pixels() - reported.low()) > slack) return null;
        int low = Math.min(Math.min(children.pixels(), children.otherShift()), reported.low());
        int high = Math.max(Math.max(children.pixels(), children.otherShift()), reported.high());
        return Estimate.between(low, high);
    }

    Estimate distance(Viewport.Evidence geometry, int originShift, int maxTravel) {
        if (otherScroller || horizontal || geometry == Viewport.Conflict.INSTANCE) return null;
        Viewport.Distance children = geometry instanceof Viewport.Distance d ? d : null;
        if (estimatedOffsets && !complete) {
            if (reverseDelta || endOffset == null || maxTravel <= 0) return null;
            // A collapsing header changes where list coordinates start. Only strong child
            // evidence can locate the overlap once the scroll offset loses that origin.
            boolean strongChildren = children != null && children.exactPositions() >= 4;
            if (originShift != 0)
                return strongChildren ? Estimate.between(children.pixels(), children.otherShift()) : null;
            if (parentScrolled) return null;
            if (children == null) return Estimate.estimated(1, maxTravel);
            int low = Math.min(children.pixels(), children.otherShift());
            int high = Math.min(maxTravel, Math.max(children.pixels(), children.otherShift()));
            if (low > high) return null;
            return strongChildren ? Estimate.between(low, high) : Estimate.estimated(low, high);
        }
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
            return Estimate.exact(measured.intValue());
        }
        int shift = children.pixels();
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
            return low == high ? Estimate.exact(shift) : Estimate.between(low, high);
        }

        // A partial stream can undercount forward motion. A jumping absolute offset can
        // instead describe a changing virtual range. Require independent, exact child positions
        // and a pixel confirmation before overriding either one.
        boolean incompleteDeltas = absolute == null && reportedMax <= 0 && !backwardsOffset && measured >= 0 && measured < shift;
        boolean discontinuousOffset = absolute != null && (backwardsOffset || rangeChanged)
                && sum >= 0 && sum <= shift + (long) slack;
        return children.exactPositions() >= 4 && children.otherShift() == shift && !reverseDelta
                && (incompleteDeltas || discontinuousOffset)
                ? Estimate.between(shift, shift) : null;
    }

    private Estimate childEstimate(Viewport.Distance children, boolean confirmRounding) {
        int shift = children.pixels();
        if (confirmRounding)
            return Estimate.between(Math.max(1, shift - slack), shift + slack);
        return children.otherShift() == shift ? Estimate.exact(shift) : Estimate.between(shift, children.otherShift());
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
        checkpointStart = startOffset;
        confirmDistance(distance);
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

    // The worker can finish the pixel check after events for the next frame have arrived.
    void confirmDistance(Integer distance) {
        captured = !estimatedOffsets && checkpointStart != null && distance != null
                ? Integer.valueOf(checkpointStart + distance) : null;
    }
}
