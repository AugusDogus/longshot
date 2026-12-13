package dev.longshot.pixel;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.*;
import android.net.Uri;
import android.util.Size;
import android.graphics.drawable.Drawable;
import android.hardware.HardwareBuffer;
import android.os.*;
import android.view.*;
import android.view.accessibility.*;
import android.widget.*;
import java.io.*;
import java.util.concurrent.*;

public final class CaptureService extends AccessibilityService {
    static CaptureService connected;
    static final String CONNECTION_CHANGED = "dev.longshot.pixel.CONNECTION_CHANGED";

    private void notifyConnectionChanged() {
        sendBroadcast(new android.content.Intent(CONNECTION_CHANGED).setPackage(getPackageName()));
    }
    private enum Stage { OFF, ARMED, SCROLLING, READING, READY, FINISHED, SAVING, SAVED }
    private Stage stage = Stage.OFF;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private LinearLayout bar;
    private WindowManager windows;
    private Target target;
    private AccessibilityNodeInfo offscreenWebContent;
    private Frames frames;
    private Viewport previous;
    private ScrollMotion motion;
    private static final int QUIET_MS = 100;
    private static final int OVERSCROLL_SETTLE_MS = 450;
    private static final String OTHER_SCROLLER = "A different area scrolled. Save the captured portion.";
    private long lastScroll, framed, overscrollDeadline;
    private File directory;
    private int generation, count, maxSwipeTravel;
    private boolean continuous, swipeCanReachEnd, revealingWebContent;
    private DebugTrace trace;

    @Override protected void onServiceConnected() {
        windows = getSystemService(WindowManager.class);
        directory = getNoBackupFilesDir();
        if (stage == Stage.OFF) worker.execute(() -> {
            File[] stale = directory.listFiles();
            if (stale != null) for (File file : stale) if (file.getName().startsWith("rows-")) file.delete();
        });
        CaptureShortcutActivity.publish(this);
        connected = this;
        notifyConnectionChanged();
    }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if ((stage != Stage.READY && stage != Stage.SCROLLING && stage != Stage.READING) || target == null || motion == null || e.getEventType() != AccessibilityEvent.TYPE_VIEW_SCROLLED ||
                e.getWindowId() != target.id() || (target.node() == null && !target.pixelsOnly())) {
            if (BuildConfig.DEBUG && trace != null && e.getEventType() == AccessibilityEvent.TYPE_VIEW_SCROLLED)
                trace.scroll(e, "ignored");
            return;
        }
        if (target.pixelsOnly()) {
            // Wait for any reported motion, but only pixels can measure this window.
            motion.revision++;
            lastScroll = SystemClock.uptimeMillis();
            if (BuildConfig.DEBUG && trace != null) trace.scroll(e, "pixel_settling");
            return;
        }
        AccessibilityNodeInfo source = e.getSource();
        if (!target.node().equals(source)) {
            boolean hasOffset = e.getScrollY() > 0 || e.getMaxScrollY() > 0;
            int dx = e.getScrollDeltaX(), dy = e.getScrollDeltaY();
            if ((dx == 0 || dx == -1) && (dy == 0 || dy == -1) && !hasOffset) return;
            boolean verticalAncestor = (dx == 0 || dx == -1) && source != null && target.ancestors().contains(source);
            motion.recordOtherScroller(verticalAncestor, hasOffset, dy);
            if (BuildConfig.DEBUG && trace != null)
                trace.scroll(e, verticalAncestor ? "ancestor" : "other_scroller");
            lastScroll = SystemClock.uptimeMillis();
            return;
        }
        // Shortly after a frame, an offset with no delta is a late report of where that frame was.
        if (stage == Stage.READY && e.getScrollDeltaY() == -1 && SystemClock.uptimeMillis() - framed < 1500 && motion.rebase(e.getScrollY(), e.getMaxScrollY())) {
            if (BuildConfig.DEBUG && trace != null) trace.scroll(e, "rebase");
            return;
        }
        if (BuildConfig.DEBUG && trace != null) trace.scroll(e, "recorded");
        motion.record(e.getScrollDeltaX(), e.getScrollDeltaY(), e.getScrollY(), e.getMaxScrollY());
        lastScroll = SystemClock.uptimeMillis();
    }
    @Override public void onInterrupt() {
        if (BuildConfig.DEBUG && trace != null) trace.event("service_interrupted");
        continuous = false;
    }
    void arm() {
        if (stage == Stage.SAVED) dismiss();
        if (stage != Stage.OFF) return;
        frames = new Frames();
        count = 0;
        bar = new LinearLayout(this);
        bar.setBackgroundResource(R.drawable.toolbar_shell);
        bar.setElevation(dp(6));
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-2, -2,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.BOTTOM | Gravity.END;
        p.x = dp(8); p.y = dp(24);
        windows.addView(bar, p);
        if (BuildConfig.DEBUG) DebugTrace.watchControls(bar, () -> stage.name());
        show(Stage.ARMED);
    }
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private void message(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }
    private Button control(String label, int icon, boolean primary, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(label);
        button.setTextSize(15);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setLetterSpacing(0);
        int ink = primary ? 0xff26213e : 0xfff6f2ff;
        button.setTextColor(ink);
        button.setBackgroundTintList(null);
        button.setBackgroundResource(primary ? R.drawable.toolbar_primary : R.drawable.toolbar_secondary);
        button.setStateListAnimator(null);
        button.setMinWidth(dp(48));
        button.setMinimumWidth(dp(48));
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(12), dp(4), dp(12), dp(4));
        if (icon != 0) {
            Drawable symbol = getDrawable(icon).mutate();
            symbol.setTint(ink);
            symbol.setBounds(0, 0, dp(18), dp(18));
            button.setCompoundDrawablesRelative(symbol, null, null, null);
            button.setCompoundDrawablePadding(dp(6));
        }
        button.setOnClickListener(v -> action.run());
        bar.addView(button);
        return button;
    }

    private void dismissControl(String label) {
        ImageButton close = new ImageButton(this);
        close.setImageResource(R.drawable.ic_close);
        close.setColorFilter(0xffd1cddd);
        close.setBackgroundResource(R.drawable.toolbar_secondary);
        close.setContentDescription(label);
        close.setTooltipText(label);
        close.setOnClickListener(v -> dismiss());
        bar.addView(close, dp(48), dp(48));
    }

    private void progress(String label) {
        TextView text = new TextView(this);
        text.setText(label);
        text.setTextSize(15);
        text.setTextColor(0xfff6f2ff);
        text.setPadding(dp(14), 0, dp(14), 0);
        text.setGravity(Gravity.CENTER);
        text.setMinHeight(dp(48));
        text.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        bar.addView(text);
    }
    // More's touch listener only watches for the lift and returns false, so the button still clicks.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private void show(Stage s) {
        stage = s;
        bar.removeAllViews();
        switch (s) {
            case ARMED -> { control("Capture", R.drawable.ic_capture, true, this::first); dismissControl("Close"); }
            case READY -> {
                Button more = control("More", R.drawable.ic_more, true, this::step);
                // Android drops an injected swipe while a finger is still on the screen, so a held
                // More starts scrolling when it is released. TalkBack's long press has no finger down.
                boolean[] touching = { false };
                more.setOnTouchListener((v, event) -> {
                    int action = event.getActionMasked();
                    touching[0] = action == MotionEvent.ACTION_DOWN || (touching[0] && action == MotionEvent.ACTION_MOVE);
                    if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && continuous) ui.post(this::step);
                    return false;
                });
                more.setOnLongClickListener(v -> { continuous = true; if (!touching[0]) step(); return true; });
                control("Save", R.drawable.ic_save, false, this::save); dismissControl("Discard capture");
            }
            case FINISHED -> { control("Save", R.drawable.ic_save, true, this::save); dismissControl("Discard capture"); }
            case READING, SCROLLING -> {
                progress(s == Stage.SCROLLING ? "Scrolling…" : "Capturing…");
                if (continuous) control("Stop", 0, false, () -> {
                    if (BuildConfig.DEBUG && trace != null) trace.event("continuous_stop_requested");
                    continuous = false;
                    show(stage);
                });
            }
            case SAVING -> progress("Saving…");
            case OFF, SAVED -> {}
        }
    }
    void captureFromShortcut() {
        if (stage != Stage.OFF && stage != Stage.ARMED && stage != Stage.SAVED) return;
        arm();
        awaitPage(generation, SystemClock.uptimeMillis() + 1500);
    }

    private void awaitPage(int token, long deadline) {
        if (token != generation || stage != Stage.ARMED) return;
        if (getSystemService(android.app.KeyguardManager.class).isKeyguardLocked()) {
            if (BuildConfig.DEBUG) traceFailedStart("locked", "Unlock your phone to capture a page.");
            dismiss();
            message("Unlock your phone to capture a page.");
            return;
        }
        AccessibilityWindowInfo page = Target.foreground(this);
        if (page != null) {
            first(page);
        } else if (SystemClock.uptimeMillis() < deadline) {
            ui.postDelayed(() -> awaitPage(token, deadline), 80);
        } else {
            if (BuildConfig.DEBUG) traceFailedStart("no_window", "Open the page you want, then tap Capture.");
            message("Open the page you want, then tap Capture.");
        }
    }

    private void first() {
        AccessibilityWindowInfo w = Target.foreground(this);
        if (w == null) {
            String why = "Open the app or page you want to capture first.";
            if (BuildConfig.DEBUG) traceFailedStart("no_window", why);
            message(why);
            return;
        }
        first(w);
    }
    private void traceFailedStart(String reason, String why) {
        trace = DebugTrace.start(getExternalFilesDir("trace"), worker);
        if (trace != null) trace.stop(reason, why);
    }
    private void first(AccessibilityWindowInfo w) {
        if (BuildConfig.DEBUG) trace = DebugTrace.start(getExternalFilesDir("trace"), worker);
        target = Target.select(w);
        if (BuildConfig.DEBUG && trace != null)
            trace.event("window", "id", target.id(), "bounds", DebugTrace.bounds(target.window()),
                    "targetClass", target.node() == null ? null : String.valueOf(target.node().getClassName()),
                    "pixelsOnly", target.pixelsOnly(), "density", getResources().getDisplayMetrics().density);
        motion = new ScrollMotion(getResources().getDisplayMetrics().density);
        previous = null;
        lastScroll = 0;
        overscrollDeadline = 0;
        swipeCanReachEnd = false;
        offscreenWebContent = null;
        revealingWebContent = false;
        maxSwipeTravel = 0;
        if (target.window().isEmpty()) {
            String why = "This app has no visible window.";
            if (BuildConfig.DEBUG && trace != null) trace.stop("empty_window", why);
            message(why);
            return;
        }
        show(Stage.READING);
        int token = generation;
        // An inset dialog can regain focus with a temporary dim. Let that transition finish
        // before making its pixels the reference for the rest of the capture.
        if (target.window().left != 0 || target.window().top != 0)
            ui.postDelayed(() -> shoot(token, 0, 0), 250);
        else shoot(token, 0, 0);
    }
    private AccessibilityWindowInfo matchingWindow() {
        AccessibilityWindowInfo w = Target.foreground(this);
        if (w == null || w.getId() != target.id()) return null;
        Rect rect = new Rect();
        w.getBoundsInScreen(rect);
        return rect.equals(target.window()) ? w : null;
    }
    private void step() {
        if (stage != Stage.READY) return;
        if (BuildConfig.DEBUG && trace != null) trace.begin(count);
        AccessibilityWindowInfo window = matchingWindow();
        if (window == null) { finishStep("window_changed", "The app window changed. Save the captured portion."); return; }
        if (previous == null) { finishStep("no_scroll_area", "This app didn’t expose a scroll area. Save the current screenshot."); return; }
        if (motion.otherScroller()) { finishStep("other_scroller", OTHER_SCROLLER); return; }
        var windowsOnDisplay = getWindows();
        var keyboards = Target.obstaclesAbove(window, windowsOnDisplay, true);
        Rect r = Target.swipeViewport(previous.bounds(), keyboards);
        if (r.isEmpty()) { finishStep("no_clear_swipe", "Couldn’t find a clear place to scroll. Save the captured portion."); return; }
        revealingWebContent = offscreenWebContent != null;
        if (revealingWebContent) {
            AccessibilityNodeInfo content = offscreenWebContent;
            offscreenWebContent = null;
            revealWebContent(content, r);
            return;
        }
        float start = Target.swipeY(r);
        // Touch exploration consumes a one-finger drag. Parallel fingers leave it a normal scroll.
        boolean touchExploration = getSystemService(AccessibilityManager.class).isTouchExplorationEnabled();
        // Stop at the end of a reported range. Dragging past it can close an overlay, such as
        // Google's AI Mode pane, and move the page under the next frame.
        Integer remaining = motion.remaining();
        int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        // Touch exploration delays passing the drag through until it detects the two fingers moving.
        int gestureSlop = touchExploration ? 4 * slop : slop;
        float end = remaining == null ? r.top + r.height() * 0.33f :
                Math.max(r.top + r.height() * 0.33f, start - remaining - gestureSlop);
        if (target.pixelsOnly()) end = Math.max(end, start - FrameOverlap.maxGestureTravel(r.height()) + 1);
        float length = start - end;
        int spacing = touchExploration ? Math.min(dp(24), r.width() / 8) : 0;
        var obstacles = Target.obstaclesAbove(window, windowsOnDisplay, false);
        obstacles.addAll(keyboards);
        PointF touch = target.swipeStart(r, length, dp(16) + spacing, obstacles);
        if (touch == null) { finishStep("no_clear_swipe", "Couldn’t find a clear place to scroll. Save the captured portion."); return; }
        float x = touch.x, releaseY = touch.y - length;
        maxSwipeTravel = (int) Math.ceil(length) + 1; // The release creeps one extra pixel.
        swipeCanReachEnd = remaining != null && remaining <= maxSwipeTravel;
        boolean canOverscroll = remaining == null || swipeCanReachEnd;
        show(Stage.SCROLLING);
        if (BuildConfig.DEBUG && trace != null)
            trace.event("swipe", "window", DebugTrace.bounds(target.window()), "target", DebugTrace.bounds(r),
                    "x", x, "startY", touch.y, "endY", releaseY, "length", length,
                    "holdEndY", releaseY - 1, "swipeMs", 320, "holdMs", 120, "remaining", remaining,
                    "fingers", touchExploration ? 2 : 1);
        // Hold the endpoint briefly to release with zero velocity and leave a reliable overlap.
        float firstX = x - spacing;
        var swipe = new GestureDescription.StrokeDescription(verticalPath(firstX, touch.y, releaseY), 0, 320, true);
        var second = touchExploration ?
                new GestureDescription.StrokeDescription(verticalPath(x + spacing, touch.y, releaseY), 0, 320, true) : null;
        var drag = new GestureDescription.Builder().addStroke(swipe);
        if (second != null) drag.addStroke(second);
        int token = generation;
        GestureResultCallback failed = new GestureResultCallback() {
            @Override public void onCancelled(GestureDescription gesture) {
                if (token == generation) finishStep("swipe_interrupted", "The swipe was interrupted. Save the captured portion.");
            }
        };
        boolean accepted = dispatchGesture(drag.build(), new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription gesture) {
                if (token != generation) return;
                show(Stage.READING);
                // A stationary pointer injects no moves. ScrollView, which React Native lists use,
                // reads its fling velocity before it records the lift, so it would fling at the
                // swipe's speed. Creeping one pixel keeps the latest samples near zero velocity.
                var releases = new GestureDescription.Builder().addStroke(
                        swipe.continueStroke(verticalPath(firstX, releaseY, releaseY - 1), 0, 120, false));
                if (second != null) releases.addStroke(
                        second.continueStroke(verticalPath(x + spacing, releaseY, releaseY - 1), 0, 120, false));
                GestureDescription release = releases.build();
                if (!dispatchGesture(release, new GestureResultCallback() {
                    @Override public void onCompleted(GestureDescription g) {
                        if (token != generation) return;
                        overscrollDeadline = overscrollSettleDeadline(canOverscroll, SystemClock.uptimeMillis());
                        if (BuildConfig.DEBUG && trace != null) trace.waitFor("after_swipe", 32, 0, 0);
                        ui.postDelayed(() -> shoot(token, 0, 0), 32);
                    }
                    @Override public void onCancelled(GestureDescription g) { failed.onCancelled(g); }
                }, ui)) failed.onCancelled(release);
            }
            @Override public void onCancelled(GestureDescription gesture) { failed.onCancelled(gesture); }
        }, ui);
        if (!accepted) failed.onCancelled(null);
    }

    private static Path verticalPath(float x, float from, float to) {
        Path path = new Path();
        path.moveTo(x, from);
        path.lineTo(x, to);
        return path;
    }

    private void revealWebContent(AccessibilityNodeInfo content, Rect bounds) {
        maxSwipeTravel = FrameOverlap.maxWebTravel(bounds.width(), bounds.height());
        overscrollDeadline = 0;
        swipeCanReachEnd = false;
        show(Stage.READING);
        // Ask the web content to reveal the node without dragging past the range of a dismissible pane.
        if (!content.refresh() || !content.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId())) {
            finishStep("reveal_failed", "The page didn’t reveal the remaining content. Save the captured portion.");
            return;
        }
        int token = generation;
        if (BuildConfig.DEBUG && trace != null)
            trace.event("reveal_web_content", "maxTravel", maxSwipeTravel);
        ui.postDelayed(() -> shoot(token, 0, 0), 450);
    }

    private void shoot(int token, int retry, int settle) {
        if (token != generation) return;
        AccessibilityWindowInfo window = matchingWindow();
        if (window == null) { finishStep("window_changed", "The app window changed during capture."); return; }
        if (previous != null && motion.otherScroller()) { finishStep("other_scroller", OTHER_SCROLLER); return; }
        if (SystemClock.uptimeMillis() - lastScroll < QUIET_MS) {
            retryAfterMotion(token, retry, settle);
            return;
        }
        if (count == 0 && settle > 0 && target.node() == null) target = Target.select(window);
        int revision = motion.revision;
        Viewport current = Viewport.read(target, Target.obstaclesAbove(window, getWindows(), true));
        if (count == 0 && (current == null || target.pixelsOnly()) && settle < 3) {
            // Quick Tap can restore the window before its scrollable accessibility nodes are ready.
            target = new Target(target.id(), target.window(), null);
            if (BuildConfig.DEBUG && trace != null) trace.waitFor("waiting_for_target", 180, retry, settle);
            ui.postDelayed(() -> shoot(token, retry, settle + 1), 180);
            return;
        }
        Viewport.Evidence shift = previous == null || current == null ? Viewport.Missing.INSTANCE : previous.childDistance(current);
        int originShift = previous == null || current == null ? 0 : previous.bounds().top - current.bounds().top;
        boolean movedOrigin = originShift != 0;
        boolean pixelsOnly = target.pixelsOnly();
        boolean webChromeConflict = target.webView() && shift == Viewport.Conflict.INSTANCE && !movedOrigin;
        ScrollMotion.Estimate estimate = pixelsOnly || revealingWebContent ? ScrollMotion.Estimate.gesture(maxSwipeTravel) :
                webChromeConflict ? motion.verifyWebDistance(previous.childDistance(current, dp(2)), maxSwipeTravel) :
                        motion.distance(shift, originShift, maxSwipeTravel);
        if (settle < 6 && (shift instanceof Viewport.Distance || webChromeConflict)) {
            // Chrome can report a WebView's final offset a few hundred milliseconds after it stops.
            // While children agree on a shift that the offsets contradict, give them time to catch up.
            if (estimate == null || (!estimate.exactOverlap() && estimate.checkPixels() && estimate.low() == estimate.high())) {
                if (BuildConfig.DEBUG && trace != null) {
                    trace.measure(previous, current, shift, movedOrigin, null);
                    trace.waitFor("offset_disagrees_with_children", 200, retry, settle);
                }
                ui.postDelayed(() -> shoot(token, retry, settle + 1), 200);
                return;
            }
        }
        boolean atReportedEnd = motion.atReportedBottom() ||
                (revealingWebContent && Integer.valueOf(0).equals(motion.remaining()));
        boolean canScroll = current != null && !atReportedEnd &&
                (pixelsOnly || Target.verticalScroll(target.node()) == Target.VerticalScroll.MORE);
        boolean smallMotion = estimate != null && !estimate.exactOverlap() && estimate.high() < maxSwipeTravel * 0.75;
        long stretchDelay = overscrollSettleDelay(current != null && (pixelsOnly || swipeCanReachEnd || !canScroll || smallMotion),
                overscrollDeadline, SystemClock.uptimeMillis());
        if (stretchDelay > 0) {
            if (BuildConfig.DEBUG && trace != null) trace.waitFor("overscroll_settling", stretchDelay, retry, settle);
            ui.postDelayed(() -> shoot(token, retry, settle), stretchDelay);
            return;
        }
        AccessibilityNodeInfo nextWebContent = current == null || !atReportedEnd ? null :
                target.webContentBelow(current.bounds(), dp(3),
                        FrameOverlap.maxWebTravel(current.bounds().width(), current.bounds().height()));
        takeScreenshotOfWindow(target.id(), getMainExecutor(), new TakeScreenshotCallback() {
            @Override public void onFailure(int reason) {
                if (token != generation) return;
                if (reason == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && retry < 3) {
                    if (BuildConfig.DEBUG && trace != null) trace.waitFor("screenshot_rate_limit", 450, retry, settle);
                    ui.postDelayed(() -> shoot(token, retry + 1, settle), 450);
                } else finishStep(reason == ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ? "secure_window" : "screenshot_error",
                        reason == ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ? "This app protects its window from screenshots."
                        : "Android couldn’t capture this window (error " + reason + ").");
            }
            @Override public void onSuccess(ScreenshotResult shot) {
                HardwareBuffer buffer = shot.getHardwareBuffer();
                if (token != generation) { buffer.close(); return; }
                if (motion.revision != revision) {
                    buffer.close();
                    if (BuildConfig.DEBUG && trace != null)
                        trace.event("screenshot_rejected", "reason", "scroll_revision_changed");
                    retryAfterMotion(token, retry, settle);
                    return;
                }
                if (matchingWindow() == null) {
                    buffer.close();
                    finishStep("window_changed", "The app window changed during capture.");
                    return;
                }
                DebugTrace debug = BuildConfig.DEBUG ? trace : null;
                String rawName = debug == null ? null : debug.nextFrame();
                motion.checkpoint();
                Frames session = frames;
                Target area = target;
                boolean webView = area.webView();
                worker.execute(() -> {
                    Frames.Result result;
                    boolean written = false;
                    Integer distance, seamY;
                    try (buffer) {
                        Bitmap gpu = Bitmap.wrapHardwareBuffer(buffer, shot.getColorSpace());
                        if (gpu == null) throw new IOException("Android returned an unreadable screenshot.");
                        Bitmap image;
                        try { image = gpu.copy(Bitmap.Config.ARGB_8888, false); }
                        finally { gpu.recycle(); }
                        if (image == null) throw new IOException("There is not enough memory for this frame.");
                        Bitmap aligned = image;
                        try {
                            aligned = Frames.alignWindow(image, area.window());
                            if (debug != null) written = debug.writeFrame(rawName, aligned);
                            Rect bounds = current == null ? null : current.bounds();
                            var alignment = session.measure(aligned, area.window(), bounds, estimate, webView);
                            distance = alignment == null ? null : alignment.distance();
                            seamY = alignment == null ? null : alignment.seamY();
                            result = session.add(aligned, area.window(), bounds, distance, seamY, directory);
                        } finally {
                            if (aligned != image) aligned.recycle();
                            image.recycle();
                        }
                    } catch (IOException | RuntimeException e) {
                        boolean rawWritten = written;
                        ui.post(() -> {
                            if (token != generation) return;
                            if (debug != null) debug.frame(rawName, rawWritten, area.window(), current, null, null, "ERROR");
                            finishStep("frame_error", "Frame capture failed. " + e.getMessage());
                        });
                        return;
                    }
                    boolean offerMore = (canScroll || nextWebContent != null) && session.hasScrollArea();
                    boolean rawWritten = written;
                    ui.post(() -> {
                        if (token != generation) return;
                        if (debug != null) {
                            debug.measure(previous, current, shift, movedOrigin, distance);
                            debug.frame(rawName, rawWritten, area.window(), current, distance, seamY, result.name());
                        }
                        if (result != Frames.Result.ADDED) { finishStep(result.name(), result.message); return; }
                        motion.confirmDistance(distance);
                        previous = current;
                        offscreenWebContent = nextWebContent;
                        framed = SystemClock.uptimeMillis();
                        count++;
                        if (!offerMore) continuous = false;
                        if (debug != null && !offerMore)
                            debug.stop(current == null || !session.hasScrollArea() ? "no_scroll_area" : "end_of_page", null);
                        show(offerMore ? Stage.READY : Stage.FINISHED);
                        if (continuous) step();
                    });
                });
            }
        });
    }
    static long overscrollSettleDeadline(boolean canOverscroll, long releasedAt) {
        // A swipe with no range, or one aimed at the end, can pull past it. Android's EdgeEffect spring
        // begins relaxing at lift, after the last scroll event, and child bounds omit the stretch.
        return canOverscroll ? releasedAt + OVERSCROLL_SETTLE_MS : 0;
    }

    static long overscrollSettleDelay(boolean reachedEnd, long deadline, long now) {
        return reachedEnd ? Math.max(0, deadline - now) : 0;
    }

    private void retryAfterMotion(int token, int retry, int settle) {
        if (settle >= 8) { finishStep("unsettled", "The page kept moving during capture. Try again once it settles."); return; }
        long remaining = QUIET_MS - (SystemClock.uptimeMillis() - lastScroll);
        if (BuildConfig.DEBUG && trace != null) trace.waitFor("scroll_in_progress", Math.max(16, remaining), retry, settle);
        ui.postDelayed(() -> shoot(token, retry, settle + 1), Math.max(16, remaining));
    }
    private void finishStep(String reason, String why) {
        if (BuildConfig.DEBUG && trace != null) trace.stop(reason, why);
        continuous = false;
        if (count == 0 && frames != null) {
            worker.execute(frames::close);
            frames = new Frames();
        }
        message(why);
        show(count == 0 ? Stage.ARMED : Stage.FINISHED);
    }
    private void save() {
        Stage prior = stage;
        show(Stage.SAVING);
        int token = generation;
        Frames session = frames;
        DebugTrace debug = BuildConfig.DEBUG ? trace : null;
        worker.execute(() -> {
            try {
                Uri uri = session.output.save(getContentResolver());
                var output = debug == null ? null :
                        DebugTrace.saved(getContentResolver(), uri, session.output.width, session.output.height);
                session.close();
                ui.post(() -> {
                    if (token != generation) return;
                    if (debug != null) debug.saved(output);
                    showSaved(uri);
                });
            } catch (IOException | RuntimeException e) {
                ui.post(() -> {
                    if (token != generation) return;
                    show(prior);
                    String why = "Save failed. " + e.getMessage() + " Tap Save to retry.";
                    if (debug != null) debug.event("save_error", "message", why);
                    message(why);
                });
            }
        });
    }
    private void showSaved(Uri uri) {
        show(Stage.SAVED);
        frames = null;
        target = null;
        previous = null;
        motion = null;
        int token = generation;
        View card = LayoutInflater.from(this).inflate(R.layout.saved_screenshot, bar, false);
        bar.addView(card);
        ImageButton thumbnail = card.findViewById(R.id.preview);
        thumbnail.setOnClickListener(v -> openSaved(uri, SavedScreenshot.Action.VIEW));
        card.findViewById(R.id.edit).setOnClickListener(v -> openSaved(uri, SavedScreenshot.Action.EDIT));
        card.findViewById(R.id.share).setOnClickListener(v -> openSaved(uri, SavedScreenshot.Action.SHARE));
        card.findViewById(R.id.close).setOnClickListener(v -> dismiss());
        card.announceForAccessibility(getString(R.string.screenshot_saved));
        AccessibilityManager access = getSystemService(AccessibilityManager.class);
        int timeout = access.getRecommendedTimeoutMillis(12000, AccessibilityManager.FLAG_CONTENT_CONTROLS |
                AccessibilityManager.FLAG_CONTENT_ICONS | AccessibilityManager.FLAG_CONTENT_TEXT);
        ui.postDelayed(() -> { if (token == generation && stage == Stage.SAVED) dismiss(); }, timeout);
        worker.execute(() -> {
            try {
                Bitmap preview = getContentResolver().loadThumbnail(uri, new Size(dp(64), dp(80)), null);
                ui.post(() -> { if (token == generation && stage == Stage.SAVED) thumbnail.setImageBitmap(preview); });
            } catch (IOException | RuntimeException e) {
                // The saved image and all card actions are available even if the provider lacks a thumbnail.
                android.util.Log.w("Longshot", "Saved screenshot thumbnail unavailable", e);
            }
        });
    }

    private void openSaved(Uri uri, SavedScreenshot.Action action) {
        try {
            SavedScreenshot.open(this, uri, action);
            dismiss();
        } catch (android.content.ActivityNotFoundException | SecurityException e) {
            message("Android couldn’t open that action. Your screenshot is saved in Pictures/Longshot.");
        }
    }

    private void dismiss() {
        if (BuildConfig.DEBUG) {
            if (trace != null) trace.end("dismissed");
            trace = null;
            DebugTrace.controlsOff();
        }
        generation++;
        continuous = false;
        stage = Stage.OFF;
        if (bar != null) windows.removeView(bar);
        bar = null;
        if (frames != null) worker.execute(frames::close);
        frames = null;
        target = null;
        previous = null;
        motion = null;
    }
    @Override public void onDestroy() {
        if (connected == this) {
            connected = null;
            notifyConnectionChanged();
        }
        dismiss();
        super.onDestroy();
    }
}
