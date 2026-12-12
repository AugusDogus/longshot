package dev.longshot.pixel;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.AtomicFile;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.concurrent.Executor;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class DebugTrace {
    private static final String TAG = "LongshotDbg";
    private final File directory;
    private final Executor worker;
    private final JSONArray events = new JSONArray();
    private final JSONArray frames = new JSONArray();
    private String reason = "in_progress";
    private String message;
    private JSONObject output;
    private int step;
    private int rawCount;

    static DebugTrace start(File root, Executor worker) {
        if (root == null) {
            Log.w(TAG, "External files directory unavailable");
            return null;
        }
        try {
            Files.createDirectories(root.toPath());
            File dir = new File(root, System.currentTimeMillis() + "-" + SystemClock.elapsedRealtimeNanos());
            if (!dir.mkdir()) throw new IOException("Cannot create " + dir);
            DebugTrace trace = new DebugTrace(dir, worker);
            trace.event("session", "directory", dir.getName());
            trace.flush();
            return trace;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Cannot create trace", e);
            return null;
        }
    }

    private DebugTrace(File directory, Executor worker) {
        this.directory = directory;
        this.worker = worker;
    }

    static JSONObject fields(Object... pairs) {
        JSONObject data = new JSONObject();
        for (int i = 0; i < pairs.length; i += 2) put(data, (String) pairs[i], pairs[i + 1]);
        return data;
    }

    private static void put(JSONObject data, String key, Object value) {
        try { data.put(key, value == null ? JSONObject.NULL : value); }
        catch (JSONException e) { Log.w(TAG, "Cannot record " + key, e); }
    }

    static JSONArray bounds(Rect rect) {
        return rect == null ? null : new JSONArray().put(rect.left).put(rect.top).put(rect.right).put(rect.bottom);
    }

    void begin(int step) { this.step = step; }

    void event(String type, Object... pairs) {
        JSONObject data = fields(pairs);
        put(data, "type", type);
        put(data, "step", step);
        put(data, "time", SystemClock.uptimeMillis());
        events.put(data);
        Log.i(TAG, data.toString());
    }

    void scroll(AccessibilityEvent event, String disposition) {
        event("scroll", "dx", event.getScrollDeltaX(), "dy", event.getScrollDeltaY(),
                "scrollY", event.getScrollY(), "maxScrollY", event.getMaxScrollY(),
                "eventTime", event.getEventTime(), "windowId", event.getWindowId(),
                "disposition", disposition);
    }

    void waitFor(String why, long ms, int retry, int settle) {
        event("wait", "reason", why, "ms", ms, "retry", retry, "settle", settle);
    }

    void measure(Viewport previous, Viewport current, Viewport.Evidence evidence, boolean movedOrigin,
                 Integer distance) {
        JSONArray matches = new JSONArray();
        if (previous != null && current != null) {
            previous.tops().forEach((anchor, top) -> {
                Integer next = current.tops().get(anchor);
                if (next != null) matches.put(new JSONArray().put(top).put(next));
            });
        }
        event("measurement", "childEvidence", evidence instanceof Viewport.Distance ? "distance"
                        : evidence == Viewport.Conflict.INSTANCE ? "conflict" : "missing",
                "childDistance", evidence instanceof Viewport.Distance d ? d.pixels() : null,
                "childTopsBeforeAfter", matches, "movedOrigin", movedOrigin, "distance", distance,
                "previousTarget", previous == null ? null : bounds(previous.bounds()),
                "target", current == null ? null : bounds(current.bounds()));
    }

    String nextFrame() { return String.format(Locale.ROOT, "frame-%02d.png", ++rawCount); }

    // Runs on the capture worker while the original bitmap still belongs to this frame.
    boolean writeFrame(String name, Bitmap image) {
        File file = new File(directory, name);
        try (FileOutputStream out = new FileOutputStream(file)) {
            if (!image.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new IOException("PNG compression failed");
            return true;
        } catch (IOException | RuntimeException e) {
            file.delete();
            Log.w(TAG, "Cannot write " + name, e);
            return false;
        }
    }

    void frame(String name, boolean written, Rect window, Viewport viewport, Integer distance, Integer seamY, String result) {
        JSONObject data = fields("file", name, "written", written, "window", bounds(window),
                "target", viewport == null ? null : bounds(viewport.bounds()), "distance", distance,
                "seamY", seamY, "result", result, "step", step);
        frames.put(data);
        Log.i(TAG, data.toString());
        flush();
    }

    void stop(String reason, String message) {
        this.reason = reason;
        this.message = message;
        event("stop", "reason", reason, "message", message);
        flush();
    }

    static JSONObject saved(ContentResolver resolver, Uri uri, int width, int height) {
        String path = null;
        String[] columns = { MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.DISPLAY_NAME };
        try (var row = resolver.query(uri, columns, null, null, null)) {
            if (row != null && row.moveToFirst()) {
                String name = row.getString(0) + row.getString(1);
                path = new File(android.os.Environment.getExternalStorageDirectory(), name).getPath();
            }
        } catch (RuntimeException e) { Log.w(TAG, "Cannot resolve " + uri, e); }
        return fields("uri", uri.toString(), "path", path, "width", width, "height", height);
    }

    void saved(JSONObject output) {
        if ("in_progress".equals(reason)) stop("manual_save", null);
        this.output = output;
        event("saved", "output", output);
        flush();
    }

    void end(String fallback) {
        if ("in_progress".equals(reason)) stop(fallback, null);
        else flush();
    }

    private void flush() {
        byte[] data = fields("schema", 1, "session", directory.getName(), "frames", frames,
                "events", events, "stopReason", reason, "message", message, "output", output)
                .toString().getBytes(StandardCharsets.UTF_8);
        worker.execute(() -> {
            AtomicFile file = new AtomicFile(new File(directory, "trace.json"));
            FileOutputStream out = null;
            try {
                out = file.startWrite();
                out.write(data);
                file.finishWrite(out);
            } catch (IOException | RuntimeException e) {
                if (out != null) file.failWrite(out);
                Log.w(TAG, "Cannot write trace", e);
            }
        });
    }

    static void watchControls(ViewGroup bar, java.util.function.Supplier<String> stage) {
        String[] last = { null };
        bar.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            StringBuilder line = new StringBuilder("CONTROLS ").append(stage.get());
            int[] xy = new int[2];
            for (int i = 0; i < bar.getChildCount(); i++) {
                View child = bar.getChildAt(i);
                CharSequence label = child instanceof Button button ? button.getText() : child.getContentDescription();
                if (label != null) appendControl(line, child, label.toString().replace(' ', '_'), xy);
            }
            View close = bar.findViewById(R.id.close);
            if (close != null) appendControl(line, close, "Dismiss_preview", xy);
            String snapshot = line.toString();
            if (!snapshot.equals(last[0])) Log.i(TAG, snapshot);
            last[0] = snapshot;
        });
    }

    private static void appendControl(StringBuilder line, View view, String label, int[] xy) {
        if (view.getWidth() == 0 || view.getHeight() == 0) return;
        view.getLocationOnScreen(xy);
        line.append(' ').append(label).append('=')
                .append(xy[0] + view.getWidth() / 2).append(',').append(xy[1] + view.getHeight() / 2);
    }

    static void controlsOff() { Log.i(TAG, "CONTROLS OFF"); }
}
