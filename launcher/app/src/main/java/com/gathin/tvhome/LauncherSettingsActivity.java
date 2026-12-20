package com.gathin.tvhome;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Remote-friendly settings owned by the launcher; system settings stay one row away. */
public final class LauncherSettingsActivity extends UiActivity {
    private SharedPreferences choices;
    private TextView colorSchemeChoice, tileRadiusChoice, columnsChoice, dockOpacityChoice, dockBlurChoice, dockEdgeChoice, menuEdgeChoice, menuOpacityChoice, dockShiftChoice, menuShiftChoice, dispersionChoice, rimChoice, menuDispersionChoice, menuRimChoice;
    /** 0 to 100 in steps of 10. */
    private static final int[] DOCK_OPACITIES = {0, 10, 20, 30, 40, 50, 60, 70, 80, 90, 100};
    /** The Gaussian blur's sigma (dp), 0 to 20 in steps of 1. */
    private int dockBlur;
    private static final String[] BACKDROPS = {Config.BACKDROP_COLOR, Config.BACKDROP_BLUR, Config.BACKDROP_LIQUID, Config.BACKDROP_GLISSE};
    private TextView dockBackdropChoice;
    private final TextView[] backdropChoices = new TextView[BACKDROPS.length];
    /** The backdrop rows' names without the "(Android N and up)" note, for the value shown on the Dock row. */
    private final String[] backdropNames = new String[BACKDROPS.length];

    /** Appends the Android-version note to a backdrop row, in regular weight (the row itself is bold). */
    /** A backdrop's row, with its description and the Android version it needs in a hint under it (like the backup
     *  hint in About). A backdrop this device cannot show (minSdk above the running Android) is dimmed, with its hint,
     *  and cannot be focused or chosen. */
    private void describeBackdrop(TextView row, int hintId, int descRes, int requirementRes, int minSdk) {
        String name = row.getText().toString();
        for (int i = 0; i < backdropChoices.length; i++) if (backdropChoices[i] == row) backdropNames[i] = name;
        TextView hint = findViewById(hintId);
        hint.setText(getString(descRes) + (requirementRes != 0 ? "\n" + getString(requirementRes) : ""));
        if (android.os.Build.VERSION.SDK_INT < minSdk) {
            row.setEnabled(false);
            row.setFocusable(false);
            row.setClickable(false);
            row.setAlpha(0.4f);
            hint.setAlpha(0.4f);
        }
    }
    private TextView wallpaperChoice;
    private TextView animationsChoice;
    private TextView openOnStartChoice;
    private TextView languageChoice, fontChoice;
    /** Local patch, not upstream: whether AppLibraryActivity's catalogue shows apps hidden with its own
     *  "Hide app" tile action (library_hidden.txt) — off by default, so a hide stays hidden until asked for. */
    private TextView libraryShowHiddenChoice, tileOutlineChoice;
    /** Slideshow parameters; stored only, nothing reads them yet. */
    private TextView aboutBackupChoice, hiddenAppsChoice, profileNameChoice, profileAvatarChoice, sleepTimerChoice, screensaverUseChoice;
    private final java.util.Set<String> hiddenNow = new java.util.HashSet<>();
    private TextView slideshowChoice, slideshowIntervalChoice, slideshowYes, slideshowNo, slideshowCollectionChoice, screensaverChoice;
    /** What the two tiles of the shared two-choice sub-page mean: 0 Slideshow Yes/No, 1 Screensaver type. */
    private int twoChoiceMode;
    /** Whether this screen was drawn with the dark menu scheme (it is redrawn when that changes). */
    private boolean menuDarkApplied;
    /** The wallpaper sub-page is picking the slideshow collection (many checks) rather than one wallpaper. */
    private boolean wallpaperMulti;
    private static final String SLIDESHOW_SET_KEY = "slideshow_set";
    private boolean slideshow;
    private int slideshowMinutes;
    private static final String SLEEP_TIMER_KEY = "sleep_timer_minutes";
    static final String SCREENSAVER_USE_KEY = "screensaver_enabled";
    private static final int DEFAULT_SLEEP_MINUTES = 5;
    private static final int[] SLIDESHOW_MINUTES = {1, 5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55, 60};
    private int columns;
    private int dockOpacity, menuOpacity;
    private String dockBackdrop;
    private boolean animations;
    private boolean libraryShowHidden;
    /** The Monochrome backdrop was on when this screen's colours were set up (rows are darker then). */
    private boolean monoApplied;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        menuDarkApplied = Config.dark(this, Config.PART_MENU);
        if (menuDarkApplied) getTheme().applyStyle(R.style.SettingsDark, true);
        monoApplied = Config.BACKDROP_COLOR.equals(Config.load(this).dockBackdrop);
        if (monoApplied) getTheme().applyStyle(menuDarkApplied ? R.style.SettingsMonoDark : R.style.SettingsMonoLight, true);
        setContentView(R.layout.activity_launcher_settings);
        choices = getSharedPreferences(Config.SETTINGS_NAME, MODE_PRIVATE);
        Config config = Config.load(this);
        columns = config.columns;
        dockOpacity = config.dockOpacity;
        menuOpacity = Config.menuOpacity(this, config.dockOpacity);
        dockBlur = Config.dockBlur(this);
        dockBackdrop = config.dockBackdrop;
        animations = config.animations;
        // Local patch, not upstream: AppLibraryActivity-only, read fresh there every time it opens — no
        // Config.java field, no changed()/recreate() needed when it flips.
        libraryShowHidden = choices.getBoolean("library_show_hidden", false);

        columnsChoice = findViewById(R.id.columnsChoice);
        columnsChoice.setOnClickListener(v -> openSub(columnsChoice, R.string.columns_label, R.string.columns_desc, MIN_COLUMNS,
                MAX_COLUMNS - MIN_COLUMNS + 1, columns, i -> {
                    columns = MIN_COLUMNS + i;
                    choices.edit().putInt("columns", columns).apply();
                    changed();
                }, i -> String.valueOf(MIN_COLUMNS + i)));
        tileOutlineChoice = findViewById(R.id.tileOutlineChoice);
        tileOutlineChoice.setOnClickListener(v -> openTileOutlineChoices());
        tileRadiusChoice = findViewById(R.id.tileRadiusChoice);
        tileRadiusChoice.setOnClickListener(v -> openSub(tileRadiusChoice, R.string.tile_radius_label, R.string.tile_radius_desc, 0,
                Config.MAX_TILE_RADIUS - Config.MIN_TILE_RADIUS + 1, Config.tileRadius(this) - Config.MIN_TILE_RADIUS, i -> {
                    choices.edit().putInt(Config.TILE_RADIUS_KEY, Config.MIN_TILE_RADIUS + i).apply();
                    AppAdapter.tileRadiusPx = Config.MIN_TILE_RADIUS + i;
                    changed();
                }, i -> (Config.MIN_TILE_RADIUS + i) + " px"));
        dockOpacityChoice = findViewById(R.id.dockOpacityChoice);
        dockOpacityChoice.setOnClickListener(v -> openSub(dockOpacityChoice, R.string.dock_opacity_label, R.string.dock_opacity_desc, 0,
                DOCK_OPACITIES.length, dockOpacity / 10, i -> {
                    dockOpacity = DOCK_OPACITIES[i];
                    choices.edit().putInt(Config.DOCK_OPACITY_KEY, dockOpacity).apply();
                    changed();
                }, i -> DOCK_OPACITIES[i] + "%"));
        menuOpacityChoice = findViewById(R.id.menuOpacityChoice);
        menuOpacityChoice.setOnClickListener(v -> openSub(menuOpacityChoice, R.string.menu_opacity_label, R.string.menu_opacity_desc, 0,
                DOCK_OPACITIES.length, menuOpacity / 10, i -> {
                    menuOpacity = DOCK_OPACITIES[i];
                    choices.edit().putInt(Config.MENU_OPACITY_KEY, menuOpacity).apply();
                    changed();
                }, i -> DOCK_OPACITIES[i] + "%"));
        // Liquid glass pixel shift, 5 to 100 dp in steps of 5.
        dockShiftChoice = findViewById(R.id.dockShiftChoice);
        dockShiftChoice.setOnClickListener(v -> openSub(dockShiftChoice, R.string.dock_shift_label, R.string.dock_shift_desc, 0,
                Config.MAX_SHIFT_DP / 5, Config.dockShiftDp(this) / 5 - 1, i -> {
                    choices.edit().putInt(Config.DOCK_SHIFT_KEY, (i + 1) * 5).apply();
                    changed();
                }, i -> (i + 1) * 5 + " dp"));
        menuShiftChoice = findViewById(R.id.menuShiftChoice);
        menuShiftChoice.setOnClickListener(v -> openSub(menuShiftChoice, R.string.menu_shift_label, R.string.menu_shift_desc, 0,
                Config.MAX_SHIFT_DP / 5, Config.menuShiftDp(this) / 5 - 1, i -> {
                    choices.edit().putInt(Config.MENU_SHIFT_KEY, (i + 1) * 5).apply();
                    changed();
                }, i -> (i + 1) * 5 + " dp"));
        // Experimental glass only: colour dispersion and the lit rim, 0 to 100 % in steps of 10; the dock's own and the menus' own.
        dispersionChoice = findViewById(R.id.dispersionChoice);
        dispersionChoice.setOnClickListener(v -> openSub(dispersionChoice, R.string.dispersion_label, R.string.dispersion_desc, 0,
                11, Math.round(Config.glisseDispersion(this, true) * 10), i -> {
                    choices.edit().putInt(Config.DISPERSION_KEY, i * 10).apply();
                    changed();
                }, i -> i * 10 + "%"));
        rimChoice = findViewById(R.id.rimChoice);
        rimChoice.setOnClickListener(v -> openSub(rimChoice, R.string.rim_label, R.string.rim_desc, 0,
                11, Math.round(Config.glisseRim(this, true) * 10), i -> {
                    choices.edit().putInt(Config.RIM_KEY, i * 10).apply();
                    changed();
                }, i -> i * 10 + "%"));
        menuDispersionChoice = findViewById(R.id.menuDispersionChoice);
        menuDispersionChoice.setOnClickListener(v -> openSub(menuDispersionChoice, R.string.menu_dispersion_label, R.string.menu_dispersion_desc, 0,
                11, Math.round(Config.glisseDispersion(this, false) * 10), i -> {
                    choices.edit().putInt(Config.MENU_DISPERSION_KEY, i * 10).apply();
                    changed();
                }, i -> i * 10 + "%"));
        menuRimChoice = findViewById(R.id.menuRimChoice);
        menuRimChoice.setOnClickListener(v -> openSub(menuRimChoice, R.string.menu_rim_label, R.string.menu_rim_desc, 0,
                11, Math.round(Config.glisseRim(this, false) * 10), i -> {
                    choices.edit().putInt(Config.MENU_RIM_KEY, i * 10).apply();
                    changed();
                }, i -> i * 10 + "%"));
        dockBlurChoice = findViewById(R.id.dockBlurChoice);
        dockBlurChoice.setOnClickListener(v -> openSub(dockBlurChoice, R.string.dock_blur_label, R.string.dock_blur_desc, 0,
                Config.MAX_DOCK_BLUR + 1, dockBlur, i -> {
                    dockBlur = i;
                    choices.edit().putInt(Config.DOCK_BLUR_KEY, dockBlur).apply();
                    changed();
                }, i -> String.valueOf(i)));
        // Liquid glass only: how wide the refracting edge is (1 to 10 dp in half steps): the dock's, and the menus' (tile
        // menu, quick panel, the clock and avatar button).
        dockEdgeChoice = findViewById(R.id.dockEdgeChoice);
        dockEdgeChoice.setOnClickListener(v -> openSub(dockEdgeChoice, R.string.dock_edge_label, R.string.dock_edge_desc, 0,
                Config.MAX_EDGE_HALF_DP - Config.MIN_EDGE_HALF_DP + 1, Config.dockEdgeHalfDp(this) - Config.MIN_EDGE_HALF_DP, i -> {
                    choices.edit().putInt(Config.DOCK_EDGE_KEY, Config.MIN_EDGE_HALF_DP + i).apply();
                    changed();
                }, i -> edgeLabel(Config.MIN_EDGE_HALF_DP + i)));
        menuEdgeChoice = findViewById(R.id.menuEdgeChoice);
        menuEdgeChoice.setOnClickListener(v -> openSub(menuEdgeChoice, R.string.menu_edge_label, R.string.menu_edge_desc, 0,
                Config.MAX_EDGE_HALF_DP - Config.MIN_EDGE_HALF_DP + 1, Config.menuEdgeHalfDp(this) - Config.MIN_EDGE_HALF_DP, i -> {
                    choices.edit().putInt(Config.MENU_EDGE_KEY, Config.MIN_EDGE_HALF_DP + i).apply();
                    changed();
                }, i -> edgeLabel(Config.MIN_EDGE_HALF_DP + i)));
        findViewById(R.id.subBack).setOnClickListener(v -> closeSub());
        githubWallpapersChoice = findViewById(R.id.githubWallpapersChoice);
        githubWallpapersChoice.setOnClickListener(v -> openDownload(githubWallpapersChoice));
        int[] backdropIds = {R.id.backdropColor, R.id.backdropBlur, R.id.backdropLiquid, R.id.backdropGlisse};
        for (int i = 0; i < backdropIds.length; i++) {
            final String value = BACKDROPS[i];
            backdropChoices[i] = findViewById(backdropIds[i]);
            backdropChoices[i].setOnClickListener(v -> {
                if (value.equals(dockBackdrop)) return;
                dockBackdrop = value;
                applyWallpaperBlur();
                applyScrim();
                choices.edit().putString(Config.DOCK_BACKDROP_KEY, value).apply();
                changed();
                if (Config.BACKDROP_COLOR.equals(value) != monoApplied) {
                    // The rows' colours come from the theme: redraw this screen and come back to this page.
                    getIntent().putExtra(REOPEN_BACKDROP, true);
                    recreate();
                    return;
                }
                refresh();
            });
        }
        describeBackdrop(backdropChoices[0], R.id.backdropColorHint, R.string.dock_backdrop_color_desc,
                R.string.dock_backdrop_color_requires, android.os.Build.VERSION_CODES.O);
        describeBackdrop(backdropChoices[1], R.id.backdropBlurHint, R.string.dock_backdrop_blur_desc, R.string.dock_backdrop_blur_requires,
                android.os.Build.VERSION_CODES.S);
        describeBackdrop(backdropChoices[2], R.id.backdropLiquidHint, R.string.dock_backdrop_liquid_desc, R.string.dock_backdrop_liquid_requires,
                android.os.Build.VERSION_CODES.TIRAMISU);
        describeBackdrop(backdropChoices[3], R.id.backdropGlisseHint, R.string.dock_backdrop_glisse_desc, R.string.dock_backdrop_glisse_requires,
                android.os.Build.VERSION_CODES.S);
        findViewById(R.id.slideshowThird).setOnClickListener(v -> setColorScheme(Config.SCHEME_MIXED));
        int[] partRows = {R.id.schemeMenuRow, R.id.schemeDockRow, R.id.schemeGridRow, R.id.schemeSubRow, R.id.schemeContextRow};
        for (int i = 0; i < partRows.length; i++) {
            final int part = i;
            findViewById(partRows[i]).setOnClickListener(v -> toggleSchemePart(part));
        }
        colorSchemeChoice = findViewById(R.id.colorSchemeChoice);
        colorSchemeChoice.setOnClickListener(v -> openColorSchemeChoices());
        dockBackdropChoice = findViewById(R.id.dockBackdropChoice);
        dockBackdropChoice.setOnClickListener(v -> openChoices(dockBackdropChoice, R.string.dock_backdrop_label));
        languageChoice = findViewById(R.id.languageChoice);
        languageChoice.setOnClickListener(v -> openLanguageChoices());
        fontChoice = findViewById(R.id.fontChoice);
        fontChoice.setOnClickListener(v -> openFontChoices());
        wallpaperChoice = findViewById(R.id.wallpaperChoice);
        wallpaperChoice.setOnClickListener(v -> openWallpapers(false));
        findViewById(R.id.wallpaperResetChoice).setOnClickListener(v -> deleteGithubWallpapers());
        findViewById(R.id.themeSettingsChoice).setOnClickListener(v -> openTheme());
        findViewById(R.id.themeBack).setOnClickListener(v -> closeTheme());
        fontsDownloadChoice = findViewById(R.id.fontsDownloadChoice);
        fontsDownloadChoice.setOnClickListener(v -> openDownload(fontsDownloadChoice, R.id.pagePersonal, R.string.fonts_github, true));
        findViewById(R.id.fontsDeleteChoice).setOnClickListener(v -> deleteGithubFonts());
        slideshow = choices.getBoolean("slideshow", false);
        slideshowMinutes = choices.getInt("slideshow_minutes", 1);
        slideshowChoice = findViewById(R.id.slideshowChoice);
        slideshowChoice.setOnClickListener(v -> openSlideshowChoices());
        slideshowYes = findViewById(R.id.slideshowYes);
        slideshowNo = findViewById(R.id.slideshowNo);
        slideshowYes.setOnClickListener(v -> { if (twoChoiceMode == 1) setScreensaver(LiquidClockLayout.KIND_CLOCK); else if (twoChoiceMode == 2) setScreensaverUse(true); else if (twoChoiceMode == 3) setColorScheme(Config.SCHEME_LIGHT); else if (twoChoiceMode == 4) setTileOutline(true); else setSlideshow(true); });
        slideshowNo.setOnClickListener(v -> { if (twoChoiceMode == 1) setScreensaver(LiquidClockLayout.KIND_AERIAL); else if (twoChoiceMode == 2) setScreensaverUse(false); else if (twoChoiceMode == 3) setColorScheme(Config.SCHEME_DARK); else if (twoChoiceMode == 4) setTileOutline(false); else setSlideshow(false); });
        screensaverUseChoice = findViewById(R.id.screensaverUseChoice);
        screensaverUseChoice.setOnClickListener(v -> openScreensaverUseChoices());
        screensaverChoice = findViewById(R.id.screensaverChoice);
        screensaverChoice.setOnClickListener(v -> openScreensaverChoices());
        sleepTimerChoice = findViewById(R.id.sleepTimerChoice);
        sleepTimerChoice.setOnClickListener(v -> openSub(sleepTimerChoice, R.string.sleep_timer, R.string.sleep_timer_desc, 0,
                SLIDESHOW_MINUTES.length, sleepTimerIndex(), i -> {
                    choices.edit().putInt(SLEEP_TIMER_KEY, SLIDESHOW_MINUTES[i]).apply();
                    changed();   // Home reads it when it rebuilds
                },
                i -> getString(R.string.slideshow_minutes, SLIDESHOW_MINUTES[i])));
        slideshowCollectionChoice = findViewById(R.id.slideshowCollectionChoice);
        slideshowCollectionChoice.setOnClickListener(v -> openWallpapers(true));
        slideshowIntervalChoice = findViewById(R.id.slideshowIntervalChoice);
        slideshowIntervalChoice.setOnClickListener(v -> openSub(slideshowIntervalChoice,
                R.string.slideshow_interval, R.string.slideshow_interval_desc, 0, SLIDESHOW_MINUTES.length,
                slideshowIndex(), i -> {
                    slideshowMinutes = SLIDESHOW_MINUTES[i];
                    choices.edit().putInt("slideshow_minutes", slideshowMinutes).apply();
                    changed();
                }, i -> getString(R.string.slideshow_minutes, SLIDESHOW_MINUTES[i])));
        animationsChoice = findViewById(R.id.animationsChoice);
        animationsChoice.setOnClickListener(v -> openAnimationChoices());
        openOnStartChoice = findViewById(R.id.openOnStartChoice);
        if (config.openOnStartChoice) {
            openOnStartChoice.setVisibility(View.VISIBLE);
            findViewById(R.id.sectionHome).setVisibility(View.VISIBLE);   // its section title only with its row
            openOnStartChoice.setOnClickListener(v -> showOpenOnStartPicker());
        }
        hiddenAppsChoice = findViewById(R.id.hiddenAppsChoice);
        hiddenAppsChoice.setOnClickListener(v -> openHiddenApps());
        findViewById(R.id.resetAppsChoice).setOnClickListener(v -> new AlertDialog.Builder(this, R.style.SettingsDialog)
                .setTitle(R.string.apps_reset_title)
                .setMessage(R.string.apps_reset_message)
                .setPositiveButton(R.string.about_reset_confirm, (dialog, which) -> {
                    LibraryApps.clearHidden(this);
                    libraryShowHidden = false;
                    choices.edit().remove("library_show_hidden").apply();
                    hiddenNow.clear();
                    changed();
                    refresh();
                    Toast.makeText(this, R.string.apps_reset_done, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show());
        libraryShowHiddenChoice = findViewById(R.id.libraryShowHiddenChoice);
        libraryShowHiddenChoice.setOnClickListener(v -> {
            libraryShowHidden = !libraryShowHidden;
            choices.edit().putBoolean("library_show_hidden", libraryShowHidden).apply();
            refresh();
        });
        findViewById(R.id.defaultHomeChoice).setOnClickListener(v -> {
            Toast.makeText(this, R.string.home_settings_help, Toast.LENGTH_LONG).show();
            open(new Intent(Settings.ACTION_HOME_SETTINGS));
        });
        setUpAbout();
        setUpProfile();
        setUpNav();
        // Rows scrolled out of a page go under the page's title (cut at the scroller's edge, faded over the last
        // 72dp by its fading edge), not over it; the sides stay open for the focused row's growth.
        clipAtEdges(findViewById(R.id.pagePersonal));
        clipAtEdges(findViewById(R.id.pageTheme));
        clipAtEdges(findViewById(R.id.pageBackup));
        clipAtEdges(findViewById(R.id.pageAbout));
        clipAtEdges(findViewById(R.id.pageApps));
        clipAtEdges(findViewById(R.id.pageProfile));
        clipAtEdges(findViewById(R.id.subScroll));
        clipAtEdges(findViewById(R.id.pageWallpaper));
        clipAtEdges(findViewById(R.id.subWallpaperScroll));
        loadWallpaper();
        applyScrim();
        // Draw the wallpaper previews now, in the background, so the picker opens with them already in the cache.
        float dp = getResources().getDisplayMetrics().density;
        WallpaperThumbs.prefetch(getApplicationContext(), (int) (64 * dp), (int) (36 * dp), 5 * dp);
        refresh();
        colorSchemeChoice.requestFocus();
        if (getIntent().getBooleanExtra(REOPEN_BACKDROP, false)) {
            getIntent().removeExtra(REOPEN_BACKDROP);
            openChoices(dockBackdropChoice, R.string.dock_backdrop_label);
        } else if (getIntent().getBooleanExtra(REOPEN_FONT, false)) {
            getIntent().removeExtra(REOPEN_FONT);
            openFontChoices();
        } else if (getIntent().getBooleanExtra(REOPEN_LANGUAGE, false)) {
            getIntent().removeExtra(REOPEN_LANGUAGE);
            openLanguageChoices();
        } else if (getIntent().getBooleanExtra(REOPEN_SCHEME, false)) {
            getIntent().removeExtra(REOPEN_SCHEME);
            openColorSchemeChoices();
        }
    }

    /** Home's current wallpaper (EXTRA_WALLPAPER), blurred like the apps grid's background. */
    static final String EXTRA_WALLPAPER = "com.gathin.tvhome.extra.SETTINGS_WALLPAPER";

    private void loadWallpaper() {
        String path = getIntent().getStringExtra(EXTRA_WALLPAPER);
        if (path == null) return;
        android.graphics.Bitmap bitmap = AppLibraryActivity.decodeForScreen(this, new File(path));
        if (bitmap == null) return;
        android.widget.ImageView view = findViewById(R.id.wallpaper);
        view.setImageBitmap(bitmap);
        wallpaperView = view;
        applyWallpaperBlur();
    }

    private android.widget.ImageView wallpaperView;

    /** The wash over the wallpaper, in every theme: 20% white, or 30% black in the dark scheme. */
    private void applyScrim() {
        View scrim = findViewById(R.id.wallpaperScrim);
        if (scrim == null) return;
        scrim.setBackgroundColor(Config.dark(this, Config.PART_MENU) ? 0x4D000000 : 0x33FFFFFF);
    }

    /** Blurred like the apps grid's background, except with the Monochrome backdrop, which has no blur at all. */
    private void applyWallpaperBlur() {
        if (wallpaperView == null) return;
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
                && !Config.BACKDROP_COLOR.equals(dockBackdrop)) {
            float sigma = 36f * getResources().getDisplayMetrics().density;
            wallpaperView.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(sigma, sigma,
                    android.graphics.Shader.TileMode.CLAMP));
        } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            wallpaperView.setRenderEffect(null);
        }
    }

    private View[] nav;
    private View[] pages;
    private int page;

    /** The left menu: focusing an entry opens its page. Pages 2 and 3 are empty for now. */
    private void setUpNav() {
        nav = new View[]{findViewById(R.id.navPersonal), findViewById(R.id.navProfile),
                findViewById(R.id.navWallpaper), findViewById(R.id.navApps), findViewById(R.id.navBackup), findViewById(R.id.navAbout)};
        pages = new View[]{findViewById(R.id.pagePersonal), findViewById(R.id.pageProfile),
                findViewById(R.id.pageWallpaper), findViewById(R.id.pageApps), findViewById(R.id.pageBackup), findViewById(R.id.pageAbout)};
        for (int i = 0; i < nav.length; i++) {
            final int index = i;
            nav[i].setOnFocusChangeListener((v, has) -> { if (has && !navLock) showPage(index); });
            nav[i].setOnClickListener(v -> showPage(index));
        }
        // The menu's ends keep focus: Down on the last entry (Up on the first) must not slip into the page on the
        // right; only Right or OK goes there.
        nav[0].setNextFocusUpId(nav[0].getId());
        nav[nav.length - 1].setNextFocusDownId(nav[nav.length - 1].getId());
        showPage(0);
    }

    /** The Profile page: the user's name (typed on the keyboard) and avatar (an emoji, picked from a list). */
    private void setUpProfile() {
        profileNameChoice = findViewById(R.id.profileNameChoice);
        profileAvatarChoice = findViewById(R.id.profileAvatarChoice);
        profileNameChoice.setOnClickListener(v -> {
            android.widget.EditText input = new android.widget.EditText(this);
            input.setSingleLine(true);
            input.setHint(R.string.profile_name_hint);
            input.setText(Avatars.name(this));
            input.setSelection(input.getText().length());
            input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(24)});
            input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
            AlertDialog dialog = new AlertDialog.Builder(this, R.style.SettingsDialog)
                    .setTitle(R.string.profile_name)
                    .setView(input)
                    .setPositiveButton(android.R.string.ok, (d, which) -> {
                        String name = input.getText().toString().trim();
                        if (name.isEmpty() || name.equals(Avatars.DEFAULT_NAME)) choices.edit().remove(Avatars.NAME_KEY).apply();
                        else choices.edit().putString(Avatars.NAME_KEY, name).apply();
                        changed();
                        refresh();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .create();
            dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
            dialog.show();
        });
        profileAvatarChoice.setOnClickListener(v -> openAvatars());
    }

    /** The avatar picker, like the wallpaper picker: a row per emoji, its picture, its name, a tick on the chosen one. */
    private void openAvatars() {
        navLock = true;
        subRow = profileAvatarChoice;
        subOpen = true;
        findViewById(R.id.pageProfile).setVisibility(View.GONE);
        showSubPage();
        findViewById(R.id.subSection).setVisibility(View.GONE);
        findViewById(R.id.subSliderCard).setVisibility(View.GONE);
        findViewById(R.id.subDownloadCard).setVisibility(View.GONE);
        findViewById(R.id.subChoices).setVisibility(View.GONE);
        findViewById(R.id.subSlideshowChoices).setVisibility(View.GONE);
        findViewById(R.id.subWallpaperScroll).setVisibility(View.VISIBLE);
        findViewById(R.id.subScroll).setVisibility(View.GONE);   // the list has its own scroller
        ((TextView) findViewById(R.id.pageTitle)).setText(R.string.profile_avatar_title);
        findViewById(R.id.subBack).setVisibility(View.GONE);
        LinearLayout list = findViewById(R.id.subWallpaperList);
        list.removeAllViews();
        wallpaperRows.clear();
        float dp = getResources().getDisplayMetrics().density;
        addBackRow(list, dp);
        List<TextView> rows = new ArrayList<>();
        String current = Avatars.avatar(this);
        TextView chosen = null;
        for (int i = -1; i < Avatars.LIST.length; i++) {
            final String emoji = i < 0 ? "" : Avatars.LIST[i][0];
            TextView row = avatarRow(dp, emoji, i < 0 ? getString(R.string.profile_avatar_none) : Avatars.LIST[i][1], i < 0);
            row.setTag(emoji);
            row.setOnClickListener(v -> {
                if (emoji.isEmpty()) choices.edit().remove(Avatars.AVATAR_KEY).apply();
                else choices.edit().putString(Avatars.AVATAR_KEY, emoji).apply();
                changed();
                for (TextView r : rows) tickAvatar(r, ((String) r.getTag()).equals(emoji));
                refresh();
            });
            tickAvatar(row, emoji.equals(current));
            if (emoji.equals(current)) chosen = row;
            rows.add(row);
            list.addView(row);
        }
        (chosen != null ? chosen : rows.get(0)).requestFocus();
        navLock = false;
    }

    /** A text view built in code from a style, in the launcher's font. */
    private TextView styledText(int style) {
        TextView text = new TextView(new android.view.ContextThemeWrapper(this, style), null, 0);
        FontFactory.applyStyle(this, text, style);
        return text;
    }

    private TextView avatarRow(float dp, String emoji, String label, boolean plainIcon) {
        TextView row = styledText(R.style.SettingsOptionRow);
        row.setText(label);
        row.setCompoundDrawablePadding((int) (14 * dp));
        row.setMinHeight((int) (52 * dp));
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (52 * dp));
        rowParams.bottomMargin = (int) (12 * dp) - 12;
        row.setLayoutParams(rowParams);
        int size = (int) (36 * dp);
        android.graphics.drawable.Drawable face;
        row.setCompoundDrawableTintList(null);   // the green tick keeps its colour
        if (plainIcon) {
            face = getDrawable(R.drawable.ic_user_circle).mutate();
            face.setTintList(getResources().getColorStateList(R.drawable.settings_text, getTheme()));   // the row's text colour
            face.setBounds(0, 0, size, size);
        } else {
            face = new Avatars.Face(emoji, size, size);
            face.setBounds(0, 0, size, size);
        }
        row.setCompoundDrawablesRelative(face, null, null, null);
        return row;
    }

    private void tickAvatar(TextView row, boolean chosen) {
        android.graphics.drawable.Drawable tick = getDrawable(chosen ? R.drawable.ic_wallpaper_checked : R.drawable.ic_wallpaper_unchecked);
        android.graphics.drawable.Drawable[] d = row.getCompoundDrawablesRelative();
        android.graphics.drawable.Drawable start = d[0];
        android.graphics.Rect bounds = start == null ? null : new android.graphics.Rect(start.getBounds());
        row.setCompoundDrawablesRelativeWithIntrinsicBounds(start, null, tick, null);
        if (start != null && bounds != null) start.setBounds(bounds);
    }

    /** The About page: what this launcher is, and its settings backup, restore and reset. */
    private void setUpAbout() {
        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException ignored) {
            // shown empty
        }
        ((TextView) findViewById(R.id.aboutHome)).setText(getString(R.string.about_home) + ": liquidOS");
        ((TextView) findViewById(R.id.aboutDeveloper)).setText(getString(R.string.about_developer) + ": KirillCh143");
        ((TextView) findViewById(R.id.aboutVersion)).setText(getString(R.string.about_version) + ": " + version);
        // "Check for updates", or "Install update" once a check found one and it was put off with Later.
        findViewById(R.id.updateCheckChoice).setOnClickListener(v -> {
            if (AppUpdater.hasUpdate(this)) AppUpdater.installAvailable(this, this::refreshUpdateBadge);
            else AppUpdater.checkNow(this, this::refreshUpdateBadge);
        });
        TextView updateAuto = findViewById(R.id.updateAutoChoice);
        Runnable showAuto = () -> updateAuto.setText(getString(R.string.update_auto) + ": "
                + getString(AppUpdater.autoCheck(this) ? R.string.yes : R.string.no));
        showAuto.run();
        updateAuto.setOnClickListener(v -> {
            AppUpdater.setAutoCheck(this, !AppUpdater.autoCheck(this));
            showAuto.run();
        });
        aboutBackupChoice = findViewById(R.id.aboutBackupChoice);
        aboutBackupChoice.setText(getString(R.string.about_backup_save) + ": Download/" + SettingsBackup.FILE_NAME);
        aboutBackupChoice.setOnClickListener(v -> {
            try {
                Toast.makeText(this, getString(R.string.about_saved, SettingsBackup.save(this)), Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                Toast.makeText(this, R.string.about_save_failed, Toast.LENGTH_LONG).show();
            }
        });
        findViewById(R.id.aboutRestoreChoice).setOnClickListener(v -> {
            try {
                if (!SettingsBackup.restore(this)) {
                    Toast.makeText(this, R.string.about_no_backup, Toast.LENGTH_LONG).show();
                    return;
                }
                afterSettingsReplaced(R.string.about_restored);
            } catch (Exception e) {
                Toast.makeText(this, R.string.about_restore_failed, Toast.LENGTH_LONG).show();
            }
        });
        findViewById(R.id.aboutResetChoice).setOnClickListener(v -> new AlertDialog.Builder(this, R.style.SettingsDialog)
                .setTitle(R.string.about_reset_title)
                .setMessage(R.string.about_reset_message)
                .setPositiveButton(R.string.about_reset_confirm, (dialog, which) -> {
                    SettingsBackup.reset(this);
                    afterSettingsReplaced(R.string.about_reset_done);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show());
    }

    /** The saved choices were replaced (restore or reset): Home rebuilds on resume, and this screen reads them afresh. */
    private void afterSettingsReplaced(int message) {
        changed();
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        recreate();
    }

    private void addBackRow(LinearLayout list, float dp) {
        TextView back = styledText(R.style.SettingsBackRow);
        back.setText(R.string.settings_back);
        LinearLayout.LayoutParams backParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (40 * dp));
        backParams.topMargin = (int) (16 * dp);
        backParams.bottomMargin = (int) (12 * dp) - 12;   // the same gap under Back as between the rows below it
        back.setLayoutParams(backParams);
        back.setOnClickListener(v -> closeSub());
        list.addView(back);
    }

    /** Every app that has a launcher entry (TV or not), by name, without this launcher itself. */
    private List<android.content.pm.ResolveInfo> launchableApps(Map<String, String> names) {
        PackageManager pm = getPackageManager();
        Map<String, android.content.pm.ResolveInfo> byPackage = new java.util.LinkedHashMap<>();
        for (String category : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            for (android.content.pm.ResolveInfo ri : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(category), 0)) {
                String pkg = ri.activityInfo.packageName;
                if (!pkg.equals(getPackageName()) && !byPackage.containsKey(pkg)) byPackage.put(pkg, ri);
            }
        }
        List<android.content.pm.ResolveInfo> apps = new ArrayList<>(byPackage.values());
        Collections.sort(apps, (a, b) -> labelOf(a, names).compareToIgnoreCase(labelOf(b, names)));
        return apps;
    }

    private String labelOf(android.content.pm.ResolveInfo ri, Map<String, String> names) {
        String custom = names.get(ri.activityInfo.packageName);
        return custom != null && !custom.isEmpty() ? custom : ri.loadLabel(getPackageManager()).toString();
    }

    /** "Manage hidden apps": every app as a row, a green check on the ones that are hidden (the same list
     *  the apps screen's "Hide app" action keeps). A tick hides the app, another takes it back. */
    private void openHiddenApps() {
        navLock = true;
        subRow = hiddenAppsChoice;
        subOpen = true;
        findViewById(R.id.pageApps).setVisibility(View.GONE);
        showSubPage();
        findViewById(R.id.subSection).setVisibility(View.GONE);
        findViewById(R.id.subSliderCard).setVisibility(View.GONE);
        findViewById(R.id.subDownloadCard).setVisibility(View.GONE);
        findViewById(R.id.subChoices).setVisibility(View.GONE);
        findViewById(R.id.subSlideshowChoices).setVisibility(View.GONE);
        findViewById(R.id.subWallpaperScroll).setVisibility(View.VISIBLE);
        findViewById(R.id.subScroll).setVisibility(View.GONE);   // the list has its own scroller
        ((TextView) findViewById(R.id.pageTitle)).setText(R.string.apps_manage_hidden_title);
        findViewById(R.id.subBack).setVisibility(View.GONE);
        LinearLayout list = findViewById(R.id.subWallpaperList);
        list.removeAllViews();
        wallpaperRows.clear();
        float dp = getResources().getDisplayMetrics().density;
        addBackRow(list, dp);
        hiddenNow.clear();
        hiddenNow.addAll(LibraryApps.loadHidden(this));
        Map<String, String> names = LibraryNames.load(this);
        List<android.content.pm.ResolveInfo> apps = launchableApps(names);
        View first = null;
        for (android.content.pm.ResolveInfo ri : apps) {
            View row = appRow(dp, ri, labelOf(ri, names));
            list.addView(row);
            if (first == null) first = row;
        }
        if (apps.isEmpty()) Toast.makeText(this, R.string.apps_hidden_none, Toast.LENGTH_SHORT).show();
        if (first != null) first.requestFocus();
        navLock = false;
    }

    /** One app as a row, like a wallpaper in the picker: its picture, its name, and a tick when it is hidden. */
    private TextView appRow(float dp, android.content.pm.ResolveInfo ri, String label) {
        final String pkg = ri.activityInfo.packageName;
        TextView row = styledText(R.style.SettingsOptionRow);
        row.setText(label);
        row.setCompoundDrawablePadding((int) (14 * dp));
        row.setCompoundDrawableTintList(null);
        row.setMinHeight((int) (52 * dp));
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (52 * dp));
        rowParams.bottomMargin = (int) (12 * dp) - 12;
        row.setLayoutParams(rowParams);
        setTick(row, hiddenNow.contains(pkg));
        row.setOnClickListener(v -> {
            boolean hide = !hiddenNow.contains(pkg);
            if (!LibraryApps.setHidden(this, pkg, hide)) {
                Toast.makeText(this, R.string.about_save_failed, Toast.LENGTH_SHORT).show();
                return;
            }
            if (hide) hiddenNow.add(pkg); else hiddenNow.remove(pkg);
            setTick(row, hide);
            changed();
        });
        int w = (int) (64 * dp), h = (int) (36 * dp);
        thumbs.execute(() -> {
            PackageManager pm = getPackageManager();
            android.graphics.drawable.Drawable art = ri.activityInfo.loadBanner(pm);
            if (art == null) art = ri.activityInfo.applicationInfo.loadBanner(pm);
            boolean banner = art != null;
            if (art == null) art = ri.loadIcon(pm);
            android.graphics.Bitmap thumb = appThumb(art, banner, w, h, 5 * dp);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                android.graphics.drawable.Drawable d = new android.graphics.drawable.BitmapDrawable(getResources(), thumb);
                d.setBounds(0, 0, w, h);
                row.setCompoundDrawablesRelative(d, null, row.getCompoundDrawablesRelative()[2], null);
            });
        });
        return row;
    }

    /** The row's tick: green when the app is hidden, an empty ring otherwise (the wallpaper picker's own). */
    private void setTick(TextView row, boolean hidden) {
        android.graphics.drawable.Drawable tick = getDrawable(hidden ? R.drawable.ic_wallpaper_checked : R.drawable.ic_wallpaper_unchecked);
        android.graphics.drawable.Drawable[] d = row.getCompoundDrawablesRelative();
        row.setCompoundDrawablesRelativeWithIntrinsicBounds(d[0], null, tick, null);
        if (d[0] != null) d[0].setBounds(0, 0, d[0].getBounds().width(), d[0].getBounds().height());
    }

    /** A banner is cropped to a rounded preview like the wallpapers'; an icon is centred as it is, on nothing. */
    private static android.graphics.Bitmap appThumb(android.graphics.drawable.Drawable art, boolean banner, int w, int h, float radius) {
        android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(out);
        if (!banner) {
            int side = Math.min(w, h);
            art.setBounds((w - side) / 2, 0, (w + side) / 2, side);
            art.draw(canvas);
            return out;
        }
        int src = canvas.saveLayer(0, 0, w, h, null);
        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        canvas.drawRoundRect(new android.graphics.RectF(0, 0, w, h), radius, radius, paint);
        paint.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN));
        float bw = Math.max(art.getIntrinsicWidth(), 1), bh = Math.max(art.getIntrinsicHeight(), 1);
        float scale = Math.max(w / bw, h / bh);
        float dw = bw * scale, dh = bh * scale;
        android.graphics.Bitmap raw = android.graphics.Bitmap.createBitmap((int) bw, (int) bh, android.graphics.Bitmap.Config.ARGB_8888);
        art.setBounds(0, 0, (int) bw, (int) bh);
        art.draw(new android.graphics.Canvas(raw));
        canvas.drawBitmap(raw, null, new android.graphics.RectF((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f), paint);
        canvas.restoreToCount(src);
        raw.recycle();
        return out;
    }

    /** The right pane's sub-page, with its fixed Back row (the wallpaper picker hides it for a Back row that scrolls). */
    private void showSubPage() {
        findViewById(R.id.pageSub).setVisibility(View.VISIBLE);
        findViewById(R.id.subBack).setVisibility(View.VISIBLE);
        findViewById(R.id.subScroll).setVisibility(View.VISIBLE);
    }

    private void clipAtEdges(View scroller) {
        scroller.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int side = (int) (60 * getResources().getDisplayMetrics().density);
            v.setClipBounds(new android.graphics.Rect(-side, 0, r - l + side, b - t));
        });
    }

    /** "Theme settings": the page of the theme's own sliders (opacity, blur, Liquid glass edge and pixel shift). */
    private boolean themeOpen;

    private boolean inThemePage(View row) {
        for (int id : new int[]{R.id.dockOpacityChoice, R.id.menuOpacityChoice, R.id.dockBlurChoice, R.id.dockEdgeChoice,
                R.id.menuEdgeChoice, R.id.dockShiftChoice, R.id.menuShiftChoice, R.id.dispersionChoice, R.id.rimChoice,
                R.id.menuDispersionChoice, R.id.menuRimChoice}) {
            if (row == findViewById(id)) return true;
        }
        return false;
    }

    private void openTheme() {
        navLock = true;
        themeOpen = true;
        findViewById(R.id.pagePersonal).setVisibility(View.GONE);
        findViewById(R.id.pageTheme).setVisibility(View.VISIBLE);
        ((TextView) findViewById(R.id.pageTitle)).setText(R.string.theme_settings);
        refresh();
        findViewById(R.id.dockOpacityChoice).requestFocus();
        navLock = false;
    }

    private void closeTheme() {
        if (!themeOpen) return;
        navLock = true;
        themeOpen = false;
        findViewById(R.id.pageTheme).setVisibility(View.GONE);
        findViewById(R.id.pagePersonal).setVisibility(View.VISIBLE);
        ((TextView) findViewById(R.id.pageTitle)).setText(R.string.nav_personalization);
        findViewById(R.id.themeSettingsChoice).requestFocus();
        navLock = false;
    }

    private void showPage(int index) {
        if (themeOpen) {
            themeOpen = false;
            findViewById(R.id.pageTheme).setVisibility(View.GONE);
        }
        if (subOpen) {
            subOpen = false;
            browsing = false;
            browseDir = null;
            if (downloadCancel != null) downloadCancel.set(true);
            findViewById(R.id.pageSub).setVisibility(View.GONE);
        }
        page = index;
        ((TextView) findViewById(R.id.pageTitle)).setText(
                new int[]{R.string.nav_personalization, R.string.nav_profile, R.string.nav_screensaver_wallpaper, R.string.nav_apps, R.string.nav_backup, R.string.nav_about}[index]);
        for (int i = 0; i < nav.length; i++) {
            nav[i].setSelected(i == index);
            pages[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
        }
    }

    private boolean inNav(View v) {
        for (View n : nav) if (n == v) return true;
        return false;
    }

    /** Right from the menu enters the open page (nothing happens on an empty one); Left from the page's
     *  left edge returns to the menu entry that is open instead of whichever one is nearest. */
    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        if (subOpen && e.getKeyCode() == android.view.KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == android.view.KeyEvent.ACTION_UP) closeSub();
            return true;
        }
        if (themeOpen && e.getKeyCode() == android.view.KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == android.view.KeyEvent.ACTION_UP) closeTheme();
            return true;
        }
        View f = getCurrentFocus();
        if (nav != null && f != null && e.getAction() == android.view.KeyEvent.ACTION_DOWN) {
            int code = e.getKeyCode();
            boolean rtl = getResources().getBoolean(R.bool.rtl_app_grid);
            boolean toContent = code == (rtl ? android.view.KeyEvent.KEYCODE_DPAD_LEFT : android.view.KeyEvent.KEYCODE_DPAD_RIGHT);
            boolean toNav = code == (rtl ? android.view.KeyEvent.KEYCODE_DPAD_RIGHT : android.view.KeyEvent.KEYCODE_DPAD_LEFT);
            if (inNav(f) && toContent) {
                if (page == 0) colorSchemeChoice.requestFocus();
                else if (page == 2) screensaverUseChoice.requestFocus();
                else if (page == 1) profileNameChoice.requestFocus();
                else if (page == 3) libraryShowHiddenChoice.requestFocus();
                else if (page == 4) findViewById(R.id.defaultHomeChoice).requestFocus();   // Backup and reset
                else if (page == 5) findViewById(R.id.updateCheckChoice).requestFocus();   // About: its update rows
                return true;
            }
            // Up/Down on the page's first/last row stays there: focus search must not fall into the menu on the left
            // (or nowhere). Only Left from the page's left edge goes back to the menu.
            boolean down = code == android.view.KeyEvent.KEYCODE_DPAD_DOWN, up = code == android.view.KeyEvent.KEYCODE_DPAD_UP;
            if (!inNav(f) && (down || up)) {
                View next = f.focusSearch(down ? View.FOCUS_DOWN : View.FOCUS_UP);
                if (next == null || inNav(next)) {
                    // Local patch: past the page's last (or first) row, the page itself scrolls to its end (or start),
                    // so a part with nothing to focus (About's support card under the update rows) still comes into view.
                    if (!subOpen && !themeOpen && pages[page] instanceof android.widget.ScrollView) {
                        android.widget.ScrollView scroller = (android.widget.ScrollView) pages[page];
                        scroller.smoothScrollTo(0, down ? scroller.getChildAt(0).getHeight() : 0);
                    }
                    return true;
                }
            }
            if (!inNav(f) && !(f instanceof StepSlider) && toNav) {
                View next = f.focusSearch(toNav && !rtl ? View.FOCUS_LEFT : View.FOCUS_RIGHT);
                if (next == null || inNav(next)) {
                    nav[page].requestFocus();
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(e);
    }

    private static final int MIN_COLUMNS = 5, MAX_COLUMNS = 7;
    private View githubWallpapersChoice, fontsDownloadChoice;
    private java.util.concurrent.atomic.AtomicBoolean downloadCancel;
    private View subRow;
    private boolean subOpen;
    /** Hiding the focused page moves focus to the menu for a moment; that must not switch pages. */
    private boolean navLock;

    private interface Label { String of(int index); }

    /** The sub-page for one numeric setting, in the right pane: a Back row and a stepped slider. */
    private void openSub(View row, int labelRes, int descRes, int base, int steps, int current,
                         StepSlider.Listener apply, Label valueLabel) {
        navLock = true;
        subRow = row;
        subOpen = true;
        findViewById(R.id.subSliderCard).setVisibility(View.VISIBLE);
        findViewById(R.id.subDownloadCard).setVisibility(View.GONE);
        findViewById(R.id.subChoices).setVisibility(View.GONE);
        findViewById(R.id.subSlideshowChoices).setVisibility(View.GONE);
        findViewById(R.id.subWallpaperScroll).setVisibility(View.GONE);
        findViewById(R.id.pagePersonal).setVisibility(View.GONE);
        findViewById(R.id.pageTheme).setVisibility(View.GONE);
        findViewById(R.id.pageWallpaper).setVisibility(View.GONE);
        showSubPage();
        ((TextView) findViewById(R.id.pageTitle)).setText(labelRes);
        findViewById(R.id.subSection).setVisibility(View.GONE);
        ((TextView) findViewById(R.id.subTitle)).setText(labelRes);
        ((TextView) findViewById(R.id.subDesc)).setText(descRes);
        StepSlider slider = findViewById(R.id.subSlider);
        int start = Math.max(0, Math.min(steps - 1, current - (labelRes == R.string.columns_label ? base : 0)));
        slider.setFormatter(valueLabel::of);
        slider.setSteps(steps, start);
        slider.setListener(apply);
        // Geometry alone sends Down from Back to the menu on the left: wire the sub-page's focus by hand.
        findViewById(R.id.subBack).setNextFocusDownId(R.id.subSlider);
        slider.setNextFocusUpId(R.id.subBack);
        slider.setNextFocusDownId(R.id.subSlider);
        slider.requestFocus();
        navLock = false;
    }

    /** The sub-page of a pick-one setting: a Back row and the options stacked as tiles, a check on the chosen one. */
    private void openChoices(View row, int labelRes) {
        navLock = true;
        subRow = row;
        subOpen = true;
        findViewById(R.id.pagePersonal).setVisibility(View.GONE);
        showSubPage();
        findViewById(R.id.subSliderCard).setVisibility(View.GONE);
        findViewById(R.id.subDownloadCard).setVisibility(View.GONE);
        findViewById(R.id.subChoices).setVisibility(View.VISIBLE);
        findViewById(R.id.subSlideshowChoices).setVisibility(View.GONE);
        findViewById(R.id.subWallpaperScroll).setVisibility(View.GONE);
        findViewById(R.id.subSection).setVisibility(View.VISIBLE);
        ((TextView) findViewById(R.id.pageTitle)).setText(labelRes);
        ((TextView) findViewById(R.id.subSection)).setText(labelRes);
        refresh();
        findViewById(R.id.subBack).setNextFocusDownId(backdropChoices[0].getId());
        backdropChoices[0].setNextFocusUpId(R.id.subBack);
        // Down goes to the next row that can take focus, and on the last one stays there (a row the Android
        // version cannot show is not focusable, so a fixed id on the last row would drop the focus).
        for (int i = 0; i < backdropChoices.length; i++) {
            int below = backdropChoices[i].getId();
            for (int k = i + 1; k < backdropChoices.length; k++) {
                if (backdropChoices[k].isFocusable()) { below = backdropChoices[k].getId(); break; }
            }
            backdropChoices[i].setNextFocusDownId(below);
        }
        for (int i = 0; i < BACKDROPS.length; i++) {
            if (BACKDROPS[i].equals(dockBackdrop)) { backdropChoices[i].requestFocus(); navLock = false; return; }
        }
        backdropChoices[0].requestFocus();
        navLock = false;
    }

    private void setColorScheme(int mode) {
        choices.edit().putInt(Config.SCHEME_KEY, mode).apply();
        applySchemeChange();
    }

    /** One part of the mixed scheme: light <-> dark. */
    private void toggleSchemePart(int part) {
        choices.edit().putBoolean(Config.PART_KEYS[part], !Config.dark(this, part)).apply();
        applySchemeChange();
    }

    private void applySchemeChange() {
        Config.applyScheme(this);
        changed();
        if (Config.dark(this, Config.PART_MENU) != menuDarkApplied) {
            // This screen's own colours changed: redraw it and come back to the same sub-page.
            getIntent().putExtra(REOPEN_SCHEME, true);
            recreate();
        } else {
            refresh();
        }
    }

    private static final String REOPEN_SCHEME = "reopen_scheme";
    private static final String REOPEN_BACKDROP = "reopen_backdrop";
    private static final String REOPEN_LANGUAGE = "reopen_language";
    private static final String REOPEN_FONT = "reopen_font";

    private boolean mode0IsMixed() {
        return Config.colorScheme(this) == Config.SCHEME_MIXED;
    }

    /** "Color scheme": Light / Dark, the same two-tile sub-page as Slideshow. */
    private void openColorSchemeChoices() {
        navLock = true;
        subRow = colorSchemeChoice;
        subOpen = true;
        findViewById(R.id.pagePersonal).setVisibility(View.GONE);
        showSubPage();
        findViewById(R.id.subSliderCard).setVisibility(View.GONE);
        findViewById(R.id.subDownloadCard).setVisibility(View.GONE);
        findViewById(R.id.subChoices).setVisibility(View.GONE);
        findViewById(R.id.subSlideshowChoices).setVisibility(View.VISIBLE);
        findViewById(R.id.subWallpaperScroll).setVisibility(View.GONE);
        findViewById(R.id.subSection).setVisibility(View.VISIBLE);
        twoChoiceMode = 3;
        findViewById(R.id.slideshowThird).setVisibility(View.VISIBLE);
        findViewById(R.id.slideshowHint).setVisibility(View.GONE);
        slideshowYes.setText(R.string.color_scheme_light);
        slideshowNo.setText(R.string.color_scheme_dark);
        ((TextView) findViewById(R.id.pageTitle)).setText(R.string.color_scheme_label);
        ((TextView) findViewById(R.id.subSection)).setText(R.string.color_scheme_label);
        refresh();
        findViewById(R.id.subBack).setNextFocusDownId(R.id.slideshowYes);
        slideshowYes.setNextFocusUpId(R.id.subBack);
        slideshowNo.setNextFocusDownId(R.id.slideshowNo);
        // Down walks Light -> Dark -> Mixed -> the four additional rows; the ends keep focus where it is.
        slideshowNo.setNextFocusDownId(R.id.slideshowThird);
        View third = findViewById(R.id.slideshowThird);
        third.setNextFocusUpId(R.id.slideshowNo);
        third.setNextFocusDownId(mode0IsMixed() ? R.id.schemeMenuRow : R.id.slideshowThird);
        findViewById(R.id.schemeMenuRow).setNextFocusUpId(R.id.slideshowThird);
        findViewById(R.id.schemeContextRow).setNextFocusDownId(R.id.schemeContextRow);   // Down on the last row stays on it
        int mode = Config.colorScheme(this);
        (mode == Config.SCHEME_DARK ? slideshowNo : mode == Config.SCHEME_MIXED ? findViewById(R.id.slideshowThird) : slideshowYes).requestFocus();
        navLock = false;
    }

    /** Picks the launcher's language and redraws this screen in it, coming back to the same sub-page. */
    private void setLanguage(String lang) {
        if (lang.equals(Lang.current(this))) return;
        Lang.set(this, lang);
        changed();   // Home rebuilds in the new language when it resumes
        getIntent().putExtra(REOPEN_LANGUAGE, true);
        recreate();
    }

    /** "Language": a list of the launcher's languages, each in its own name, a tick on the chosen one. */
    private void openLanguageChoices() {
        String[] codes = new String[Lang.LIST.length], names = new String[Lang.LIST.length];
        for (int i = 0; i < codes.length; i++) { codes[i] = Lang.LIST[i][0]; names[i] = Lang.LIST[i][2]; }
        openOptionList(languageChoice, R.string.language_label, codes, names, Lang.current(this), this::setLanguage, false);
    }

    /** "Animations": a sub-page with Yes and No, like the other pick-one settings. */
    private void openAnimationChoices() {
        openOptionList(animationsChoice, R.string.animations_label, new String[]{"on", "off"},
                new String[]{getString(R.string.yes), getString(R.string.no)}, animations ? "on" : "off", code -> {
                    animations = "on".equals(code);
                    choices.edit().putBoolean("animations", animations).apply();
                    Motion.apply(this);   // the settings screen itself stops animating at once
                    changed();
                    openAnimationChoices();   // the tick moves to the new choice
                }, false);
    }

    /** Picks the launcher's font and redraws this screen in it, coming back to the same sub-page. */
    private void setFont(String code) {
        if (code.equals(UiFonts.current(this))) return;
        UiFonts.set(this, code);
        changed();   // Home rebuilds with the new font when it resumes
        getIntent().putExtra(REOPEN_FONT, true);
        recreate();
    }

    /** "Font": the bundled fonts, each name drawn in its own letters, a tick on the chosen one. */
    private void openFontChoices() {
        String[][] fonts = UiFonts.available(this);
        String[] codes = new String[fonts.length], names = new String[fonts.length];
        for (int i = 0; i < codes.length; i++) { codes[i] = fonts[i][0]; names[i] = fonts[i][1]; }
        openOptionList(fontChoice, R.string.font_label, codes, names, UiFonts.current(this), this::setFont, true);
    }

    /** A sub-page of pick-one rows (like the avatar list): a Back row, one row per option, a tick on the current one. */
    private void openOptionList(View from, int titleRes, String[] codes, String[] names, String current,
                                java.util.function.Consumer<String> pick, boolean ownFaces) {
        navLock = true;
        subRow = from;
        subOpen = true;
        findViewById(R.id.pagePersonal).setVisibility(View.GONE);
        showSubPage();
        findViewById(R.id.subSection).setVisibility(View.GONE);
        findViewById(R.id.subSliderCard).setVisibility(View.GONE);
        findViewById(R.id.subDownloadCard).setVisibility(View.GONE);
        findViewById(R.id.subChoices).setVisibility(View.GONE);
        findViewById(R.id.subSlideshowChoices).setVisibility(View.GONE);
        findViewById(R.id.subWallpaperScroll).setVisibility(View.VISIBLE);
        findViewById(R.id.subScroll).setVisibility(View.GONE);   // the list has its own scroller
        ((TextView) findViewById(R.id.pageTitle)).setText(titleRes);
        findViewById(R.id.subBack).setVisibility(View.GONE);
        LinearLayout list = findViewById(R.id.subWallpaperList);
        list.removeAllViews();
        wallpaperRows.clear();
        float dp = getResources().getDisplayMetrics().density;
        addBackRow(list, dp);
        TextView chosen = null, first = null, last = null;
        for (int i = 0; i < codes.length; i++) {
            final String code = codes[i];
            TextView row = styledText(R.style.SettingsOptionRow);
            row.setText(names[i]);
            if (ownFaces) row.setTypeface(UiFonts.sample(this, code));
            row.setMinHeight((int) (52 * dp));
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (52 * dp));
            rowParams.bottomMargin = (int) (12 * dp) - 12;
            row.setLayoutParams(rowParams);
            row.setCompoundDrawableTintList(null);   // the tick keeps its colour
            row.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                    getDrawable(code.equals(current) ? R.drawable.ic_wallpaper_checked : R.drawable.ic_wallpaper_unchecked), null);
            row.setOnClickListener(v -> pick.accept(code));
            list.addView(row);
            if (first == null) first = row;
            last = row;
            if (code.equals(current)) chosen = row;
        }
        if (last.getId() == View.NO_ID) last.setId(View.generateViewId());
        last.setNextFocusDownId(last.getId());   // Down on the last option stays on it
        (chosen != null ? chosen : first).requestFocus();
        navLock = false;
    }

    private void setTileOutline(boolean on) {
        choices.edit().putBoolean(Config.TILE_OUTLINE_KEY, on).apply();
        changed();
        refresh();
    }

    /** "App outline": Yes / No, the same two-tile sub-page as "Use screensaver". */
    private void openTileOutlineChoices() {
        navLock = true;
        subRow = tileOutlineChoice;
        subOpen = true;
        findViewById(R.id.pagePersonal).setVisibility(View.GONE);
        showSubPage();
        findViewById(R.id.subSliderCard).setVisibility(View.GONE);
        findViewById(R.id.subDownloadCard).setVisibility(View.GONE);
        findViewById(R.id.subChoices).setVisibility(View.GONE);
        findViewById(R.id.subSlideshowChoices).setVisibility(View.VISIBLE);
        findViewById(R.id.subWallpaperScroll).setVisibility(View.GONE);
        findViewById(R.id.subSection).setVisibility(View.VISIBLE);
        twoChoiceMode = 4;
        findViewById(R.id.slideshowHint).setVisibility(View.GONE);
        findViewById(R.id.slideshowThird).setVisibility(View.GONE);
        slideshowYes.setText(R.string.yes);
        slideshowNo.setText(R.string.no);
        ((TextView) findViewById(R.id.pageTitle)).setText(R.string.tile_outline_label);
        ((TextView) findViewById(R.id.subSection)).setText(R.string.tile_outline_label);
        refresh();
        findViewById(R.id.subBack).setNextFocusDownId(R.id.slideshowYes);
        slideshowYes.setNextFocusUpId(R.id.subBack);
        slideshowNo.setNextFocusDownId(R.id.slideshowNo);
        (Config.tileOutline(this) ? slideshowYes : slideshowNo).requestFocus();
        navLock = false;
    }

    /** Whether Home starts the screensaver by itself after the sleep timer (on until switched off). */
    private boolean screensaverUsed() {
        return choices.getBoolean(SCREENSAVER_USE_KEY, true);
    }

    private void setScreensaverUse(boolean on) {
        choices.edit().putBoolean(SCREENSAVER_USE_KEY, on).apply();
        changed();   // Home reads it when it rebuilds
        refresh();
    }

    /** "Use screensaver": Yes / No, the same two-tile sub-page as Slideshow. */
    private void openScreensaverUseChoices() {
        navLock = true;
        subRow = screensaverUseChoice;
        subOpen = true;
        findViewById(R.id.pageWallpaper).setVisibility(View.GONE);
        showSubPage();
        findViewById(R.id.subSliderCard).setVisibility(View.GONE);
        findViewById(R.id.subDownloadCard).setVisibility(View.GONE);
        findViewById(R.id.subChoices).setVisibility(View.GONE);
        findViewById(R.id.subSlideshowChoices).setVisibility(View.VISIBLE);
        findViewById(R.id.subWallpaperScroll).setVisibility(View.GONE);
        findViewById(R.id.subSection).setVisibility(View.VISIBLE);
        twoChoiceMode = 2;
        findViewById(R.id.slideshowHint).setVisibility(View.GONE);
        findViewById(R.id.slideshowThird).setVisibility(View.GONE);
        slideshowYes.setText(R.string.yes);
        slideshowNo.setText(R.string.no);
        ((TextView) findViewById(R.id.pageTitle)).setText(R.string.screensaver_use);
        ((TextView) findViewById(R.id.subSection)).setText(R.string.screensaver_use);
        refresh();
        findViewById(R.id.subBack).setNextFocusDownId(R.id.slideshowYes);
        slideshowYes.setNextFocusUpId(R.id.subBack);
        slideshowNo.setNextFocusDownId(R.id.slideshowNo);
        (screensaverUsed() ? slideshowYes : slideshowNo).requestFocus();
        navLock = false;
    }

    private boolean screensaverIsClock() {
        return LiquidClockLayout.KIND_CLOCK.equals(choices.getString(LiquidClockLayout.KIND_KEY, getString(R.string.screensaver_kind)));
    }

    private void setScreensaver(String kind) {
        choices.edit().putString(LiquidClockLayout.KIND_KEY, kind).apply();   // read when the screensaver starts
        refresh();
    }

    /** Screensaver type: the same two-tile sub-page as Slideshow, with the video first and the clock second. */
    private void openScreensaverChoices() {
        navLock = true;
        twoChoiceMode = 1;
        subRow = screensaverChoice;
        subOpen = true;
        findViewById(R.id.pageWallpaper).setVisibility(View.GONE);
        showSubPage();
        findViewById(R.id.subSliderCard).setVisibility(View.GONE);
        findViewById(R.id.subDownloadCard).setVisibility(View.GONE);
        findViewById(R.id.subChoices).setVisibility(View.GONE);
        findViewById(R.id.subWallpaperScroll).setVisibility(View.GONE);
        findViewById(R.id.subSlideshowChoices).setVisibility(View.VISIBLE);
        findViewById(R.id.subSection).setVisibility(View.VISIBLE);
        slideshowYes.setText(R.string.screensaver_kind_clock);
        slideshowNo.setText(R.string.screensaver_kind_aerial);
        findViewById(R.id.slideshowHint).setVisibility(View.VISIBLE);
        findViewById(R.id.slideshowThird).setVisibility(View.GONE);
        ((TextView) findViewById(R.id.pageTitle)).setText(R.string.screensaver_kind_label);
        ((TextView) findViewById(R.id.subSection)).setText(R.string.screensaver_kind_label);
        refresh();
        findViewById(R.id.subBack).setNextFocusDownId(R.id.slideshowYes);
        slideshowYes.setNextFocusUpId(R.id.subBack);
        slideshowNo.setNextFocusDownId(R.id.slideshowNo);
        (screensaverIsClock() ? slideshowYes : slideshowNo).requestFocus();
        navLock = false;
    }

    private void setSlideshow(boolean on) {
        if (slideshow == on) return;
        slideshow = on;
        choices.edit().putBoolean("slideshow", on).apply();
        changed();
        refresh();
    }

    /** Slideshow: a Back row and the Yes / No tiles, a check on the chosen one (like the dock backdrop). */
    private void openSlideshowChoices() {
        navLock = true;
        subRow = slideshowChoice;
        subOpen = true;
        findViewById(R.id.pageWallpaper).setVisibility(View.GONE);
        showSubPage();
        findViewById(R.id.subSliderCard).setVisibility(View.GONE);
        findViewById(R.id.subDownloadCard).setVisibility(View.GONE);
        findViewById(R.id.subChoices).setVisibility(View.GONE);
        findViewById(R.id.subSlideshowChoices).setVisibility(View.VISIBLE);
        findViewById(R.id.subWallpaperScroll).setVisibility(View.GONE);
        findViewById(R.id.subSection).setVisibility(View.VISIBLE);
        twoChoiceMode = 0;
        findViewById(R.id.slideshowHint).setVisibility(View.GONE);
        findViewById(R.id.slideshowThird).setVisibility(View.GONE);
        slideshowYes.setText(R.string.yes);
        slideshowNo.setText(R.string.no);
        ((TextView) findViewById(R.id.pageTitle)).setText(R.string.slideshow_label);
        ((TextView) findViewById(R.id.subSection)).setText(R.string.slideshow_label);
        refresh();
        findViewById(R.id.subBack).setNextFocusDownId(R.id.slideshowYes);
        slideshowYes.setNextFocusUpId(R.id.subBack);
        slideshowNo.setNextFocusDownId(R.id.slideshowNo);
        (slideshow ? slideshowYes : slideshowNo).requestFocus();
        navLock = false;
    }

    private int sleepTimerIndex() {
        int minutes = choices.getInt(SLEEP_TIMER_KEY, DEFAULT_SLEEP_MINUTES);
        for (int i = 0; i < SLIDESHOW_MINUTES.length; i++) if (SLIDESHOW_MINUTES[i] == minutes) return i;
        return 1;
    }

    private int slideshowIndex() {
        for (int i = 0; i < SLIDESHOW_MINUTES.length; i++) if (SLIDESHOW_MINUTES[i] == slideshowMinutes) return i;
        return 0;
    }

    /** The sub-page that copies the GitHub wallpaper collection onto the TV, with a progress bar. */
    private void openDownload(View row) {
        openDownload(row, R.id.pageWallpaper, R.string.wallpapers_github, false);
    }

    /** The same sub-page for the fonts (Personalization > Advanced): fonts true copies them instead of wallpapers. */
    private void openDownload(View row, int pageToHide, int titleRes, boolean fonts) {
        navLock = true;
        subRow = row;
        subOpen = true;
        findViewById(pageToHide).setVisibility(View.GONE);
        showSubPage();
        findViewById(R.id.subSection).setVisibility(View.GONE);
        findViewById(R.id.subSliderCard).setVisibility(View.GONE);
        findViewById(R.id.subChoices).setVisibility(View.GONE);
        findViewById(R.id.subSlideshowChoices).setVisibility(View.GONE);
        findViewById(R.id.subWallpaperScroll).setVisibility(View.GONE);
        findViewById(R.id.subDownloadCard).setVisibility(View.VISIBLE);
        ((TextView) findViewById(R.id.pageTitle)).setText(titleRes);
        TextView status = findViewById(R.id.dlStatus);
        android.widget.ProgressBar bar = findViewById(R.id.dlBar);
        bar.setIndeterminate(false);   // the stock indeterminate bar cannot have rounded ends; the text says it is connecting
        bar.setProgress(0);
        status.setText(R.string.dl_connecting);
        findViewById(R.id.subBack).setNextFocusDownId(R.id.subBack);
        findViewById(R.id.subBack).requestFocus();
        navLock = false;
        if (downloadCancel != null) downloadCancel.set(true);
        downloadCancel = new java.util.concurrent.atomic.AtomicBoolean();
        WallpaperDownloader.Listener listener = new WallpaperDownloader.Listener() {
            @Override public void onProgress(int done, int total, String name) {
                bar.setIndeterminate(false);
                bar.setMax(total);
                bar.setProgress(done);
                status.setText(getString(R.string.dl_progress, done, total, fonts ? name : wallpaperLabel(name)));
            }
            @Override public void onDone(int added, int skipped) {
                bar.setIndeterminate(false);
                bar.setProgress(bar.getMax());
                status.setText(getString(R.string.dl_done, added, skipped));
                if (added > 0) changed();
            }
            @Override public void onError() {
                bar.setIndeterminate(false);
                bar.setProgress(0);
                status.setText(R.string.dl_failed);
            }
        };
        if (fonts) FontStore.download(this, downloadCancel, listener);
        else WallpaperDownloader.start(this, downloadCancel, listener);
    }

    /** Deletes the fonts downloaded from GitHub; a chosen one goes back to Outfit. */
    private void deleteGithubFonts() {
        String chosen = UiFonts.current(this);
        if (FontStore.deleteAll(this) == 0) {
            Toast.makeText(this, R.string.fonts_github_none, Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, R.string.fonts_github_deleted, Toast.LENGTH_SHORT).show();
        if (!UiFonts.OUTFIT.equals(chosen)) {
            UiFonts.set(this, UiFonts.OUTFIT);
            changed();   // Home rebuilds in Outfit when it resumes
            recreate();
        } else {
            refresh();
        }
    }

    private void closeSub() {
        if (!subOpen) return;
        if (browsing) {
            browseUp();
            return;
        }
        navLock = true;
        subOpen = false;
        if (downloadCancel != null) downloadCancel.set(true);
        boolean fromProfile = subRow == profileAvatarChoice;
        boolean fromApps = subRow == hiddenAppsChoice;
        boolean fromWallpapers = subRow == githubWallpapersChoice || subRow == wallpaperChoice || subRow == slideshowCollectionChoice || subRow == screensaverChoice || subRow == screensaverUseChoice || subRow == sleepTimerChoice || subRow == slideshowChoice || subRow == slideshowIntervalChoice;
        findViewById(R.id.pageSub).setVisibility(View.GONE);
        if (inThemePage(subRow)) {
            findViewById(R.id.pageTheme).setVisibility(View.VISIBLE);
            ((TextView) findViewById(R.id.pageTitle)).setText(R.string.theme_settings);
            refresh();
            subRow.requestFocus();
            navLock = false;
            return;
        }
        findViewById(fromProfile ? R.id.pageProfile : fromApps ? R.id.pageApps : fromWallpapers ? R.id.pageWallpaper
                : R.id.pagePersonal).setVisibility(View.VISIBLE);
        ((TextView) findViewById(R.id.pageTitle)).setText(fromProfile ? R.string.nav_profile : fromApps ? R.string.nav_apps
                : fromWallpapers ? R.string.nav_screensaver_wallpaper : R.string.nav_personalization);
        refresh();
        if (subRow != null) subRow.requestFocus();
        navLock = false;
    }

    @Override
    public void onBackPressed() {
        if (subOpen) closeSub();
        else if (themeOpen) closeTheme();
        else super.onBackPressed();
    }

    /** A group or picture name in the app's language (res/values-xx/wallpaper_names.xml), as it is when unlisted. */
    private String localName(String name) {
        for (String pair : getResources().getStringArray(R.array.wallpaper_names)) {
            int cut = pair.indexOf('=');
            if (cut > 0 && pair.substring(0, cut).equals(name)) return pair.substring(cut + 1);
        }
        return name;
    }

    private static String builtinName(String choice) {
        for (String[] e : DefaultWallpaper.EXTRA) if (e[0].equals(choice)) return e[1];
        return choice;
    }

    /** Removes what "Download wallpapers from GitHub" put on the TV: the group folders under wallpapers/. Pictures
     *  placed straight in wallpapers/ (by a theme) stay. A picked wallpaper that is gone falls back to the built-in. */
    private void deleteGithubWallpapers() {
        File dir = Config.dir(this);
        File root = dir == null ? null : new File(dir, ThemeFiles.WALLPAPERS);
        File[] entries = root == null ? null : root.listFiles();
        int removed = 0;
        if (entries != null) {
            for (File group : entries) {
                if (!group.isDirectory()) continue;
                File[] files = group.listFiles();
                if (files != null) for (File f : files) if (f.delete()) removed++;
                group.delete();
            }
        }
        if (removed == 0) {
            Toast.makeText(this, R.string.wallpapers_github_none, Toast.LENGTH_SHORT).show();
            return;
        }
        String current = choices.getString(Config.WALLPAPER_CHOICE_KEY, null);
        if (current != null && !"none".equals(current) && !DefaultWallpaper.isChoice(current)
                && WallpaperRotation.find(WallpaperRotation.images(root), current) == null) {
            choices.edit().putString(Config.WALLPAPER_CHOICE_KEY, DefaultWallpaper.CHOICE).apply();
        }
        changed();
        Toast.makeText(this, R.string.wallpapers_github_deleted, Toast.LENGTH_SHORT).show();
        refresh();
    }

    private final List<TextView> wallpaperRows = new ArrayList<>();
    private final java.util.concurrent.ExecutorService thumbs = java.util.concurrent.Executors.newSingleThreadExecutor();

    @Override
    protected void onResume() {
        super.onResume();
        AppUpdater.resumePending(this);   // back from "Install unknown apps"
        refreshUpdateBadge();
    }

    /** Local patch: a red dot on the top right corner of About's icon chip in the menu while a newer liquidOS waits
     *  on GitHub (AppUpdater). */
    private void refreshUpdateBadge() {
        TextView updateRow = findViewById(R.id.updateCheckChoice);
        updateRow.setText(AppUpdater.hasUpdate(this) ? R.string.update_install_now : R.string.update_check);
        UpdateBadge.endCentre(updateRow, AppUpdater.hasUpdate(this), 8f, 15f);   // where a row's value would end
        ViewGroup about = findViewById(R.id.navAbout);
        for (int i = 0; about != null && i < about.getChildCount(); i++) {
            if (about.getChildAt(i) instanceof ImageView) {
                UpdateBadge.onChildCorner(about, about.getChildAt(i), AppUpdater.hasUpdate(this), 8f, 1.5f);
            }
        }
    }

    @Override
    protected void onDestroy() {
        thumbs.shutdownNow();
        super.onDestroy();
    }

    /** The sub-page of the wallpaper: Back, then every picture with a preview, in groups; a green check marks
     *  the one in use. The built-in one comes first; GitHub groups appear only once downloaded. */
    private void openWallpapers(boolean multi) {
        navLock = true;
        wallpaperMulti = multi;
        subRow = multi ? slideshowCollectionChoice : wallpaperChoice;
        subOpen = true;
        findViewById(R.id.pageWallpaper).setVisibility(View.GONE);
        showSubPage();
        findViewById(R.id.subSection).setVisibility(View.GONE);
        findViewById(R.id.subSliderCard).setVisibility(View.GONE);
        findViewById(R.id.subDownloadCard).setVisibility(View.GONE);
        findViewById(R.id.subChoices).setVisibility(View.GONE);
        findViewById(R.id.subSlideshowChoices).setVisibility(View.GONE);
        findViewById(R.id.subWallpaperScroll).setVisibility(View.VISIBLE);
        findViewById(R.id.subScroll).setVisibility(View.GONE);   // the list has its own scroller
        ((TextView) findViewById(R.id.pageTitle)).setText(multi ? R.string.slideshow_collection : R.string.wallpaper_label);
        LinearLayout list = findViewById(R.id.subWallpaperList);
        list.removeAllViews();
        wallpaperRows.clear();
        float dp = getResources().getDisplayMetrics().density;
        // Back is the first row of the list, so it scrolls away with the rest instead of staying put.
        findViewById(R.id.subBack).setVisibility(View.GONE);
        addBackRow(list, dp);

        File dir = Config.dir(this);
        File root = dir == null ? null : new File(dir, ThemeFiles.WALLPAPERS);
        java.util.Map<String, List<File>> groups = new java.util.TreeMap<>();
        // Pictures straight in wallpapers/ (not in a GitHub group folder) are the ones taken from files.
        List<File> own = new ArrayList<>();
        for (File image : WallpaperRotation.images(root)) {
            File parent = image.getParentFile();
            if (parent != null && !parent.equals(root)) {
                List<File> group = groups.get(parent.getName());
                if (group == null) groups.put(parent.getName(), group = new ArrayList<>());
                group.add(image);
            } else own.add(image);
        }

        // Local patch: "My wallpapers" first, before the built-in ones: a picture from the TV's storage or a USB
        // drive, and the ones already taken from there.
        addWallpaperSection(list, getString(R.string.wallpapers_own), dp);
        filesRow = addFilesRow(list, getString(R.string.wallpaper_from_files), R.drawable.ic_folder, dp);
        filesRow.setOnClickListener(v -> openFiles());
        for (File image : own) addWallpaperRow(list, wallpaperLabel(image.getName()), image.getName(), image, dp);

        addWallpaperSection(list, getString(R.string.wallpapers_standard), dp);
        addWallpaperRow(list, getString(R.string.wallpaper_default_name), DefaultWallpaper.CHOICE, null, dp);
        for (String[] extra : DefaultWallpaper.EXTRA) addWallpaperRow(list, localName(extra[1]), extra[0], null, dp);
        for (java.util.Map.Entry<String, List<File>> g : groups.entrySet()) {
            addWallpaperSection(list, localName(g.getKey()), dp);
            for (File image : g.getValue()) {
                addWallpaperRow(list, localName(wallpaperLabel(image.getName())), image.getName(), image, dp);
            }
        }
        markWallpaper();

        TextView first = wallpaperRows.get(0);
        TextView last = wallpaperRows.get(wallpaperRows.size() - 1);
        last.setNextFocusDownId(last.getId());
        TextView chosen = first;
        for (TextView row : wallpaperRows) if (isChosenWallpaper((String) row.getTag())) chosen = row;
        chosen.requestFocus();
        navLock = false;
    }

    private void addWallpaperSection(LinearLayout list, String title, float dp) {
        TextView section = styledText(R.style.SettingsSection);
        section.setText(title);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (list.getChildCount() <= 1 ? 19 * dp - (8 * dp - 12) : 14 * dp);   // (Back's own gap is the rows' now)
        lp.bottomMargin = (int) (2 * dp);
        section.setLayoutParams(lp);
        list.addView(section);
    }

    private void addWallpaperRow(LinearLayout list, String label, String choice, File file, float dp) {
        TextView row = styledText(R.style.SettingsOptionRow);
        row.setId(View.generateViewId());
        row.setText(label);
        row.setTag(choice);
        row.setCompoundDrawablePadding((int) (14 * dp));
        row.setCompoundDrawableTintList(null);
        row.setMinHeight((int) (52 * dp));
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (52 * dp));
        rowParams.bottomMargin = (int) (12 * dp) - 12;
        row.setLayoutParams(rowParams);
        row.setOnClickListener(v -> {
            if (wallpaperMulti) {
                java.util.Set<String> set = new java.util.HashSet<>(slideshowSet());
                if (!set.remove(choice)) set.add(choice);
                choices.edit().putStringSet(SLIDESHOW_SET_KEY, set).apply();
                changed();
                markWallpaper();
                return;
            }
            // Picking one wallpaper ends the slideshow.
            slideshow = false;
            choices.edit().putString(Config.WALLPAPER_CHOICE_KEY, choice).putBoolean("slideshow", false).apply();
            changed();
            Toast.makeText(this, R.string.wallpaper_applied, Toast.LENGTH_SHORT).show();
            markWallpaper();
        });
        list.addView(row);
        wallpaperRows.add(row);
        int w = (int) (64 * dp), h = (int) (36 * dp);
        String key = WallpaperThumbs.key(this, file, choice, w, h);
        android.graphics.Bitmap ready = WallpaperThumbs.peek(key);
        if (ready != null) {
            setThumb(row, ready, w, h);   // cached: there at once, nothing to wait for
            return;
        }
        thumbs.execute(() -> {
            android.graphics.Bitmap thumb = WallpaperThumbs.load(this, key, file, choice, w, h, 5 * dp);
            if (thumb == null) return;
            runOnUiThread(() -> { if (!isDestroyed()) setThumb(row, thumb, w, h); });
        });
    }

    // ---- Wallpaper > Choose from files ----------------------------------------------------------------

    private static final int FILES_PERMISSION_REQUEST = 41;
    /** The list of drives, in place of a folder, when the TV has more than one. */
    private static final File DRIVES = new File("liquidos-drives");
    /** The wallpaper picker is showing the file browser; Back goes up a folder instead of closing it. */
    private boolean browsing;
    private File browseDir;
    private TextView filesRow;

    /** A row like a wallpaper's, with an icon on a grey tile where the preview would be. */
    private TextView addFilesRow(LinearLayout list, String label, int iconRes, float dp) {
        TextView row = styledText(R.style.SettingsOptionRow);
        row.setId(View.generateViewId());
        row.setText(label);
        row.setSingleLine(true);
        row.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.setCompoundDrawablePadding((int) (14 * dp));
        row.setCompoundDrawableTintList(null);
        row.setMinHeight((int) (52 * dp));
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (52 * dp));
        rowParams.bottomMargin = (int) (12 * dp) - 12;
        row.setLayoutParams(rowParams);
        if (iconRes != 0) setThumb(row, iconThumb(iconRes, (int) (64 * dp), (int) (36 * dp), dp), (int) (64 * dp), (int) (36 * dp));
        list.addView(row);
        return row;
    }

    private android.graphics.Bitmap iconThumb(int iconRes, int w, int h, float dp) {
        android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(out);
        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        paint.setColor(0xFF55545E);
        canvas.drawRoundRect(new android.graphics.RectF(0, 0, w, h), 5 * dp, 5 * dp, paint);
        android.graphics.drawable.Drawable icon = getDrawable(iconRes);
        if (icon != null) {
            int side = (int) (22 * dp);
            icon.setBounds((w - side) / 2, (h - side) / 2, (w + side) / 2, (h + side) / 2);
            icon.draw(canvas);
        }
        return out;
    }

    private String filesPermission() {
        return android.os.Build.VERSION.SDK_INT >= 33 ? "android.permission.READ_MEDIA_IMAGES"
                : android.Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private void openFiles() {
        if (checkSelfPermission(filesPermission()) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{filesPermission()}, FILES_PERMISSION_REQUEST);
            return;
        }
        List<File> drives = drives(null);
        if (drives.isEmpty()) {
            Toast.makeText(this, R.string.files_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        browse(drives.size() == 1 ? drives.get(0) : DRIVES, null);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != FILES_PERMISSION_REQUEST) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            if (subOpen && !browsing) openFiles();
        } else {
            Toast.makeText(this, R.string.files_permission_denied, Toast.LENGTH_LONG).show();
        }
    }

    /** The TV's own storage, then every mounted USB drive or card, with names for them when names is given. */
    private List<File> drives(List<String> names) {
        List<File> drives = new ArrayList<>();
        File internal = android.os.Environment.getExternalStorageDirectory();
        if (internal != null && internal.isDirectory()) {
            drives.add(internal);
            if (names != null) names.add(getString(R.string.files_internal));
        }
        android.os.storage.StorageManager storage = getSystemService(android.os.storage.StorageManager.class);
        if (storage == null) return drives;
        for (android.os.storage.StorageVolume volume : storage.getStorageVolumes()) {
            String state = volume.getState();
            if (volume.isPrimary() || !(android.os.Environment.MEDIA_MOUNTED.equals(state)
                    || android.os.Environment.MEDIA_MOUNTED_READ_ONLY.equals(state))) continue;
            File d = android.os.Build.VERSION.SDK_INT >= 30 ? volume.getDirectory()
                    : volume.getUuid() != null ? new File("/storage/" + volume.getUuid()) : null;
            if (d == null || !d.isDirectory() || drives.contains(d)) continue;
            drives.add(d);
            if (names != null) names.add(volume.getDescription(this));
        }
        return drives;
    }

    /** Shows a folder (or the drives): Back, then its folders and its pictures, by name. from is the folder
     *  Back came up out of, which gets the focus. */
    private void browse(File dir, File from) {
        navLock = true;
        browsing = true;
        browseDir = dir;
        LinearLayout list = findViewById(R.id.subWallpaperList);
        list.removeAllViews();
        wallpaperRows.clear();
        float dp = getResources().getDisplayMetrics().density;
        addBackRow(list, dp);
        List<TextView> rows = new ArrayList<>();
        TextView focus = null;
        if (dir == DRIVES) {
            ((TextView) findViewById(R.id.pageTitle)).setText(R.string.wallpaper_from_files);
            List<String> names = new ArrayList<>();
            List<File> drives = drives(names);
            for (int i = 0; i < drives.size(); i++) {
                File drive = drives.get(i);
                TextView row = addFilesRow(list, names.get(i), i == 0 ? R.drawable.ic_folder : R.drawable.ic_device_usb, dp);
                row.setOnClickListener(v -> browse(drive, null));
                rows.add(row);
                if (drive.equals(from)) focus = row;
            }
        } else {
            List<File> drives = drives(null);
            ((TextView) findViewById(R.id.pageTitle)).setText(drives.size() > 0 && dir.equals(drives.get(0))
                    ? getString(R.string.files_internal) : dir.getName());
            File[] entries = dir.listFiles();
            List<File> folders = new ArrayList<>(), pictures = new ArrayList<>();
            if (entries != null) {
                for (File f : entries) {
                    String name = f.getName();
                    if (name.startsWith(".")) continue;
                    if (f.isDirectory()) {
                        if (!(name.equals("Android") && drives.contains(dir))) folders.add(f);   // other apps' data
                    } else if (WallpaperImport.pickable(name) && f.length() > 0) {
                        pictures.add(f);
                    }
                }
            }
            java.util.Comparator<File> byName = (a, b) -> a.getName().compareToIgnoreCase(b.getName());
            Collections.sort(folders, byName);
            Collections.sort(pictures, byName);
            int shown = 0;
            for (File folder : folders) {
                if (shown++ >= 500) break;
                TextView row = addFilesRow(list, folder.getName(), R.drawable.ic_folder, dp);
                row.setOnClickListener(v -> browse(folder, null));
                rows.add(row);
                if (folder.equals(from)) focus = row;
            }
            int w = (int) (64 * dp), h = (int) (36 * dp);
            for (File picture : pictures) {
                if (shown++ >= 500) break;
                TextView row = addFilesRow(list, picture.getName(), 0, dp);
                row.setOnClickListener(v -> pickFile(picture));
                rows.add(row);
                String key = WallpaperThumbs.key(this, picture, picture.getName(), w, h);
                android.graphics.Bitmap ready = WallpaperThumbs.peek(key);
                if (ready != null) {
                    setThumb(row, ready, w, h);
                } else {
                    thumbs.execute(() -> {
                        if (!browsing || browseDir != dir) return;   // left this folder before its turn came
                        android.graphics.Bitmap thumb = WallpaperThumbs.load(this, key, picture, picture.getName(), w, h, 5 * dp);
                        if (thumb == null) return;
                        runOnUiThread(() -> { if (!isDestroyed() && row.isAttachedToWindow()) setThumb(row, thumb, w, h); });
                    });
                }
            }
        }
        if (rows.isEmpty()) {
            TextView empty = styledText(R.style.SettingsHint);
            empty.setText(R.string.files_empty);
            empty.setPadding(empty.getPaddingLeft(), (int) (8 * dp), empty.getPaddingRight(), 0);
            list.addView(empty);
        }
        View first = list.getChildAt(0);
        View last = rows.isEmpty() ? first : rows.get(rows.size() - 1);
        last.setNextFocusDownId(last.getId() != View.NO_ID ? last.getId() : View.NO_ID);
        ((android.widget.ScrollView) findViewById(R.id.subWallpaperScroll)).scrollTo(0, 0);
        (focus != null ? focus : rows.isEmpty() ? first : rows.get(0)).requestFocus();
        navLock = false;
    }

    /** Back in the browser: the folder above, the drives, and from the top back to the wallpaper picker. */
    private void browseUp() {
        File from = browseDir;
        List<File> drives = drives(null);
        if (from == null || from == DRIVES || (drives.contains(from) && drives.size() <= 1)) {
            browsing = false;
            browseDir = null;
            openWallpapers(wallpaperMulti);
            if (filesRow != null) filesRow.requestFocus();
            return;
        }
        File parent = from.getParentFile();
        browse(drives.contains(from) || parent == null ? DRIVES : parent, from);
    }

    /** Copies the picture into the collection and uses it: as the wallpaper, or into the slideshow's set. */
    private void pickFile(File picture) {
        if (navLock) return;
        navLock = true;
        Toast.makeText(this, R.string.files_copying, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            java.util.Set<String> old = WallpaperImport.ownNames(getApplicationContext());
            String name = WallpaperImport.copy(getApplicationContext(), picture);
            runOnUiThread(() -> {
                navLock = false;
                if (isDestroyed()) return;
                if (name == null) {
                    Toast.makeText(this, R.string.files_copy_failed, Toast.LENGTH_LONG).show();
                    return;
                }
                // The new own wallpaper replaced the old one: the slideshow forgets the old one.
                old.remove(name);
                java.util.Set<String> kept = new java.util.HashSet<>(slideshowSet());
                if (kept.removeAll(old)) choices.edit().putStringSet(SLIDESHOW_SET_KEY, kept).apply();
                if (wallpaperMulti) {
                    java.util.Set<String> set = new java.util.HashSet<>(slideshowSet());
                    set.add(name);
                    choices.edit().putStringSet(SLIDESHOW_SET_KEY, set).apply();
                } else {
                    slideshow = false;
                    choices.edit().putString(Config.WALLPAPER_CHOICE_KEY, name).putBoolean("slideshow", false).apply();
                }
                changed();
                Toast.makeText(this, R.string.wallpaper_applied, Toast.LENGTH_SHORT).show();
                browsing = false;
                browseDir = null;
                if (subOpen) openWallpapers(wallpaperMulti);   // it is in the list now, with its check
            });
        }, "wallpaper-import").start();
    }

    private void setThumb(TextView row, android.graphics.Bitmap thumb, int w, int h) {
        android.graphics.drawable.Drawable d = new android.graphics.drawable.BitmapDrawable(getResources(), thumb);
        d.setBounds(0, 0, w, h);
        row.setCompoundDrawablesRelative(d, null, row.getCompoundDrawablesRelative()[2], null);
    }

    private java.util.Set<String> slideshowSet() {
        return choices.getStringSet(SLIDESHOW_SET_KEY, java.util.Collections.<String>emptySet());
    }

    private boolean isChosenWallpaper(String choice) {
        if (wallpaperMulti) return slideshowSet().contains(choice);
        if (slideshow) return false;
        String current = choices.getString(Config.WALLPAPER_CHOICE_KEY, null);
        if (current == null) {
            // Nothing picked: Home shows the downloaded collection if there is one, else the built-in picture.
            return DefaultWallpaper.CHOICE.equals(choice) && wallpaperRows.size() > 0
                    && !hasDownloadedWallpapers();
        }
        return current.equals(choice);
    }

    private boolean hasDownloadedWallpapers() {
        File dir = Config.dir(this);
        return dir != null && !WallpaperRotation.images(new File(dir, ThemeFiles.WALLPAPERS)).isEmpty();
    }

    /** Green check on the chosen row, an empty ring on the others. */
    private void markWallpaper() {
        for (TextView row : wallpaperRows) {
            android.graphics.drawable.Drawable[] d = row.getCompoundDrawablesRelative();
            row.setCompoundDrawablesRelativeWithIntrinsicBounds(d[0], null,
                    getDrawable(isChosenWallpaper((String) row.getTag())
                            ? R.drawable.ic_wallpaper_checked : R.drawable.ic_wallpaper_unchecked), null);
            if (d[0] != null) d[0].setBounds(0, 0, d[0].getBounds().width(), d[0].getBounds().height());
        }
    }

    /** Off, then every app with a TV entry point by name. Saved at once; it is read on the next boot. */
    private void showOpenOnStartPicker() {
        PackageManager pm = getPackageManager();
        List<String[]> apps = new ArrayList<>();
        Intent tv = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        for (ResolveInfo r : pm.queryIntentActivities(tv, 0)) {
            String pkg = r.activityInfo.packageName;
            if (pkg.equals(getPackageName())) continue;
            boolean seen = false;
            for (String[] a : apps) seen |= a[1].equals(pkg);
            if (!seen) apps.add(new String[]{r.loadLabel(pm).toString(), pkg});
        }
        Collections.sort(apps, (a, b) -> a[0].compareToIgnoreCase(b[0]));
        String[] labels = new String[apps.size() + 1];
        labels[0] = getString(R.string.off);
        String current = choices.getString(OpenOnStart.KEY, "");
        int checked = 0;
        for (int i = 0; i < apps.size(); i++) {
            labels[i + 1] = apps.get(i)[0];
            if (apps.get(i)[1].equals(current)) checked = i + 1;
        }
        new AlertDialog.Builder(this, R.style.SettingsDialog)
                .setTitle(R.string.open_on_start_label)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    dialog.dismiss();
                    if (which == 0) choices.edit().remove(OpenOnStart.KEY).apply();
                    else {
                        OpenOnStart.skipThisBoot(this);
                        choices.edit().putString(OpenOnStart.KEY, apps.get(which - 1)[1]).apply();
                    }
                    refresh();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** The picked app's name, its package when it is gone, or Off. */
    private String openOnStartLabel() {
        String pkg = choices.getString(OpenOnStart.KEY, "");
        if (pkg.isEmpty()) return getString(R.string.off);
        try {
            PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return pkg;
        }
    }

    /** A wallpaper file name as shown: no extension, hyphens and underscores read as spaces. */
    static String wallpaperLabel(String fileName) {
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        return base.replace('-', ' ').replace('_', ' ');
    }

    /**
     * A choice was saved. Home rebuilds when it next resumes because the change count moved, whether these
     * settings are left with Back or with the remote's Home button (which cancels the activity result).
     */
    private void changed() {
        setResult(RESULT_OK);
        choices.edit().putLong(Config.SETTINGS_REVISION_KEY,
                choices.getLong(Config.SETTINGS_REVISION_KEY, 0) + 1).apply();
    }

    /** An edge size in half-dp steps as text: 4 is "2 dp", 5 is "2.5 dp". */
    private static String edgeLabel(int halfDp) {
        return (halfDp / 2) + (halfDp % 2 == 1 ? ".5" : "") + " dp";
    }

    private void refresh() {
        columnsChoice.setText(getString(R.string.columns_label) + ": " + Math.max(MIN_COLUMNS, Math.min(MAX_COLUMNS, columns)));
        colorSchemeChoice.setText(getString(R.string.color_scheme_label) + ": "
                + getString(Config.colorScheme(this) == Config.SCHEME_DARK ? R.string.color_scheme_dark
                : Config.colorScheme(this) == Config.SCHEME_MIXED ? R.string.color_scheme_mixed : R.string.color_scheme_light));
        tileRadiusChoice.setText(getString(R.string.tile_radius_label) + ": " + Config.tileRadius(this) + " px");
        tileOutlineChoice.setText(getString(R.string.tile_outline_label) + ": " + getString(Config.tileOutline(this) ? R.string.yes : R.string.no));
        dockOpacityChoice.setText(getString(R.string.dock_opacity_label) + ": " + dockOpacity + "%");
        menuOpacityChoice.setText(getString(R.string.menu_opacity_label) + ": " + menuOpacity + "%");
        dockBlurChoice.setText(getString(R.string.dock_blur_label) + ": " + dockBlur);
        boolean liquidTheme = Config.isLiquid(dockBackdrop) && android.os.Build.VERSION.SDK_INT >= (Config.BACKDROP_GLISSE.equals(dockBackdrop) ? android.os.Build.VERSION_CODES.S : android.os.Build.VERSION_CODES.TIRAMISU);
        // Theme settings: transparency for every theme, blur with Frosted ice and Liquid glass, the glass effect with Liquid glass only.
        boolean blurTheme = !Config.BACKDROP_COLOR.equals(dockBackdrop);
        findViewById(R.id.themeSectionBlur).setVisibility(blurTheme ? View.VISIBLE : View.GONE);
        dockBlurChoice.setVisibility(blurTheme ? View.VISIBLE : View.GONE);
        findViewById(R.id.themeSectionDock).setVisibility(liquidTheme ? View.VISIBLE : View.GONE);
        findViewById(R.id.themeSectionMenu).setVisibility(liquidTheme ? View.VISIBLE : View.GONE);
        dockShiftChoice.setVisibility(liquidTheme ? View.VISIBLE : View.GONE);
        menuShiftChoice.setVisibility(liquidTheme ? View.VISIBLE : View.GONE);
        boolean glisseTheme = liquidTheme && Config.BACKDROP_GLISSE.equals(dockBackdrop);
        dispersionChoice.setVisibility(glisseTheme ? View.VISIBLE : View.GONE);
        rimChoice.setVisibility(glisseTheme ? View.VISIBLE : View.GONE);
        menuDispersionChoice.setVisibility(glisseTheme ? View.VISIBLE : View.GONE);
        menuRimChoice.setVisibility(glisseTheme ? View.VISIBLE : View.GONE);
        dispersionChoice.setText(getString(R.string.dispersion_label) + ": " + Math.round(Config.glisseDispersion(this, true) * 100) + "%");
        rimChoice.setText(getString(R.string.rim_label) + ": " + Math.round(Config.glisseRim(this, true) * 100) + "%");
        menuDispersionChoice.setText(getString(R.string.menu_dispersion_label) + ": " + Math.round(Config.glisseDispersion(this, false) * 100) + "%");
        menuRimChoice.setText(getString(R.string.menu_rim_label) + ": " + Math.round(Config.glisseRim(this, false) * 100) + "%");
        dockShiftChoice.setText(getString(R.string.dock_shift_label) + ": " + Config.dockShiftDp(this) + " dp");
        menuShiftChoice.setText(getString(R.string.menu_shift_label) + ": " + Config.menuShiftDp(this) + " dp");
        dockEdgeChoice.setVisibility(liquidTheme ? View.VISIBLE : View.GONE);
        menuEdgeChoice.setVisibility(liquidTheme ? View.VISIBLE : View.GONE);
        dockEdgeChoice.setText(getString(R.string.dock_edge_label) + ": " + edgeLabel(Config.dockEdgeHalfDp(this)));
        menuEdgeChoice.setText(getString(R.string.menu_edge_label) + ": " + edgeLabel(Config.menuEdgeHalfDp(this)));
        String backdropLabel = "";
        for (int i = 0; i < backdropChoices.length; i++) {
            boolean on = BACKDROPS[i].equals(dockBackdrop);
            backdropChoices[i].setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0,
                    on ? R.drawable.ic_settings_check : 0, 0);
            if (on) backdropLabel = backdropNames[i] != null ? backdropNames[i] : backdropChoices[i].getText().toString();
        }
        dockBackdropChoice.setText(getString(R.string.dock_backdrop_label) + ": " + backdropLabel);
        languageChoice.setText(getString(R.string.language_label) + ": " + Lang.nameOf(Lang.current(this)));
        fontChoice.setText(getString(R.string.font_label) + ": " + UiFonts.nameOf(UiFonts.current(this)));
        animationsChoice.setText(getString(R.string.animations_state,
                getString(animations ? R.string.yes : R.string.no)));
        String wallpaperCurrent = choices.getString(Config.WALLPAPER_CHOICE_KEY, null);
        slideshowCollectionChoice.setText(getString(R.string.slideshow_collection_state, slideshowSet().size()));
        wallpaperChoice.setText(getString(R.string.wallpaper_state,
                slideshow ? getString(R.string.slideshow_label)
                : "none".equals(wallpaperCurrent) ? getString(R.string.wallpaper_none)
                        : DefaultWallpaper.CHOICE.equals(wallpaperCurrent) ? getString(R.string.wallpaper_default_name)
                        : DefaultWallpaper.isChoice(wallpaperCurrent) ? localName(builtinName(wallpaperCurrent))
                        : wallpaperCurrent != null ? localName(wallpaperLabel(wallpaperCurrent))
                        : getString(R.string.wallpaper_theme_default)));
        boolean firstChosen = twoChoiceMode == 1 ? screensaverIsClock() : twoChoiceMode == 2 ? screensaverUsed() : twoChoiceMode == 3 ? Config.colorScheme(this) == Config.SCHEME_LIGHT : twoChoiceMode == 4 ? Config.tileOutline(this) : slideshow;
        boolean schemePage = twoChoiceMode == 3;
        int schemeMode = Config.colorScheme(this);
        slideshowYes.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0,
                firstChosen ? R.drawable.ic_settings_check : 0, 0);
        slideshowNo.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0,
                schemePage ? (schemeMode == Config.SCHEME_DARK ? R.drawable.ic_settings_check : 0)
                        : firstChosen ? 0 : R.drawable.ic_settings_check, 0);
        ((TextView) findViewById(R.id.slideshowThird)).setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0,
                schemeMode == Config.SCHEME_MIXED ? R.drawable.ic_settings_check : 0, 0);
        // "Additional settings": only on the colour scheme's page, and only for the mixed scheme.
        findViewById(R.id.schemeAdvanced).setVisibility(schemePage && schemeMode == Config.SCHEME_MIXED ? View.VISIBLE : View.GONE);
        // The extra rows are gone unless Mixed is chosen: Down from Mixed must then stay on Mixed, not leave focus nowhere.
        if (schemePage) findViewById(R.id.slideshowThird).setNextFocusDownId(
                schemeMode == Config.SCHEME_MIXED ? R.id.schemeMenuRow : R.id.slideshowThird);
        int[] partRows = {R.id.schemeMenuRow, R.id.schemeDockRow, R.id.schemeGridRow, R.id.schemeSubRow, R.id.schemeContextRow};
        int[] partNames = {R.string.scheme_part_menu, R.string.scheme_part_dock, R.string.scheme_part_grid, R.string.scheme_part_sub, R.string.scheme_part_context};
        for (int i = 0; i < partRows.length; i++) {
            ((TextView) findViewById(partRows[i])).setText(getString(partNames[i]) + ": "
                    + getString(Config.dark(this, i) ? R.string.color_scheme_dark : R.string.color_scheme_light));
        }
        screensaverChoice.setText(getString(R.string.screensaver_state,
                getString(screensaverIsClock() ? R.string.screensaver_state_clock : R.string.screensaver_state_aerial)));
        slideshowChoice.setText(getString(R.string.slideshow_state,
                getString(slideshow ? R.string.yes : R.string.no)));
        slideshowIntervalChoice.setText(getString(R.string.slideshow_interval_state,
                getString(R.string.slideshow_minutes, slideshowMinutes)));
        openOnStartChoice.setText(getString(R.string.open_on_start_state, openOnStartLabel()));
        profileNameChoice.setText(getString(R.string.profile_name) + ": " + Avatars.name(this));
        String avatarNow = Avatars.avatar(this);
        profileAvatarChoice.setText(getString(R.string.profile_avatar) + ": "
                + (avatarNow.isEmpty() ? getString(R.string.profile_avatar_none) : avatarNow));
        screensaverUseChoice.setText(getString(R.string.screensaver_use) + ": "
                + getString(screensaverUsed() ? R.string.yes : R.string.no));
        sleepTimerChoice.setText(getString(R.string.sleep_timer) + ": "
                + getString(R.string.slideshow_minutes, SLIDESHOW_MINUTES[sleepTimerIndex()]));
        hiddenAppsChoice.setText(getString(R.string.apps_manage_hidden) + ": " + LibraryApps.loadHidden(this).size());
        libraryShowHiddenChoice.setText(getString(R.string.library_show_hidden_state,
                getString(libraryShowHidden ? R.string.on : R.string.off)));
    }

    private void open(Intent intent) {
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, R.string.not_available, Toast.LENGTH_LONG).show();
        }
    }
}
