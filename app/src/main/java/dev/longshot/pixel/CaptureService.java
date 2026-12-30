package dev.longshot.pixel;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.*;
import android.net.Uri;
import android.util.Size;
import android.graphics.drawable.Drawable;
import android.hardware.HardwareBuffer;
import android.os.*;
import android.util.Log;
import android.view.*;
import android.view.accessibility.*;
import android.widget.*;
import java.io.*;
import java.util.List;
import java.util.concurrent.*;

public final class CaptureService extends AccessibilityService {
    static CaptureService connected;
    static final String CONNECTION_CHANGED = "dev.longshot.pixel.CONNECTION_CHANGED";

    private void notifyConnectionChanged() {
        sendBroadcast(new android.content.Intent(CONNECTION_CHANGED).setPackage(getPackageName()));
    }
    private static final String TAG = "Longshot";
    private enum Stage { OFF, ARMED, SCROLLING, READING, READY, FINISHED, SAVING, SAVED }
    private Stage stage = Stage.OFF;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private LinearLayout bar;
    private WindowManager windows;
    private Target target;
    private Frames frames;
    private Viewport previous;
    private ScrollMotion motion;
    private static final int QUIET_MS = 100;
    private static final int OVERSCROLL_SETTLE_MS = 450;
    /** How long after a frame Chrome can still report where that frame was. */
    private static final int LATE_OFFSET_MS = 1500;
    private static final String OTHER_SCROLLER = "A different area scrolled. Save the captured portion.";
    private static final String NO_CLEAR_SWIPE = "Couldn’t find a clear place to scroll. Save the captured portion.";
    private long lastScroll, framed, overscrollDeadline;
    private File directory;
    private int generation, count, maxSwipeTravel;
    private boolean reverseList;
    private boolean continuous, swipeCanReachEnd, swipeRepeated;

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
        if ((stage != Stage.READY && stage != Stage.SCROLLING && stage != Stage.READING) || target == null || motion == null ||
                e.getEventType() != AccessibilityEvent.TYPE_VIEW_SCROLLED || e.getWindowId() != target.id() || target.node() == null) return;
        AccessibilityNodeInfo source = e.getSource();
        if (!target.node().equals(source)) {
            boolean hasOffset = e.getScrollY() > 0 || e.getMaxScrollY() > 0;
            int dx = e.getScrollDeltaX(), dy = e.getScrollDeltaY();
            if ((dx == 0 || dx == -1) && (dy == 0 || dy == -1) && !hasOffset) return;
            boolean verticalAncestor = (dx == 0 || dx == -1) && source != null && target.ancestors().contains(source);
            motion.recordOtherScroller(verticalAncestor, hasOffset, dy);
            lastScroll = SystemClock.uptimeMillis();
            return;
        }
        // Shortly after a frame, and before the next swipe moves the page, a report with no delta or a
        // backward one can say late where that frame was.
        if ((stage == Stage.READY || motion.measuring()) && SystemClock.uptimeMillis() - framed < LATE_OFFSET_MS &&
                motion.rebase(e.getScrollDeltaX(), e.getScrollDeltaY(), e.getScrollY(), e.getMaxScrollY())) return;
        motion.record(e.getScrollDeltaX(), e.getScrollDeltaY(), e.getScrollY(), e.getMaxScrollY());
        lastScroll = SystemClock.uptimeMillis();
    }
    @Override public void onInterrupt() { continuous = false; }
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
        // Keep the bar out of the home gesture's area. A tap that slides there starts the launcher's
        // recents animation, which then takes the swipe that More sends to the app.
        p.setFitInsetsTypes(WindowInsets.Type.systemBars() | WindowInsets.Type.mandatorySystemGestures());
        p.x = dp(8); p.y = dp(8);
        windows.addView(bar, p);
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
                // A cancelled touch disarms it.
                boolean[] touching = { false };
                more.setOnTouchListener((v, event) -> {
                    switch (event.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN -> touching[0] = true;
                        case MotionEvent.ACTION_UP -> {
                            touching[0] = false;
                            if (continuous) ui.post(this::step);
                        }
                        case MotionEvent.ACTION_CANCEL -> {
                            touching[0] = false;
                            continuous = false;
                        }
                        default -> {}
                    }
                    return false;
                });
                more.setOnLongClickListener(v -> { continuous = true; if (!touching[0]) step(); return true; });
                control("Save", R.drawable.ic_save, false, this::save); dismissControl("Discard capture");
            }
            case FINISHED -> { control("Save", R.drawable.ic_save, true, this::save); dismissControl("Discard capture"); }
            case READING, SCROLLING -> {
                progress(s == Stage.SCROLLING ? "Scrolling…" : "Capturing…");
                if (continuous) control("Stop", 0, false, () -> { continuous = false; show(stage); });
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
            message("Open the page you want, then tap Capture.");
        }
    }

    private void first() {
        AccessibilityWindowInfo w = Target.foreground(this);
        if (w == null) { message("Open the app or page you want to capture first."); return; }
        first(w);
    }
    private void first(AccessibilityWindowInfo w) {
        target = Target.select(w);
        motion = new ScrollMotion(getResources().getDisplayMetrics().density);
        previous = null;
        lastScroll = 0;
        overscrollDeadline = 0;
        swipeCanReachEnd = false;
        swipeRepeated = false;
        maxSwipeTravel = 0;
        if (target.window().isEmpty()) { message("This app has no visible window."); return; }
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
        AccessibilityWindowInfo window = matchingWindow();
        if (window == null) { finishStep("The app window changed. Save the captured portion."); return; }
        if (previous == null) { finishStep("This app didn’t expose a scroll area. Save the current screenshot."); return; }
        if (motion.otherScroller()) { finishStep(OTHER_SCROLLER); return; }
        var windowsOnDisplay = getWindows();
        var keyboards = Target.obstaclesAbove(window, windowsOnDisplay, true);
        Rect r = Target.swipeViewport(previous.bounds(), keyboards);
        if (r.isEmpty()) { finishStep(NO_CLEAR_SWIPE); return; }
        // Touch exploration consumes a one-finger drag. Parallel fingers leave it a normal scroll.
        boolean touchExploration = getSystemService(AccessibilityManager.class).isTouchExplorationEnabled();
        // Stop at the end of a reported range. Dragging past it can close an overlay, such as
        // Google's AI Mode pane, and move the page under the next frame.
        Integer remaining = motion.remaining();
        int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        // Touch exploration delays passing the drag through until it detects the two fingers moving.
        int gestureSlop = touchExploration ? 4 * slop : slop;
        float start = Target.swipeY(r);
        // Leave more shared content around tall attachments in reverse lists.
        float end = r.top + r.height() * (reverseList ? 0.46f : 0.33f);
        if (remaining != null) end = Math.max(end, start - remaining - gestureSlop);
        // Whole pixels: Android rounds gesture points, and a fractional endpoint can round the
        // one-pixel creep below away until the end of the hold.
        int length = Math.round(start - end);
        int spacing = touchExploration ? Math.min(dp(24), r.width() / 8) : 0;
        var obstacles = Target.obstaclesAbove(window, windowsOnDisplay, false);
        obstacles.addAll(keyboards);
        PointF touch = target.swipeStart(r, length, dp(16) + spacing, obstacles);
        if (length <= 0 || touch == null) { finishStep(NO_CLEAR_SWIPE); return; }
        int x = Math.round(touch.x), startY = Math.round(touch.y);
        maxSwipeTravel = length + 1; // The release creeps one extra pixel.
        swipeCanReachEnd = remaining != null && remaining <= maxSwipeTravel;
        boolean canOverscroll = remaining == null || swipeCanReachEnd;
        show(Stage.SCROLLING);
        int firstX = x - spacing;
        Integer secondX = touchExploration ? x + spacing : null;
        swipe(generation, swipeLegs(length), 0, firstX, secondX, startY, null, null, canOverscroll);
    }

    /** Part of a swipe at a constant speed. */
    record Leg(int pixels, int millis) {}

    /**
     * Slows a swipe down before it stops. Android predicts where a moving finger will be at the next
     * frame, so a drag that stops at full speed carries the page past the endpoint and back again.
     * The last leg holds the endpoint to release with zero velocity and leave a reliable overlap.
     * A stationary pointer injects no moves. ScrollView, which React Native lists use, reads its
     * fling velocity before it records the lift, so it would fling at the swipe's speed. Creeping
     * one pixel keeps the latest samples near zero velocity.
     */
    static List<Leg> swipeLegs(int length) {
        int slow = Math.round(length * 0.11f), slowest = Math.round(length * 0.03f);
        return List.of(new Leg(length - slow - slowest, 200), new Leg(slow, 70), new Leg(slowest, 50), new Leg(1, 120));
    }

    /** Dispatches one leg and, once it completes, the next. A second finger moves alongside when given. */
    private void swipe(int token, List<Leg> legs, int index, int firstX, Integer secondX, int y,
                       GestureDescription.StrokeDescription first, GestureDescription.StrokeDescription second,
                       boolean canOverscroll) {
        Leg leg = legs.get(index);
        int end = y - leg.pixels();
        boolean last = index == legs.size() - 1;
        var firstStroke = stroke(first, verticalPath(firstX, y, end), leg.millis(), !last);
        var secondStroke = secondX == null ? null : stroke(second, verticalPath(secondX, y, end), leg.millis(), !last);
        var gesture = new GestureDescription.Builder().addStroke(firstStroke);
        if (secondStroke != null) gesture.addStroke(secondStroke);
        boolean accepted = dispatchGesture(gesture.build(), new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription completed) {
                if (token != generation) return;
                if (last) {
                    show(Stage.READING);
                    overscrollDeadline = overscrollSettleDeadline(canOverscroll, SystemClock.uptimeMillis());
                    ui.postDelayed(() -> shoot(token, 0, 0), 32);
                    return;
                }
                swipe(token, legs, index + 1, firstX, secondX, end, firstStroke, secondStroke, canOverscroll);
            }
            @Override public void onCancelled(GestureDescription cancelled) { swipeInterrupted(token); }
        }, ui);
        if (!accepted) swipeInterrupted(token);
    }

    private void swipeInterrupted(int token) {
        if (token == generation) finishStep("The swipe was interrupted. Save the captured portion.");
    }

    private static GestureDescription.StrokeDescription stroke(GestureDescription.StrokeDescription previous, Path path,
                                                               int millis, boolean continues) {
        return previous == null ? new GestureDescription.StrokeDescription(path, 0, millis, continues)
                : previous.continueStroke(path, 0, millis, continues);
    }

    private static Path verticalPath(float x, float from, float to) {
        Path path = new Path();
        path.moveTo(x, from);
        path.lineTo(x, to);
        return path;
    }

    private void shoot(int token, int retry, int settle) {
        if (token != generation) return;
        AccessibilityWindowInfo window = matchingWindow();
        if (window == null) { finishStep("The app window changed during capture."); return; }
        if (previous != null && motion.otherScroller()) { finishStep(OTHER_SCROLLER); return; }
        if (SystemClock.uptimeMillis() - lastScroll < QUIET_MS) {
            retryAfterMotion(token, retry, settle);
            return;
        }
        if (count == 0 && settle > 0 && target.node() == null) target = Target.select(window);
        int revision = motion.revision;
        long readFrom = SystemClock.uptimeMillis();
        Viewport current = Viewport.read(target, Target.obstaclesAbove(window, getWindows(), true));
        if (count == 0 && current == null && settle < 3) {
            // Quick Tap can restore the window before its scrollable accessibility nodes are ready.
            target = new Target(target.id(), target.window(), null);
            ui.postDelayed(() -> shoot(token, retry, settle + 1), 180);
            return;
        }
        Viewport.Evidence shift = previous == null || current == null ? Viewport.Missing.INSTANCE : previous.childDistance(current);
        int originShift = previous == null || current == null ? 0 : previous.bounds().top - current.bounds().top;
        boolean webView = target.webView();
        boolean webChromeConflict = webView && shift == Viewport.Conflict.INSTANCE && originShift == 0;
        ScrollMotion.Estimate estimate = webChromeConflict ?
                motion.verifyWebDistance(previous.childDistance(current, dp(2)), maxSwipeTravel) :
                motion.distance(shift, originShift, maxSwipeTravel);
        boolean unmoved = previous != null && current != null && !motion.reported() && previous.unmoved(current);
        // Chrome can report a scroll, and move its children, well after the page moves on screen.
        if (unmoved && settle >= (webView ? 6 : 1)) {
            if (swipeRepeated) { finishStep("The page didn’t scroll any further. Save the captured portion."); return; }
            // Something else took the swipe, such as a system gesture that was still ending.
            Log.d(TAG, "The page didn't move. Swiping again.");
            swipeRepeated = true;
            show(Stage.READY);
            step();
            return;
        }
        long remeasure = previous == null || settle >= 6 ? 0 : unmoved && !webView ? 50 :
                remeasureDelay(shift, estimate, webView, originShift == 0 && motion.reverseListMotion());
        if (remeasure > 0) {
            Log.d(TAG, "Measuring again in " + remeasure + " ms: children " + shift.getClass().getSimpleName() +
                    ", estimate " + estimate + ", " + motion);
            // A list can move its last few pixels without another report to refresh cached positions.
            if (estimate == null) clearCache();
            ui.postDelayed(() -> shoot(token, retry, settle + 1), remeasure);
            return;
        }
        boolean canScroll = current != null && !motion.atReportedBottom() &&
                Target.verticalScroll(target.node()) == Target.VerticalScroll.MORE;
        boolean smallMotion = estimate != null && estimate.high() < maxSwipeTravel * 0.75;
        long stretchDelay = overscrollSettleDelay(current != null && (swipeCanReachEnd || !canScroll || smallMotion),
                overscrollDeadline, SystemClock.uptimeMillis());
        if (stretchDelay > 0) {
            ui.postDelayed(() -> shoot(token, retry, settle), stretchDelay);
            return;
        }
        long shotFrom = SystemClock.uptimeMillis();
        takeScreenshotOfWindow(target.id(), getMainExecutor(), new TakeScreenshotCallback() {
            @Override public void onFailure(int reason) {
                if (token != generation) return;
                if (reason == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && retry < 3) {
                    ui.postDelayed(() -> shoot(token, retry + 1, settle), 450);
                } else finishStep(reason == ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ? "This app protects its window from screenshots."
                        : "Android couldn’t capture this window (error " + reason + ").");
            }
            @Override public void onSuccess(ScreenshotResult shot) {
                HardwareBuffer buffer = shot.getHardwareBuffer();
                long shotAt = SystemClock.uptimeMillis();
                if (token != generation) { buffer.close(); return; }
                if (motion.revision != revision) {
                    buffer.close();
                    retryAfterMotion(token, retry, settle);
                    return;
                }
                if (matchingWindow() == null) {
                    buffer.close();
                    finishStep("The app window changed during capture.");
                    return;
                }
                reverseList = originShift == 0 && motion.reverseListMotion();
                int reverseTravel = reverseList ? maxSwipeTravel : 0;
                String motionState = motion.toString();
                motion.checkpoint();
                framed = SystemClock.uptimeMillis();
                Frames session = frames;
                Target area = target;
                worker.execute(() -> {
                    Frames.Result result;
                    Integer distance;
                    long measureFrom, writeFrom;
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
                            Rect bounds = current == null ? null : current.bounds();
                            measureFrom = SystemClock.uptimeMillis();
                            distance = session.measure(aligned, area.window(), bounds, estimate, shift, reverseTravel);
                            writeFrom = SystemClock.uptimeMillis();
                            result = session.add(aligned, area.window(), bounds, distance, directory);
                        } finally {
                            if (aligned != image) aligned.recycle();
                            image.recycle();
                        }
                    } catch (IOException | RuntimeException e) {
                        ui.post(() -> { if (token == generation) finishStep("Frame capture failed. " + e.getMessage()); });
                        return;
                    }
                    boolean scrollArea = canScroll && session.hasScrollArea();
                    long written = SystemClock.uptimeMillis();
                    String timing = "read " + (shotFrom - readFrom) + ", screenshot " + (shotAt - shotFrom) + ", copy " +
                            (measureFrom - shotAt) + ", measure " + (writeFrom - measureFrom) + ", write " + (written - writeFrom) + " ms";
                    ui.post(() -> {
                        if (token != generation) return;
                        motion.confirm(result == Frames.Result.ADDED ? distance : null);
                        // A late report can place the frame at the end of the range.
                        boolean offerMore = scrollArea && !Integer.valueOf(0).equals(motion.remaining());
                        Log.d(TAG, "Frame " + count + ": " + result + ", distance " + distance + ", estimate " + estimate +
                                ", children " + shift + ", origin shift " + originShift + ", " + motionState + "; " + timing);
                        if (result != Frames.Result.ADDED) { finishStep(result.message); return; }
                        previous = current;
                        swipeRepeated = false;
                        count++;
                        if (!offerMore) continuous = false;
                        show(offerMore ? Stage.READY : Stage.FINISHED);
                        if (continuous) step();
                    });
                });
            }
        });
    }
    /** How long to wait before measuring the same swipe again, or 0 when the estimate can be used. */
    static long remeasureDelay(Viewport.Evidence shift, ScrollMotion.Estimate estimate, boolean webView,
                               boolean reverseList) {
        // A Compose list can creep a few pixels while its children are being read, so they disagree
        // until it stops. Reading them again takes long enough that a short wait will do.
        if (estimate == null && shift == Viewport.Conflict.INSTANCE && !webView) return 50;
        // Tall messages can leave too few children to measure, however long it waits. The pixels decide.
        if (estimate == null && shift == Viewport.Missing.INSTANCE && reverseList) return 0;
        // Other reports need time to catch up: a native list can rebound after its last move, and
        // Chrome can report a WebView's final offset a few hundred milliseconds after it stops.
        if (estimate == null) return 200;
        // Only Chrome's offsets can still turn a pixel check of the children's shift into an exact distance.
        return webView && shift != Viewport.Missing.INSTANCE && estimate.checkPixels() &&
                estimate.low() == estimate.high() ? 200 : 0;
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
        if (settle >= 8) { finishStep("The page kept moving during capture. Try again once it settles."); return; }
        long remaining = QUIET_MS - (SystemClock.uptimeMillis() - lastScroll);
        ui.postDelayed(() -> shoot(token, retry, settle + 1), Math.max(16, remaining));
    }
    private void finishStep(String why) {
        Log.i(TAG, "Capture stopped after " + count + " frames: " + why);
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
        worker.execute(() -> {
            try {
                Uri uri = session.output.save(getContentResolver());
                session.close();
                ui.post(() -> { if (token == generation) showSaved(uri); });
            } catch (IOException | RuntimeException e) {
                ui.post(() -> { if (token == generation) { show(prior); message("Save failed. " + e.getMessage() + " Tap Save to retry."); } });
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
