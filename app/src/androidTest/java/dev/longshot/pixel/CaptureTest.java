package dev.longshot.pixel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.Rect;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.view.inspector.WindowInspector;
import android.widget.Button;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Captures fixture lists on a real device or emulator with the running service, then checks
 * every row of the saved image against the list's own drawing. A wrong distance repeats or drops
 * rows, which shows up as rows that don't match.
 */
@RunWith(AndroidJUnit4.class)
public class CaptureTest {
    private static final String SERVICE = "dev.longshot.pixel/dev.longshot.pixel.CaptureService";
    /** Mean RGB difference per channel above which a row doesn't match. Text antialiasing differs slightly. */
    private static final double ROW_TOLERANCE = 6;
    /** Pixels a list can move back as touch positions round. */
    private static final int ROUNDING = 2;
    private static Instrumentation instrumentation;
    private static UiAutomation automation;
    private static String enabledBefore;

    @BeforeClass public static void enableService() throws IOException {
        instrumentation = InstrumentationRegistry.getInstrumentation();
        // Without this flag, the test's own accessibility connection would suppress the service.
        automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        enabledBefore = shell("settings get secure enabled_accessibility_services").trim();
        if (!enabledBefore.contains(SERVICE)) {
            String services = enabledBefore.isEmpty() || enabledBefore.equals("null") ? SERVICE : enabledBefore + ":" + SERVICE;
            shell("settings put secure enabled_accessibility_services " + services);
        }
        shell("settings put secure accessibility_enabled 1");
        await("the Longshot service to connect", 10_000, () -> CaptureService.connected != null);
    }

    @AfterClass public static void restoreServices() throws IOException {
        if (enabledBefore != null && !enabledBefore.contains(SERVICE))
            shell(enabledBefore.isEmpty() || enabledBefore.equals("null")
                    ? "settings delete secure enabled_accessibility_services"
                    : "settings put secure enabled_accessibility_services " + enabledBefore);
    }

    @Test public void capturesAListToItsEnd() throws Exception {
        assertCapturesWholeList(CaptureFixture.Layout.PAGE, false);
    }

    @Test public void continuousCaptureReachesTheEnd() throws Exception {
        assertCapturesWholeList(CaptureFixture.Layout.PAGE, true);
    }

    @Test public void capturesABottomSheetOverAPage() throws Exception {
        assertCapturesWholeList(CaptureFixture.Layout.SHEET, false);
    }

    @Test public void capturesAScrollableDialog() throws Exception {
        assertCapturesWholeList(CaptureFixture.Layout.DIALOG, false);
    }

    @Test public void capturesAListAboveTheKeyboard() throws Exception {
        assertCapturesWholeList(CaptureFixture.Layout.KEYBOARD, false);
    }

    @Test public void swipesAgainWhenSomethingElseTakesTheSwipe() throws Exception {
        assertCapturesWholeList(CaptureFixture.Layout.PAGE, false, true);
    }

    private void assertCapturesWholeList(CaptureFixture.Layout layout, boolean continuous) throws Exception {
        assertCapturesWholeList(layout, continuous, false);
    }

    private void assertCapturesWholeList(CaptureFixture.Layout layout, boolean continuous, boolean loseSwipe) throws Exception {
        shell("logcat -c");
        try {
            capture(layout, continuous, loseSwipe);
        } catch (AssertionError e) {
            // The service logs each frame and why a capture stopped.
            throw new AssertionError(e.getMessage() + "\n" + shell("logcat -d -s Longshot:D"), e);
        }
    }

    private void capture(CaptureFixture.Layout layout, boolean continuous, boolean loseSwipe) throws Exception {
        Context app = instrumentation.getTargetContext();
        Intent open = new Intent(app, CaptureFixture.class).putExtra(CaptureFixture.LAYOUT, layout.name());
        try (ActivityScenario<CaptureFixture> scenario = ActivityScenario.launch(open)) {
            // Let the dialog, sheet or keyboard settle where the user would see it.
            SystemClock.sleep(1500);
            AtomicReference<Rect> list = new AtomicReference<>(), window = new AtomicReference<>();
            AtomicReference<Bitmap> content = new AtomicReference<>();
            AtomicInteger scrolledBack = new AtomicInteger();
            scenario.onActivity(activity -> {
                list.set(screenBounds(activity.target()));
                window.set(screenBounds(activity.target().getRootView()));
                content.set(activity.content());
                activity.target().setOnScrollChangeListener((view, x, y, oldX, oldY) ->
                        scrolledBack.accumulateAndGet(oldY - y, Math::max));
                if (loseSwipe) activity.target().setOnTouchListener((view, event) -> {
                    if (event.getActionMasked() == MotionEvent.ACTION_UP) view.setOnTouchListener(null);
                    return true;
                });
            });
            long newestBefore = newestImage(app.getContentResolver());
            app.startActivity(new Intent(app, CaptureShortcutActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));

            await("Longshot to take the first frame", 10_000, () -> barLabels().contains("Save"));
            assertBarClearOfHomeGesture(app);
            if (continuous) {
                holdAndRelease();
            } else {
                for (int step = 0; step < 40 && offersMore(); step++) {
                    onButton("More", Button::performClick);
                    await("the step to finish", 15_000, () -> barLabels().contains("Save"));
                }
            }
            await("the capture to reach the end", 90_000, CaptureTest::finished);
            assertTrue("a swipe overshot and scrolled back " + scrolledBack.get() + " px", scrolledBack.get() <= ROUNDING);
            onButton("Save", Button::performClick);

            Uri saved = awaitSavedImage(app.getContentResolver(), newestBefore);
            try {
                Bitmap image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.getContentResolver(), saved),
                        (decoder, info, source) -> decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE));
                assertMatches(image, window.get(), list.get(), content.get());
            } finally {
                app.getContentResolver().delete(saved, null, null);
            }
        }
    }

    /**
     * The saved image is the first frame's top, the list's content, then the last frame's bottom.
     * The content between must be the whole list, row for row.
     */
    private static void assertMatches(Bitmap image, Rect window, Rect list, Bitmap content) {
        int top = list.top - window.top, bottom = window.bottom - list.bottom;
        int rows = image.getHeight() - top - bottom;
        assertEquals("captured list height", content.getHeight(), rows);
        int left = list.left - window.left, width = list.width();
        int[] actual = new int[width], expected = new int[width];
        int wrong = 0, firstWrong = -1;
        for (int y = 0; y < rows; y++) {
            image.getPixels(actual, 0, width, left, top + y, width, 1);
            content.getPixels(expected, 0, width, 0, y, width, 1);
            if (meanDifference(actual, expected) > ROW_TOLERANCE) {
                if (firstWrong < 0) firstWrong = y;
                wrong++;
            }
        }
        assertEquals("rows that differ from the list, first at content row " + firstWrong, 0, wrong);
    }

    private static double meanDifference(int[] a, int[] b) {
        long sum = 0;
        for (int i = 0; i < a.length; i++) {
            sum += Math.abs((a[i] & 255) - (b[i] & 255))
                    + Math.abs(((a[i] >> 8) & 255) - ((b[i] >> 8) & 255))
                    + Math.abs(((a[i] >> 16) & 255) - ((b[i] >> 16) & 255));
        }
        return sum / (3.0 * a.length);
    }

    private static Rect screenBounds(View view) {
        int[] xy = new int[2];
        view.getLocationOnScreen(xy);
        return new Rect(xy[0], xy[1], xy[0] + view.getWidth(), xy[1] + view.getHeight());
    }

    /** A tap that slides into the home gesture's area starts the launcher, which takes the next swipe. */
    private static void assertBarClearOfHomeGesture(Context app) {
        WindowMetrics screen = app.getSystemService(WindowManager.class).getMaximumWindowMetrics();
        int gestureTop = screen.getBounds().bottom -
                screen.getWindowInsets().getInsets(WindowInsets.Type.mandatorySystemGestures()).bottom;
        Rect bar = new Rect();
        onButton("Save", save -> bar.set(screenBounds(save.getRootView())));
        assertTrue("the bar " + bar + " ends above the home gesture at " + gestureTop, !bar.isEmpty() && bar.bottom <= gestureTop);
    }

    /**
     * The labels on Longshot's floating bar. The service runs in this process, so one read on the
     * main thread sees a whole stage, never the bar halfway between two.
     */
    private static Set<String> barLabels() {
        Set<String> labels = new HashSet<>();
        instrumentation.runOnMainSync(() -> {
            for (Button button : barButtons()) labels.add(button.getText().toString());
        });
        return labels;
    }

    /** Main thread. */
    private static List<Button> barButtons() {
        List<Button> buttons = new ArrayList<>();
        for (View window : WindowInspector.getGlobalWindowViews())
            if (window.getContext() == CaptureService.connected && window instanceof ViewGroup bar)
                for (int i = 0; i < bar.getChildCount(); i++) if (bar.getChildAt(i) instanceof Button button) buttons.add(button);
        return buttons;
    }

    private static boolean offersMore() { return barLabels().contains("More"); }

    private static boolean finished() {
        Set<String> labels = barLabels();
        return labels.contains("Save") && !labels.contains("More");
    }

    /** Runs an action on a button, and fails if the bar doesn't have it. */
    private static void onButton(String label, Consumer<Button> action) {
        AtomicBoolean found = new AtomicBoolean();
        instrumentation.runOnMainSync(() -> {
            for (Button button : barButtons()) if (label.contentEquals(button.getText())) {
                found.set(true);
                action.accept(button);
                return;
            }
        });
        assertTrue("Longshot's " + label + " button is on the bar", found.get());
    }

    /**
     * Holds More like a finger, past the long-press timeout, then lifts. Android drops a swipe
     * injected while a finger is down, so continuous capture must wait for the lift to start.
     */
    private static void holdAndRelease() {
        // The bar grows as its buttons change. Touch More where it ends up, not where Save will be.
        Rect bounds = new Rect(), before = new Rect();
        await("the More button to settle", 5_000, () -> {
            before.set(bounds);
            onButton("More", more -> bounds.set(screenBounds(more)));
            return !bounds.isEmpty() && bounds.equals(before);
        });
        long down = SystemClock.uptimeMillis();
        inject(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY(), 0));
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 400);
        assertTrue("capture waits for the finger to lift", offersMore());
        long up = SystemClock.uptimeMillis();
        inject(MotionEvent.obtain(down, up, MotionEvent.ACTION_UP, bounds.exactCenterX(), bounds.exactCenterY(), 0));
        await("continuous capture to start after the lift", 5_000, () -> !offersMore());
    }

    private static void inject(MotionEvent event) {
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        assertTrue("touch injected", automation.injectInputEvent(event, true));
        event.recycle();
    }

    /** The newest image ID, so the test only ever reads and deletes the image it saved. */
    private static long newestImage(ContentResolver resolver) {
        try (Cursor row = resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                new String[] {MediaStore.Images.Media._ID}, null, null, MediaStore.Images.Media._ID + " DESC")) {
            return row != null && row.moveToFirst() ? row.getLong(0) : 0;
        }
    }

    private static Uri awaitSavedImage(ContentResolver resolver, long newestBefore) {
        AtomicReference<Uri> saved = new AtomicReference<>();
        await("the capture to be saved", 30_000, () -> {
            try (Cursor row = resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    new String[] {MediaStore.Images.Media._ID},
                    MediaStore.Images.Media.RELATIVE_PATH + " LIKE ? AND " + MediaStore.Images.Media._ID + " > ?",
                    new String[] {"Pictures/Longshot%", Long.toString(newestBefore)},
                    MediaStore.Images.Media._ID + " DESC")) {
                if (row == null || !row.moveToFirst()) return false;
                saved.set(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, row.getLong(0)));
                return true;
            }
        });
        return saved.get();
    }

    private static void await(String what, long timeoutMs, BooleanSupplier done) {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        while (!done.getAsBoolean()) {
            if (SystemClock.uptimeMillis() > deadline) fail("Timed out waiting for " + what + ".");
            SystemClock.sleep(100);
        }
    }

    private static String shell(String command) throws IOException {
        try (ParcelFileDescriptor output = automation.executeShellCommand(command);
             FileInputStream in = new ParcelFileDescriptor.AutoCloseInputStream(output)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
