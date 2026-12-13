package dev.longshot.pixel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.accessibilityservice.AccessibilityServiceInfo;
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
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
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
    private static Instrumentation instrumentation;
    private static UiAutomation automation;
    private static String enabledBefore;

    @BeforeClass public static void enableService() throws IOException {
        instrumentation = InstrumentationRegistry.getInstrumentation();
        // Without this flag, the test's own accessibility connection would suppress the service.
        automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        AccessibilityServiceInfo info = automation.getServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        automation.setServiceInfo(info);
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

    private void assertCapturesWholeList(CaptureFixture.Layout layout, boolean continuous) throws Exception {
        shell("logcat -c");
        try {
            capture(layout, continuous);
        } catch (AssertionError e) {
            // The service logs each frame and why a capture stopped.
            throw new AssertionError(e.getMessage() + "\n" + shell("logcat -d -s Longshot:D"), e);
        }
    }

    private void capture(CaptureFixture.Layout layout, boolean continuous) throws Exception {
        Context app = instrumentation.getTargetContext();
        Intent open = new Intent(app, CaptureFixture.class).putExtra(CaptureFixture.LAYOUT, layout.name());
        try (ActivityScenario<CaptureFixture> scenario = ActivityScenario.launch(open)) {
            // Let the dialog, sheet or keyboard settle where the user would see it.
            SystemClock.sleep(1500);
            AtomicReference<Rect> list = new AtomicReference<>(), window = new AtomicReference<>();
            AtomicReference<Bitmap> content = new AtomicReference<>();
            scenario.onActivity(activity -> {
                list.set(screenBounds(activity.target()));
                window.set(screenBounds(activity.target().getRootView()));
                content.set(activity.content());
            });
            long newestBefore = newestImage(app.getContentResolver());
            app.startActivity(new Intent(app, CaptureShortcutActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));

            await("Longshot to take the first frame", 10_000, () -> button("More") != null || button("Save") != null);
            if (continuous) {
                holdAndRelease(button("More"));
            } else {
                for (int step = 0; step < 40 && button("More") != null; step++) {
                    click(button("More"), AccessibilityNodeInfo.ACTION_CLICK);
                    await("the step to finish", 15_000, () -> button("Save") != null);
                }
            }
            await("the capture to reach the end", 90_000, () -> button("More") == null && button("Save") != null);
            click(button("Save"), AccessibilityNodeInfo.ACTION_CLICK);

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

    /** A button on Longshot's floating bar, found the way an accessibility client would. */
    private static AccessibilityNodeInfo button(String label) {
        for (AccessibilityWindowInfo window : automation.getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null) continue;
            List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByText(label);
            for (AccessibilityNodeInfo node : found) if (label.contentEquals(node.getText())) return node;
        }
        return null;
    }

    private static void click(AccessibilityNodeInfo button, int action) {
        assertNotNull("Longshot's button", button);
        assertTrue("Longshot's button accepts the action", button.performAction(action));
    }

    /**
     * Holds More like a finger, past the long-press timeout, then lifts. Android drops a swipe
     * injected while a finger is down, so continuous capture must wait for the lift to start.
     */
    private static void holdAndRelease(AccessibilityNodeInfo more) {
        assertNotNull("Longshot's More button", more);
        Rect bounds = new Rect();
        more.getBoundsInScreen(bounds);
        long down = SystemClock.uptimeMillis();
        inject(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY(), 0));
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 400);
        assertNotNull("capture waits for the finger to lift", button("More"));
        long up = SystemClock.uptimeMillis();
        inject(MotionEvent.obtain(down, up, MotionEvent.ACTION_UP, bounds.exactCenterX(), bounds.exactCenterY(), 0));
        await("continuous capture to start after the lift", 5_000, () -> button("Stop") != null || button("More") == null);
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
