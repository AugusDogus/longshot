package dev.longshot.pixel;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.Paint;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.BitmapFactory;
import java.io.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class FramesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final int WIDTH = 480, HEIGHT = 800, TOP = 64, FOOT = 30;

    @Test public void trimsBalancedWindowShadowsAndKeepsTheScrollArea() throws Exception {
        Bitmap padded = Bitmap.createBitmap(24, 28, Bitmap.Config.ARGB_8888);
        padded.eraseColor(Color.argb(32, 0, 0, 0));
        Paint paint = new Paint();
        paint.setColor(Color.BLUE);
        new Canvas(padded).drawRect(2, 4, 22, 24, paint);
        Rect window = new Rect(50, 70, 70, 90);
        Bitmap aligned = Frames.alignWindow(padded, window);
        try (Frames frames = new Frames()) {
            assertNotSame(padded, aligned);
            assertEquals(Frames.Result.ADDED, frames.add(aligned, window, window, null, temp.getRoot()));
            assertEquals(20, frames.output.width);
            assertEquals(20, frames.output.height);
            assertTrue(frames.hasScrollArea());
            assertFalse(padded.isRecycled());
            assertEquals(Color.BLUE, padded.getPixel(2, 4));
            padded.setPixel(0, 0, Color.RED);
            assertSame(padded, Frames.alignWindow(padded, window));
        } finally {
            if (aligned != padded) aligned.recycle();
            padded.recycle();
        }
    }

    @Test public void exportsEveryRowOnceWithPinnedControlsAndAnUnevenFinalStep() throws Exception {
        int[] offsets = {0, 275, 543, 816, 843};
        int finalOffset = offsets[offsets.length-1];
        Bitmap expected = Bitmap.createBitmap(WIDTH, HEIGHT + finalOffset, Bitmap.Config.ARGB_8888);
        expected.eraseColor(Color.WHITE);
        Canvas canvas = new Canvas(expected);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(15);
        paint.setColor(Color.DKGRAY);
        java.util.Random random = new java.util.Random(831);
        for (int y = TOP + 22; y < expected.getHeight() - FOOT; y += 24)
            canvas.drawText("Entry " + y + "    " + Long.toUnsignedString(random.nextLong(), 36) +
                    "    " + Long.toUnsignedString(random.nextLong(), 36), 20, y, paint);
        paint.setColor(Color.rgb(32, 61, 42)); canvas.drawRect(0, 0, WIDTH, TOP, paint);
        paint.setColor(Color.GRAY); canvas.drawRect(0, expected.getHeight()-FOOT, WIDTH, expected.getHeight(), paint);

        Rect window = new Rect(0, 0, WIDTH, HEIGHT);
        Rect viewport = new Rect(0, TOP, WIDTH, HEIGHT-FOOT);
        int previous = 0;
        try (Frames frames = new Frames()) {
            for (int offset : offsets) {
                Bitmap view = viewport(expected, offset);
                try {
                    int shift = offset - previous;
                    var estimate = shift == 0 ? null : ScrollMotion.Estimate.between(shift - 1, shift);
                    Integer measured = frames.measure(view, window, viewport, estimate, Viewport.Missing.INSTANCE, 0);
                    assertEquals("Scroll offset " + offset, shift == 0 ? null : Integer.valueOf(shift), measured);
                    assertEquals(Frames.Result.ADDED, frames.add(view, window, viewport, measured, temp.getRoot()));
                }
                finally { view.recycle(); }
                previous = offset;
            }
            Bitmap end = viewport(expected, finalOffset);
            try { assertEquals(Frames.Result.STILL, frames.add(end, window, viewport, 0, temp.getRoot())); }
            finally { end.recycle(); }
            Bitmap unrelated = viewport(expected, 0);
            try {
                assertEquals(Frames.Result.UNMEASURED, frames.add(unrelated, window, viewport, null, temp.getRoot()));
                assertEquals(Frames.Result.GAP, frames.add(unrelated, window, viewport, HEIGHT, temp.getRoot()));
            } finally { unrelated.recycle(); }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            frames.output.writePng(output);
            byte[] png = output.toByteArray();
            Bitmap actual = BitmapFactory.decodeByteArray(png, 0, png.length);
            assertEquals(expected.getHeight(), actual.getHeight());
            assertEquals(WIDTH, actual.getWidth());
            int[] want = new int[WIDTH], got = new int[WIDTH];
            for (int y = 0; y < expected.getHeight(); y++) {
                expected.getPixels(want, 0, WIDTH, 0, y, WIDTH, 1);
                actual.getPixels(got, 0, WIDTH, 0, y, WIDTH, 1);
                assertArrayEquals("Decoded PNG row " + y, want, got);
            }
        }
        assertEquals(0, temp.getRoot().listFiles().length);
    }

    @Test public void finalJoinKeepsMovingMediaEntirelyInTheNewFrame() throws Exception {
        assertJoinsAroundMovingMedia(56, 56);
    }

    @Test public void joinsAroundMovingMediaWhenTheListDriftedAfterItsChildrenWereRead() throws Exception {
        assertJoinsAroundMovingMedia(56, 54);
    }

    private void assertJoinsAroundMovingMedia(int shift, int children) throws Exception {
        Bitmap expected = page(WIDTH, HEIGHT + shift, TOP, FOOT, 123);
        Bitmap before = viewport(expected, 0).copy(Bitmap.Config.ARGB_8888, true);
        Bitmap after = viewport(expected, shift);
        Paint media = new Paint();
        media.setColor(Color.BLUE);
        new Canvas(before).drawRect(0, 400, WIDTH, HEIGHT - FOOT, media);
        Rect window = new Rect(0, 0, WIDTH, HEIGHT);
        Rect area = new Rect(0, TOP, WIDTH, HEIGHT - FOOT);
        try (Frames frames = new Frames()) {
            frames.measure(before, window, area, null, Viewport.Missing.INSTANCE, 0);
            assertEquals(Frames.Result.ADDED, frames.add(before, window, area, null, temp.getRoot()));
            Integer distance = frames.measure(after, window, area, shift == children ?
                    ScrollMotion.Estimate.between(shift, shift) : ScrollMotion.Estimate.between(children - 3, children + 3),
                    new Viewport.Distance(children, 6, children), 0);
            assertEquals(Integer.valueOf(shift), distance);
            assertEquals(Frames.Result.ADDED, frames.add(after, window, area, distance, temp.getRoot()));
            assertRows(expected, 0, WIDTH, WIDTH, export(frames));
        }
    }

    @Test public void reverseListWithNoCompleteChildrenNeedsVerifiedPixels() throws Exception {
        assertJoinsAReverseList(Viewport.Missing.INSTANCE, null, 220);
    }

    @Test public void reverseListMayDriftAfterItsChildrenWereRead() throws Exception {
        var motion = new ScrollMotion(3);
        motion.record(-1, -1, 7549, 7649);
        motion.record(-1, -1, 5506, 5606);
        var children = new Viewport.Distance(218, 2, 218);
        assertJoinsAReverseList(children, motion.distance(children, 0, 240), 220);
        // Pixels that contradict the children are still refused.
        var elsewhere = new Viewport.Distance(150, 2, 150);
        assertJoinsAReverseList(elsewhere, motion.distance(elsewhere, 0, 240), null);
    }

    private void assertJoinsAReverseList(Viewport.Evidence children, ScrollMotion.Estimate estimate, Integer distance)
            throws Exception {
        int shift = 220;
        Bitmap expected = page(WIDTH, HEIGHT + shift, TOP, FOOT, 77);
        Bitmap before = viewport(expected, 0);
        Bitmap after = viewport(expected, shift);
        Rect window = new Rect(0, 0, WIDTH, HEIGHT);
        Rect area = new Rect(0, TOP, WIDTH, HEIGHT - FOOT);
        try (Frames frames = new Frames()) {
            frames.measure(before, window, area, null, Viewport.Missing.INSTANCE, 0);
            assertEquals(Frames.Result.ADDED, frames.add(before, window, area, null, temp.getRoot()));
            Integer measured = frames.measure(after, window, area, estimate, children, 240);
            assertEquals(distance, measured);
            if (distance == null) return;
            assertEquals(Frames.Result.ADDED, frames.add(after, window, area, measured, temp.getRoot()));
            assertRows(expected, 0, WIDTH, WIDTH, export(frames));
        }
    }

    private static Bitmap viewport(Bitmap expected, int offset) {
        return frame(expected, HEIGHT, TOP, FOOT, offset);
    }

    /** A page of numbered rows under a {@code top} strip and over a {@code foot} strip. */
    private static Bitmap page(int width, int height, int top, int foot, long seed) {
        Bitmap page = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        page.eraseColor(Color.WHITE);
        Canvas canvas = new Canvas(page);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(15);
        paint.setColor(Color.DKGRAY);
        java.util.Random random = new java.util.Random(seed);
        for (int y = top + 22; y < height - foot; y += 24)
            canvas.drawText("Entry " + y + "    " + Long.toUnsignedString(random.nextLong(), 36) +
                    "    " + Long.toUnsignedString(random.nextLong(), 36), 20, y, paint);
        paint.setColor(Color.rgb(32, 61, 42)); canvas.drawRect(0, 0, width, top, paint);
        paint.setColor(Color.GRAY); canvas.drawRect(0, height - foot, width, height, paint);
        return page;
    }

    /** What the app's window shows with the page scrolled {@code offset} pixels. */
    private static Bitmap frame(Bitmap page, int height, int top, int foot, int offset) {
        int width = page.getWidth();
        int[] pixels = new int[width * height];
        page.getPixels(pixels, 0, width, 0, 0, width, top);
        page.getPixels(pixels, top * width, width, 0, top + offset, width, height - top - foot);
        page.getPixels(pixels, (height - foot) * width, width, 0, page.getHeight() - foot, width, foot);
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888);
    }

    private static Bitmap export(Frames frames) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        frames.output.writePng(output);
        byte[] png = output.toByteArray();
        return BitmapFactory.decodeByteArray(png, 0, png.length);
    }

    /** Every row of {@code expected} must appear once in the saved image, in the columns {@code x} to {@code x + w}. */
    private static void assertRows(Bitmap expected, int x, int w, int imageWidth, Bitmap actual) {
        assertEquals(expected.getHeight(), actual.getHeight());
        assertEquals(imageWidth, actual.getWidth());
        int[] want = new int[w], got = new int[w];
        for (int y = 0; y < expected.getHeight(); y++) {
            expected.getPixels(want, 0, w, x, y, w, 1);
            actual.getPixels(got, 0, w, x, y, w, 1);
            assertArrayEquals("Row " + y, want, got);
        }
    }

    private void add(Frames frames, Bitmap view, Rect window, Rect area, Integer distance, Frames.Result result) throws IOException {
        try { assertEquals(result, frames.add(view, window, area, distance, temp.getRoot())); }
        finally { view.recycle(); }
    }

    @Test public void joinsFramesFromAWindowBelowTheScreenOrigin() throws Exception {
        // Split screen with the app on the bottom. Window and area are in screen coordinates.
        int[] offsets = {0, 275, 543, 816, 843};
        Bitmap expected = page(WIDTH, HEIGHT + 843, TOP, FOOT, 831);
        Rect window = new Rect(0, 1300, WIDTH, 1300 + HEIGHT), area = new Rect(0, 1300 + TOP, WIDTH, 1300 + HEIGHT - FOOT);
        int previous = 0;
        try (Frames frames = new Frames()) {
            for (int offset : offsets) {
                add(frames, frame(expected, HEIGHT, TOP, FOOT, offset), window, area, offset - previous, Frames.Result.ADDED);
                previous = offset;
            }
            assertRows(expected, 0, WIDTH, WIDTH, export(frames));
        }
        assertEquals(0, temp.getRoot().listFiles().length);
    }

    @Test public void exportsALandscapeWindowWithoutPinnedBars() throws Exception {
        int width = 2400, height = 1080;
        int[] offsets = {0, 431, 917, 1200};
        Bitmap expected = page(width, height + 1200, 0, 0, 831);
        Rect window = new Rect(0, 0, width, height);
        int previous = 0;
        try (Frames frames = new Frames()) {
            for (int offset : offsets) {
                add(frames, frame(expected, height, 0, 0, offset), window, window, offset - previous, Frames.Result.ADDED);
                previous = offset;
            }
            assertRows(expected, 0, width, width, export(frames));
        }
    }

    @Test public void stitchesTheScrollingPaneBesideAStaticOne() throws Exception {
        // Landscape mail: the list on the left scrolls, the message on the right stays.
        int pane = 1200, height = 1080;
        int[] offsets = {0, 420, 900};
        Bitmap list = page(pane, height + 900, 0, 0, 831), detail = page(pane, height, 0, 0, 97);
        Rect window = new Rect(0, 0, 2 * pane, height), area = new Rect(0, 0, pane, height);
        int previous = 0;
        try (Frames frames = new Frames()) {
            for (int offset : offsets) {
                Bitmap view = Bitmap.createBitmap(2 * pane, height, Bitmap.Config.ARGB_8888);
                new Canvas(view).drawBitmap(frame(list, height, 0, 0, offset), 0, 0, null);
                new Canvas(view).drawBitmap(frame(detail, height, 0, 0, 0), pane, 0, null);
                add(frames, view, window, area, offset - previous, Frames.Result.ADDED);
                previous = offset;
            }
            assertRows(list, 0, pane, 2 * pane, export(frames));
        }
    }

    @Test public void zeroNegativeAndOversizedDistancesAppendNothing() throws Exception {
        Bitmap expected = page(WIDTH, HEIGHT + 275, TOP, FOOT, 831);
        Rect window = new Rect(0, 0, WIDTH, HEIGHT), area = new Rect(0, TOP, WIDTH, HEIGHT - FOOT);
        try (Frames frames = new Frames()) {
            add(frames, frame(expected, HEIGHT, TOP, FOOT, 0), window, area, null, Frames.Result.ADDED);
            add(frames, frame(expected, HEIGHT, TOP, FOOT, 275), window, area, 275, Frames.Result.ADDED);
            for (int distance : new int[] {0, HEIGHT, HEIGHT + 5, -275})
                add(frames, frame(expected, HEIGHT, TOP, FOOT, 275), window, area, distance,
                        distance == 0 ? Frames.Result.STILL : distance < 0 ? Frames.Result.UNMEASURED : Frames.Result.GAP);
            assertEquals(HEIGHT + 275, frames.output.height);
            assertRows(expected, 0, WIDTH, WIDTH, export(frames));
        }
    }

    @Test public void aShortScrollAreaNeedsOnlySomeOfItToOverlap() throws Exception {
        // A 300-pixel list in a bottom sheet over a still page. It scrolls 250, leaving 50 rows of overlap.
        Bitmap sheet = page(WIDTH, 550, 0, 0, 97);
        Rect window = new Rect(0, 0, WIDTH, HEIGHT), area = new Rect(0, 500, WIDTH, 800);
        Bitmap[] views = new Bitmap[2];
        for (int offset : new int[] {0, 250}) {
            views[offset == 0 ? 0 : 1] = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
            views[offset == 0 ? 0 : 1].eraseColor(Color.rgb(238, 238, 238));
            new Canvas(views[offset == 0 ? 0 : 1]).drawBitmap(sheet, 0, 500 - offset, null);
        }
        try (Frames frames = new Frames()) {
            assertEquals(Frames.Result.ADDED, frames.add(views[0], window, area, null, temp.getRoot()));
            assertEquals(Frames.Result.ADDED, frames.add(views[1], window, area, 250, temp.getRoot()));
            assertEquals(HEIGHT + 250, frames.output.height);
            Bitmap expected = Bitmap.createBitmap(WIDTH, HEIGHT + 250, Bitmap.Config.ARGB_8888);
            new Canvas(expected).drawBitmap(views[0], 0, 0, null);
            // The join is the middle of the overlap: rows of the first frame above it, of the second below.
            Canvas joins = new Canvas(expected);
            joins.clipRect(0, 775, WIDTH, HEIGHT + 250);
            joins.drawBitmap(views[1], 0, 250, null);
            assertRows(expected, 0, WIDTH, WIDTH, export(frames));
            // Scrolling by the whole list height leaves no overlap.
            assertEquals(Frames.Result.GAP, frames.add(views[1], window, area, 300, temp.getRoot()));
            assertEquals(HEIGHT + 250, frames.output.height);
        } finally {
            for (Bitmap view : views) view.recycle();
        }
    }

    @Test public void rotationBetweenFramesIsRefusedInsteadOfJoined() throws Exception {
        Bitmap portrait = page(WIDTH, HEIGHT, 0, 0, 831);
        try (Frames frames = new Frames()) {
            add(frames, frame(portrait, HEIGHT, 0, 0, 0), new Rect(0, 0, WIDTH, HEIGHT), new Rect(0, 0, WIDTH, HEIGHT), null, Frames.Result.ADDED);
            Bitmap landscape = Bitmap.createBitmap(HEIGHT, WIDTH, Bitmap.Config.ARGB_8888);
            try {
                assertEquals(Frames.Result.RESIZED, frames.add(landscape, new Rect(0, 0, HEIGHT, WIDTH), new Rect(0, 0, HEIGHT, WIDTH), 275, temp.getRoot()));
            } finally { landscape.recycle(); }
            assertEquals(HEIGHT, frames.output.height);
            assertRows(portrait, 0, WIDTH, WIDTH, export(frames));
        }
    }
}

