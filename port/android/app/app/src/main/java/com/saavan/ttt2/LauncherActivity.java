package com.saavan.ttt2;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Launcher (r22 redesign): an animated home screen over the game's art - PLAY, SELECT ISO, SELECT TITLE UPDATE,
 * OPTIONS (every setting: Settings.java), CREDITS (Credits.java). The player picks their own disc image and
 * Title Update 3 with Android's file picker; libmain.so builds the game folder from them (android_install.cpp).
 * Motion: opacity and transform only (no live blur), 0.2-0.4 s transitions; OPTIONS -> LAUNCHER -> REMOVE
 * ANIMATIONS (or the system's "Remove animations") shows everything at once.
 * Game folder, saves and logs: Android/data/com.saavan.ttt2/files.
 */
public class LauncherActivity extends Activity {
    private static final int PICK_ISO = 1, PICK_TU = 2, PICK_FOLDER = 3, PICK_DLC_DIR = 4, PICK_DLC_FILES = 5, PICK_DRIVER = 6;

    // The game's colours: Tekken red, steel / silver, smoke violet, ink black.
    static final int RED = Color.rgb(226, 22, 34), RED_DARK = Color.rgb(120, 8, 16), SILVER = Color.rgb(222, 224, 232),
        STEEL = Color.rgb(150, 154, 170), INK = Color.rgb(9, 8, 13), SMOKE = Color.rgb(64, 58, 88), BLUE = Color.rgb(70, 160, 255);

    private SharedPreferences prefs;
    private FrameLayout root, pages;
    private ImageView bg;
    private final List<View> streaks = new ArrayList<>();
    private final List<Animator> loops = new ArrayList<>();
    private View home, current;
    private ImageView bg2;                          // r50: the second launcher picture (crossfades with the first)
    private TextView status, cornerVersion, cornerArrow;
    private View playBadge;
    private ProgressBar progress;
    private MenuItem playItem, isoItem, tuItem;
    private final List<MenuItem> menuItems = new ArrayList<>();
    private View installPanel;
    private TextView installText, installTitle;
    private ProgressBar installBar;
    private volatile boolean cancel;
    private boolean installing, entered;
    private Typeface bold, semi, regular;

    static String dataRoot(Context c) {
        File f = c.getExternalFilesDir(null);
        if (f == null) f = c.getFilesDir();
        return f.getAbsolutePath();
    }

    private boolean installed() {
        return new File(dataRoot(this), "game/tekken.img").exists() && new File(dataRoot(this), "game/.ttt2-installed").exists();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("ttt2", MODE_PRIVATE);
        useFullScreen(this);
        try { bold = getResources().getFont(R.font.oswald_bold); semi = getResources().getFont(R.font.oswald_semibold); regular = getResources().getFont(R.font.oswald_regular); }
        catch (Exception e) { bold = Typeface.DEFAULT_BOLD; semi = Typeface.DEFAULT_BOLD; regular = Typeface.DEFAULT; }
        Settings.enforce(this);                 // r28: locked settings back to their tested values
        setContentView(buildRoot());
        hideSystemBars();
        refresh();
        // r28: updates from volvisionmods.com - a popup now if there is a newer version, a notification later.
        if (savedInstanceState == null) VolvisionUpdateChannel.checkForUpdates(this, VolvisionUpdateChannel.versionName(this));
        UpdateJob.createChannel(this);
        UpdateJob.schedule(this);
        if (android.os.Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("asked_notifications", false)
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            prefs.edit().putBoolean("asked_notifications", true).apply();
            requestPermissions(new String[] { "android.permission.POST_NOTIFICATIONS" }, 77);
        }
    }

    /** r23: draw under the camera cut-out too (it left a black band down one side in landscape). Option: "full_screen". */
    static void useFullScreen(Activity a) {
        if (!a.getSharedPreferences("ttt2", MODE_PRIVATE).getBoolean("full_screen", true)) return;
        WindowManager.LayoutParams lp = a.getWindow().getAttributes();
        lp.layoutInDisplayCutoutMode = android.os.Build.VERSION.SDK_INT >= 30
            ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        a.getWindow().setAttributes(lp);
    }

    private boolean noAnim() { return Settings.animationsOff(this); }
    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    // ================================================================ building blocks
    private TextView text(String s, float size, int color, Typeface tf) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setTypeface(tf);
        t.setIncludeFontPadding(false);
        return t;
    }

    private static FrameLayout.LayoutParams flp(int w, int h, int gravity) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h);
        p.gravity = gravity;
        return p;
    }

    private LinearLayout.LayoutParams llp(int w, int h, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.topMargin = dp(top);
        return p;
    }

    /** A slanted plate (the game's menu look): dark glass, a red edge on the left, a silver hairline. */
    static final class Plate extends android.graphics.drawable.Drawable {
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float slant;
        Plate(float slant, int fillColor, int edgeColor) {
            this.slant = slant;
            fill.setColor(fillColor);
            edge.setColor(edgeColor);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(1.5f);
            line.setColor(Color.argb(95, 235, 238, 255));
        }
        @Override public void draw(Canvas c) {
            float w = getBounds().width(), h = getBounds().height();
            Path p = new Path();
            p.moveTo(slant, 0); p.lineTo(w, 0); p.lineTo(w - slant, h); p.lineTo(0, h); p.close();
            c.drawPath(p, fill);
            // r35: glass sheen on the upper half
            Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
            sheen.setShader(new android.graphics.LinearGradient(0, 0, 0, h * 0.6f, Color.argb(46, 255, 255, 255), Color.argb(0, 255, 255, 255),
                android.graphics.Shader.TileMode.CLAMP));
            c.drawPath(p, sheen);
            c.drawPath(p, line);
            Path e = new Path();
            float ew = slant * 0.55f + 6;
            e.moveTo(slant, 0); e.lineTo(slant + ew, 0); e.lineTo(ew, h); e.lineTo(0, h); e.close();
            c.drawPath(e, edge);
        }
        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(android.graphics.ColorFilter cf) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** A home-menu entry: the plate, a bright plate on top shown on press / focus, the title and a small subtitle. */
    final class MenuItem extends FrameLayout {
        final View glow;
        final TextView title, sub;
        MenuItem(String label, Runnable action) { this(label, action, 19, false); }
        MenuItem(String label, Runnable action, float size, boolean centre) {
            super(LauncherActivity.this);
            setFocusable(true);
            setClickable(true);
            final float slant = size >= 20 ? dp(16) : dp(11);
            setBackground(new Plate(slant, Color.argb(185, 12, 10, 18), RED));
            glow = new View(getContext());
            glow.setBackground(new Plate(slant, Color.argb(160, 160, 14, 26), Color.rgb(255, 70, 70)));
            glow.setAlpha(0f);
            addView(glow, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            LinearLayout col = new LinearLayout(getContext());
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(centre ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
            col.setPadding(centre ? dp(14) : dp(28), 0, centre ? dp(10) : dp(16), 0);
            title = text(label, size, SILVER, bold);
            title.setLetterSpacing(0.06f);
            title.setSingleLine(true);
            col.addView(title);
            sub = text("", Math.max(8.5f, size * 0.5f), STEEL, regular);
            sub.setLetterSpacing(0.03f);
            sub.setSingleLine(true);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            sub.setPadding(0, dp(2), 0, 0);
            sub.setVisibility(GONE);
            col.addView(sub);
            addView(col, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            setOnClickListener(v -> action.run());
            setOnFocusChangeListener((v, f) -> highlight(f));
            setOnTouchListener((v, ev) -> {
                if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) press(true);
                else if (ev.getActionMasked() == MotionEvent.ACTION_UP || ev.getActionMasked() == MotionEvent.ACTION_CANCEL) press(false);
                return false;
            });
        }
        void setSub(String s) { sub.setText(s); sub.setVisibility(s == null || s.isEmpty() ? GONE : VISIBLE); }
        void press(boolean down) {
            if (noAnim()) { glow.setAlpha(down || isFocused() ? 1f : 0f); return; }
            animate().scaleX(down ? 0.96f : 1f).scaleY(down ? 0.96f : 1f).setDuration(down ? 120 : 220).setInterpolator(new DecelerateInterpolator()).start();
            glow.animate().alpha(down || isFocused() ? 1f : 0f).setDuration(down ? 120 : 260).start();
        }
        void highlight(boolean on) {
            if (noAnim()) { glow.setAlpha(on ? 1f : 0f); return; }
            glow.animate().alpha(on ? 1f : 0f).setDuration(220).start();
        }
    }

    /** An original play badge: a red disc, a white triangle and a soft ring (not any brand's logo). */
    final class PlayBadge extends View {
        final Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG), tri = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        PlayBadge() {
            super(LauncherActivity.this);
            disc.setColor(RED);
            tri.setColor(Color.WHITE);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(dp(1.5f));
            ring.setColor(Color.argb(150, 255, 120, 120));
        }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), r = Math.min(w, h) / 2f - dp(2);
            c.drawCircle(w / 2, h / 2, r + dp(1), ring);
            c.drawCircle(w / 2, h / 2, r - dp(1), disc);
            Path p = new Path();
            float s = r * 0.42f;
            p.moveTo(w / 2 - s * 0.7f, h / 2 - s);
            p.lineTo(w / 2 + s, h / 2);
            p.lineTo(w / 2 - s * 0.7f, h / 2 + s);
            p.close();
            c.drawPath(p, tri);
        }
    }

    // ================================================================ root and home
    private View aurora;

    private View buildRoot() {
        root = new FrameLayout(this);
        root.setBackgroundColor(INK);

        bg = new ImageView(this);
        bg.setImageResource(R.drawable.home_bg);
        // r23: filled edge to edge and anchored at the top (the logo is there): CENTER_CROP cut the logo off on wide
        // phones. The motion's zoom pivots on the top edge.
        bg.setScaleType(ImageView.ScaleType.MATRIX);
        bg.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fitBackground());
        root.addView(bg, flp(-1, -1, Gravity.FILL));
        // r50: the second picture (home_bg2, from the private repository's "ui" release at build time) if the APK has it
        final int second = getResources().getIdentifier("home_bg2", "drawable", getPackageName());
        if (second != 0) {
            bg2 = new ImageView(this);
            bg2.setImageResource(second);
            bg2.setScaleType(ImageView.ScaleType.MATRIX);
            bg2.setAlpha(0f);
            bg2.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fitImage(bg2));
            root.addView(bg2, flp(-1, -1, Gravity.FILL));
        }

        // Static scrims (no live blur): darker left half for the menu, darker bottom edge for the footer.
        View left = new View(this);
        left.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            new int[] { Color.argb(215, 6, 5, 10), Color.argb(130, 6, 5, 10), Color.argb(0, 6, 5, 10) }));
        root.addView(left, flp(-1, -1, Gravity.FILL));
        View bottom = new View(this);
        bottom.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
            new int[] { Color.argb(220, 6, 5, 10), Color.argb(0, 6, 5, 10) }));
        root.addView(bottom, flp(-1, dp(90), Gravity.BOTTOM));

        // r35: colourful aurora (slow drift) and, on the sub-pages, the art blurred behind glass.
        aurora = new View(this);
        aurora.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {
            Color.argb(70, 120, 40, 220), Color.argb(0, 0, 0, 0), Color.argb(60, 230, 30, 70), Color.argb(0, 0, 0, 0), Color.argb(70, 30, 120, 255) }));
        aurora.setAlpha(0.55f);
        root.addView(aurora, flp(-1, -1, Gravity.FILL));
        if (!noAnim()) {
            ObjectAnimator au = ObjectAnimator.ofFloat(aurora, View.ALPHA, 0.35f, 0.75f);
            au.setDuration(6000);
            au.setRepeatCount(ObjectAnimator.INFINITE);
            au.setRepeatMode(ObjectAnimator.REVERSE);
            au.start();
        }

        // r35: an even dark tint over the whole art behind the glass pages (the blurred art's bright right edge showed).
        pageTint = new View(this);
        pageTint.setBackgroundColor(Color.argb(150, 8, 6, 16));
        pageTint.setAlpha(0f);
        root.addView(pageTint, flp(-1, -1, Gravity.FILL));

        // Light streaks sweeping across (transform + opacity only).
        int[][] streakColors = { { RED, 0 }, { SILVER, 0 }, { BLUE, 0 } };
        for (int i = 0; i < 3; i++) {
            View s = new View(this);
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] { Color.argb(0, 255, 255, 255), withAlpha(streakColors[i][0], 200), Color.argb(0, 255, 255, 255) });
            s.setBackground(g);
            s.setRotation(-14f);
            s.setAlpha(0f);
            root.addView(s, flp(dp(260), dp(i == 1 ? 1.5f : 2.5f), Gravity.TOP | Gravity.START));
            streaks.add(s);
        }

        pages = new FrameLayout(this);
        root.addView(pages, flp(-1, -1, Gravity.FILL));
        // The art goes under the camera cut-out; the menus keep clear of it.
        root.setOnApplyWindowInsetsListener((v, in) -> {
            android.view.DisplayCutout c = in.getDisplayCutout();
            int l = c != null ? c.getSafeInsetLeft() : 0, r = c != null ? c.getSafeInsetRight() : 0;
            pages.setPadding(l, 0, r, 0);
            if (installPanel != null) installPanel.setPadding(l, 0, r, 0);
            return in;
        });
        home = buildHome();
        pages.addView(home, flp(-1, -1, Gravity.FILL));
        current = home;

        installPanel = buildInstallPanel();
        installPanel.setVisibility(View.GONE);
        root.addView(installPanel, flp(-1, -1, Gravity.FILL));
        return root;
    }

    private static final float BG_ZOOM = 1.035f;

    private void fitBackground() { fitImage(bg); }

    private void fitImage(ImageView bg) {
        android.graphics.drawable.Drawable d = bg.getDrawable();
        int vw = bg.getWidth(), vh = bg.getHeight();
        if (d == null || vw == 0 || vh == 0) return;
        float iw = d.getIntrinsicWidth(), ih = d.getIntrinsicHeight();
        float scale = Math.max(vw / iw, vh / ih);
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(scale, scale);
        m.postTranslate((vw - iw * scale) / 2f, 0);
        bg.setImageMatrix(m);
        bg.setPivotX(vw / 2f);
        bg.setPivotY(0);
    }

    private static int withAlpha(int c, int a) { return Color.argb(a, Color.red(c), Color.green(c), Color.blue(c)); }

    /**
     * r50 HOME (after the WWE 2K16 1.3.0 launcher, in the game's own colours): the art across the whole screen (the two
     * launcher pictures crossfading), a glass top bar (the game's name, OPTIONS / UPDATES / CREDITS, the version), the
     * main block at the bottom left (a headline, one big PLAY with a breathing red glow, SELECT GAME / TITLE UPDATE and
     * the status) and, at the bottom right, the CATONIX card over three live tiles: ONLINE (players on CATONIX Online
     * right now), GPU (the GPU and the driver in use) and CONTROLS (the touch layout editor).
     */
    private TextView onlineValue, onlineDetail, gpuValue, gpuDetail, headline;
    private View playGlow;

    private View buildHome() {
        FrameLayout f = new FrameLayout(this);
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        final float hdp = Math.min(dm.heightPixels, dm.widthPixels) / dm.density;
        final float wdp = Math.max(dm.heightPixels, dm.widthPixels) / dm.density;
        final float k = Math.max(0.72f, Math.min(1.25f, hdp * 0.60f / 250f));
        final int panelW = Math.round(340 * Math.max(1f, k));

        // ---- top bar: the game's name on the left, the pages and the version on the right
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(24), dp(12), dp(18), dp(18));
        top.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[] { Color.argb(215, 5, 4, 9), Color.argb(120, 5, 4, 9), Color.argb(0, 5, 4, 9) }));
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.VERTICAL);
        TextView game = text("TEKKEN TAG TOURNAMENT 2", 17 * k, Color.WHITE, bold);
        game.setLetterSpacing(0.10f);
        game.setShadowLayer(dp(10), 0, 0, Color.argb(160, 226, 22, 34));
        brand.addView(game);
        LinearLayout tagRow = new LinearLayout(this);
        tagRow.setOrientation(LinearLayout.HORIZONTAL);
        tagRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView chip = text("ANDROID", 8.5f, Color.WHITE, bold);
        chip.setLetterSpacing(0.25f);
        chip.setPadding(dp(7), dp(2), dp(7), dp(2));
        GradientDrawable chipBg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[] { RED, Color.rgb(150, 30, 200) });
        chipBg.setCornerRadius(dp(4));
        chip.setBackground(chipBg);
        tagRow.addView(chip);
        TextView by = text("NATIVE PORT  \u2022  BY CATONIX", 9f, Color.argb(215, 230, 232, 240), semi);
        by.setLetterSpacing(0.22f);
        by.setPadding(dp(8), 0, 0, 0);
        tagRow.addView(by);
        brand.addView(tagRow, llp(-2, -2, 4));
        top.addView(brand, new LinearLayout.LayoutParams(0, -2, 1f));
        MenuItem options = new MenuItem("OPTIONS", () -> showPage(buildOptions()), 12.5f, true);
        MenuItem updates = new MenuItem("UPDATES", () -> VolvisionUpdateChannel.open(this, VolvisionUpdateChannel.STORE_URL), 12.5f, true);
        MenuItem credits = new MenuItem("CREDITS", () -> showPage(buildCredits()), 12.5f, true);
        for (MenuItem m : new MenuItem[] { options, updates, credits }) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(104), dp(36));
            lp.leftMargin = dp(6);
            top.addView(m, lp);
        }
        cornerVersion = text(version(), 9.5f, STEEL, semi);
        cornerVersion.setPadding(dp(12), 0, 0, 0);
        top.addView(cornerVersion);
        f.addView(top, flp(-1, -2, Gravity.TOP));

        // ---- main block, bottom left
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        View rule = new View(this);
        rule.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[] { RED, Color.rgb(150, 30, 200), Color.argb(0, 70, 160, 255) }));
        head.addView(rule, new LinearLayout.LayoutParams(dp(34), dp(2)));
        TextView kicker = text("TAG TEAM BATTLE", 9.5f * k, Color.argb(225, 255, 190, 190), semi);
        kicker.setLetterSpacing(0.36f);
        kicker.setPadding(dp(8), 0, 0, 0);
        head.addView(kicker);
        panel.addView(head);
        headline = text("READY TO FIGHT", 30 * k, Color.WHITE, bold);
        headline.setLetterSpacing(0.07f);
        headline.setShadowLayer(dp(16), 0, 0, Color.argb(210, 226, 22, 34));
        panel.addView(headline, llp(-2, -2, 2));

        playItem = new MenuItem("\u25B6  PLAY", this::play, 26 * k, false);
        isoItem = new MenuItem("SELECT GAME", this::chooseGameSource, 15 * k, false);
        tuItem = new MenuItem("TITLE UPDATE", () -> pick(PICK_TU), 15 * k, false);
        playItem.title.setLetterSpacing(0.16f);
        FrameLayout playWrap = new FrameLayout(this);
        playWrap.setClipChildren(false);
        playGlow = new View(this);
        GradientDrawable glow = new GradientDrawable();
        glow.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        glow.setColors(new int[] { Color.argb(150, 255, 40, 60), Color.argb(70, 160, 20, 200), Color.argb(0, 0, 0, 0) });
        glow.setGradientRadius(dp(panelW * 0.62f));
        playGlow.setBackground(glow);
        playWrap.addView(playGlow, flp(-1, -1, Gravity.FILL));
        if (!noAnim()) {
            View shine = new View(this);
            shine.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] { Color.argb(0, 255, 255, 255), Color.argb(80, 255, 255, 255), Color.argb(0, 255, 255, 255) }));
            shine.setRotation(18f);
            playItem.addView(shine, new FrameLayout.LayoutParams(dp(46), -1));
            ObjectAnimator sweep = ObjectAnimator.ofFloat(shine, View.TRANSLATION_X, -dp(90), dp(panelW + 90));
            sweep.setDuration(3400);
            sweep.setStartDelay(1200);
            sweep.setRepeatCount(ObjectAnimator.INFINITE);
            sweep.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
            sweep.start();
        }
        playWrap.addView(playItem, flp(-1, -1, Gravity.FILL));
        panel.addView(playWrap, llp(dp(panelW), dp(60 * k), Math.round(10 * k)));
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.addView(isoItem, weighted(dp(50 * k), 0));
        row1.addView(tuItem, weighted(dp(50 * k), 8));
        panel.addView(row1, llp(dp(panelW), dp(50 * k), Math.round(8 * k)));
        status = text("", 10.5f, STEEL, regular);
        status.setMaxLines(2);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setPadding(dp(4), 0, 0, 0);
        panel.addView(status, llp(dp(panelW), -2, Math.round(8 * k)));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setVisibility(View.GONE);
        panel.addView(progress, llp(dp(panelW), dp(4), 4));
        FrameLayout.LayoutParams mp = flp(-2, -2, Gravity.START | Gravity.BOTTOM);
        mp.leftMargin = dp(24);
        mp.bottomMargin = dp(14);
        f.addView(panel, mp);

        // ---- right column: the CATONIX card over the live tiles
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setGravity(Gravity.END);
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable pg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[] { Color.argb(200, 30, 8, 14), Color.argb(190, 12, 10, 20) });
        pg.setCornerRadius(dp(26));
        pg.setStroke(dp(1), Color.argb(160, 226, 22, 34));
        pill.setBackground(pg);
        pill.setPadding(dp(8), dp(6), dp(14), dp(6));
        playBadge = new PlayBadge();
        pill.addView(playBadge, new LinearLayout.LayoutParams(dp(32), dp(32)));
        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        names.setPadding(dp(9), 0, dp(4), 0);
        TextView portBy = text("PORTED BY", 8f, STEEL, semi);
        portBy.setLetterSpacing(0.28f);
        names.addView(portBy);
        TextView name = text(Credits.PORT_BY, 16, Color.WHITE, bold);
        name.setLetterSpacing(0.10f);
        names.addView(name);
        TextView yt = text("YOUTUBE", 7.5f, Color.rgb(255, 90, 90), semi);
        yt.setLetterSpacing(0.3f);
        names.addView(yt);
        pill.addView(names);
        cornerArrow = text("\u203A", 22, Color.WHITE, bold);
        cornerArrow.setPadding(dp(2), 0, 0, dp(3));
        pill.addView(cornerArrow);
        pill.setFocusable(true);
        pill.setClickable(true);
        pill.setOnClickListener(v -> open(Credits.BUTTONS[0][1]));
        tapFeedback(pill);
        right.addView(pill);

        // Three tiles when they fit next to the main block, two on narrow phones.
        final float avail = wdp - panelW - 24 - 22 - 24;
        final int tilesShown = avail >= 3 * 104 + 16 ? 3 : 2;
        final int tileW = Math.round(Math.max(104, Math.min(150, (avail - (tilesShown - 1) * 8) / tilesShown)));
        LinearLayout tiles = new LinearLayout(this);
        tiles.setOrientation(LinearLayout.HORIZONTAL);
        View online = tile("ONLINE", "CHECKING...", "CATONIX ONLINE", Color.rgb(60, 220, 120), v -> showOnlineInfo());
        onlineValue = ((TextView[]) online.getTag())[0];
        onlineDetail = ((TextView[]) online.getTag())[1];
        tiles.addView(online, new LinearLayout.LayoutParams(dp(tileW), -2));
        View gpu = tile("GPU", gpuName(), driverName(), Color.rgb(70, 160, 255), v -> {
            if (GpuInfo.isMali(this))
                new AlertDialog.Builder(this).setTitle(gpuName())
                    .setMessage("Custom GPU drivers are for Adreno GPUs only. On Mali the game uses the phone's own driver, "
                        + "with lighter settings (540p at most). For more speed: OPTIONS > DISPLAY > Resolution 360p, Shadows OFF.")
                    .setPositiveButton("OK", null).show();
            else chooseDriver(null);
        });
        gpuValue = ((TextView[]) gpu.getTag())[0];
        gpuDetail = ((TextView[]) gpu.getTag())[1];
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(dp(tileW), -2);
        gp.leftMargin = dp(8);
        tiles.addView(gpu, gp);
        if (tilesShown == 3) {
            View controls = tile("CONTROLS", "TOUCH", "EDIT THE LAYOUT", Color.rgb(190, 90, 255),
                v -> startActivity(new Intent(this, ControlsEditorActivity.class)));
            LinearLayout.LayoutParams cp2 = new LinearLayout.LayoutParams(dp(tileW), -2);
            cp2.leftMargin = dp(8);
            tiles.addView(controls, cp2);
        }
        right.addView(tiles, llp(-2, -2, 10));
        FrameLayout.LayoutParams rp = flp(-2, -2, Gravity.END | Gravity.BOTTOM);
        rp.rightMargin = dp(22);
        rp.bottomMargin = dp(14);
        f.addView(right, rp);
        f.setTag(right);

        menuItems.clear();
        menuItems.add(playItem); menuItems.add(isoItem); menuItems.add(tuItem);
        menuItems.add(options); menuItems.add(updates); menuItems.add(credits);
        return f;
    }

    /** A glass tile: a coloured top edge, a caption, a value and a detail line (its tag: { value, detail }). */
    private View tile(String caption, String value, String detail, int accent, View.OnClickListener click) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setPadding(dp(13), dp(10), dp(12), dp(11));
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[] { Color.argb(185, 24, 20, 36), Color.argb(170, 9, 8, 15) });
        g.setCornerRadius(dp(14));
        g.setStroke(dp(1), Color.argb(70, 255, 255, 255));
        t.setBackground(g);
        View edge = new View(this);
        GradientDrawable eg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[] { accent, withAlpha(accent, 0) });
        eg.setCornerRadius(dp(2));
        edge.setBackground(eg);
        t.addView(edge, new LinearLayout.LayoutParams(dp(42), dp(3)));
        TextView c = text(caption, 8.5f, withAlpha(accent, 255), semi);
        c.setLetterSpacing(0.3f);
        t.addView(c, llp(-2, -2, 7));
        TextView v = text(value, 15, Color.WHITE, bold);
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.addView(v, llp(-1, -2, 4));
        TextView d = text(detail, 9.5f, STEEL, regular);
        d.setSingleLine(true);
        d.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.addView(d, llp(-1, -2, 3));
        t.setTag(new TextView[] { v, d });
        t.setFocusable(true);
        t.setClickable(true);
        t.setOnClickListener(click);
        tapFeedback(t);
        return t;
    }

    private String gpuName() {
        String r = GpuInfo.renderer(this).replace("(TM)", "").replace("  ", " ").trim();
        return r.isEmpty() ? "YOUR GPU" : r.toUpperCase(java.util.Locale.ROOT);
    }

    private String driverName() {
        String d = prefs.getString("vk_driver", "");
        return d.isEmpty() ? "PHONE'S OWN DRIVER" : "DRIVER: " + d.toUpperCase(java.util.Locale.ROOT);
    }

    private void refreshTiles() {
        if (gpuDetail != null) gpuDetail.setText(driverName());
        if (gpuValue != null) gpuValue.setText(gpuName());
    }

    /** Players on CATONIX Online now (the server's public /info). */
    private void fetchOnline() {
        if (onlineValue == null) return;
        new Thread(() -> {
            String value = "OFFLINE", detail = "CATONIX ONLINE";
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(
                    "https://ttt2-online.indurkarsavanru.workers.dev/info").openConnection();
                c.setConnectTimeout(4000);
                c.setReadTimeout(4000);
                try (java.io.InputStream in = c.getInputStream()) {
                    java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) > 0 && b.size() < 65536) b.write(buf, 0, n);
                    org.json.JSONObject j = new org.json.JSONObject(b.toString("UTF-8"));
                    int players = j.optInt("players", 0), rooms = j.optInt("sessions", 0);
                    value = players + (players == 1 ? " PLAYER" : " PLAYERS");
                    detail = rooms + (rooms == 1 ? " ROOM OPEN" : " ROOMS OPEN");
                }
            } catch (Exception ignored) {}
            final String v = value, d = detail;
            runOnUiThread(() -> { if (onlineValue != null) { onlineValue.setText(v); onlineDetail.setText(d); } });
        }, "ttt2-online-info").start();
    }

    private void showOnlineInfo() {
        new AlertDialog.Builder(this).setTitle("CATONIX Online")
            .setMessage("The free online server for this port, run by CATONIX.\n\nIn the game: ONLINE MODE connects by itself. "
                + "Then PLAYER MATCH: one player creates a room, the other searches and joins.\n\n"
                + "Players need the same app version. Mobile data and Wi-Fi both work.")
            .setPositiveButton("OK", null).show();
        fetchOnline();
    }

    private LinearLayout.LayoutParams weighted(int h, int left) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, h, 1f);
        p.leftMargin = dp(left);
        return p;
    }

    private String version() {
        try { return "v" + getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception e) { return ""; }
    }

    // ================================================================ motion
    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        refreshTiles();                                  // r50
        fetchOnline();
        if (!entered) { entered = true; root.post(this::enter); }
        startLoops();
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopLoops();
    }

    /** Entrance: the art fades and settles, the menu slides in one entry after another, the corner fades in. */
    private void enter() {
        View corner = (View) home.getTag();
        if (noAnim()) {
            bg.setAlpha(1f); bg.setScaleX(BG_ZOOM); bg.setScaleY(BG_ZOOM);
            for (MenuItem m : menuItems) { m.setAlpha(1f); m.setTranslationY(0); }
            corner.setAlpha(1f);
            playItem.requestFocus();
            return;
        }
        bg.setAlpha(0f); bg.setScaleX(1.10f); bg.setScaleY(1.10f);
        bg.animate().alpha(1f).scaleX(BG_ZOOM).scaleY(BG_ZOOM).setDuration(400).setInterpolator(new DecelerateInterpolator()).start();
        for (int i = 0; i < menuItems.size(); i++) {
            MenuItem m = menuItems.get(i);
            m.setAlpha(0f);
            m.setTranslationY(dp(24));
            m.animate().alpha(1f).translationY(0).setStartDelay(160 + i * 55L).setDuration(320).setInterpolator(new DecelerateInterpolator(1.6f)).start();
        }
        corner.setAlpha(0f);
        corner.animate().alpha(1f).setStartDelay(420).setDuration(300).start();
        playItem.postDelayed(playItem::requestFocus, 500);
    }

    /** Background motion: a slow drift of the art and light streaks crossing now and then. */
    private void startLoops() {
        stopLoops();
        if (noAnim()) { bg.setScaleX(BG_ZOOM); bg.setScaleY(BG_ZOOM); bg.setTranslationX(0); bg.setTranslationY(0); return; }
        // Drift within the zoom's margin (1.75% each side), so no edge ever shows.
        float mx = Math.max(1f, root.getWidth() * (BG_ZOOM - 1f) / 2f * 0.9f);
        ObjectAnimator drift = ObjectAnimator.ofFloat(bg, View.TRANSLATION_X, -mx, mx);
        drift.setDuration(18000);
        drift.setRepeatCount(ValueAnimator.INFINITE);
        drift.setRepeatMode(ValueAnimator.REVERSE);
        drift.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
        drift.start();
        loops.add(drift);
        float my = Math.max(1f, root.getHeight() * (BG_ZOOM - 1f) * 0.8f);
        ObjectAnimator driftY = ObjectAnimator.ofFloat(bg, View.TRANSLATION_Y, 0, -my);
        driftY.setDuration(23000);
        driftY.setRepeatCount(ValueAnimator.INFINITE);
        driftY.setRepeatMode(ValueAnimator.REVERSE);
        driftY.start();
        loops.add(driftY);
        if (playBadge != null) {
            ObjectAnimator px = ObjectAnimator.ofFloat(playBadge, View.SCALE_X, 1f, 1.14f);
            ObjectAnimator py = ObjectAnimator.ofFloat(playBadge, View.SCALE_Y, 1f, 1.14f);
            for (ObjectAnimator a : new ObjectAnimator[] { px, py }) {
                a.setDuration(700);
                a.setRepeatCount(ValueAnimator.INFINITE);
                a.setRepeatMode(ValueAnimator.REVERSE);
                a.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
                a.start();
                loops.add(a);
            }
            ObjectAnimator ar = ObjectAnimator.ofFloat(cornerArrow, View.TRANSLATION_X, 0, dp(5));
            ar.setDuration(600);
            ar.setRepeatCount(ValueAnimator.INFINITE);
            ar.setRepeatMode(ValueAnimator.REVERSE);
            ar.start();
            loops.add(ar);
        }
        // r50: the two pictures take turns (9 s each, 1.6 s crossfade) and the PLAY glow breathes
        if (bg2 != null) {
            bg2.setScaleX(BG_ZOOM); bg2.setScaleY(BG_ZOOM);
            ValueAnimator swap = ValueAnimator.ofFloat(0f, 1f);
            swap.setDuration(21200);
            swap.setRepeatCount(ValueAnimator.INFINITE);
            swap.setInterpolator(new LinearInterpolator());
            swap.addUpdateListener(an -> {
                float t = (float) an.getAnimatedValue() * 21.2f, a;
                if (t < 9f) a = 0f;
                else if (t < 10.6f) a = (t - 9f) / 1.6f;
                else if (t < 19.6f) a = 1f;
                else a = 1f - (t - 19.6f) / 1.6f;
                bg2.setAlpha(a);
                bg2.setTranslationX(bg.getTranslationX());
                bg2.setTranslationY(bg.getTranslationY());
            });
            swap.start();
            loops.add(swap);
        }
        if (playGlow != null) {
            ObjectAnimator ga = ObjectAnimator.ofFloat(playGlow, View.ALPHA, 0.35f, 1f);
            ObjectAnimator gs = ObjectAnimator.ofFloat(playGlow, View.SCALE_X, 0.96f, 1.10f);
            for (ObjectAnimator a : new ObjectAnimator[] { ga, gs }) {
                a.setDuration(1500);
                a.setRepeatCount(ValueAnimator.INFINITE);
                a.setRepeatMode(ValueAnimator.REVERSE);
                a.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
                a.start();
                loops.add(a);
            }
        }
        for (int i = 0; i < streaks.size(); i++) {
            final View s = streaks.get(i);
            final int idx = i;
            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
            a.setDuration(2600 + i * 500L);
            a.setStartDelay(900 + i * 1700L);
            a.setRepeatCount(ValueAnimator.INFINITE);
            a.setInterpolator(new LinearInterpolator());
            a.addUpdateListener(an -> {
                float t = (float) an.getAnimatedValue();
                float w = root.getWidth(), h = root.getHeight();
                s.setTranslationX(-dp(300) + t * (w + dp(600)));
                s.setTranslationY(h * (0.18f + 0.27f * idx) - t * h * 0.12f);
                s.setAlpha((float) Math.sin(Math.PI * t) * (idx == 1 ? 0.55f : 0.8f));
            });
            a.start();
            loops.add(a);
        }
    }

    private void stopLoops() {
        for (Animator a : loops) a.cancel();
        loops.clear();
        for (View s : streaks) s.setAlpha(0f);
    }

    /** Page change: the old page slides out to the left and fades, the new one slides in from the right. */
    // r35: the art blurs behind the glass pages (Android 12+), sharp again on the home screen.
    private View pageTint;

    private void glassBackground(boolean on) {
        if (pageTint != null) {
            if (noAnim()) pageTint.setAlpha(on ? 1f : 0f);
            else pageTint.animate().alpha(on ? 1f : 0f).setDuration(260).start();
        }
        if (bg == null || android.os.Build.VERSION.SDK_INT < 31) return;
        try {
            for (ImageView v : new ImageView[] { bg, bg2 }) {
                if (v == null) continue;
                if (on) v.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(dp(18), dp(18), android.graphics.Shader.TileMode.MIRROR));
                else v.setRenderEffect(null);
            }
        } catch (Throwable ignored) {}
    }

    private void showPage(View next) {
        if (next == current) return;
        final View old = current;
        current = next;
        glassBackground(next != home);
        if (next.getParent() == null) pages.addView(next, flp(-1, -1, Gravity.FILL));
        if (noAnim()) {
            if (old != home) pages.removeView(old); else old.setVisibility(View.GONE);
            next.setVisibility(View.VISIBLE); next.setAlpha(1f); next.setTranslationX(0);
            next.requestFocus();
            return;
        }
        old.animate().alpha(0f).translationX(-dp(36)).setDuration(220).setInterpolator(new DecelerateInterpolator())
            .setListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator a) {
                    old.animate().setListener(null);
                    if (old != home) pages.removeView(old); else old.setVisibility(View.GONE);
                }
            }).start();
        next.setVisibility(View.VISIBLE);
        next.setAlpha(0f);
        next.setTranslationX(dp(36));
        next.animate().alpha(1f).translationX(0).setStartDelay(90).setDuration(300).setInterpolator(new DecelerateInterpolator(1.4f))
            .setListener(null).start();
        next.requestFocus();
    }

    private void goHome() {
        home.setAlpha(noAnim() ? 1f : home.getAlpha());
        showPage(home);
        refresh();
        playItem.requestFocus();
    }

    @Override
    public void onBackPressed() {
        if (installPanel.getVisibility() == View.VISIBLE) return;
        if (current != home) goHome();
        else super.onBackPressed();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if ((keyCode == KeyEvent.KEYCODE_BUTTON_B) && current != home) { goHome(); return true; }
        return super.onKeyDown(keyCode, event);
    }

    // ================================================================ page frame
    /** A page: a back plate and a title at the top left, the content under it on a dark glass panel. */
    private FrameLayout page(String title, View content) {
        FrameLayout f = new FrameLayout(this);
        f.setClickable(true);
        View shade = new View(this);
        shade.setBackgroundColor(Color.argb(150, 6, 5, 10));
        f.addView(shade, flp(-1, -1, Gravity.FILL));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(26), dp(16), dp(26), dp(12));
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text("‹  BACK", 13, SILVER, semi);
        back.setLetterSpacing(0.12f);
        back.setPadding(dp(22), dp(7), dp(20), dp(7));
        back.setBackground(new Plate(dp(10), Color.argb(170, 12, 10, 18), RED));
        back.setFocusable(true);
        back.setOnClickListener(v -> goHome());
        tapFeedback(back);
        head.addView(back);
        TextView t = text(title, 26, SILVER, bold);
        t.setLetterSpacing(0.1f);
        t.setPadding(dp(18), 0, 0, 0);
        head.addView(t);
        View bar = new View(this);
        bar.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[] { RED, Color.argb(0, 226, 22, 34) }));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, dp(2), 1f);
        bp.leftMargin = dp(16);
        head.addView(bar, bp);
        col.addView(head);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, 0, 1f);
        cp.topMargin = dp(10);
        col.addView(content, cp);
        f.addView(col, flp(-1, -1, Gravity.FILL));
        return f;
    }

    private void tapFeedback(View v) {
        v.setOnTouchListener((view, ev) -> {
            if (noAnim()) return false;
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN)
                view.animate().scaleX(0.95f).scaleY(0.95f).alpha(0.85f).setDuration(110).start();
            else if (ev.getActionMasked() == MotionEvent.ACTION_UP || ev.getActionMasked() == MotionEvent.ACTION_CANCEL)
                view.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(220).start();
            return false;
        });
    }

    // r35: frosted glass - a light top-left sheen over a tinted dark body, a fine bright rim, rounded corners.
    private GradientDrawable panel(int alpha) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {
            Color.argb(Math.min(255, alpha * 3 / 4), 52, 46, 78), Color.argb(alpha * 2 / 3, 20, 18, 34), Color.argb(alpha, 12, 10, 20) });
        g.setStroke(dp(1), Color.argb(80, 255, 255, 255));
        g.setCornerRadius(dp(16));
        return g;
    }

    // ================================================================ OPTIONS
    private String optionsGroup = "DISPLAY";

    private View buildOptions() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        // Group tabs.
        HorizontalScrollView tabsScroll = new HorizontalScrollView(this);
        tabsScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout tabs = new LinearLayout(this);
        tabsScroll.addView(tabs);
        col.addView(tabsScroll);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(4), dp(6), dp(4), dp(20));
        sv.addView(list);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, 0, 1f);
        sp.topMargin = dp(8);
        col.addView(sv, sp);

        final List<TextView> tabViews = new ArrayList<>();
        String[] groups = new String[Settings.GROUPS.length + 1];
        System.arraycopy(Settings.GROUPS, 0, groups, 0, Settings.GROUPS.length);
        groups[groups.length - 1] = "TOOLS";
        if (!Settings.groupVisible(this, optionsGroup)) optionsGroup = "DISPLAY";
        for (String g : groups) {
            if (!Settings.groupVisible(this, g)) continue;
            TextView tab = text(g, 13, STEEL, semi);
            tab.setLetterSpacing(0.14f);
            tab.setPadding(dp(18), dp(8), dp(18), dp(8));
            tab.setFocusable(true);
            tab.setOnClickListener(v -> {
                optionsGroup = g;
                for (TextView tv : tabViews) styleTab(tv, tv.getText().toString().equals(optionsGroup));
                fillOptions(list);
                if (!noAnim()) {
                    list.setAlpha(0f); list.setTranslationY(dp(10));
                    list.animate().alpha(1f).translationY(0).setDuration(240).setInterpolator(new DecelerateInterpolator()).start();
                }
                sv.scrollTo(0, 0);
            });
            tapFeedback(tab);
            tabViews.add(tab);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-2, -2);
            tp.rightMargin = dp(6);
            tabs.addView(tab, tp);
        }
        for (TextView tv : tabViews) styleTab(tv, tv.getText().toString().equals(optionsGroup));
        fillOptions(list);
        return page("OPTIONS", col);
    }

    private void styleTab(TextView t, boolean on) {
        t.setTextColor(on ? Color.WHITE : STEEL);
        t.setBackground(new Plate(dp(9), on ? Color.argb(200, 150, 12, 24) : Color.argb(140, 12, 10, 18), on ? Color.rgb(255, 80, 80) : Color.argb(120, 226, 22, 34)));
    }

    private void fillOptions(LinearLayout list) {
        list.removeAllViews();
        if (optionsGroup.equals("TOOLS")) { fillTools(list); return; }
        final LinkedHashMap<String, LinkedHashMap<String, String>> ini = Settings.readIni(this);
        if (optionsGroup.equals("ONLINE"))
            list.addView(note("ONLINE PLAY ON ANDROID: COMING SOON. The PC version goes online through Steam, which phones do not have - "
                + "online matches need our own online service, which is being built. Offline modes all work."), llp(-1, -2, 6));
        if (optionsGroup.equals("DISPLAY") || optionsGroup.equals("GAME") || optionsGroup.equals("ONLINE"))
            list.addView(note("These are the game's own settings (settings.ini) - the same as in the game's Options menu. They apply the next time the game starts."));
        else if (optionsGroup.equals("PERFORMANCE"))
            list.addView(note("For smooth play: Resolution 540p or 720p, Async pipelines ON, Async shaders ON, Big cores ON. "
                + "The first match on each stage builds its shaders once; later starts load them."));
        for (Settings.Opt o : Settings.ALL)
            if (o.group.equals(optionsGroup) && !Settings.locked(this, o)) list.addView(optionRow(o, ini), llp(-1, -2, 6));
        if (!Settings.devUnlocked(this) && optionsGroup.equals("DISPLAY"))
            list.addView(note("Performance settings are set for the smoothest play and cannot be changed."), llp(-1, -2, 6));
        if (optionsGroup.equals("CONTROLS"))
            list.addView(actionRow("EDIT LAYOUT", "Move each part of the touch pad and set its own size and opacity.",
                () -> startActivity(new Intent(this, ControlsEditorActivity.class))), llp(-1, -2, 6));
        if (optionsGroup.equals("DEBUG")) {
            list.addView(actionRow("CUSTOM VARIABLES", "Any other runtime switch, one NAME=VALUE per line (advanced).", this::editCustom), llp(-1, -2, 6));
        }
    }

    private TextView note(String s) {
        TextView t = text(s, 11, STEEL, regular);
        t.setLineSpacing(0, 1.15f);
        t.setPadding(dp(6), dp(2), dp(6), dp(6));
        return t;
    }

    private View optionRow(Settings.Opt o, LinkedHashMap<String, LinkedHashMap<String, String>> ini) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(8), dp(10), dp(8));
        row.setBackground(panel(175));
        row.setFocusable(true);
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(o.label.toUpperCase(java.util.Locale.ROOT), 14.5f, SILVER, semi);
        name.setLetterSpacing(0.06f);
        labels.addView(name);
        TextView help = text(o.help, 10.5f, STEEL, regular);
        help.setPadding(0, dp(3), dp(10), 0);
        labels.addView(help);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1f));

        final int n = Settings.choices(this, o);
        final int[] idx = { Math.min(o.index(Settings.get(this, o, ini)), n - 1) };
        TextView left = text("◀", 14, RED, bold);
        left.setPadding(dp(10), dp(6), dp(10), dp(6));
        TextView value = text(o.labels[idx[0]], 14, Color.WHITE, bold);
        value.setGravity(Gravity.CENTER);
        value.setMinWidth(dp(132));
        TextView right = text("▶", 14, RED, bold);
        right.setPadding(dp(10), dp(6), dp(10), dp(6));
        row.addView(left); row.addView(value); row.addView(right);

        Runnable apply = () -> {
            Settings.set(this, o, o.values[idx[0]], ini);
            value.setText(o.labels[idx[0]]);
            if (!noAnim()) {
                value.setScaleX(1.18f); value.setScaleY(1.18f); value.setAlpha(0.4f);
                value.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(220).setInterpolator(new DecelerateInterpolator()).start();
            }
            if (o.key.equals("no_anim")) { if (noAnim()) stopLoops(); else startLoops(); }
        };
        left.setOnClickListener(v -> { idx[0] = (idx[0] + n - 1) % n; apply.run(); });
        right.setOnClickListener(v -> { idx[0] = (idx[0] + 1) % n; apply.run(); });
        row.setOnClickListener(v -> { idx[0] = (idx[0] + 1) % n; apply.run(); });
        row.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) { idx[0] = (idx[0] + n - 1) % n; apply.run(); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) { idx[0] = (idx[0] + 1) % n; apply.run(); return true; }
            return false;
        });
        row.setOnFocusChangeListener((v, f) -> row.setBackground(f ? focusPanel() : panel(175)));
        tapFeedback(left); tapFeedback(right);
        return row;
    }

    private GradientDrawable focusPanel() {
        GradientDrawable g = panel(200);
        g.setStroke(dp(2), RED);
        return g;
    }

    private View actionRow(String title, String help, Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(10), dp(14), dp(10));
        row.setBackground(panel(175));
        row.setFocusable(true);
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(title, 14.5f, SILVER, semi);
        name.setLetterSpacing(0.06f);
        labels.addView(name);
        TextView h = text(help, 10.5f, STEEL, regular);
        h.setPadding(0, dp(3), 0, 0);
        labels.addView(h);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(text("▶", 14, RED, bold));
        row.setOnClickListener(v -> action.run());
        row.setOnFocusChangeListener((v, f) -> row.setBackground(f ? focusPanel() : panel(175)));
        tapFeedback(row);
        return row;
    }

    private void fillTools(LinearLayout list) {
        list.addView(note("Game folder, saves and logs: " + dataRoot(this) + "\nSaves: TTT2Recomp/saves   Log: TTT2Recomp/log.txt"));
        list.addView(actionRow(installed() ? "REINSTALL GAME" : "INSTALL GAME", "Builds the game folder again from the chosen ISO or game folder and Title Update.", this::startInstall), llp(-1, -2, 6));
        list.addView(actionRow(shadersBuilt(this) ? "BUILD SHADERS (DONE - CHECK FOR NEW)" : "BUILD SHADERS",
            "Prepares every graphics shader now (one time, 10-40 minutes) so matches start without missing stages or characters.", this::startShaderBuild), llp(-1, -2, 6));
        list.addView(actionRow("ADD DLC", "Your own DLC packages (Bonus Tracks, Bonus Movies...). Installed now: " + dlcCount() + ".", this::chooseDlc), llp(-1, -2, 6));
        if (dlcCount() > 0) list.addView(actionRow("REMOVE DLC", "Takes the added DLC out of the game.", this::removeDlc), llp(-1, -2, 6));
        final String drv = prefs.getString("vk_driver", "");
        list.addView(actionRow("GPU DRIVER: " + (drv.isEmpty() ? "PHONE'S OWN" : drv.toUpperCase(java.util.Locale.ROOT)),
            "Adreno only: a custom Vulkan driver (.zip). On new Adreno phones the phone's own driver is usually the fastest (tested: Turnip was slower on Adreno 8xx). Try one only if the game has glitches or runs badly.",
            () -> chooseDriver(list)), llp(-1, -2, 6));
        list.addView(actionRow("EDIT TOUCH CONTROLS", "Move, resize and fade each on-screen button.", () -> startActivity(new Intent(this, ControlsEditorActivity.class))), llp(-1, -2, 6));
        // r39: costume test mode - every graphics cache off (slow), to find the white clothes.
        final boolean ct = prefs.getBoolean("costume_test", false);
        list.addView(actionRow("COSTUME TEST MODE: " + (ct ? "ON" : "OFF"),
            "For the white clothes: turns every graphics shortcut off (the game runs slower). Play one ghost battle, then SAVE LOGS.",
            () -> { prefs.edit().putBoolean("costume_test", !ct).apply(); fillOptions(list); }), llp(-1, -2, 6));
        list.addView(actionRow("SAVE LOGS", "Saves the logs as a zip in Download/TTT2 Logs on your phone, to send with a problem report.", this::exportDebug), llp(-1, -2, 6));
        list.addView(actionRow("CHECK FOR UPDATES", "Asks volvisionmods.com for a newer version.",
            () -> VolvisionUpdateChannel.checkNow(this, VolvisionUpdateChannel.versionName(this))), llp(-1, -2, 6));
        list.addView(actionRow("LOGS", "The crash report, the start of the log, important lines and the end.", this::showLog), llp(-1, -2, 6));
        if (Settings.devUnlocked(this))
            list.addView(actionRow("FRAMES", "The frames saved by DEBUG -> SAVE FRAMES.", this::showFrames), llp(-1, -2, 6));
        list.addView(actionRow("CLEAR SHADER CACHE", "Deletes the compiled shaders and the Vulkan pipeline cache (they are built again while playing).", this::clearShaderCache), llp(-1, -2, 6));
        list.addView(actionRow("RESET ALL OPTIONS", "Every option back to its default (custom variables are kept).", () ->
            new AlertDialog.Builder(this).setTitle("Reset all options?").setPositiveButton("Reset", (d, w) -> {
                Settings.resetAll(this);
                toastStatus("Options reset to the defaults.");
            }).setNegativeButton("Cancel", null).show()), llp(-1, -2, 6));
    }

    // ================================================================ r49: custom GPU drivers
    private java.io.File driversDir() { java.io.File d = new java.io.File(getFilesDir(), "drivers"); d.mkdirs(); return d; }

    private void chooseDriver(LinearLayout list) {
        java.io.File[] dirs = driversDir().listFiles(java.io.File::isDirectory);
        final List<String> names = new ArrayList<>();
        if (dirs != null) for (java.io.File f : dirs) if (Settings.driverLibrary(f) != null) names.add(f.getName());
        java.util.Collections.sort(names);
        final String current = prefs.getString("vk_driver", "");
        final List<String> items = new ArrayList<>();
        items.add((current.isEmpty() ? "\u2713  " : "     ") + "Phone's own driver (default)");
        for (String n : names) items.add((n.equals(current) ? "\u2713  " : "     ") + n);
        items.add("+  Import a driver (.zip)...");
        if (!names.isEmpty()) items.add("-  Delete a driver...");
        new AlertDialog.Builder(this).setTitle("GPU driver").setItems(items.toArray(new String[0]), (d, which) -> {
            if (which == 0) { prefs.edit().putString("vk_driver", "").apply(); toastStatus("GPU driver: the phone's own."); if (list != null) fillOptions(list); refreshTiles(); }
            else if (which <= names.size()) {
                prefs.edit().putString("vk_driver", names.get(which - 1)).apply();
                toastStatus("GPU driver: " + names.get(which - 1) + " (if the game will not start, pick the phone's own again).");
                if (list != null) fillOptions(list);
                refreshTiles();
            }
            else if (which == names.size() + 1) pick(PICK_DRIVER);
            else new AlertDialog.Builder(this).setTitle("Delete a driver").setItems(names.toArray(new String[0]), (d2, w2) -> {
                String n = names.get(w2);
                deleteTree(new java.io.File(driversDir(), n));
                if (n.equals(prefs.getString("vk_driver", ""))) prefs.edit().putString("vk_driver", "").apply();
                toastStatus("Deleted " + n + ".");
                if (list != null) fillOptions(list);
                refreshTiles();
            }).show();
        }).show();
    }

    /** A driver package (.zip: the driver's .so and meta.json) into the app's own storage (drivers can only load from there). */
    private void importDriver(Uri uri) {
        toastStatus("Importing the driver...");
        new Thread(() -> {
            String result;
            String base = nameOf(uri.toString(), "driver").replaceAll("(?i)\\.zip$", "").replaceAll("[^A-Za-z0-9._-]", "_");
            if (base.isEmpty()) base = "driver";
            java.io.File dir = new java.io.File(driversDir(), base);
            deleteTree(dir);
            dir.mkdirs();
            int files = 0;
            try (java.io.InputStream in = getContentResolver().openInputStream(uri);
                 java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(new java.io.BufferedInputStream(in))) {
                java.util.zip.ZipEntry e;
                byte[] buf = new byte[1 << 16];
                while ((e = zip.getNextEntry()) != null) {
                    if (e.isDirectory()) continue;
                    String name = new java.io.File(e.getName()).getName();      // flattened: no folders, no ".."
                    if (name.isEmpty() || name.startsWith(".")) continue;
                    try (java.io.OutputStream out = new java.io.FileOutputStream(new java.io.File(dir, name))) {
                        int n;
                        while ((n = zip.read(buf)) > 0) out.write(buf, 0, n);
                    }
                    files++;
                }
                String lib = Settings.driverLibrary(dir);
                if (lib == null) { deleteTree(dir); result = "That zip has no driver (.so) inside."; }
                else {
                    prefs.edit().putString("vk_driver", base).apply();
                    result = "Driver " + base + " imported (" + lib + ") and chosen. If the game will not start, pick the phone's own driver again.";
                }
            } catch (Exception ex) {
                deleteTree(dir);
                result = "The driver could not be imported: " + ex.getMessage();
            }
            final String msg = result;
            runOnUiThread(() -> { refreshTiles(); new AlertDialog.Builder(this).setTitle("GPU driver").setMessage(msg).setPositiveButton("OK", null).show(); });
        }, "ttt2-driver").start();
    }

    private void editCustom() {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setTypeface(Typeface.MONOSPACE);
        e.setMinLines(5);
        e.setText(prefs.getString("env_custom", ""));
        e.setHint("TTT2_EXAMPLE=1");
        new AlertDialog.Builder(this).setTitle("Custom variables").setView(e)
            .setPositiveButton("Save", (d, w) -> prefs.edit().putString("env_custom", e.getText().toString()).apply())
            .setNegativeButton("Cancel", null).show();
    }

    private void clearShaderCache() {
        File root = new File(dataRoot(this));
        int n = 0;
        for (File d : new File[] { new File(root, "TTT2Recomp"), new File(root, "TTT2Recomp/shadercache"), new File(root, "TTT2Recomp/shadercache/ucode"), new File(root, "ttt2/port/shadercache-debug"), new File(root, "TTT2Recomp/native_spv") }) {
            File[] files = d.listFiles();
            if (files == null) continue;
            for (File f : files) {
                String s = f.getName();
                if (f.isFile() && (s.endsWith(".dxbc") || s.endsWith(".dxvk-cache") || s.endsWith(".bin") || s.endsWith(".spv") || s.equals("prebuilt.txt")) && f.delete()) n++;
            }
        }
        toastStatus("Shader cache cleared (" + n + " files).");
    }

    private void toastStatus(String s) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
        if (status != null) status.setText(s);
    }

    // ================================================================ CREDITS
    /** r23: Catonix's profile card (photo, name, what the port is, the links, three buttons), then the work it is built on. */
    private View buildCredits() {
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(4), dp(4), dp(4), dp(24));
        sv.addView(col);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(22), dp(20), dp(22), dp(20));
        card.setBackground(card(225));
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(catonixPhoto(), new LinearLayout.LayoutParams(dp(96), dp(96)));
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(22), 0, 0, 0);
        TextView name = text(Credits.PORT_BY, 34, Color.WHITE, bold);
        name.setLetterSpacing(0.04f);
        info.addView(name);
        info.addView(text(Credits.SUBTITLE, 14, SILVER, regular), llp(-2, -2, 6));
        for (String[] l : Credits.LINKS) {
            LinearLayout line = new LinearLayout(this);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.addView(text(l[0] + "  ", 12.5f, STEEL, regular));
            TextView url = text(l[1], 12.5f, SILVER, regular);
            url.setFocusable(true);
            url.setOnClickListener(v -> open(l[1]));
            line.addView(url);
            if (!l[2].isEmpty()) line.addView(text("  " + l[2], 12.5f, STEEL, regular));
            info.addView(line, llp(-2, -2, 5));
        }
        top.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));
        card.addView(top);
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < Credits.BUTTONS.length; i++) {
            final String[] b = Credits.BUTTONS[i];
            TextView btn = text(b[0], 14, Color.WHITE, semi);
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(dp(8), dp(11), dp(8), dp(11));
            GradientDrawable g = new GradientDrawable();
            g.setColor(Color.rgb(214, 24, 44));
            g.setCornerRadius(dp(10));
            btn.setBackground(g);
            btn.setFocusable(true);
            btn.setOnClickListener(v -> open(b[1]));
            tapFeedback(btn);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) bp.leftMargin = dp(10);
            buttons.addView(btn, bp);
        }
        card.addView(buttons, llp(-1, -2, 18));
        col.addView(card);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(22), dp(16), dp(22), dp(16));
        list.setBackground(card(200));
        TextView built = text("BUILT WITH", 11, RED, semi);
        built.setLetterSpacing(0.25f);
        list.addView(built);
        for (String[] t : Credits.THANKS) {
            TextView h = text(t[0], 13.5f, SILVER, semi);
            list.addView(h, llp(-1, -2, 10));
            TextView d = text(t[1], 11.5f, STEEL, regular);
            d.setPadding(0, dp(2), 0, 0);
            list.addView(d);
        }
        col.addView(list, llp(-1, -2, 12));

        // r28: the version; tapping it 7 times turns the developer settings on or off (for testing only).
        TextView ver = text("VERSION " + VolvisionUpdateChannel.versionName(this) + (Settings.devUnlocked(this) ? "   (developer settings on)" : ""), 11, STEEL, semi);
        ver.setLetterSpacing(0.15f);
        ver.setPadding(dp(6), 0, dp(6), 0);
        final int[] taps = { 0 };
        ver.setOnClickListener(v -> {
            if (++taps[0] < 7) return;
            taps[0] = 0;
            boolean on = !Settings.devUnlocked(this);
            Settings.setDevUnlocked(this, on);
            if (!on) Settings.enforce(this);
            ver.setText("VERSION " + VolvisionUpdateChannel.versionName(this) + (on ? "   (developer settings on)" : ""));
            toastStatus(on ? "Developer settings on (Options shows everything)." : "Developer settings off (tested values restored).");
        });
        col.addView(ver, llp(-1, -2, 12));

        TextView disc = text(Credits.DISCLAIMER, 10.5f, STEEL, regular);
        disc.setLineSpacing(0, 1.15f);
        disc.setPadding(dp(6), 0, dp(6), 0);
        col.addView(disc, llp(-1, -2, 12));

        if (!noAnim()) {
            for (int i = 0; i < col.getChildCount(); i++) {
                View v = col.getChildAt(i);
                v.setAlpha(0f);
                v.setTranslationY(dp(18));
                v.animate().alpha(1f).translationY(0).setStartDelay(160 + i * 80L).setDuration(300).setInterpolator(new DecelerateInterpolator()).start();
            }
        }
        return page("CREDITS", sv);
    }

    /** The credits' cards: near-black, rounded, a thin light border. */
    private GradientDrawable card(int alpha) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.argb(alpha, 8, 6, 10));
        g.setStroke(dp(1), Color.argb(70, 220, 224, 235));
        g.setCornerRadius(dp(18));
        return g;
    }

    /** Catonix's profile photo (res/drawable-nodpi/catonix.png), round with a light ring. */
    private View catonixPhoto() {
        int id = getResources().getIdentifier("catonix", "drawable", getPackageName());
        View v;
        if (id != 0) {
            ImageView iv = new ImageView(this);
            iv.setImageResource(id);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            v = iv;
        } else {
            TextView t = text("C", 40, Color.WHITE, bold);
            t.setGravity(Gravity.CENTER);
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] { RED, RED_DARK });
            g.setShape(GradientDrawable.OVAL);
            t.setBackground(g);
            v = t;
        }
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline o) { o.setOval(0, 0, view.getWidth(), view.getHeight()); }
        });
        v.setClipToOutline(true);
        v.setForeground(ring());
        return v;
    }

    private GradientDrawable ring() {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setStroke(dp(3), Color.rgb(236, 236, 240));
        return g;
    }

    private TextView link(String label, String url) {
        TextView t = text(label, 12, BLUE, regular);
        t.setPadding(0, dp(3), 0, 0);
        t.setFocusable(true);
        t.setOnClickListener(v -> open(url));
        return t;
    }

    private void open(String url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (Exception e) { toastStatus("No app can open " + url); }
    }

    // ================================================================ state
    private void refresh() {
        if (playItem == null) return;
        boolean ok = installed();
        String iso = prefs.getString("iso", null), tu = prefs.getString("tu", null), folder = prefs.getString("folder", null);
        isoItem.setSub(folder != null ? "FOLDER: " + folderName(folder) : iso == null ? "ISO OR FOLDER" : nameOf(iso, ""));
        tuItem.setSub(tu == null ? (folder != null ? "NOT NEEDED" : "NOT CHOSEN") : nameOf(tu, ""));
        final boolean ready = folder != null || (iso != null && tu != null);
        playItem.setSub(installing ? "PLEASE WAIT..." : ok ? (shadersBuilt(this) ? "READY TO FIGHT" : "READY  -  SHADERS: OPTIONS > TOOLS") : ready ? "TAP TO INSTALL" : "CHOOSE GAME + TITLE UPDATE FIRST");
        if (headline != null) headline.setText(installing ? "INSTALLING..." : ok ? "READY TO FIGHT" : ready ? "INSTALL THE GAME" : "SET UP YOUR GAME");   // r50
        playItem.setAlpha(installing ? 0.5f : 1f);
        isoItem.setEnabled(!installing);
        tuItem.setEnabled(!installing);
        if (!installing && status.getText().length() == 0)
            status.setText(ok ? "Game installed." : "Choose your disc image (or extracted game folder) and Title Update 3 (about 10 GB free space needed).");
    }

    private String nameOf(String uri, String fallback) {
        if (uri == null) return fallback;
        try (Cursor c = getContentResolver().query(Uri.parse(uri), new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        return Uri.parse(uri).getLastPathSegment();
    }

    private void pick(int code) {
        if (installing) return;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i, code);
    }

    // r30: the game from a disc image or from a folder (extracted from the disc, or an installed game folder).
    private void chooseGameSource() {
        if (installing) return;
        new AlertDialog.Builder(this).setTitle("Select your game")
            .setItems(new String[] { "Disc image (.iso)", "Extracted game folder" }, (d, which) -> {
                if (which == 0) pick(PICK_ISO);
                else {
                    new AlertDialog.Builder(this).setTitle("Extracted game folder")
                        .setMessage("Choose the folder that holds default.xex, nrfo.bin and the data000-041.bin files (extracted from your disc), "
                            + "or an installed game folder with tekken.img and the update folder.\n\nIf Title Update 3 is not inside the folder, "
                            + "select it with SELECT TITLE UPDATE.")
                        .setPositiveButton("Choose folder", (d2, w2) -> pickTree(PICK_FOLDER)).setNegativeButton("Cancel", null).show();
                }
            }).show();
    }

    private void pickTree(int code) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i, code);
    }

    private String folderName(String treeUri) {
        try {
            String id = android.provider.DocumentsContract.getTreeDocumentId(Uri.parse(treeUri));
            int c = id.indexOf(':');
            String path = c >= 0 ? id.substring(c + 1) : id;
            return path.isEmpty() ? "/" : path;
        } catch (Exception e) { return "chosen"; }
    }

    /** A tree's direct children: {name, document uri, mime}. */
    private List<String[]> children(Uri tree, String parentDocId) {
        List<String[]> out = new ArrayList<>();
        Uri kids = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId);
        try (Cursor c = getContentResolver().query(kids, new String[] {
                android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE }, null, null, null)) {
            while (c != null && c.moveToNext())
                out.add(new String[] { c.getString(1), android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)).toString(),
                                       c.getString(2), c.getString(0) });
        } catch (Exception ignored) {}
        return out;
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null) return;
        if (request == PICK_DLC_FILES || request == PICK_DLC_DIR) { addDlc(request, data); return; }
        if (data.getData() == null) return;
        if (request == PICK_DRIVER) { importDriver(data.getData()); return; }      // r49
        Uri uri = data.getData();
        try { getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) {}
        if (request == PICK_FOLDER) prefs.edit().putString("folder", uri.toString()).remove("iso").apply();
        else if (request == PICK_ISO) prefs.edit().putString("iso", uri.toString()).remove("folder").apply();
        else prefs.edit().putString("tu", uri.toString()).apply();
        status.setText("");
        refresh();
        // Ready and nothing installed yet: offer the install straight away.
        if (!installed() && (prefs.getString("folder", null) != null || (prefs.getString("iso", null) != null && prefs.getString("tu", null) != null)))
            new AlertDialog.Builder(this).setTitle("Install the game?")
                .setMessage("Builds the game folder from your game files and Title Update 3 (about 10 GB free space, several minutes).")
                .setPositiveButton("Install", (d, w) -> startInstall()).setNegativeButton("Later", null).show();
    }

    // ================================================================ install
    private View buildInstallPanel() {
        FrameLayout f = new FrameLayout(this);
        f.setClickable(true);
        View shade = new View(this);
        shade.setBackgroundColor(Color.argb(200, 4, 3, 8));
        f.addView(shade, flp(-1, -1, Gravity.FILL));
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(26), dp(20), dp(26), dp(18));
        card.setBackground(panel(235));
        installTitle = text("INSTALLING", 22, Color.WHITE, bold);
        installTitle.setLetterSpacing(0.12f);
        card.addView(installTitle);
        installText = text("", 12, STEEL, regular);
        card.addView(installText, llp(-1, -2, 8));
        installBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        installBar.setMax(100);
        installBar.setProgressTintList(android.content.res.ColorStateList.valueOf(RED));
        card.addView(installBar, llp(-1, dp(8), 10));
        TextView cancelB = text("CANCEL", 13, Color.WHITE, semi);
        cancelB.setLetterSpacing(0.12f);
        cancelB.setPadding(dp(20), dp(7), dp(18), dp(7));
        cancelB.setBackground(new Plate(dp(9), Color.argb(200, 60, 10, 16), RED));
        cancelB.setFocusable(true);
        cancelB.setOnClickListener(v -> { cancel = true; installText.setText("Cancelling..."); });
        tapFeedback(cancelB);
        LinearLayout.LayoutParams cp = llp(-2, -2, 14);
        cp.gravity = Gravity.END;
        card.addView(cancelB, cp);
        f.addView(card, flp(dp(460), -2, Gravity.CENTER));
        return f;
    }

    private void showInstallPanel(boolean show) {
        if (noAnim()) { installPanel.setVisibility(show ? View.VISIBLE : View.GONE); installPanel.setAlpha(1f); return; }
        if (show) {
            installPanel.setVisibility(View.VISIBLE);
            installPanel.setAlpha(0f);
            installPanel.setScaleX(1.04f); installPanel.setScaleY(1.04f);
            installPanel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260).setListener(null).start();
        } else {
            installPanel.animate().alpha(0f).setDuration(220).setListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator a) { installPanel.animate().setListener(null); installPanel.setVisibility(View.GONE); }
            }).start();
        }
    }

    // r43: Android's raw errors in plain words
    private static String installHint(String err) {
        if (err != null && err.contains("Permission Denial"))
            return "the app can no longer read a file you picked (after a reinstall Android forgets it). Pick your game and "
                + "Title Update again, from the Download folder.";
        return err;
    }

    private void startInstall() {
        if (installing) return;
        final String folder = prefs.getString("folder", null);
        if (folder == null && (prefs.getString("iso", null) == null || prefs.getString("tu", null) == null)) {
            toastStatus("Select your game (ISO or folder) and Title Update first.");
            return;
        }
        installing = true;
        cancel = false;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (current != home) goHome();
        installTitle.setText("INSTALLING");
        installText.setText("Starting...");
        installBar.setProgress(0);
        showInstallPanel(true);
        refresh();
        if (folder != null) { new Thread(() -> installFromFolder(Uri.parse(folder)), "ttt2-install").start(); return; }
        new Thread(() -> {
            String error;
            try (ParcelFileDescriptor iso = getContentResolver().openFileDescriptor(Uri.parse(prefs.getString("iso", "")), "r");
                 ParcelFileDescriptor tu = getContentResolver().openFileDescriptor(Uri.parse(prefs.getString("tu", "")), "r")) {
                if (iso == null || tu == null) throw new Exception("Could not open the chosen files.");
                error = Native.install("/proc/self/fd/" + iso.getFd(), "/proc/self/fd/" + tu.getFd(), dataRoot(this), new Native.Listener() {
                    @Override public void progress(int percent, String text) {
                        runOnUiThread(() -> { installBar.setProgress(percent); installText.setText(text); });
                    }
                    @Override public boolean cancelled() { return cancel; }
                });
            } catch (Throwable t) {
                error = t.toString();
            }
            final String err = error;
            runOnUiThread(() -> {
                installing = false;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                showInstallPanel(false);
                status.setText(err == null ? "Installed. Press PLAY." : "Install failed: " + installHint(err));
                refresh();
                if (err == null) startShaderBuild();
            });
        }, "ttt2-install").start();
    }

    /** r30: the folder's files (and its update/ folder) opened and handed to Native.installFolder. Worker thread. */
    private void installFromFolder(Uri tree) {
        String error;
        List<ParcelFileDescriptor> open = new ArrayList<>();
        try {
            String root = android.provider.DocumentsContract.getTreeDocumentId(tree);
            List<String> names = new ArrayList<>(), paths = new ArrayList<>();
            for (String[] k : children(tree, root)) {
                if (android.provider.DocumentsContract.Document.MIME_TYPE_DIR.equals(k[2])) {
                    if (!k[0].equalsIgnoreCase("update")) continue;
                    for (String[] u : children(tree, k[3])) {
                        if (android.provider.DocumentsContract.Document.MIME_TYPE_DIR.equals(u[2])) continue;
                        ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(Uri.parse(u[1]), "r");
                        if (pfd == null) continue;
                        open.add(pfd); names.add("update/" + u[0]); paths.add("/proc/self/fd/" + pfd.getFd());
                    }
                    continue;
                }
                ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(Uri.parse(k[1]), "r");
                if (pfd == null) continue;
                open.add(pfd); names.add(k[0]); paths.add("/proc/self/fd/" + pfd.getFd());
            }
            if (names.isEmpty()) throw new Exception("The folder is empty or could not be read.");
            ParcelFileDescriptor tu = null;
            String tuUri = prefs.getString("tu", null);
            if (tuUri != null) { tu = getContentResolver().openFileDescriptor(Uri.parse(tuUri), "r"); if (tu != null) open.add(tu); }
            error = Native.installFolder(names.toArray(new String[0]), paths.toArray(new String[0]), tu != null ? "/proc/self/fd/" + tu.getFd() : "",
                dataRoot(this), new Native.Listener() {
                    @Override public void progress(int percent, String text) {
                        runOnUiThread(() -> { installBar.setProgress(percent); installText.setText(text); });
                    }
                    @Override public boolean cancelled() { return cancel; }
                });
        } catch (Throwable t) {
            error = t.getMessage() != null ? t.getMessage() : t.toString();
        } finally {
            for (ParcelFileDescriptor p : open) try { p.close(); } catch (Exception ignored) {}
        }
        final String err = error;
        runOnUiThread(() -> {
            installing = false;
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            showInstallPanel(false);
            status.setText(err == null ? "Installed. Press PLAY." : "Install failed: " + installHint(err));
            refresh();
            if (err == null) startShaderBuild();
        });
    }

    // ================================================================ DLC (r30)
    private int dlcCount() {
        File[] f = new File(dataRoot(this), "game/dlc").listFiles((d, n) -> n.endsWith(".ttt2-dlc"));
        return f == null ? 0 : f.length;
    }

    private void chooseDlc() {
        if (installing) return;
        if (!installed()) { toastStatus("Install the game first."); return; }
        new AlertDialog.Builder(this).setTitle("Add DLC")
            .setMessage("Adds your own Tekken Tag Tournament 2 DLC (Xbox 360 content packages, e.g. the Bonus Tracks and Bonus Movies packs). "
                + "Choose the package files, or a folder that holds them.")
            .setPositiveButton("Choose files", (d, w) -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(i, PICK_DLC_FILES);
            })
            .setNeutralButton("Choose folder", (d, w) -> pickTree(PICK_DLC_DIR))
            .setNegativeButton("Cancel", null).show();
    }

    /** The chosen packages copied to a temporary folder (names kept), checked and extracted by Native.installDlc. */
    private void addDlc(int request, Intent data) {
        final List<String[]> picked = new ArrayList<>();       // {name, uri}
        if (request == PICK_DLC_FILES) {
            ClipData cd = data.getClipData();
            if (cd != null) for (int i = 0; i < cd.getItemCount(); i++) picked.add(new String[] { nameOf(cd.getItemAt(i).getUri().toString(), "dlc" + i), cd.getItemAt(i).getUri().toString() });
            else if (data.getData() != null) picked.add(new String[] { nameOf(data.getData().toString(), "dlc"), data.getData().toString() });
        } else if (data.getData() != null) {
            Uri tree = data.getData();
            collectDlc(tree, android.provider.DocumentsContract.getTreeDocumentId(tree), "", 0, picked);
        }
        if (picked.isEmpty()) { toastStatus("No files chosen."); return; }
        installing = true;
        cancel = false;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        installTitle.setText("ADDING DLC");
        installText.setText("Copying...");
        installBar.setProgress(0);
        showInstallPanel(true);
        new Thread(() -> {
            String msg;
            File tmp = new File(dataRoot(this), "tmp/dlc_in");
            deleteTree(tmp);
            try {
                if (!tmp.mkdirs() && !tmp.isDirectory()) throw new Exception("Could not create a temporary folder.");
                byte[] buf = new byte[1 << 20];
                for (int i = 0; i < picked.size() && !cancel; i++) {
                    final int n = i;
                    runOnUiThread(() -> { installText.setText("Copying " + picked.get(n)[0] + "..."); installBar.setProgress(n * 30 / picked.size()); });
                    File out = new File(tmp, picked.get(i)[0].replaceAll("[\\\\/:*?\"<>|]", "_"));
                    if (out.getParentFile() != null) out.getParentFile().mkdirs();
                    try (InputStream in = getContentResolver().openInputStream(Uri.parse(picked.get(i)[1]));
                         OutputStream os = new java.io.FileOutputStream(out)) {
                        if (in == null) continue;
                        int r;
                        while ((r = in.read(buf)) > 0 && !cancel) os.write(buf, 0, r);
                    }
                }
                if (cancel) throw new Exception("Cancelled.");
                String r = Native.installDlc(tmp.getAbsolutePath(), dataRoot(this), new Native.Listener() {
                    @Override public void progress(int percent, String text) {
                        runOnUiThread(() -> { installBar.setProgress(30 + percent * 70 / 100); installText.setText(text); });
                    }
                    @Override public boolean cancelled() { return cancel; }
                });
                msg = r != null && r.startsWith("OK:") ? r.substring(3) + " DLC package(s) added. They are in the game now." : "DLC not added: " + r;
            } catch (Throwable t) {
                msg = "DLC not added: " + (t.getMessage() != null ? t.getMessage() : t.toString());
            } finally {
                deleteTree(tmp);
            }
            final String m = msg;
            runOnUiThread(() -> {
                installing = false;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                showInstallPanel(false);
                new AlertDialog.Builder(this).setTitle("DLC").setMessage(m).setPositiveButton("OK", null).show();
                refresh();
            });
        }, "ttt2-dlc").start();
    }

    /** Files under a chosen DLC folder (3 levels), each under 2 GB, with their folder path kept in the name. */
    private void collectDlc(Uri tree, String docId, String prefix, int depth, List<String[]> out) {
        if (depth > 3 || out.size() > 200) return;
        for (String[] k : children(tree, docId)) {
            if (android.provider.DocumentsContract.Document.MIME_TYPE_DIR.equals(k[2])) collectDlc(tree, k[3], prefix + k[0] + "/", depth + 1, out);
            else out.add(new String[] { prefix + k[0], k[1] });
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    private void removeDlc() {
        if (installing) return;
        int n = dlcCount();
        if (n == 0) { toastStatus("No DLC installed."); return; }
        new AlertDialog.Builder(this).setTitle("Remove DLC").setMessage("Removes the " + n + " DLC package(s) from the game (your own package files are not touched).")
            .setPositiveButton("Remove", (d, w) -> { deleteTree(new File(dataRoot(this), "game/dlc")); toastStatus("DLC removed."); })
            .setNegativeButton("Cancel", null).show();
    }

    // ================================================================ shaders (r23)
    static boolean shadersBuilt(Context c) {
        return new File(dataRoot(c), "TTT2Recomp/shadercache/prebuilt.txt").isFile();
    }

    /** Every game shader compiled ahead of time (Native.buildShaders): the match's first start no longer builds them while it runs. */
    private void startShaderBuild() {
        if (installing) return;
        if (!installed()) { toastStatus("Install the game first."); return; }
        installing = true;
        cancel = false;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (current != home) goHome();
        installTitle.setText("BUILDING SHADERS");
        installText.setText("Finding the game's shaders... (one time, 10-40 minutes; keep the app open)");
        installBar.setProgress(0);
        showInstallPanel(true);
        refresh();
        // r35: the build never calls back into Java; the UI polls its progress.
        final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
        final boolean[] finished = { false };
        final Runnable poll = new Runnable() {
            @Override public void run() {
                if (finished[0]) return;
                long v = 0;
                try { v = Native.shaderProgress(); Native.cancelShaders(cancel); } catch (Throwable ignored) {}
                long done = v >>> 32, total = v & 0xFFFFFFFFL;
                if (total > 0) {
                    int pct = (int) Math.min(100, done * 100 / total);
                    installBar.setProgress(pct);
                    installText.setText((done >= total ? "Finishing up... " : "Building shaders: " + done + " / " + total)
                        + "\nOne time only. Keep the app open - it continues where it stopped.");
                }
                ui.postDelayed(this, 300);
            }
        };
        ui.postDelayed(poll, 300);
        new Thread(() -> {
            String error;
            try {
                error = Native.buildShaders(dataRoot(this), null);
            } catch (Throwable t) {
                error = t.toString();
            }
            final String err = error;
            ui.post(() -> {
                finished[0] = true;
                installing = false;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                showInstallPanel(false);
                status.setText(err == null ? "Shaders built. Press PLAY." : err);
                refresh();
            });
        }, "ttt2-shaders").start();
    }

    private void play() {
        if (installing) return;
        Settings.enforce(this);
        if (installed() && !shadersBuilt(this) && !prefs.getBoolean("skip_shader_prompt", false)) {
            new AlertDialog.Builder(this).setTitle("Build shaders first?")
                .setMessage("Recommended once: every graphics shader is prepared now (10-40 minutes), so matches start with the stage and "
                    + "characters ready instead of building them while you play.")
                .setPositiveButton("Build now", (d, w) -> startShaderBuild())
                .setNegativeButton("Play anyway", (d, w) -> { prefs.edit().putBoolean("skip_shader_prompt", true).apply(); play(); })
                .show();
            return;
        }
        if (!installed()) {
            // r43: a game folder counts too (it was ISO + Title Update only: "select your ISO" with a folder picked)
            if (prefs.getString("folder", null) != null || (prefs.getString("iso", null) != null && prefs.getString("tu", null) != null))
                startInstall();
            else toastStatus("Select your game (ISO or folder) and Title Update first.");
            return;
        }
        if (noAnim()) { startActivity(new Intent(this, GameActivity.class)); return; }
        // A short flash out before the game takes over.
        root.animate().alpha(0f).setDuration(240).setListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) {
                root.animate().setListener(null);
                startActivity(new Intent(LauncherActivity.this, GameActivity.class));
                overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
                root.postDelayed(() -> root.setAlpha(1f), 600);
            }
        }).start();
    }

    // ================================================================ logs, frames, export (unchanged)
    private TextView label(String s, float size, int color) { return text(s, size, color, Typeface.DEFAULT); }

    private LinearLayout.LayoutParams lp(int top) { return llp(-1, -2, top); }

    private static String tail(File f, int max) {
        if (!f.isFile()) return null;
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), max)];
            long skip = f.length() - b.length;
            if (skip > 0) in.skip(skip);
            int n = in.read(b);
            return new String(b, 0, Math.max(n, 0), "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    private static final Pattern KEY = Pattern.compile(
        "err:|warn:|error|Error|FAILED|failed|\\[android\\]|\\[gpu-hw\\] (present|device|adapter|shader)|presenting through|cannot|\\[path\\]|D3DCompile|vkd3d|Vulkan|DXVK");

    /** The first 60 lines of log.txt and up to 150 important lines (errors, renderer setup) from its first 4 MB. */
    private static String keyLines(File f) {
        if (!f.isFile()) return null;
        StringBuilder head = new StringBuilder("===== log.txt (start) =====\n");
        StringBuilder key = new StringBuilder("===== log.txt (important lines) =====\n");
        int n = 0, k = 0;
        long bytes = 0;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null && bytes < 4_000_000) {
                bytes += line.length() + 1;
                if (n++ < 60) head.append(line).append('\n');
                else if (k < 150 && KEY.matcher(line).find()) { key.append(line).append('\n'); k++; }
            }
        } catch (Exception e) {
            return null;
        }
        return head.append('\n').append(key).append('\n').toString();
    }

    /** BMP (32-bit, as gpu_hw_d3d11.h WriteBmp writes it: top-down when the height is negative) to a Bitmap. */
    private static Bitmap readBmp(File f) {
        try (InputStream in = new FileInputStream(f)) {
            byte[] h = new byte[54];
            if (in.read(h) != 54 || h[0] != 'B' || h[1] != 'M') return null;
            int w = (h[18] & 255) | (h[19] & 255) << 8 | (h[20] & 255) << 16 | h[21] << 24;
            int hh = (h[22] & 255) | (h[23] & 255) << 8 | (h[24] & 255) << 16 | h[25] << 24;
            boolean topDown = hh < 0;
            int ht = Math.abs(hh);
            if (w <= 0 || ht <= 0 || w > 8192 || ht > 8192) return null;
            byte[] px = new byte[w * ht * 4];
            int got = 0;
            while (got < px.length) { int r = in.read(px, got, px.length - got); if (r < 0) break; got += r; }
            int[] argb = new int[w * ht];
            for (int y = 0; y < ht; y++) {
                int row = topDown ? y : ht - 1 - y;
                for (int x = 0; x < w; x++) {
                    int i = (row * w + x) * 4;
                    argb[y * w + x] = 0xFF000000 | (px[i + 2] & 255) << 16 | (px[i + 1] & 255) << 8 | (px[i] & 255);
                }
            }
            return Bitmap.createBitmap(argb, w, ht, Bitmap.Config.ARGB_8888);
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    private static void zipDir(ZipOutputStream z, File dir, String prefix, long maxEach) throws java.io.IOException {
        File[] files = dir.listFiles();
        if (files == null) return;
        byte[] buf = new byte[65536];
        for (File f : files) {
            if (f.isDirectory()) { zipDir(z, f, prefix + f.getName() + "/", maxEach); continue; }
            String n = f.getName();
            if (n.endsWith(".dxbc") || n.endsWith(".bin") || n.endsWith(".spv") || n.endsWith(".tmp") || n.endsWith(".dxvk-cache") || f.length() > maxEach) continue;
            if (prefix.endsWith("native_spv/")) continue;
            z.putNextEntry(new ZipEntry(prefix + n));
            try (InputStream in = new FileInputStream(f)) { int r; while ((r = in.read(buf)) > 0) z.write(buf, 0, r); }
            z.closeEntry();
        }
    }

    /** r28: the logs, the self-test and settings as Download/TTT2 Logs/TTT2-Logs-<time>.zip (internal storage), in the background. */
    private void exportDebug() {
        final String name = "TTT2-Logs-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(new java.util.Date()) + ".zip";
        toastStatus("Saving logs…");
        new Thread(() -> {
            String msg;
            try {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                v.put(MediaStore.Downloads.MIME_TYPE, "application/zip");
                v.put(MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/TTT2 Logs");
                v.put(MediaStore.Downloads.IS_PENDING, 1);
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) throw new Exception("could not create the file in Download");
                try (OutputStream os = getContentResolver().openOutputStream(uri); ZipOutputStream z = new ZipOutputStream(os)) {
                    z.putNextEntry(new ZipEntry("about.txt"));
                    z.write(("Tekken Tag 2 for Android v" + VolvisionUpdateChannel.versionName(this) + "\n"
                        + "Device: " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL + ", Android " + android.os.Build.VERSION.RELEASE + "\n"
                        + "Saved: " + new java.util.Date() + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    z.closeEntry();
                    zipDir(z, new File(dataRoot(this), "TTT2Recomp"), "TTT2Recomp/", 40_000_000L);
                    zipDir(z, new File(dataRoot(this), "ttt2/port"), "ttt2/port/", 40_000_000L);
                    // r33: the system log of this app (the game's process included): it still holds a crash that
                    // happened before the game could write its own log (library load, driver, a Java error).
                    z.putNextEntry(new ZipEntry("logcat.txt"));
                    try {
                        Process lp = new ProcessBuilder("logcat", "-d", "-v", "threadtime", "-b", "main,system,crash", "-t", "30000")
                            .redirectErrorStream(true).start();
                        try (InputStream in = lp.getInputStream()) {
                            byte[] lb = new byte[65536]; int r; long total = 0;
                            while ((r = in.read(lb)) > 0 && total < 30_000_000L) { z.write(lb, 0, r); total += r; }
                        }
                        lp.waitFor();
                    } catch (Throwable t) {
                        z.write(("logcat failed: " + t).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    }
                    z.closeEntry();
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.Downloads.IS_PENDING, 0);
                getContentResolver().update(uri, done, null, null);
                msg = "Logs saved: Download/TTT2 Logs/" + name;
            } catch (Exception e) {
                msg = "Saving the logs failed: " + e.getMessage();
            }
            final String m = msg;
            runOnUiThread(() -> {
                toastStatus(m);
                if (!isFinishing()) new AlertDialog.Builder(this).setTitle("Logs").setMessage(m).setPositiveButton("OK", null).show();
            });
        }, "save-logs").start();
    }

    /** Debug: the game's rendered frame (fb_native.bmp) and the window's back buffer (fb_back.bmp). */
    private void showFrames() {
        File dir = new File(dataRoot(this), "ttt2/port");
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(10), dp(10), dp(10), dp(10));
        for (String name : new String[] { "fb_native.bmp", "fb_back.bmp", "fbdump.bmp" }) {
            File f = new File(dir, name);
            col.addView(label(name + (f.isFile() ? "  (" + f.length() / 1024 + " KB, " + new java.util.Date(f.lastModified()) + ")" : "  - not saved yet"), 13, Color.WHITE));
            Bitmap b = f.isFile() ? readBmp(f) : null;
            if (b != null) {
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(b);
                iv.setAdjustViewBounds(true);
                col.addView(iv, lp(4));
            }
        }
        col.addView(label("Turn on \"Debug: save frames\", PLAY for 20 seconds, come back here.", 12, Color.GRAY), lp(8));
        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        new AlertDialog.Builder(this).setTitle("Frames").setView(sv).setNegativeButton("Close", null).show();
    }

    /** crash.txt (if the last start crashed), log_start.txt, the end of log.txt, the DXVK logs. */
    private void showLog() {
        File dir = new File(dataRoot(this), "TTT2Recomp");
        StringBuilder sb = new StringBuilder();
        String crash = tail(new File(dir, "crash.txt"), 20_000);
        if (crash != null && !crash.isEmpty()) sb.append("===== crash.txt =====\n").append(crash).append("\n");
        String gst = tail(new File(dir, "gpu_selftest.txt"), 8_000);
        if (gst != null) sb.append("===== gpu_selftest.txt =====\n").append(gst).append("\n");
        String start = tail(new File(dir, "log_start.txt"), 4_000);
        if (start != null) sb.append("===== log_start.txt =====\n").append(start).append("\n");
        String key = keyLines(new File(dir, "log.txt"));
        if (key != null) sb.append(key);
        String log = tail(new File(dir, "log.txt"), 60_000);
        sb.append("===== log.txt (end) =====\n").append(log != null ? log : "no log yet (" + dir + "/log.txt)").append("\n");
        File[] others = dir.listFiles((d, name) -> name.endsWith(".log"));
        if (others != null)
            for (File f : others) {
                String t = tail(f, 20_000);
                if (t != null) sb.append("===== ").append(f.getName()).append(" (end) =====\n").append(t).append("\n");
            }
        final String all = sb.toString();
        TextView tv = label(all, 11, Color.WHITE);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(10), dp(10), dp(10), dp(10));
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this).setTitle("Logs").setView(sv)
            .setPositiveButton("Copy all", (d, w) -> ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("ttt2 log", all)))
            .setNeutralButton("Share", (d, w) -> {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_SUBJECT, "TTT2 Android log");
                i.putExtra(Intent.EXTRA_TEXT, all.length() > 90_000 ? all.substring(all.length() - 90_000) : all);
                startActivity(Intent.createChooser(i, "Share log"));
            })
            .setNegativeButton("Close", null).show();
    }

}
