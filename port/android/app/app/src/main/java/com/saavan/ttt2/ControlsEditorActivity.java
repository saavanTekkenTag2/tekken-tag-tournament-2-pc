package com.saavan.ttt2;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * r35: the touch controls' layout editor, laid out like a handheld emulator's: a glass side panel and the pad full screen.
 * Tap a control to pick it, drag it to move it (snaps to the grid when SNAP is on); SIZE and OPACITY set the picked
 * control's; SHOW / HIDE takes it off the screen; MOVE: STICK / D-PAD changes the movement control; GRID changes the
 * snap step; RESET puts everything back; DONE saves. Read by TouchOverlay when the game starts.
 */
public class ControlsEditorActivity extends Activity {
    private TouchOverlay pad;
    private TextView pickedName, visibleBtn, moveBtn, snapBtn, gridBtn;
    private SeekBar size, opacity;
    private boolean updating;
    private float d;
    // r49: the panel used to sit on the left edge over the stick / D-pad, so it could not be picked or moved. Now it
    // opens on the side away from the picked control (and closes with the EDIT pill, top left).
    private ScrollView scroll;
    private TextView pill;
    private boolean panelOpen;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LauncherActivity.useFullScreen(this);
        d = getResources().getDisplayMetrics().density;
        FrameLayout root = new FrameLayout(this);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[] { Color.rgb(36, 22, 58), Color.rgb(12, 10, 22), Color.rgb(58, 12, 26) }));

        pad = new TouchOverlay(this);
        pad.editMode = true;
        pad.loadLayout();
        root.addView(pad, new FrameLayout.LayoutParams(-1, -1));

        // Glass side panel.
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(px(12), px(12), px(12), px(12));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[] { Color.argb(200, 40, 34, 62), Color.argb(215, 16, 14, 26) });
        bg.setStroke(px(1), Color.argb(90, 255, 255, 255));
        bg.setCornerRadius(18 * d);
        panel.setBackground(bg);

        TextView title = label("EDIT CONTROLS", 15, Color.WHITE);
        title.setLetterSpacing(0.12f);
        panel.addView(title);
        TextView hint = label("Tap a control, then drag it.", 11, Color.argb(170, 220, 224, 235));
        hint.setPadding(0, px(2), 0, px(8));
        panel.addView(hint);

        pickedName = label("A", 20, Color.rgb(255, 90, 110));
        panel.addView(pickedName);
        panel.addView(label("SIZE", 11, Color.rgb(170, 174, 196)));
        size = new SeekBar(this);
        size.setMax(150);                    // 50% .. 200%
        panel.addView(size, new LinearLayout.LayoutParams(-1, -2));
        panel.addView(label("OPACITY", 11, Color.rgb(170, 174, 196)));
        opacity = new SeekBar(this);
        opacity.setMax(85);                  // 15% .. 100%
        panel.addView(opacity, new LinearLayout.LayoutParams(-1, -2));

        visibleBtn = button("HIDE", Color.argb(200, 70, 66, 96), v -> {
            pad.ev[pad.selected] = !pad.ev[pad.selected];
            showPicked(pad.selected);
        });
        panel.addView(visibleBtn, rowLp());
        moveBtn = button("", Color.argb(200, 70, 66, 96), v -> { pad.dpad = !pad.dpad; refreshToggles(); pad.invalidate(); });
        panel.addView(moveBtn, rowLp());
        snapBtn = button("", Color.argb(200, 70, 66, 96), v -> { pad.snap = !pad.snap; refreshToggles(); pad.invalidate(); });
        panel.addView(snapBtn, rowLp());
        gridBtn = button("", Color.argb(200, 70, 66, 96), v -> {
            pad.grid = pad.grid == 8 ? 16 : pad.grid == 16 ? 24 : pad.grid == 24 ? 32 : 8;
            refreshToggles(); pad.invalidate();
        });
        panel.addView(gridBtn, rowLp());
        panel.addView(button("RESET ALL", Color.argb(200, 70, 66, 96), v -> { pad.resetLayout(); showPicked(pad.selected); refreshToggles(); }), rowLp());
        panel.addView(button("DONE", Color.rgb(214, 24, 60), v -> { pad.saveLayout(); finish(); }), rowLp());

        scroll = new ScrollView(this);
        scroll.addView(panel);
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(px(200), -2, Gravity.END | Gravity.CENTER_VERTICAL);
        pp.leftMargin = pp.rightMargin = px(16);
        root.addView(scroll, pp);
        scroll.setVisibility(View.GONE);                 // opens when a control is picked (or with the pill)

        pill = button("EDIT \u25B8", Color.argb(220, 214, 24, 60), v -> setPanel(!panelOpen));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        lp.leftMargin = px(14); lp.topMargin = px(12);
        root.addView(pill, lp);

        pad.selectionListener = i -> { showPicked(i); setPanel(true); };
        size.setOnSeekBarChangeListener(new Seek() { @Override public void onProgressChanged(SeekBar s, int v, boolean user) {
            if (updating) return; pad.es[pad.selected] = 0.5f + v / 100f; pad.relayout(); } });
        opacity.setOnSeekBarChangeListener(new Seek() { @Override public void onProgressChanged(SeekBar s, int v, boolean user) {
            if (updating) return; pad.ea[pad.selected] = 0.15f + v / 100f; pad.invalidate(); } });
        setContentView(root);
        showPicked(pad.selected);
        refreshToggles();
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    private int px(float v) { return Math.round(v * d); }

    /** Opens the panel on the half of the screen away from the picked control, or closes it. */
    private void setPanel(boolean open) {
        panelOpen = open;
        pill.setText(open ? "CLOSE \u25C2" : "EDIT \u25B8");
        if (!open) {
            scroll.animate().alpha(0f).setDuration(140).withEndAction(() -> { if (!panelOpen) scroll.setVisibility(View.GONE); }).start();
            return;
        }
        int w = pad.getWidth();
        boolean controlOnLeft = w > 0 && pad.cx[pad.selected] < w / 2f;
        FrameLayout.LayoutParams pp = (FrameLayout.LayoutParams) scroll.getLayoutParams();
        int gravity = (controlOnLeft ? Gravity.END : Gravity.START) | Gravity.CENTER_VERTICAL;
        if (pp.gravity != gravity) { pp.gravity = gravity; scroll.setLayoutParams(pp); }
        if (scroll.getVisibility() != View.VISIBLE) { scroll.setAlpha(0f); scroll.setVisibility(View.VISIBLE); }
        scroll.animate().alpha(1f).setDuration(160).start();
    }

    private LinearLayout.LayoutParams rowLp() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = px(7);
        return p;
    }

    private void showPicked(int i) {
        updating = true;
        pickedName.setText(i == TouchOverlay.E_MOVE ? (pad.dpad ? "D-PAD" : "STICK") : TouchOverlay.NAMES[i]);
        size.setProgress(Math.round((pad.es[i] - 0.5f) * 100));
        opacity.setProgress(Math.round((pad.ea[i] - 0.15f) * 100));
        visibleBtn.setText(pad.ev[i] ? "HIDE THIS" : "SHOW THIS");
        updating = false;
        pad.invalidate();
    }

    private void refreshToggles() {
        moveBtn.setText(pad.dpad ? "MOVE: D-PAD" : "MOVE: STICK");
        snapBtn.setText(pad.snap ? "SNAP: ON" : "SNAP: OFF");
        gridBtn.setText("GRID: " + pad.grid);
        if (pad.selected == TouchOverlay.E_MOVE) pickedName.setText(pad.dpad ? "D-PAD" : "STICK");
    }

    @Override
    public void onBackPressed() { pad.saveLayout(); super.onBackPressed(); }

    private TextView label(String s, float sizeSp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView button(String s, int color, View.OnClickListener l) {
        TextView t = label(s, 12.5f, Color.WHITE);
        t.setGravity(Gravity.CENTER);
        t.setPadding(px(10), px(9), px(10), px(9));
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setStroke(px(1), Color.argb(70, 255, 255, 255));
        g.setCornerRadius(12 * d);
        t.setBackground(g);
        t.setOnClickListener(l);
        t.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(80).start();
            else if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP || e.getActionMasked() == android.view.MotionEvent.ACTION_CANCEL)
                v.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
            return false;
        });
        return t;
    }

    private abstract static class Seek implements SeekBar.OnSeekBarChangeListener {
        @Override public void onStartTrackingTouch(SeekBar s) {}
        @Override public void onStopTrackingTouch(SeekBar s) {}
    }
}
