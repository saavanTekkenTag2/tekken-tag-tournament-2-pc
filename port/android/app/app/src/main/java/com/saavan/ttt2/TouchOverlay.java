package com.saavan.ttt2;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/**
 * On-screen pad drawn over the game (r35: every control on its own, the way handheld-console emulators lay theirs out).
 *
 * Eleven controls - MOVE (an analog stick or an 8-way D-pad), A B X Y, LB RB LT RT, START, BACK - each with its own
 * position, size, opacity and on/off (prefs te_<key>_x/y/s/a/v; x/y are offsets from the default place as a fraction of
 * the screen). ControlsEditorActivity moves them (drag, snap to a grid), sizes and hides them. The whole pad's size and
 * opacity from OPTIONS > CONTROLS multiply in. Fed to XInput slot 0 through Native.setTouchPad; a physical controller
 * works too (SDL, the same XInput slot).
 */
public class TouchOverlay extends View {
    static final int UP = 0x1, DOWN = 0x2, LEFT = 0x4, RIGHT = 0x8, START = 0x10, BACK = 0x20,
        LB = 0x100, RB = 0x200, A = 0x1000, B = 0x2000, X = 0x4000, Y = 0x8000;
    static final int LT = 0x10000, RT = 0x20000; // overlay-only bits, sent as trigger values

    static final int E_MOVE = 0, E_A = 1, E_B = 2, E_X = 3, E_Y = 4, E_LB = 5, E_RB = 6, E_LT = 7, E_RT = 8, E_START = 9, E_BACK = 10, COUNT = 11;
    static final String[] NAMES = { "MOVE", "A", "B", "X", "Y", "LB", "RB", "LT", "RT", "START", "BACK" };
    private static final String[] KEYS = { "move", "a", "b", "x", "y", "lb", "rb", "lt", "rt", "start", "back" };
    private static final int[] BITS = { 0, A, B, X, Y, LB, RB, LT, RT, START, BACK };
    private static final int[] COLORS = { 0, Color.rgb(88, 200, 60), Color.rgb(230, 52, 52), Color.rgb(48, 128, 240), Color.rgb(250, 190, 40),
        0, 0, 0, 0, 0, 0 };

    // Layout per control: offset (fraction of the view), scale, opacity, shown.
    final float[] ex = new float[COUNT], ey = new float[COUNT], es = new float[COUNT], ea = new float[COUNT];
    final boolean[] ev = new boolean[COUNT];
    boolean dpad;                    // MOVE is a D-pad (else an analog stick)
    boolean snap = true;             // editor: snap to the grid
    int grid = 16;                   // editor: grid step in dp

    final float[] cx = new float[COUNT], cy = new float[COUNT], rad = new float[COUNT];   // r49: the editor reads cx
    private final RectF[] box = new RectF[COUNT];
    private final float[] press = new float[COUNT];
    private final float[] defX = new float[COUNT], defY = new float[COUNT];

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG),
        dash = new Paint(Paint.ANTI_ALIAS_FLAG), gridPaint = new Paint();
    private final float density;
    private float globalScale = 1f;
    private int movePointer = -1;
    private float knobX, knobY;
    private int lastState = -1, lastLx, lastLy, pressed, dpadDir;

    // Editor mode (ControlsEditorActivity).
    boolean editMode;
    int selected = E_A;
    interface SelectionListener { void selected(int control); }
    SelectionListener selectionListener;
    private int drag = -1;
    private float dragX, dragY, dragEx, dragEy;

    public TouchOverlay(Context c) {
        super(c);
        density = getResources().getDisplayMetrics().density;
        for (int i = 0; i < COUNT; i++) box[i] = new RectF();
        stroke.setStyle(Paint.Style.STROKE);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        dash.setStyle(Paint.Style.STROKE);
        dash.setStrokeWidth(2 * density);
        dash.setPathEffect(new DashPathEffect(new float[] { 10 * density, 6 * density }, 0));
        gridPaint.setColor(Color.argb(28, 255, 255, 255));
        gridPaint.setStrokeWidth(1);
        setFocusable(false);
        loadLayout();
    }

    private SharedPreferences prefs() { return getContext().getSharedPreferences("ttt2", Context.MODE_PRIVATE); }

    void loadLayout() {
        SharedPreferences p = prefs();
        globalScale = Math.max(0.6f, Math.min(1.5f, p.getInt("touch_size", 100) / 100f));
        float globalAlpha = Math.max(0.15f, Math.min(1f, p.getInt("touch_alpha", 100) / 100f));
        setAlpha(editMode ? 1f : globalAlpha);
        dpad = "dpad".equals(p.getString("touch_move", "stick"));
        snap = p.getBoolean("touch_snap", true);
        grid = p.getInt("touch_grid", 16);
        for (int i = 0; i < COUNT; i++) {
            ex[i] = p.getFloat("te_" + KEYS[i] + "_x", 0f);
            ey[i] = p.getFloat("te_" + KEYS[i] + "_y", 0f);
            es[i] = p.getFloat("te_" + KEYS[i] + "_s", 1f);
            ea[i] = p.getFloat("te_" + KEYS[i] + "_a", 1f);
            ev[i] = p.getBoolean("te_" + KEYS[i] + "_v", true);
        }
        relayout();
    }

    void saveLayout() {
        SharedPreferences.Editor e = prefs().edit();
        for (int i = 0; i < COUNT; i++)
            e.putFloat("te_" + KEYS[i] + "_x", ex[i]).putFloat("te_" + KEYS[i] + "_y", ey[i])
             .putFloat("te_" + KEYS[i] + "_s", es[i]).putFloat("te_" + KEYS[i] + "_a", ea[i]).putBoolean("te_" + KEYS[i] + "_v", ev[i]);
        e.putString("touch_move", dpad ? "dpad" : "stick").putBoolean("touch_snap", snap).putInt("touch_grid", grid);
        e.apply();
    }

    void resetLayout() {
        for (int i = 0; i < COUNT; i++) { ex[i] = 0; ey[i] = 0; es[i] = 1; ea[i] = 1; ev[i] = true; }
        relayout();
    }

    void relayout() { if (getWidth() > 0) layoutControls(getWidth(), getHeight()); invalidate(); }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) { layoutControls(w, h); }

    /** Default places (the r23 layout), then each control moved by its offset and scaled about its own centre. */
    private void layoutControls(int w, int h) {
        float u = Math.min(w, h) / 10f * globalScale;
        float d = u * 1.25f;
        float fx = w - u * 2.6f, fy = h - u * 2.6f;
        float sx = w - u * 4.3f, sy = h - u * 6.7f, bw = u * 1.8f, bh = u * 0.9f, gap = u * 0.2f;
        float mw = u * 1.9f, mh = u * 0.75f;
        defX[E_MOVE] = u * 2.4f; defY[E_MOVE] = h - u * 2.5f;
        defX[E_A] = fx; defY[E_A] = fy + d;
        defX[E_B] = fx + d; defY[E_B] = fy;
        defX[E_X] = fx - d; defY[E_X] = fy;
        defX[E_Y] = fx; defY[E_Y] = fy - d;
        defX[E_LB] = sx - bw / 2 - gap / 2; defY[E_LB] = sy + gap / 2 + bh / 2;
        defX[E_RB] = sx + bw / 2 + gap / 2; defY[E_RB] = sy + gap / 2 + bh / 2;
        defX[E_LT] = sx - bw / 2 - gap / 2; defY[E_LT] = sy - gap / 2 - bh / 2;
        defX[E_RT] = sx + bw / 2 + gap / 2; defY[E_RT] = sy - gap / 2 - bh / 2;
        defX[E_BACK] = w / 2f - mw / 2 - u * 0.2f; defY[E_BACK] = u * 0.68f;
        defX[E_START] = w / 2f + mw / 2 + u * 0.2f; defY[E_START] = u * 0.68f;
        for (int i = 0; i < COUNT; i++) {
            float s = es[i];
            cx[i] = defX[i] + ex[i] * w;
            cy[i] = defY[i] + ey[i] * h;
            if (i == E_MOVE) rad[i] = u * 1.7f * s;
            else if (i <= E_Y) rad[i] = u * 0.62f * s;
            else {
                float pw = (i >= E_START ? mw : bw) * s, ph = (i >= E_START ? mh : bh) * s;
                box[i].set(cx[i] - pw / 2, cy[i] - ph / 2, cx[i] + pw / 2, cy[i] + ph / 2);
                rad[i] = ph / 2;
            }
            if (i <= E_Y) box[i].set(cx[i] - rad[i], cy[i] - rad[i], cx[i] + rad[i], cy[i] + rad[i]);
        }
        if (movePointer < 0) { knobX = cx[E_MOVE]; knobY = cy[E_MOVE]; }
    }

    private static boolean isPill(int i) { return i >= E_LB; }

    private boolean hit(int i, float x, float y) {
        if (!ev[i]) return false;
        if (isPill(i)) { RectF b = new RectF(box[i]); b.inset(-box[i].height() * 0.2f, -box[i].height() * 0.2f); return b.contains(x, y); }
        float dx = x - cx[i], dy = y - cy[i];
        return dx * dx + dy * dy <= rad[i] * rad[i] * 1.35f;
    }

    // ---------------------------------------------------------------- input
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (editMode) return editTouch(e);
        int action = e.getActionMasked();
        int upIndex = (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP) ? e.getActionIndex() : -1;
        if (action == MotionEvent.ACTION_CANCEL) upIndex = -2;
        int state = 0;
        boolean moveHeld = false;
        float lx = 0, ly = 0;
        final float mcx = cx[E_MOVE], mcy = cy[E_MOVE], mr = rad[E_MOVE];
        for (int i = 0; i < e.getPointerCount(); i++) {
            if (upIndex == -2 || i == upIndex) {
                if (e.getPointerId(i) == movePointer) movePointer = -1;
                continue;
            }
            int id = e.getPointerId(i);
            float x = e.getX(i), y = e.getY(i);
            float dx = x - mcx, dy = y - mcy;
            boolean inMoveZone = ev[E_MOVE] && dx * dx + dy * dy < mr * mr * (dpad ? 1.8f : 2.6f);
            boolean onButton = false;
            for (int b = 1; b < COUNT; b++) if (hit(b, x, y)) { onButton = true; break; }
            if (id == movePointer || (movePointer < 0 && inMoveZone && !onButton)) {
                movePointer = id;
                moveHeld = true;
                float len = (float) Math.sqrt(dx * dx + dy * dy);
                if (dpad) {
                    if (len > mr * 0.18f) state |= direction(dx, -dy);     // small dead zone in the middle
                } else {
                    if (len > mr) { dx *= mr / len; dy *= mr / len; }
                    knobX = mcx + dx; knobY = mcy + dy;
                    lx = dx / mr; ly = -dy / mr;
                }
                continue;
            }
            for (int b = 1; b < COUNT; b++) if (hit(b, x, y)) state |= BITS[b];
        }
        if (!moveHeld) { movePointer = -1; knobX = mcx; knobY = mcy; }
        // The stick also drives the d-pad bits (Tekken reads the d-pad for movement).
        if (!dpad && (float) Math.sqrt(lx * lx + ly * ly) > 0.35f) state |= direction(lx, ly);
        dpadDir = state & 0xF;
        int ilx = Math.round(lx * 32767), ily = Math.round(ly * 32767);
        if (state != lastState || ilx != lastLx || ily != lastLy) {
            if ((state & ~lastState) != 0 && lastState != -1) performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            lastState = state; lastLx = ilx; lastLy = ily;
            pressed = state;
            try {
                Native.setTouchPad(state & 0xFFFF, ilx, ily, 0, 0, (state & LT) != 0 ? 255 : 0, (state & RT) != 0 ? 255 : 0);
            } catch (Throwable ignored) {}
        }
        postInvalidateOnAnimation();
        return true;
    }

    /** 8-way direction bits for a vector (x right, y up). */
    private static int direction(float x, float y) {
        double ang = Math.toDegrees(Math.atan2(y, x));
        if (ang < 0) ang += 360;
        switch ((int) Math.round(ang / 45.0) % 8) {
            case 0: return RIGHT;
            case 1: return RIGHT | UP;
            case 2: return UP;
            case 3: return UP | LEFT;
            case 4: return LEFT;
            case 5: return LEFT | DOWN;
            case 6: return DOWN;
            default: return DOWN | RIGHT;
        }
    }

    private RectF outline(int i) {
        RectF b = new RectF(box[i]);
        if (i == E_MOVE) b.set(cx[i] - rad[i], cy[i] - rad[i], cx[i] + rad[i], cy[i] + rad[i]);
        return b;
    }

    private boolean editTouch(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                drag = -1;
                for (int i = COUNT - 1; i >= 0; i--) {
                    RectF b = outline(i);
                    b.inset(-8 * density, -8 * density);
                    if (b.contains(x, y)) { drag = i; break; }
                }
                if (drag >= 0) {
                    selected = drag;
                    if (selectionListener != null) selectionListener.selected(selected);
                    dragX = x; dragY = y; dragEx = ex[drag]; dragEy = ey[drag];
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (drag >= 0) {
                    int w = getWidth(), h = getHeight();
                    float nx = defX[drag] + dragEx * w + (x - dragX), ny = defY[drag] + dragEy * h + (y - dragY);
                    if (snap && grid > 0) {
                        float g = grid * density;
                        nx = Math.round(nx / g) * g;
                        ny = Math.round(ny / g) * g;
                    }
                    float hw = isPill(drag) ? box[drag].width() / 2 : rad[drag], hh = isPill(drag) ? box[drag].height() / 2 : rad[drag];
                    nx = clamp(nx, hw, w - hw);
                    ny = clamp(ny, hh, h - hh);
                    ex[drag] = (nx - defX[drag]) / w;
                    ey[drag] = (ny - defY[drag]) / h;
                    layoutControls(w, h);
                    invalidate();
                }
                return true;
            default:
                drag = -1;
                return true;
        }
    }

    private static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }

    // ---------------------------------------------------------------- drawing
    @Override
    protected void onDraw(Canvas c) {
        if (editMode && snap && grid > 0) {
            float g = grid * density;
            for (float x = 0; x < getWidth(); x += g) c.drawLine(x, 0, x, getHeight(), gridPaint);
            for (float y = 0; y < getHeight(); y += g) c.drawLine(0, y, getWidth(), y, gridPaint);
        }
        boolean animating = false;
        for (int i = 1; i < COUNT; i++) {
            float target = (pressed & BITS[i]) != 0 ? 1f : 0f;
            if (press[i] != target) { press[i] += (target - press[i]) * 0.35f; if (Math.abs(target - press[i]) < 0.02f) press[i] = target; else animating = true; }
        }
        float st = movePointer >= 0 ? 1f : 0f;
        if (press[0] != st) { press[0] += (st - press[0]) * 0.3f; if (Math.abs(st - press[0]) < 0.02f) press[0] = st; else animating = true; }

        for (int i = 0; i < COUNT; i++) {
            if (!ev[i] && !editMode) continue;
            float alpha = ea[i] * (ev[i] ? 1f : 0.25f);
            if (i == E_MOVE) { if (dpad) drawDpad(c, alpha); else drawStick(c, alpha); }
            else if (isPill(i)) drawPill(c, i, alpha);
            else drawFace(c, i, alpha);
        }
        if (editMode)
            for (int i = 0; i < COUNT; i++) {
                RectF b = outline(i);
                b.inset(-6 * density, -6 * density);
                dash.setColor(i == selected ? Color.argb(240, 255, 60, 90) : Color.argb(90, 255, 255, 255));
                c.drawRoundRect(b, 12 * density, 12 * density, dash);
            }
        if (animating) postInvalidateOnAnimation();
    }

    private static int a(int color, float alpha) { return Color.argb(Math.round(Color.alpha(color) * alpha), Color.red(color), Color.green(color), Color.blue(color)); }
    private static int mix(int c1, int c2, float t) {
        return Color.argb(Math.round(Color.alpha(c1) + (Color.alpha(c2) - Color.alpha(c1)) * t), Math.round(Color.red(c1) + (Color.red(c2) - Color.red(c1)) * t),
            Math.round(Color.green(c1) + (Color.green(c2) - Color.green(c1)) * t), Math.round(Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * t));
    }

    private void drawStick(Canvas c, float alpha) {
        float r = rad[E_MOVE], x0 = cx[E_MOVE], y0 = cy[E_MOVE], p = press[E_MOVE];
        fill.setShader(new RadialGradient(x0, y0 - r * 0.3f, r * 1.2f, a(Color.argb(150, 40, 38, 52), alpha), a(Color.argb(120, 8, 8, 14), alpha), Shader.TileMode.CLAMP));
        c.drawCircle(x0, y0, r, fill);
        fill.setShader(null);
        stroke.setStrokeWidth(2.5f * density);
        stroke.setColor(a(Color.argb(170, 200, 204, 220), alpha));
        c.drawCircle(x0, y0, r, stroke);
        stroke.setStrokeWidth(2f * density);
        stroke.setColor(a(mix(Color.argb(90, 226, 22, 34), Color.argb(230, 255, 60, 60), p), alpha));
        c.drawCircle(x0, y0, r * 0.82f, stroke);
        fill.setColor(a(Color.argb(120, 230, 230, 240), alpha));
        for (int i = 0; i < 4; i++) {
            double ang = Math.PI / 2 * i;
            c.drawCircle(x0 + (float) Math.cos(ang) * r * 0.66f, y0 + (float) Math.sin(ang) * r * 0.66f, 2.2f * density, fill);
        }
        if (p > 0.01f) {
            fill.setColor(a(Color.argb(Math.round(70 * p), 255, 50, 50), alpha));
            c.drawCircle(knobX, knobY, r * 0.62f, fill);
        }
        float kr = r * 0.44f * (1f - 0.06f * p);
        fill.setShader(new LinearGradient(knobX, knobY - kr, knobX, knobY + kr, a(Color.argb(235, 236, 238, 246), alpha), a(Color.argb(235, 110, 114, 132), alpha), Shader.TileMode.CLAMP));
        c.drawCircle(knobX, knobY, kr, fill);
        fill.setShader(null);
        stroke.setStrokeWidth(3f * density);
        stroke.setColor(a(Color.argb(230, 226, 22, 34), alpha));
        c.drawCircle(knobX, knobY, kr * 0.72f, stroke);
    }

    /** A cross of four arms; the pressed arm(s) light up. */
    private void drawDpad(Canvas c, float alpha) {
        float r = rad[E_MOVE] * 0.92f, x0 = cx[E_MOVE], y0 = cy[E_MOVE], t = r * 0.36f;
        Path cross = new Path();
        cross.addRoundRect(new RectF(x0 - t, y0 - r, x0 + t, y0 + r), t * 0.4f, t * 0.4f, Path.Direction.CW);
        cross.addRoundRect(new RectF(x0 - r, y0 - t, x0 + r, y0 + t), t * 0.4f, t * 0.4f, Path.Direction.CW);
        fill.setShader(new LinearGradient(x0, y0 - r, x0, y0 + r, a(Color.argb(190, 60, 60, 76), alpha), a(Color.argb(190, 14, 14, 22), alpha), Shader.TileMode.CLAMP));
        c.drawPath(cross, fill);
        fill.setShader(null);
        stroke.setStrokeWidth(2f * density);
        stroke.setColor(a(Color.argb(170, 210, 214, 228), alpha));
        c.drawRoundRect(new RectF(x0 - t, y0 - r, x0 + t, y0 + r), t * 0.4f, t * 0.4f, stroke);
        c.drawRoundRect(new RectF(x0 - r, y0 - t, x0 + r, y0 + t), t * 0.4f, t * 0.4f, stroke);
        int[] bits = { UP, DOWN, LEFT, RIGHT };
        float[][] arm = { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };
        for (int k = 0; k < 4; k++) {
            float ax = x0 + arm[k][0] * r * 0.62f, ay = y0 + arm[k][1] * r * 0.62f;
            boolean on = (dpadDir & bits[k]) != 0;
            if (on) {
                fill.setColor(a(Color.argb(150, 255, 60, 70), alpha));
                c.drawCircle(ax, ay, t * 1.05f, fill);
            }
            Path tri = new Path();
            float s = t * 0.45f, dx = arm[k][0], dy = arm[k][1];
            tri.moveTo(ax + dx * s, ay + dy * s);
            tri.lineTo(ax - dy * s - dx * s * 0.6f, ay + dx * s - dy * s * 0.6f);
            tri.lineTo(ax + dy * s - dx * s * 0.6f, ay - dx * s - dy * s * 0.6f);
            tri.close();
            fill.setColor(a(on ? Color.WHITE : Color.argb(200, 220, 224, 236), alpha));
            c.drawPath(tri, fill);
        }
        fill.setColor(a(Color.argb(160, 30, 30, 40), alpha));
        c.drawCircle(x0, y0, t * 0.55f, fill);
    }

    private void drawFace(Canvas c, int i, float alpha) {
        float p = press[i], r = rad[i] * (1f - 0.08f * p);
        int col = COLORS[i];
        if (p > 0.01f) {
            fill.setColor(a(Color.argb(Math.round(90 * p), Color.red(col), Color.green(col), Color.blue(col)), alpha));
            c.drawCircle(cx[i], cy[i], rad[i] * (1.15f + 0.35f * p), fill);
        }
        int top = mix(Color.argb(205, Color.red(col), Color.green(col), Color.blue(col)), Color.argb(255, 255, 255, 255), 0.25f + 0.25f * p);
        int bottom = mix(Color.argb(205, Color.red(col) / 3, Color.green(col) / 3, Color.blue(col) / 3), Color.argb(255, Color.red(col), Color.green(col), Color.blue(col)), p);
        fill.setShader(new RadialGradient(cx[i] - r * 0.3f, cy[i] - r * 0.4f, r * 1.6f, a(top, alpha), a(bottom, alpha), Shader.TileMode.CLAMP));
        c.drawCircle(cx[i], cy[i], r, fill);
        fill.setShader(null);
        fill.setColor(a(Color.argb(Math.round(60 - 30 * p), 255, 255, 255), alpha));
        c.drawOval(cx[i] - r * 0.62f, cy[i] - r * 0.86f, cx[i] + r * 0.62f, cy[i] - r * 0.12f, fill);
        stroke.setStrokeWidth(2f * density);
        stroke.setColor(a(Color.argb(200, 255, 255, 255), alpha));
        c.drawCircle(cx[i], cy[i], r, stroke);
        text.setTextSize(r * 0.95f);
        text.setColor(a(Color.argb(245, 255, 255, 255), alpha));
        text.setShadowLayer(3 * density, 0, density, Color.argb(Math.round(160 * alpha), 0, 0, 0));
        c.drawText(NAMES[i], cx[i], cy[i] - (text.descent() + text.ascent()) / 2, text);
        text.clearShadowLayer();
    }

    private void drawPill(Canvas c, int i, float alpha) {
        float p = press[i];
        RectF r = new RectF(box[i]);
        float shrink = r.height() * 0.05f * p;
        r.inset(shrink, shrink);
        float rr = r.height() / 2;
        if (p > 0.01f) {
            RectF g = new RectF(r);
            g.inset(-r.height() * 0.22f * p, -r.height() * 0.22f * p);
            fill.setColor(a(Color.argb(Math.round(80 * p), 255, 50, 50), alpha));
            c.drawRoundRect(g, g.height() / 2, g.height() / 2, fill);
        }
        int top = mix(Color.argb(190, 70, 72, 88), Color.argb(235, 240, 60, 60), p);
        int bottom = mix(Color.argb(190, 16, 16, 24), Color.argb(235, 140, 10, 20), p);
        fill.setShader(new LinearGradient(r.left, r.top, r.left, r.bottom, a(top, alpha), a(bottom, alpha), Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rr, rr, fill);
        fill.setShader(null);
        stroke.setStrokeWidth(1.8f * density);
        stroke.setColor(a(mix(Color.argb(170, 210, 214, 228), Color.argb(255, 255, 220, 220), p), alpha));
        c.drawRoundRect(r, rr, rr, stroke);
        fill.setColor(a(Color.argb(220, 226, 22, 34), alpha));
        c.drawCircle(r.left + rr, r.centerY(), rr * 0.18f, fill);
        text.setTextSize(r.height() * 0.42f);
        text.setColor(a(Color.argb(240, 255, 255, 255), alpha));
        c.drawText(NAMES[i], r.centerX() + rr * 0.15f, r.centerY() - (text.descent() + text.ascent()) / 2, text);
    }
}
