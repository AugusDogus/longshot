package dev.longshot.pixel;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Bundle;
import android.util.Rational;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Supplies repeatable window and scroll cases without signing into other apps. */
public final class DebugFixtureActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String fixture = getIntent().getStringExtra("fixture");
        if ("secure".equals(fixture)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        FrameLayout page = new FrameLayout(this);
        setContentView(page);
        ScrollView pageList = rows("Page", "long".equals(fixture) ? 750 : 38);
        if ("keyboard".equals(fixture)) {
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
                    .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT), 550);
        } else {
            page.addView(pageList, new FrameLayout.LayoutParams(-1, -1));
        }
        if ("sheet".equals(fixture)) {
            int height = Math.round(getResources().getDisplayMetrics().heightPixels * 0.42f);
            page.addView(rows("Sheet", 24), new FrameLayout.LayoutParams(-1, height, Gravity.BOTTOM));
        } else if ("dialog".equals(fixture)) {
            new AlertDialog.Builder(this).setTitle("Scrollable test dialog").setView(rows("Dialog", 28)).show();
        } else if ("pip".equals(fixture)) {
            page.postDelayed(() -> {
                Rect bounds = new Rect();
                page.getGlobalVisibleRect(bounds);
                enterPictureInPictureMode(new PictureInPictureParams.Builder().setAspectRatio(new Rational(16, 9))
                        .setSourceRectHint(bounds).setAutoEnterEnabled(true).build());
            }, 700);
            page.postDelayed(this::finish, 45_000);
        }
    }

    @SuppressLint("SetTextI18n") // Keep fixture labels stable across device locale changes.
    private ScrollView rows(String label, int count) {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.WHITE);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        for (int row = 1; row <= count; row++) {
            TextView view = new TextView(this);
            view.setGravity(Gravity.CENTER_VERTICAL);
            int side = Math.round(18 * getResources().getDisplayMetrics().density);
            int height = Math.round((47 + row * 13 % 43) * getResources().getDisplayMetrics().density);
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
