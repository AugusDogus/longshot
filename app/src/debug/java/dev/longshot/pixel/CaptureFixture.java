package dev.longshot.pixel;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Scroll layouts with known content, so the capture tests can compare a capture with what it should show. */
public final class CaptureFixture extends Activity {
    static final String LAYOUT = "layout";

    /** Where the list to capture sits: alone, in a bottom sheet, in a dialog, or above a keyboard. */
    enum Layout { PAGE, SHEET, DIALOG, KEYBOARD }

    private ScrollView target;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Layout layout = Layout.valueOf(getIntent().getStringExtra(LAYOUT));
        FrameLayout page = new FrameLayout(this);
        setContentView(page);
        ScrollView pageList = rows("Page", 38);
        target = pageList;
        switch (layout) {
            case PAGE -> page.addView(pageList, new FrameLayout.LayoutParams(-1, -1));
            case SHEET -> {
                page.addView(pageList, new FrameLayout.LayoutParams(-1, -1));
                int height = Math.round(getResources().getDisplayMetrics().heightPixels * 0.42f);
                target = rows("Sheet", 24);
                page.addView(target, new FrameLayout.LayoutParams(-1, height, Gravity.BOTTOM));
            }
            case DIALOG -> {
                page.addView(pageList, new FrameLayout.LayoutParams(-1, -1));
                target = rows("Dialog", 28);
                new AlertDialog.Builder(this).setTitle("Scrollable test dialog").setView(target).show();
            }
            case KEYBOARD -> {
                getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
                LinearLayout content = new LinearLayout(this);
                content.setOrientation(LinearLayout.VERTICAL);
                EditText input = new EditText(this);
                input.setSingleLine(true);
                input.setHint("Keyboard fixture");
                page.addView(content, new FrameLayout.LayoutParams(-1, -1));
                content.addView(input, new LinearLayout.LayoutParams(-1, -2));
                content.addView(pageList, new LinearLayout.LayoutParams(-1, 0, 1));
                input.requestFocus();
                input.postDelayed(() -> getSystemService(InputMethodManager.class)
                        .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT), 300);
            }
        }
    }

    /** The list a capture should extend. Call on the main thread. */
    ScrollView target() { return target; }

    /** Draws the target list's whole content, as a complete capture should show it. Main thread. */
    Bitmap content() {
        View rows = target.getChildAt(0);
        Bitmap page = Bitmap.createBitmap(rows.getWidth(), rows.getHeight(), Bitmap.Config.ARGB_8888);
        rows.draw(new Canvas(page));
        return page;
    }

    @SuppressLint("SetTextI18n") // Fixed labels, whatever the device's locale.
    private ScrollView rows(String label, int count) {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.WHITE);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        float density = getResources().getDisplayMetrics().density;
        for (int row = 1; row <= count; row++) {
            TextView view = new TextView(this);
            view.setGravity(Gravity.CENTER_VERTICAL);
            int side = Math.round(18 * density);
            // Uneven heights, so a wrong distance can't line rows up by accident.
            int height = Math.round((47 + row * 13 % 43) * density);
            view.setPadding(side, 0, side, 0);
            view.setTextColor(Color.BLACK);
            view.setTextSize(18);
            view.setText(label + " row " + row + "     Marker " + (row * 713 + 91));
            view.setBackgroundColor(Color.HSVToColor(new float[] {row * 37 % 360, 0.2f, 0.96f}));
            list.addView(view, new LinearLayout.LayoutParams(-1, height));
        }
        return scroll;
    }
}
