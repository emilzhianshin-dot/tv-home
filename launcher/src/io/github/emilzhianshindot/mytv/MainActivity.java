package io.github.emilzhianshindot.mytv;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Apple TV style home screen: clock top-left, pills top-right, the focused dock app's name over an
 * ambient glow, a dock of pinned apps, and a separate app grid.
 * Plain framework views only (no AndroidX), no network, no background work.
 */
public class MainActivity extends Activity {
    private static final int VISIBLE_FAVORITES = 4;

    // Favorites are stored in the same preferences as the Android 7 launcher.
    private String[] dockApps;
    private String liveTvPkg, inputPickerPkg;
    private int cols;

    static final class App {
        String pkg, label;
        ComponentName component;
        ActivityInfo activity;
        Drawable art, icon;
        boolean tvApp;
        int color;
    }

    /** App to focus after the next buildApps(), so a pinned or moved tile keeps focus. */
    private String focusPkg;

    private final Map<String, Integer> colorCache = new HashMap<>();
    private final List<View> dockCards = new ArrayList<>();
    private final List<View> gridCards = new ArrayList<>();
    private final List<View> pills = new ArrayList<>();

    private HomeScrollView scroll;
    private LinearLayout content, dockRow;
    private HorizontalScrollView favorites;
    private FrameLayout hero;
    private LinearLayout grid;
    private View glow;
    private ImageView wallBack, wallFront;
    private View gridShade;
    private TextView allAppsButton, liveTvButton;
    private App liveTvApp;
    private boolean showingAllApps;
    private boolean lightMode;
    private int wallpaperRequest;
    private int tileWidth, tileHeight;
    private int dockTileWidth, firstVisibleFavorite;
    private List<App> installedApps;
    private String[] wallpapers = new String[0];
    private int wallIndex = -1;
    private long wallChangedAt;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable rotateWallpaper = this::nextWallpaper;
    static final long WALLPAPER_INTERVAL_MS = 10 * 60 * 1000;
    private TextView greeting, clock, ampm, date, title, wifiPill, appsLabel;
    private int glowColor = 0xFF3A3A3A;
    private int lastFocusedId = View.NO_ID;
    private int packageSeq;
    private PopupWindow inputsPopup;

    private final BroadcastReceiver tick = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { updateClock(); updateWifi(); }
    };
    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (Intent.ACTION_PACKAGE_REMOVED.equals(i.getAction())
                    && i.getBooleanExtra(Intent.EXTRA_DATA_REMOVED, false)
                    && !i.getBooleanExtra(Intent.EXTRA_REPLACING, false) && i.getData() != null) {
                List<String> dock = new ArrayList<>(Arrays.asList(dockApps));
                if (dock.remove(i.getData().getSchemeSpecificPart())) storeDock(dock);
            }
            installedApps = null;
            colorCache.clear();
            buildApps();
        }
    };

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // The dock edited from the long-press menu wins over config.xml.
        String saved = getPreferences(MODE_PRIVATE).getString("dock", null);
        dockApps = saved != null ? (saved.isEmpty() ? new String[0] : saved.split(","))
                : new String[0];
        liveTvPkg = getString(R.string.live_tv_package);
        inputPickerPkg = getString(R.string.input_picker_package);
        cols = Math.max(2, Math.min(getResources().getInteger(R.integer.columns),
                (getResources().getDisplayMetrics().widthPixels - dp(136)) / dp(105)));
        int width = getResources().getDisplayMetrics().widthPixels;
        tileWidth = Math.max(1, (width - dp(136) - dp(16) * cols) / cols);
        tileHeight = Math.max(1, tileWidth * 9 / 16);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        lightMode = LauncherSettings.light(this);
        setContentView(buildUi());
        buildApps();

        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pf.addDataScheme("package");
        registerSystemReceiver(packages, pf);
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean light = LauncherSettings.light(this);
        if (light != lightMode) {
            lightMode = light;
            wallIndex = -1;
            wallpaperRequest++;
            wallBack.setImageDrawable(null);
            wallFront.setImageDrawable(null);
            installedApps = null;
            colorCache.clear();
            buildApps();
        }
        UpdateActivity.checkIfEnabled(this);
        IntentFilter tf = new IntentFilter(Intent.ACTION_TIME_TICK);
        tf.addAction(Intent.ACTION_TIME_CHANGED);
        tf.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        tf.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        registerSystemReceiver(tick, tf);
        updateClock();
        updateWifi();
        View last = lastFocusedId == View.NO_ID ? null : findViewById(lastFocusedId);
        if (last == null && !showingAllApps) last = dockCards.isEmpty() ? allAppsButton : dockCards.get(0);
        if (last != null) last.requestFocus();
        // Catch installs/removals that happened while another app was in front.
        // getChangedPackages is API 26+; on older TVs the package receiver alone keeps the list fresh.
        if (android.os.Build.VERSION.SDK_INT >= 26 && getPackageManager().getChangedPackages(packageSeq) != null) {
            installedApps = null;
            colorCache.clear();
            buildApps();
        }

        // New photo on return if the current one has been up for the full interval.
        if (wallIndex < 0 || (!lightMode && SystemClock.elapsedRealtime() - wallChangedAt >= WALLPAPER_INTERVAL_MS)) {
            nextWallpaper();
        } else if (!lightMode) {
            scheduleWallpaper(WALLPAPER_INTERVAL_MS - (SystemClock.elapsedRealtime() - wallChangedAt));
        }
    }

    private void registerSystemReceiver(BroadcastReceiver receiver, IntentFilter filter) {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(receiver, filter);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(rotateWallpaper);
        unregisterReceiver(tick);
        if (inputsPopup != null) inputsPopup.dismiss();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(packages);
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (inputsPopup != null) inputsPopup.dismiss();
        showAppScreen(false);
    }

    @Override public void onBackPressed() {
        if (showingAllApps) showAppScreen(false);
    }

    private void showAppScreen(boolean show) {
        showingAllApps = show;
        hero.setVisibility(show ? View.GONE : View.VISIBLE);
        appsLabel.setVisibility(show ? View.VISIBLE : View.GONE);
        grid.setVisibility(show ? View.VISIBLE : View.GONE);
        scroll.scrollTo(0, 0);
        View target = show ? (gridCards.isEmpty() ? appsLabel : gridCards.get(0)) : allAppsButton;
        fadeGlow(show ? 0.35f : 1f);
        target.requestFocus();
    }

    // ---------------------------------------------------------------- layout

    private View buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // Wallpaper: two stacked layers so a new photo can crossfade in over the old one.
        wallBack = wallpaperLayer();
        wallFront = wallpaperLayer();
        root.addView(wallBack, new FrameLayout.LayoutParams(-1, -1));
        root.addView(wallFront, new FrameLayout.LayoutParams(-1, -1));
        // Scrim: darker at the top (clock, pills) and bottom (dock) so text stays readable.
        View scrim = new View(this);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xB3000000, 0x40000000, 0x26000000, 0x8C000000, 0xE6000000}));
        root.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
        gridShade = new View(this);
        gridShade.setBackgroundColor(0xB3000000);
        gridShade.setAlpha(0f);
        root.addView(gridShade, new FrameLayout.LayoutParams(-1, -1));
        try {
            wallpapers = getAssets().list("wallpapers");
        } catch (java.io.IOException ignored) { }

        glow = new View(this);
        root.addView(glow, new FrameLayout.LayoutParams(-1, -1));
        setGlow(glowColor);

        scroll = new HomeScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setFillViewport(true);
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        scroll.addView(content, new FrameLayout.LayoutParams(-1, -2));

        // Hero: exactly one screen tall, header on top, title + dock at the bottom.
        hero = new FrameLayout(this);
        hero.setClipChildren(false);
        int screenH = getResources().getDisplayMetrics().heightPixels;
        content.addView(hero, new LinearLayout.LayoutParams(-1, screenH));

        hero.addView(buildHeader(), lp(-1, -2, Gravity.TOP, dp(48), dp(36), dp(48), 0));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setClipChildren(false);
        bottom.setClipToPadding(false);
        hero.addView(bottom, lp(-1, -2, Gravity.BOTTOM, dp(48), 0, dp(48), dp(30)));

        title = text(34, "sans-serif-light", Color.WHITE);
        title.setShadowLayer(dp(18), 0, 0, 0x66000000);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bottom.addView(title, new LinearLayout.LayoutParams(-2, -2));
        ((LinearLayout.LayoutParams) title.getLayoutParams()).setMargins(dp(8), 0, 0, dp(14));

        dockRow = new LinearLayout(this);
        dockRow.setOrientation(LinearLayout.HORIZONTAL);
        dockRow.setGravity(Gravity.CENTER);
        dockRow.setClipChildren(false);
        dockRow.setClipToPadding(false);
        GradientDrawable band = new GradientDrawable();
        band.setCornerRadius(dp(26));
        band.setColor(0x1FFFFFFF);
        band.setStroke(dp(1), 0x14FFFFFF);
        LinearLayout dockBar = new LinearLayout(this);
        dockBar.setGravity(Gravity.CENTER_VERTICAL);
        bottom.addView(dockBar, new LinearLayout.LayoutParams(-1, -2));
        favorites = new HorizontalScrollView(this) {
            @Override protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect rect) {
                return 0;
            }
        };
        favorites.setBackground(band);
        favorites.setFocusable(false);
        favorites.setClipToPadding(true);
        favorites.setHorizontalScrollBarEnabled(false);
        favorites.setOverScrollMode(View.OVER_SCROLL_NEVER);
        favorites.addOnLayoutChangeListener((v, left, top, right, bottomEdge, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left != oldRight - oldLeft) layoutFavorites(right - left);
            scrollFavoritesToFocus();
        });
        favorites.addView(dockRow, new FrameLayout.LayoutParams(-2, -2));
        dockBar.addView(favorites, new LinearLayout.LayoutParams(0, -2, 1f));
        allAppsButton = pill("", R.drawable.ic_apps);
        allAppsButton.setContentDescription("Все приложения");
        allAppsButton.setOnClickListener(v -> showAppScreen(true));
        dockBar.addView(allAppsButton, llp(dp(48), dp(48), dp(10), 0, 0, 0));

        appsLabel = text(11, "sans-serif-medium", 0x99FFFFFF);
        appsLabel.setText("Все приложения");
        appsLabel.setFocusable(true);
        appsLabel.setId(View.generateViewId());
        appsLabel.setVisibility(View.GONE);
        appsLabel.setLetterSpacing(0.22f);
        content.addView(appsLabel, llp(-2, -2, dp(68), dp(36), 0, dp(18)));

        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        grid.setVisibility(View.GONE);
        content.addView(grid, llp(-1, -2, dp(68), 0, dp(68), dp(160)));
        return root;
    }

    private View buildHeader() {
        FrameLayout header = new FrameLayout(this);
        header.setClipChildren(false);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        greeting = text(10, "sans-serif-medium", 0xB3FFFFFF);
        greeting.setLetterSpacing(0.25f);
        greeting.setSingleLine(true);
        greeting.setPadding(0, 0, dp(16), 0);
        left.addView(greeting);

        LinearLayout clockRow = new LinearLayout(this);
        clockRow.setGravity(Gravity.BOTTOM);
        clock = text(54, "sans-serif-thin", Color.WHITE);
        clock.setIncludeFontPadding(false);
        clockRow.addView(clock);
        ampm = text(12, "sans-serif-light", 0xCCFFFFFF);
        clockRow.addView(ampm, llp(-2, -2, dp(6), 0, 0, dp(8)));
        left.addView(clockRow, llp(-2, -2, 0, dp(2), 0, dp(2)));

        date = text(10, "sans-serif-medium", 0x99FFFFFF);
        date.setSingleLine(true);
        date.setPadding(0, 0, dp(16), 0); // letterSpacing is not counted in the measured width
        date.setLetterSpacing(0.22f);
        left.addView(date);
        liveTvButton = pill("Эфирное ТВ", R.drawable.ic_tv);
        GradientDrawable tvBackground = new GradientDrawable();
        tvBackground.setCornerRadius(dp(18));
        tvBackground.setColor(0xE6222B36);
        tvBackground.setStroke(dp(1), 0x80FFFFFF);
        liveTvButton.setBackground(tvBackground);
        liveTvButton.setOnFocusChangeListener((v, has) -> {
            tvBackground.setColor(has ? 0xFFF4F7FA : 0xE6222B36);
            liveTvButton.setTextColor(has ? 0xFF101820 : Color.WHITE);
            if (has) lastFocusedId = v.getId();
        });
        updateLiveTvIcon();
        liveTvButton.setOnClickListener(v -> openLiveTv());
        left.addView(liveTvButton, llp(-2, dp(36), 0, dp(14), 0, 0));
        for (TextView t : new TextView[]{greeting, clock, ampm, date}) t.setShadowLayer(dp(10), 0, dp(1), 0xB3000000);
        header.addView(left, new FrameLayout.LayoutParams(dp(420), -2, Gravity.START | Gravity.TOP));

        LinearLayout right = new LinearLayout(this);
        right.setGravity(Gravity.CENTER_VERTICAL);
        right.setClipChildren(false);
        TextView inputs = pill("Входы", R.drawable.ic_inputs);
        inputs.setOnClickListener(v -> showInputs(v));
        wifiPill = pill("Wi-Fi", R.drawable.ic_wifi);
        wifiPill.setOnClickListener(v -> launch(new Intent(Settings.ACTION_WIFI_SETTINGS)));
        TextView settings = pill("Настройки", R.drawable.ic_settings);
        settings.setOnClickListener(v -> startActivity(new Intent(this, LauncherSettings.class)));
        for (TextView p : new TextView[]{inputs, wifiPill, settings}) {
            right.addView(p, llp(-2, dp(30), dp(10), 0, 0, 0));
            pills.add(p);
        }
        header.addView(right, new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.TOP));
        return header;
    }

    private void updateLiveTvIcon() {
        Drawable icon = liveTvApp != null ? copyArt(liveTvApp.icon) : getDrawable(R.drawable.ic_tv);
        int max = dp(22);
        int w = Math.max(1, icon.getIntrinsicWidth());
        int h = Math.max(1, icon.getIntrinsicHeight());
        float scale = (float) max / Math.max(w, h);
        icon.setBounds(0, 0, Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
        liveTvButton.setCompoundDrawables(icon, null, null, null);
    }

    private TextView pill(String label, int icon) {
        TextView p = text(11, "sans-serif-medium", 0xE6FFFFFF);
        p.setText(label);
        Drawable graphic = getDrawable(icon).mutate();
        int size = dp(label.isEmpty() ? 20 : 14);
        graphic.setBounds(0, 0, size, size);
        p.setCompoundDrawables(graphic, null, null, null);
        p.setCompoundDrawablePadding(dp(6));
        graphic.setTint(0xE6FFFFFF);
        p.setGravity(Gravity.CENTER);
        p.setPadding(dp(14), 0, dp(14), 0);
        p.setFocusable(true);
        p.setId(View.generateViewId());
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(15));
        bg.setColor(0x66000000);
        bg.setStroke(dp(1), 0x33FFFFFF);
        p.setBackground(bg);
        p.setOnFocusChangeListener((v, has) -> {
            bg.setColor(has ? 0xF2FFFFFF : 0x66000000);
            ((TextView) v).setTextColor(has ? 0xFF111111 : 0xE6FFFFFF);
            graphic.setTint(has ? 0xFF111111 : 0xE6FFFFFF);
            if (has) { lastFocusedId = v.getId(); scroll.smoothScrollTo(0, 0); fadeGlow(1f); }
        });
        return p;
    }

    // ---------------------------------------------------------------- apps

    private List<App> loadApps() {
        PackageManager pm = getPackageManager();
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            android.content.pm.ChangedPackages changed = pm.getChangedPackages(packageSeq);
            if (changed != null) packageSeq = changed.getSequenceNumber();
        }
        // TV apps first; phone-style apps (LAUNCHER only, e.g. salom.tv mobile) fill in after them.
        List<ResolveInfo> found = new ArrayList<>(pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), PackageManager.GET_RESOLVED_FILTER));
        found.addAll(pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0));
        Map<String, App> byPkg = new HashMap<>();
        for (ResolveInfo ri : found) {
            ActivityInfo ai = ri.activityInfo;
            if (getPackageName().equals(ai.packageName) || byPkg.containsKey(ai.packageName)) continue;
            App a = new App();
            a.pkg = ai.packageName;
            a.label = String.valueOf(ri.loadLabel(pm));
            a.component = new ComponentName(ai.packageName, ai.name);
            a.activity = ai;
            a.icon = ri.loadIcon(pm);
            a.tvApp = ri.filter != null && ri.filter.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
            Drawable banner = a.tvApp ? ai.loadBanner(pm) : null;
            a.art = banner != null ? banner : a.icon;
            a.color = sampleColor(a.pkg, a.art);
            byPkg.put(a.pkg, a);
        }

        List<App> apps = new ArrayList<>(byPkg.values());
        Collections.sort(apps, (x, y) -> x.label.compareToIgnoreCase(y.label));
        return apps;
    }

    private void buildApps() {
        View focused = getCurrentFocus();
        String selected = focusPkg;
        if (selected == null && focused != null && focused.getTag() instanceof App) {
            selected = ((App) focused.getTag()).pkg;
        }
        focusPkg = null;
        if (installedApps == null) {
            installedApps = loadApps();
            liveTvApp = findLiveTvApp();
            updateLiveTvIcon();
        }
        List<App> dock = new ArrayList<>();
        for (String pkg : dockApps) {
            for (App app : installedApps) if (app != liveTvApp && pkg.equals(app.pkg)) { dock.add(app); break; }
        }
        List<App> rest = installedApps;
        dockRow.removeAllViews();
        grid.removeAllViews();
        dockCards.clear();
        gridCards.clear();
        for (App app : dock) {
            dockRow.addView(tile(app, true), llp(dockTileWidth, -2, dp(6), 0, dp(6), 0));
        }
        int viewport = favorites.getWidth();
        layoutFavorites(viewport > 0 ? viewport : getResources().getDisplayMetrics().widthPixels
                - 2 * dp(48) - dp(48) - dp(10));

        LinearLayout row = null;
        for (int i = 0; i < rest.size(); i++) {
            if (i % cols == 0) {
                row = new LinearLayout(this);
                row.setClipChildren(false);
                row.setClipToPadding(false);
                grid.addView(row, llp(-1, -2, 0, 0, 0, dp(26)));
            }
            View tile = tile(rest.get(i), false);
            row.addView(tile, llp(tileWidth, -2, dp(8), 0, dp(8), 0));
        }
        wireFocus();
        title.setText(dock.isEmpty() ? "" : dock.get(0).label);
        View target = showingAllApps ? (gridCards.isEmpty() ? appsLabel : gridCards.get(0))
                : (dockCards.isEmpty() ? allAppsButton : dockCards.get(0));
        for (View card : showingAllApps ? gridCards : dockCards) {
            if (((App) card.getTag()).pkg.equals(selected)) {
                target = card;
                break;
            }
        }
        if (!showingAllApps && dockCards.isEmpty()) title.setText("");
        if ((focused == null || focused.getTag() instanceof App || selected != null) && target != focused) {
            target.requestFocus();
        }
        scrollFavoritesToFocus();
    }

    private void layoutFavorites(int viewportWidth) {
        if (viewportWidth <= 0) return;
        int side = dp(16);
        int gap = 2 * dp(6);
        int available = viewportWidth - 2 * side;
        if (available < VISIBLE_FAVORITES * (gap + 1)) return;
        int slot = available / VISIBLE_FAVORITES;
        dockTileWidth = slot - gap;
        favorites.setPadding(side, dp(18), side + available % VISIBLE_FAVORITES, dp(18));
        int height = Math.max(1, dockTileWidth * 9 / 16);
        for (View card : dockCards) {
            View box = (View) card.getParent();
            ViewGroup.LayoutParams boxParams = box.getLayoutParams();
            if (boxParams.width != dockTileWidth) {
                boxParams.width = dockTileWidth;
                box.setLayoutParams(boxParams);
            }
            ViewGroup.LayoutParams cardParams = card.getLayoutParams();
            if (cardParams.height != height) {
                cardParams.height = height;
                card.setLayoutParams(cardParams);
            }
        }
    }

    private void scrollFavoritesToFocus() {
        int selected = dockCards.indexOf(getCurrentFocus());
        int first = Math.min(firstVisibleFavorite, Math.max(0, dockCards.size() - VISIBLE_FAVORITES));
        if (selected >= 0) {
            first = Math.min(first, selected);
            first = Math.max(first, selected - VISIBLE_FAVORITES + 1);
        }
        firstVisibleFavorite = first;
        favorites.scrollTo(first * (dockTileWidth + 2 * dp(6)), 0);
    }

    /** A 16:9 card with the app's banner; the name shows under it while focused. */
    private View tile(App app, boolean inDock) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        box.setClipToPadding(false);

        FrameLayout card = new FrameLayout(this);
        card.setId(View.generateViewId());
        card.setFocusable(true);
        card.setClickable(true);
        card.setTag(app);
        card.setClipToOutline(true);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(10));
            }
        });
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(darken(app.color, 0.45f));
        card.setBackground(bg);

        ImageView img = new ImageView(this);
        img.setImageDrawable(copyArt(app.art));
        img.setScaleType(ImageView.ScaleType.FIT_CENTER);
        img.setPadding(dp(12), dp(8), dp(12), dp(8));
        card.addView(img, new FrameLayout.LayoutParams(-1, -1));

        // Focus ring and sheen, drawn above the art.
        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(dp(10));
        ring.setStroke(dp(2), 0xE6FFFFFF);
        ring.setOrientation(GradientDrawable.Orientation.TL_BR);
        ring.setColors(new int[]{0x26FFFFFF, 0x00FFFFFF, 0x00FFFFFF});
        View shine = new View(this);
        shine.setBackground(ring);
        shine.setAlpha(0f);
        card.addView(shine, new FrameLayout.LayoutParams(-1, -1));

        int height = inDock ? Math.max(1, dockTileWidth * 9 / 16) : tileHeight;
        box.addView(card, new LinearLayout.LayoutParams(-1, height));

        TextView label = text(11, "sans-serif-medium", Color.WHITE);
        label.setText(app.label);
        label.setSingleLine(true);
        label.setGravity(Gravity.CENTER);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (!inDock) box.addView(label, llp(-1, -2, 0, dp(10), 0, 0));

        card.setOnClickListener(v -> openApp(app));
        card.setOnLongClickListener(v -> {
            showAppMenu(v, app);
            return true;
        });
        card.setOnFocusChangeListener((v, has) -> {
            shine.setAlpha(has ? 1f : 0f);
            if (!has) return;
            lastFocusedId = v.getId();
            if (inDock) {
                title.setText(app.label);
                setGlow(app.color);
                fadeGlow(1f);
                scroll.smoothScrollTo(0, 0);
                scrollFavoritesToFocus();
            } else {
                fadeGlow(0.35f);
                scrollToRow(box);
            }
        });

        (inDock ? dockCards : gridCards).add(card);
        return box;
    }

    /** Explicit D-pad targets: one row per press, ends of rows and of the top bar don't wrap. */
    private void wireFocus() {
        int d = dockCards.size(), g = gridCards.size();
        for (int i = 0; i < pills.size(); i++) {
            View p = pills.get(i);
            p.setNextFocusLeftId(i == 0 ? liveTvButton.getId() : pills.get(i - 1).getId());
            p.setNextFocusRightId(i == pills.size() - 1 ? p.getId() : pills.get(i + 1).getId());
            p.setNextFocusUpId(p.getId());
            p.setNextFocusDownId(d > 0 ? dockCards.get(0).getId() : allAppsButton.getId());
        }
        int topId = pills.get(0).getId();
        liveTvButton.setNextFocusRightId(topId);
        liveTvButton.setNextFocusDownId(d > 0 ? dockCards.get(0).getId() : allAppsButton.getId());
        liveTvButton.setNextFocusUpId(liveTvButton.getId());
        liveTvButton.setNextFocusLeftId(liveTvButton.getId());
        allAppsButton.setNextFocusUpId(topId);
        allAppsButton.setNextFocusRightId(allAppsButton.getId());
        allAppsButton.setNextFocusLeftId(d == 0 ? allAppsButton.getId() : dockCards.get(d - 1).getId());
        for (int i = 0; i < d; i++) {
            View c = dockCards.get(i);
            c.setNextFocusUpId(i == 0 ? liveTvButton.getId() : topId);
            c.setNextFocusLeftId(i == 0 ? c.getId() : dockCards.get(i - 1).getId());
            c.setNextFocusRightId(i == d - 1 ? allAppsButton.getId() : dockCards.get(i + 1).getId());
            c.setNextFocusDownId(c.getId());
        }
        int lastRow = (g - 1) / cols;
        for (int j = 0; j < g; j++) {
            View c = gridCards.get(j);
            int r = j / cols, col = j % cols;
            c.setNextFocusUpId(r == 0
                    ? c.getId()
                    : gridCards.get(j - cols).getId());
            c.setNextFocusDownId(j + cols < g ? gridCards.get(j + cols).getId()
                    : r < lastRow ? gridCards.get(g - 1).getId() : c.getId());
            c.setNextFocusLeftId(col == 0 ? c.getId() : gridCards.get(j - 1).getId());
            c.setNextFocusRightId(col == cols - 1 || j == g - 1 ? c.getId() : gridCards.get(j + 1).getId());
        }
    }

    private void scrollToRow(View tileBox) {
        View row = (View) tileBox.getParent();
        int y = grid.getTop() + row.getTop();
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int target = y - (int) (screenH * 0.32f);
        int max = Math.max(0, content.getHeight() - scroll.getHeight());
        int position = Math.max(0, Math.min(target, max));
        if (lightMode) scroll.scrollTo(0, position);
        else scroll.smoothScrollTo(0, position);
    }

    // ---------------------------------------------------------------- inputs

    private void showInputs(View anchor) {
        List<TextView> rows = new ArrayList<>();
        TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        List<TvInputInfo> inputs = new ArrayList<>();
        if (tim != null) {
            for (TvInputInfo input : tim.getTvInputList()) {
                if (input.isPassthroughInput() && (android.os.Build.VERSION.SDK_INT < 24 || !input.isHidden(this))) {
                    inputs.add(input);
                }
            }
        }
        Collections.sort(inputs, (x, y) -> inputLabel(x).compareToIgnoreCase(inputLabel(y)));
        Intent picker = tvHandler(new Intent("com.android.tv.action.VIEW_INPUTS"), false);
        for (TvInputInfo input : inputs) {
            rows.add(inputRow(inputLabel(input), () -> {
                Intent source = tvHandler(new Intent(Intent.ACTION_VIEW,
                        TvContract.buildChannelUriForPassthroughInput(input.getId())), true);
                if (source != null && launch(source)) return;
                if (openInputPicker(picker)) {
                    notifyUser("Выберите нужный вход в меню телевизора.");
                } else {
                    notifyUser("Прошивка не разрешает переключить этот вход из лаунчера. Нажмите кнопку источников на пульте.");
                }
            }));
        }
        if (picker != null || packageIntent(inputPickerPkg) != null) {
            rows.add(inputRow("Меню источников телевизора", () -> {
                if (!openInputPicker(picker)) notifyUser("Меню источников недоступно. Нажмите кнопку источников на пульте.");
            }));
        }
        if (rows.isEmpty()) {
            notifyUser("Телевизор не предоставил список входов. Нажмите кнопку источников на пульте.");
        } else {
            showMenu(anchor, rows, dp(240));
        }
    }

    private boolean openInputPicker(Intent picker) {
        if (picker != null && launch(picker)) return true;
        Intent configured = packageIntent(inputPickerPkg);
        return configured != null && launch(configured);
    }

    private App findLiveTvApp() {
        for (App app : installedApps) {
            if ((app.activity.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    && Arrays.asList("live tv", "live channels", "эфирное тв", "прямой эфир")
                    .contains(app.label.trim().toLowerCase(Locale.ROOT))) return app;
        }
        for (String pkg : new String[]{liveTvPkg.split("/")[0], "com.android.tv",
                "com.google.android.tv", "com.realtek.dtv", "com.realtek.tv.atv"}) {
            for (App app : installedApps) if (pkg.equals(app.pkg)) return app;
        }
        return null;
    }

    private void openLiveTv() {
        if (liveTvApp != null && openApp(liveTvApp)) return;
        Intent configured = packageIntent(liveTvPkg);
        if (configured != null && launch(configured)) return;
        notifyUser("Приложение эфирного ТВ не найдено. Откройте эфир кнопкой источников на пульте.");
    }

    /** Long-press menu for a tile: pin to / remove from the dock, move within it, uninstall. */
    private void showAppMenu(View card, App app) {
        List<String> dock = new ArrayList<>();
        dock.addAll(Arrays.asList(dockApps));
        int at = dock.indexOf(app.pkg);
        List<TextView> rows = new ArrayList<>();
        if (at < 0 && app != liveTvApp) {
            rows.add(inputRow("Добавить в избранное", () -> { dock.add(app.pkg); saveDock(dock, app.pkg); }));
        } else if (at >= 0) {
            if (at > 0) rows.add(inputRow("Сдвинуть влево", () -> {
                Collections.swap(dock, at, at - 1); saveDock(dock, app.pkg);
            }));
            if (at < dock.size() - 1) rows.add(inputRow("Сдвинуть вправо", () -> {
                Collections.swap(dock, at, at + 1); saveDock(dock, app.pkg);
            }));
            rows.add(inputRow("Убрать из избранного", () -> { dock.remove(app.pkg); saveDock(dock, app.pkg); }));
        }
        int systemFlags = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
        if ((app.activity.applicationInfo.flags & systemFlags) == 0) {
            rows.add(inputRow("Удалить приложение", () -> uninstall(app)));
        }
        if (!rows.isEmpty()) showMenu(card, rows, dp(240));
        else notifyUser("Эфирное ТВ доступно отдельной кнопкой на главном экране.");
    }

    private void uninstall(App app) {
        Intent remove = new Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.fromParts("package", app.pkg, null));
        if (!launch(remove)) notifyUser("Телевизор не открыл окно удаления приложения.");
    }

    private void saveDock(List<String> dock, String focus) {
        storeDock(dock);
        focusPkg = focus;
        buildApps();
    }

    private void storeDock(List<String> dock) {
        dockApps = dock.toArray(new String[0]);
        getPreferences(MODE_PRIVATE).edit().putString("dock", android.text.TextUtils.join(",", dock)).apply();
    }

    /** A focusable dropdown of rows under the anchor; each row's tag is the Runnable it runs. */
    private void showMenu(View anchor, List<TextView> rows, int width) {
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(8), dp(8), dp(8), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        bg.setColor(0xF02A2A2E);
        bg.setStroke(dp(1), 0x26FFFFFF);
        list.setBackground(bg);

        ScrollView menuScroll = new ScrollView(this) {
            @Override public boolean dispatchKeyEvent(KeyEvent event) {
                if (swallowLongPressRelease(event)) return true;
                return super.dispatchKeyEvent(event);
            }
        };
        menuScroll.setVerticalScrollBarEnabled(false);
        menuScroll.addView(list);
        PopupWindow pw = new PopupWindow(menuScroll, width, -2, true);
        for (TextView r : rows) {
            r.setOnClickListener(v -> { pw.dismiss(); ((Runnable) v.getTag()).run(); });
            list.addView(r, new LinearLayout.LayoutParams(-1, dp(36)));
        }
        for (int i = 0; i < rows.size(); i++) {
            TextView r = rows.get(i);
            r.setNextFocusUpId(rows.get(Math.max(0, i - 1)).getId());
            r.setNextFocusDownId(rows.get(Math.min(rows.size() - 1, i + 1)).getId());
            r.setNextFocusLeftId(r.getId());
            r.setNextFocusRightId(r.getId());
        }
        pw.setOutsideTouchable(true);
        pw.setElevation(dp(16));
        pw.setOnDismissListener(() -> { inputsPopup = null; anchor.requestFocus(); });
        inputsPopup = pw;
        // Open upwards when there's no room below (dock tiles sit at the bottom edge).
        list.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int[] at = new int[2];
        anchor.getLocationOnScreen(at);
        int below = getResources().getDisplayMetrics().heightPixels - (at[1] + anchor.getHeight());
        int naturalHeight = list.getMeasuredHeight();
        boolean opensBelow = below >= naturalHeight + dp(16) || below >= at[1];
        int height = Math.min(naturalHeight, Math.max(dp(48), (opensBelow ? below : at[1]) - dp(16)));
        pw.setHeight(height);
        int yoff = opensBelow ? dp(8) : -(anchor.getHeight() + height + dp(8));
        pw.showAsDropDown(anchor, 0, yoff, Gravity.START);
        rows.get(0).requestFocus();
    }

    private Intent tvHandler(Intent intent, boolean requireTvAuthority) {
        int flags = PackageManager.MATCH_DEFAULT_ONLY | PackageManager.GET_RESOLVED_FILTER;
        for (ResolveInfo ri : getPackageManager().queryIntentActivities(intent, flags)) {
            ActivityInfo info = ri.activityInfo;
            if ((info.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0 || !info.exported) continue;
            if (!requireTvAuthority) return intent.setComponent(new ComponentName(info.packageName, info.name));
            if (ri.filter != null) {
                for (int i = 0; i < ri.filter.countDataAuthorities(); i++) {
                    if (TvContract.AUTHORITY.equals(ri.filter.getDataAuthority(i).getHost())) {
                        return intent.setComponent(new ComponentName(info.packageName, info.name));
                    }
                }
            }
        }
        return null;
    }

    private String inputLabel(TvInputInfo t) {
        CharSequence c = android.os.Build.VERSION.SDK_INT >= 24 ? t.loadCustomLabel(this) : null;
        if (c == null || c.length() == 0) c = t.loadLabel(this);
        return c != null && c.length() != 0 ? c.toString() : "Источник ТВ";
    }

    private TextView inputRow(String label, Runnable action) {
        TextView r = text(13, "sans-serif", Color.WHITE);
        r.setText(label);
        r.setTag(action);
        r.setId(View.generateViewId());
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(14), 0, dp(14), 0);
        r.setFocusable(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(Color.TRANSPARENT);
        r.setBackground(bg);
        r.setOnFocusChangeListener((v, has) -> {
            bg.setColor(has ? 0xF2FFFFFF : Color.TRANSPARENT);
            r.setTextColor(has ? 0xFF111111 : Color.WHITE);
        });
        return r;
    }

    // ---------------------------------------------------------------- status

    private void updateClock() {
        Calendar now = Calendar.getInstance();
        int h = now.get(Calendar.HOUR_OF_DAY);
        greeting.setText(h < 5 ? "ДОБРОЙ НОЧИ" : h < 12 ? "ДОБРОЕ УТРО" : h < 17 ? "ДОБРЫЙ ДЕНЬ" : "ДОБРЫЙ ВЕЧЕР");
        boolean is24 = android.text.format.DateFormat.is24HourFormat(this);
        clock.setText(new SimpleDateFormat(is24 ? "H:mm" : "h:mm", Locale.getDefault()).format(now.getTime()));
        ampm.setText(is24 ? "" : (h < 12 ? "AM" : "PM"));
        Locale russian = new Locale("ru", "RU");
        date.setText(new SimpleDateFormat("EEEE  d MMMM", russian).format(now.getTime()).toUpperCase(russian));
    }

    private void updateWifi() {
        String name = "Wi-Fi";
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null && wm.getConnectionInfo() != null) {
                String s = wm.getConnectionInfo().getSSID();
                if (s != null && !s.contains("unknown ssid")) name = s.replace("\"", "");
                if (wm.getConnectionInfo().getNetworkId() == -1) name = "Нет сети";
            }
        } catch (SecurityException ignored) { }
        wifiPill.setText(name);
    }

    // ---------------------------------------------------------------- glow

    private void setGlow(int color) {
        glowColor = color;
        GradientDrawable g = new GradientDrawable();
        g.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        g.setGradientCenter(0.5f, 0.78f);
        g.setGradientRadius(getResources().getDisplayMetrics().widthPixels * 0.62f);
        g.setColors(new int[]{withAlpha(color, 0.5f), withAlpha(color, 0.14f), Color.TRANSPARENT});
        glow.setBackground(g);
    }

    private void fadeGlow(float alpha) {
        glow.setAlpha(alpha);
        gridShade.setAlpha(alpha < 1f ? 1f : 0f);
    }

    // ---------------------------------------------------------------- wallpaper

    private ImageView wallpaperLayer() {
        ImageView v = new ImageView(this);
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        return v;
    }

    /** Decode the next photo off the main thread, then crossfade it in over the current one. */
    private void nextWallpaper() {
        handler.removeCallbacks(rotateWallpaper);
        if (wallpapers.length == 0) return;
        if (wallIndex < 0) {
            wallIndex = Math.max(0, getPreferences(MODE_PRIVATE).getInt("wallpaper", 0)) % wallpapers.length;
        } else {
            wallIndex = (wallIndex + 1) % wallpapers.length;
        }
        getPreferences(MODE_PRIVATE).edit().putInt("wallpaper", wallIndex).apply();
        wallChangedAt = SystemClock.elapsedRealtime();
        String name = "wallpapers/" + wallpapers[wallIndex];
        int request = ++wallpaperRequest;
        int widthLimit = lightMode ? 640 : 1280;
        new Thread(() -> {
            Bitmap bm = null;
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            try (java.io.InputStream in = getAssets().open(name)) {
                BitmapFactory.decodeStream(in, null, options);
            } catch (java.io.IOException ignored) { return; }
            options.inJustDecodeBounds = false;
            options.inPreferredConfig = Bitmap.Config.RGB_565;
            options.inSampleSize = 1;
            while (options.outWidth / options.inSampleSize > widthLimit) options.inSampleSize *= 2;
            try (java.io.InputStream in = getAssets().open(name)) {
                bm = BitmapFactory.decodeStream(in, null, options);
            } catch (java.io.IOException ignored) { }
            Bitmap result = bm;
            runOnUiThread(() -> {
                if (request == wallpaperRequest) showWallpaper(result);
            });
        }, "tvhome-wallpaper").start();
        if (!lightMode) scheduleWallpaper(WALLPAPER_INTERVAL_MS);
    }

    private void showWallpaper(Bitmap bm) {
        if (bm == null || isDestroyed()) return;
        if (lightMode) {
            wallBack.setImageDrawable(null);
            wallFront.setAlpha(1f);
            wallFront.setImageBitmap(bm);
            return;
        }
        // Swap roles: the old front becomes the back, the new photo fades in on top.
        ImageView old = wallFront;
        wallFront = wallBack;
        wallBack = old;
        ViewGroup root = (ViewGroup) wallFront.getParent();
        root.removeView(wallFront);
        root.addView(wallFront, 1, new FrameLayout.LayoutParams(-1, -1));
        wallFront.setImageBitmap(bm);
        wallFront.setAlpha(0f);
        wallFront.animate().alpha(1f).setDuration(firstWallpaper ? 600 : 2000).withEndAction(() -> {
            wallBack.setImageDrawable(null); // release the previous photo
        }).start();
        firstWallpaper = false;
    }

    private boolean firstWallpaper = true;

    private void scheduleWallpaper(long delay) {
        handler.removeCallbacks(rotateWallpaper);
        handler.postDelayed(rotateWallpaper, Math.max(1000, delay));
    }

    private Drawable copyArt(Drawable original) {
        Drawable.ConstantState state = original.getConstantState();
        return state == null ? original : state.newDrawable(getResources()).mutate();
    }

    /** Sample the app icon for the background glow. */
    private int sampleColor(String pkg, Drawable d) {
        Integer cached = colorCache.get(pkg);
        if (cached != null) return cached;
        int color = 0xFF3A3A3A;
        try {
            Bitmap bm = Bitmap.createBitmap(24, 14, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bm);
            android.graphics.Rect oldBounds = d.copyBounds();
            try {
                d.setBounds(0, 0, 24, 14);
                d.draw(c);
            } finally {
                d.setBounds(oldBounds);
            }
            float[] hsv = new float[3];
            double r = 0, g = 0, b = 0, w = 0;
            for (int y = 0; y < 14; y++) for (int x = 0; x < 24; x++) {
                int p = bm.getPixel(x, y);
                if (Color.alpha(p) < 128) continue;
                Color.colorToHSV(p, hsv);
                double weight = 0.05 + hsv[1] * hsv[2];
                r += Color.red(p) * weight; g += Color.green(p) * weight; b += Color.blue(p) * weight; w += weight;
            }
            bm.recycle();
            if (w > 0) {
                Color.colorToHSV(Color.rgb((int) (r / w), (int) (g / w), (int) (b / w)), hsv);
                if (hsv[1] > 0.12f) { hsv[1] = Math.max(hsv[1], 0.75f); hsv[2] = 0.85f; }
                else { hsv[1] = 0f; hsv[2] = 0.45f; }
                color = Color.HSVToColor(hsv);
            }
        } catch (RuntimeException ignored) { }
        colorCache.put(pkg, color);
        return color;
    }

    // ---------------------------------------------------------------- helpers

    private boolean launch(Intent i) {
        try {
            if (!i.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean openApp(App app) {
        return launch(new Intent(Intent.ACTION_MAIN)
                .addCategory(app.tvApp ? Intent.CATEGORY_LEANBACK_LAUNCHER : Intent.CATEGORY_LAUNCHER)
                .setComponent(app.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
    }

    /** pkg is a package name, or "pkg/.Activity" when the app's launch intent is the wrong screen. */
    private Intent packageIntent(String pkg) {
        if (pkg.isEmpty()) return null;
        if (pkg.contains("/")) {
            ComponentName name = ComponentName.unflattenFromString(pkg);
            return name == null ? null : new Intent(Intent.ACTION_MAIN).setComponent(name);
        }
        Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        return i != null ? i : getPackageManager().getLaunchIntentForPackage(pkg);
    }

    private void notifyUser(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private TextView text(float sp, String family, int color) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(Typeface.create(family, Typeface.NORMAL));
        t.setTextColor(color);
        return t;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static FrameLayout.LayoutParams lp(int w, int h, int gravity, int l, int t, int r, int b) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h, gravity);
        p.setMargins(l, t, r, b);
        return p;
    }

    private static LinearLayout.LayoutParams llp(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(l, t, r, b);
        return p;
    }

    private static int withAlpha(int c, float a) {
        return Color.argb(Math.round(a * 255), Color.red(c), Color.green(c), Color.blue(c));
    }

    private static int darken(int c, float f) {
        return Color.rgb((int) (Color.red(c) * f), (int) (Color.green(c) * f), (int) (Color.blue(c) * f));
    }

    private boolean swallowOkUp;

    private static boolean isOk(int key) {
        return key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER;
    }

    private boolean swallowLongPressRelease(KeyEvent event) {
        if (!swallowOkUp || !isOk(event.getKeyCode())) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            swallowOkUp = false;
            return false;
        }
        if (event.getAction() == KeyEvent.ACTION_UP) swallowOkUp = false;
        return true;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (swallowLongPressRelease(e)) return true;
        int key = e.getKeyCode();
        View focused = getCurrentFocus();
        boolean onTile = focused != null && focused.getTag() instanceof App;
        // Holding OK on a tile opens its menu (pin, move, uninstall) instead of launching it.
        if (isOk(key) && onTile && e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() > 0) {
            if (e.getRepeatCount() == 1) {
                swallowOkUp = true;
                focused.setPressed(false);
                showAppMenu(focused, (App) focused.getTag());
            }
            return true;
        }
        // Menu key: the tile's menu on a tile, otherwise the Inputs dropdown.
        if (key == KeyEvent.KEYCODE_MENU && e.getAction() == KeyEvent.ACTION_UP) {
            if (onTile) showAppMenu(focused, (App) focused.getTag());
            else if (!pills.isEmpty()) showInputs(pills.get(0));
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    /** ScrollView that never auto-scrolls to the focused child; the activity scrolls it by row. */
    static final class HomeScrollView extends android.widget.ScrollView {
        HomeScrollView(Context c) { super(c); }
        @Override protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect r) { return 0; }
    }
}
