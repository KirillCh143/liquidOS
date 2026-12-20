package com.gathin.tvhome;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * App tiles. The first {@link MainActivity#COLUMNS} positions are the pinned dock (favourites, fixed order,
 * then empty slots up to a full row, see {@link DockSlots}), then the module cards the owner chose to show
 * (by label), the rest is alphabetical.
 */
public class AppAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    interface TileListener {
        void onTileFocused(int position, View card);

        /** Called for a D-pad direction key on a tile. Return true when handled (focus stays put). */
        boolean onTileVerticalKey(int position, int keyCode);

        void onLibraryRequested();
        void onLibraryFocused();
        /** Hold OK on a tile: the activity shows the tile menu (move, remove from Home, app info). */
        void onTileLongPress(int position, View card);
        void onLibraryUp();
    }

    static final class Entry {
        static final int APP = 0, HOME_SETTINGS = 1, CARD = 2, EMPTY = 3;

        final int kind;
        final String label;
        final ComponentName component;
        final String pkg;
        /** Loaded by reload() once the dock's truncation has decided which tiles are shown at all. */
        Drawable banner;
        Drawable icon;
        /** Text under the tile when it is focused in the grid: the label, plus the caption for a card. */
        final String name;
        /** Ambient glow colour; 0 until sampled from the banner, or the card's accent from the start. */
        int ambient;
        /** uniform_tiles card fill, top and bottom colour; null until sampled from the icon. */
        int[] backdrop;

        Entry(String label, ComponentName component, Drawable banner, Drawable icon) {
            this(APP, label, component, banner, icon, null, 0);
        }

        Entry(int kind, String label, ComponentName component, Drawable banner, Drawable icon, String caption, int accent) {
            this.kind = kind;
            this.label = label;
            this.component = component;
            this.pkg = component.getPackageName();
            this.banner = banner;
            this.icon = icon;
            this.name = caption == null ? label : label + " \u00B7 " + caption;
            this.ambient = accent;
        }
    }

    static final float FOCUS_SCALE = 1.26f;
    /** Local patch: an unfocused tile's own resting size, up from 1f (tileWidthPx already leaves room for
     *  FOCUS_SCALE, so this still fits inside the cell/gutter without touching neighbours). */
    static final float REST_SCALE = 1.05f;
    /** Design size of a tile (dp); tiles shrink from here when the columns don't fit, see tileWidthPx. */
    static final float DESIGN_W_DP = 189f, DESIGN_H_DP = 114f;

    /**
     * Tile width for a grid of this inner width: the cell minus room for the focus zoom and the glass
     * highlight, capped at the design size so 4 columns on a 1080p TV look exactly as before.
     */
    static int tileWidthPx(int innerWidthPx, int columns, float density) {
        int design = Math.round(DESIGN_W_DP * density);
        if (innerWidthPx <= 0 || columns <= 0) return design;
        int cell = innerWidthPx / columns;
        // Local patch: the tile is 80% of its cell (was: the cell minus the focus zoom's room), so tiles are
        // wider and the gaps between them narrower; a focused tile (x1.26) still clears its neighbours.
        int fit = Math.round(cell * 0.8047f);   // = 239 px at a 297 px cell: tile size as before, 46 px between tiles
        return Math.max(Math.round(80 * density), Math.min(design, fit));
    }

    static int tileHeightPx(int tileWidthPx) {
        return Math.round(tileWidthPx * DESIGN_H_DP / DESIGN_W_DP);
    }

    /** Height of one grid item: the tile, the name label under it and the item's own padding. */
    static int itemHeightPx(int tileHeightPx, float density) {
        return itemHeightPx(tileHeightPx, true, density);
    }

    /** The same for either layout: the plain grid (dock_row false) uses the compact spacing. */
    static int itemHeightPx(int tileHeightPx, boolean dockRow, float density) {
        return tileHeightPx + Math.round((dockRow ? ITEM_EXTRA_DP : COMPACT_ITEM_EXTRA_DP) * density);
    }

    /**
     * dock_row false: 4dp padding above and below, a 4dp gap and a 20dp name label. The plain grid fits more
     * rows on the screen, and with item_app.xml's roomier spacing the tiles came out small with wide gaps
     * between them.
     */
    static final float COMPACT_ITEM_EXTRA_DP = 4 + 4 + 4 + 20;

    /** item_app.xml: 8dp padding above and below, a 7dp gap and the 22dp name label under the tile. */
    static final float ITEM_EXTRA_DP = 45;
    /** DockDecoration's offsets above and below the dock row. */
    static final float DOCK_EXTRA_DP = 6 + 12;
    /** Room kept under the dock row (MainActivity places the dock with the same). */
    static final float BOTTOM_ROOM_DP = 7.9f;   // local patch: was 30; the dock sits 22dp lower in all (+10%, +20%, -10% of its height)
    /** dock_row false: room above the first row for its zoom and glass (MainActivity places the grid with it). */
    static final float TOP_ROOM_DP = 12;

    private final Context ctx;
    private final boolean dockTitle;
    /** The owner's saved order (reorder button, Order): key -> rank. Empty when there is none or it no longer applies. */
    private Map<String, Integer> savedRanks = Collections.emptyMap();
    /** Dock size recorded with the saved order (Order.docked), or -1: then dock_apps says which tiles are docked. */
    private int savedDocked = -1;
    /** Reorder mode: no empty dock slots, so every position holds a tile that can move. */
    private boolean reordering;
    private final TileListener listener;
    private final int dockSize;
    /** config dock_row: false makes the dock apps the first tiles of one plain grid (names shown, no empty slots). */
    private final boolean dockRow;
    /** config single_row: tiles sit in one sideways row, each as wide as a grid column would be. */
    private final boolean singleRow;
    /** config always_show_names: the alpha of an unfocused tile's name (0 hides it). */
    private final float restNameAlpha;
    /** cinematic_home: only then does a launch record the last-opened app the shelf uses. */
    private final boolean cinematic;
    /** Dock order (config.xml dock_apps, or a theme's config.json). */
    private final List<String> favourites;
    /** Grid apps fill the dock slots dock_apps leaves free (config.xml, fill_dock). */
    private final boolean fillDock;
    /** Dock apps found at the last reload, and the empty slots after them. */
    private int docked, emptySlots;
    /** Never shown as tiles (res/values/config.xml, hidden_apps). */
    private final Set<String> hidden;
    /** Apps pre-seeded into the App library's "added" set (config.xml library_apps); empty by default. */
    private final Set<String> libraryPreload;
    private final boolean animations;
    private final boolean showLibrary;
    /** Packages with a leanback entry at the last reload(): their tiles launch with the leanback category. */
    private Set<String> leanbackPackages = new HashSet<>();
    private final boolean showHomeSettings;
    /** Calmer motion for weak GPUs (config.xml, reduced_motion): no overshoot, shorter fades. */
    private final boolean reducedMotion;
    /** The focus zoom may overshoot (config.xml, focus_overshoot). */
    private final boolean focusOvershoot;
    /** Package to the action its tile sends instead of the start screen (config.xml, launch_actions). */
    private final Map<String, String> launchActions;
    /** Hold OK opens the activity's tile menu (config.xml, tile_menu); false opens App info, as before. */
    private final boolean tileMenu;
    /** Tile names and bundled banners that replace the app's own (config.xml, app_labels and app_banners). */
    private final Map<String, String> appLabels, appBanners;
    /** Every app tile is its icon on a card tinted from that icon, never its banner (config.xml, uniform_tiles). */
    private final boolean uniformTiles;
    /** Local patch: true for Home's own adapter (locks the grid to dock_apps, see reload()); false for
     *  AppLibraryActivity's adapter, which shows every app — the dock still leads, sorted first as always. */
    private final boolean lockToDock;
    /** Local patch (tvOS reference screenshot): a drop shadow under every tile, via elevation — card's existing
     *  outline provider (its rounded-rect) shapes it. Off for Home (unchanged look); on for AppLibraryActivity. */
    private final boolean tileShadow;
    /** Local patch: AppLibraryActivity's own "show hidden library apps" choice (Launcher settings) — meaningless
     *  when lockToDock, since Home never consults the hidden set at all. */
    private final boolean showHiddenLibraryApps;
    private final List<Entry> items = new ArrayList<>();

    /** Monochrome: the focused tile's outline is a plain 1dp white stroke at 15%, no gradient, glow or shader. */
    private final boolean plainRim;
    /** Frosted ice: the focused tile's outline is the gradient stroke alone, without the inner-glow shader. */
    private final boolean strokeOnlyRim;

    AppAdapter(Context ctx, TileListener listener, int dockSize, Config cfg, boolean lockToDock, boolean tileShadow,
               boolean showHiddenLibraryApps) {
        this.ctx = ctx;
        this.listener = listener;
        this.dockSize = dockSize;
        this.lockToDock = lockToDock;
        this.showHiddenLibraryApps = showHiddenLibraryApps;
        this.tileShadow = tileShadow;
        this.favourites = cfg.dockApps;
        this.fillDock = cfg.fillDock;
        this.hidden = new HashSet<>(cfg.hiddenApps);
        this.libraryPreload = new HashSet<>(cfg.libraryApps);
        this.animations = cfg.animations;
        this.plainRim = Config.BACKDROP_COLOR.equals(cfg.dockBackdrop);
        this.strokeOnlyRim = Config.BACKDROP_BLUR.equals(cfg.dockBackdrop);
        this.showHomeSettings = cfg.showHomeSettingsShortcut;
        // Local patch: the library tile at the end of the grid is off; the top-bar library_button stays as the
        // only way in, since cfg.appLibrary itself (tile_menu's Remove from Home, the top-bar button) stays on.
        this.showLibrary = false;
        this.reducedMotion = cfg.reducedMotion;
        this.focusOvershoot = cfg.focusOvershoot;
        this.dockTitle = cfg.dockTitle;
        this.dockRow = cfg.dockRow;
        this.singleRow = cfg.singleRow;
        this.restNameAlpha = cfg.alwaysShowNames ? 0.75f : 0f;
        this.cinematic = cfg.cinematicHome;
        this.launchActions = cfg.launchActions;
        this.tileMenu = cfg.tileMenu;
        this.appLabels = cfg.appLabels;
        this.appBanners = cfg.appBanners;
        this.uniformTiles = cfg.uniformTiles;
        // Tiles keep their identity across reload(), so a focused tile stays on its app instead of
        // its view being rebound to whatever app now sits in that slot.
        setHasStableIds(true);
    }

    /** Prepared tile list built on a background thread (or main thread), ready to apply on the UI thread. */
    static final class Prepared {
        final List<Entry> items;
        final Set<String> leanbackPackages;
        final int candidateCount, docked, emptySlots;

        Prepared(List<Entry> items, Set<String> leanbackPackages, int candidateCount, int docked, int emptySlots) {
            this.items = items;
            this.leanbackPackages = leanbackPackages;
            this.candidateCount = candidateCount;
            this.docked = docked;
            this.emptySlots = emptySlots;
        }
    }

    private static final class CachedArt {
        final String label;
        final Drawable banner;
        final Drawable icon;
        final int bytes;

        CachedArt(String label, Drawable banner, Drawable icon, int bytes) {
            this.label = label;
            this.banner = banner;
            this.icon = icon;
            this.bytes = bytes;
        }
    }

    // Memory-capped artwork cache shared between Home and AppLibraryActivity (downsampled banners/icons).
    // Always cloned via ConstantState.newDrawable() before binding so two ImageViews never share one callback.
    private static LruCache<String, CachedArt> artCache;
    /** Snapshot of Home's current dock entries so AppLibraryActivity can draw Frame 0 without blocking on PM. */
    private static volatile List<Entry> sharedDockEntries = Collections.emptyList();

    private static synchronized LruCache<String, CachedArt> artCache(Context ctx) {
        if (artCache == null) {
            android.app.ActivityManager am = ctx.getSystemService(android.app.ActivityManager.class);
            boolean lowRam = am != null && am.isLowRamDevice();
            int maxBytes = lowRam ? 4 * 1024 * 1024 : 8 * 1024 * 1024;
            artCache = new LruCache<String, CachedArt>(maxBytes) {
                @Override protected int sizeOf(String key, CachedArt value) {
                    return Math.max(1024, value.bytes);
                }
            };
        }
        return artCache;
    }

    /** Clears cached app artwork (called on memory pressure or package changes). */
    static synchronized void clearArtworkCache() {
        if (artCache != null) artCache.evictAll();
        sharedDockEntries = Collections.emptyList();
    }

    private static Drawable cloneDrawable(Drawable d, Resources res) {
        if (d == null) return null;
        Drawable.ConstantState cs = d.getConstantState();
        return cs != null ? cs.newDrawable(res) : d;
    }

    private static int drawableBytes(Drawable d) {
        if (d instanceof BitmapDrawable) {
            Bitmap b = ((BitmapDrawable) d).getBitmap();
            return b != null && !b.isRecycled() ? b.getAllocationByteCount() : 4096;
        }
        return 4096;
    }

    /**
     * Seeds AppLibraryActivity's first row from Home's already-loaded dock tiles (< 1 ms, zero PackageManager IPC)
     * so the dock slide-up entrance starts immediately while the full catalogue loads on a background thread.
     */
    boolean seedFromHomeDock() {
        List<Entry> src = sharedDockEntries;
        if (src == null || src.isEmpty()) return false;
        Resources res = ctx.getResources();
        List<Entry> seeded = new ArrayList<>(Math.min(src.size(), dockSize));
        for (int i = 0; i < src.size() && seeded.size() < dockSize; i++) {
            Entry e = src.get(i);
            if (e.kind != Entry.APP && e.kind != Entry.CARD) continue;
            Entry copy = new Entry(e.kind, e.label, e.component,
                    cloneDrawable(e.banner, res), cloneDrawable(e.icon, res), null, e.ambient);
            seeded.add(copy);
        }
        if (seeded.isEmpty()) return false;
        items.clear();
        items.addAll(seeded);
        docked = seeded.size();
        emptySlots = 0;
        notifyDataSetChanged();
        return true;
    }

    /**
     * Rebuilds the tiles synchronously. A shown module card stands in for every tile of its package (same component,
     * so focus follows it); hidden_apps wins over a card, and a card's package in dock_apps takes that slot.
     */
    void reload(List<Cards.Card> cards, List<ResolveInfo> leanback) {
        apply(prepare(cards, leanback));
    }

    /** Builds the tile list and decodes downsampled artwork; safe to run on a background thread. */
    Prepared prepare(List<Cards.Card> cards, List<ResolveInfo> leanback) {
        final Map<String, Integer> ranksSnap = savedRanks;
        final int dockedSnap = savedDocked;
        final boolean reorderingSnap = reordering;
        PackageManager pm = ctx.getPackageManager();
        // The LEANBACK query is shared with the module-card check (MainActivity); copy it before adding
        // library apps so the caller's list stays as it was.
        List<ResolveInfo> found = new ArrayList<>(leanback);
        Set<String> tvPackages = new HashSet<>();
        for (ResolveInfo ri : found) if (ri.activityInfo != null) tvPackages.add(ri.activityInfo.packageName);
        Set<String> seenPkgs = new HashSet<>(tvPackages);
        for (ResolveInfo ri : pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            if (ri.activityInfo != null && seenPkgs.add(ri.activityInfo.packageName)) found.add(ri);
        }
        Map<String, Cards.Card> cardByPkg = new HashMap<>();
        for (Cards.Card c : cards) cardByPkg.put(c.pkg, c);
        Map<String, String> customNames = LibraryNames.load(ctx);
        Set<String> hiddenLib = lockToDock ? Collections.emptySet() : LibraryApps.loadHidden(ctx);
        LruCache<String, CachedArt> cache = artCache(ctx);
        Resources res = ctx.getResources();

        // Filter candidates first; on Home (lockToDock), if savedRanks / dock_apps / cards already fill dockSize,
        // skip calling ri.loadLabel(pm) on the remaining 40-80 fallback apps that can never make the dock.
        List<ResolveInfo> priority = new ArrayList<>();
        List<ResolveInfo> fallback = new ArrayList<>();
        Set<String> fallbackUniquePkgs = new HashSet<>();
        for (ResolveInfo ri : found) {
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(ctx.getPackageName()) || !ri.activityInfo.exported) continue;
            ComponentName component = new ComponentName(pkg, ri.activityInfo.name);
            if (lockToDock) {
                if (!favourites.contains(pkg) && hidden.contains(pkg)) continue;
            } else if (hidden.contains(pkg) || (hiddenLib.contains(pkg) && !showHiddenLibraryApps)) {
                continue;
            }
            Cards.Card card = cardByPkg.get(pkg);
            if (card != null && !card.component.equals(component)) continue;
            boolean isPriority = !lockToDock
                    || ranksSnap.containsKey(component.flattenToShortString())
                    || favourites.contains(pkg)
                    || card != null;
            if (isPriority) priority.add(ri);
            else {
                fallback.add(ri);
                fallbackUniquePkgs.add(pkg);
            }
        }
        boolean skipFallbackLabels = lockToDock && priority.size() >= dockSize;
        List<ResolveInfo> toLabel = skipFallbackLabels ? priority : found.isEmpty() ? priority : concat(priority, fallback);

        List<Entry> fresh = new ArrayList<>();
        Map<Entry, ResolveInfo> source = new java.util.IdentityHashMap<>();
        Map<Entry, String> rawLabels = new java.util.IdentityHashMap<>();
        Set<String> seen = new HashSet<>();
        for (ResolveInfo ri : toLabel) {
            String pkg = ri.activityInfo.packageName;
            ComponentName component = new ComponentName(pkg, ri.activityInfo.name);
            Cards.Card card = cardByPkg.get(pkg);
            String artKey = component.flattenToShortString() + (uniformTiles ? "|u" : "|b");
            CachedArt cached = cache.get(artKey);
            String rawLabel = cached != null ? cached.label : null;
            String label;
            if (card != null) {
                label = card.label;
            } else if (customNames.containsKey(pkg)) {
                label = Cards.cleanLabel(customNames.get(pkg), pkg);
            } else if (appLabels.containsKey(pkg)) {
                label = Cards.cleanLabel(appLabels.get(pkg), pkg);
            } else {
                if (rawLabel == null) rawLabel = Cards.cleanLabel(String.valueOf(ri.loadLabel(pm)), pkg);
                label = rawLabel;
            }
            if (!seen.add(pkg + '\n' + label)) continue;
            Entry entry = card != null
                    ? new Entry(Entry.CARD, label, component, null, null, card.caption, card.accent)
                    : new Entry(label, component, null, null);
            fresh.add(entry);
            source.put(entry, ri);
            if (rawLabel != null) rawLabels.put(entry, rawLabel);
        }
        Collections.sort(fresh, (a, b) -> {
            int saved = Order.compare(ranksSnap, a.component.flattenToShortString(), b.component.flattenToShortString());
            if (saved != 0) return saved;
            int fa = favourites.indexOf(a.pkg), fb = favourites.indexOf(b.pkg);
            if (fa >= 0 || fb >= 0) {
                if (fa < 0) return 1;
                if (fb < 0) return -1;
                return Integer.compare(fa, fb);
            }
            boolean ca = a.kind == Entry.CARD, cb = b.kind == Entry.CARD;
            if (ca != cb) return ca ? -1 : 1;
            return a.label.compareToIgnoreCase(b.label);
        });
        int totalCandidates = fresh.size() + (skipFallbackLabels ? fallbackUniquePkgs.size() : 0);
        if (lockToDock && fresh.size() > dockSize) fresh.subList(dockSize, fresh.size()).clear();
        for (Entry entry : fresh) {
            ResolveInfo ri = source.get(entry);
            String artKey = entry.component.flattenToShortString() + (uniformTiles ? "|u" : "|b");
            String bundledName = appBanners.get(entry.pkg);
            if (bundledName != null && !(uniformTiles && entry.kind != Entry.CARD)) {
                entry.banner = bundledBanner(bundledName);
            }
            CachedArt cached = entry.banner == null ? cache.get(artKey) : null;
            if (cached != null) {
                entry.banner = cloneDrawable(cached.banner, res);
                entry.icon = cloneDrawable(cached.icon, res);
            } else {
                if (entry.banner == null && !(uniformTiles && entry.kind != Entry.CARD)) {
                    entry.banner = loadBanner(pm, ri);
                }
                if (entry.banner == null) entry.icon = ri.loadIcon(pm);
                if (bundledName == null) {
                    int bytes = drawableBytes(entry.banner) + drawableBytes(entry.icon);
                    cache.put(artKey, new CachedArt(rawLabels.get(entry), entry.banner, entry.icon, bytes));
                    // Hand a fresh clone to the entry so cache keeps its own immutable template.
                    entry.banner = cloneDrawable(entry.banner, res);
                    entry.icon = cloneDrawable(entry.icon, res);
                }
            }
        }
        if (showHomeSettings
                && pm.resolveActivity(new Intent(Settings.ACTION_HOME_SETTINGS), 0) != null) {
            fresh.add(new Entry(Entry.HOME_SETTINGS, ctx.getString(R.string.home_settings),
                    new ComponentName(ctx, HomeSettingsActivity.class), null,
                    ctx.getDrawable(R.drawable.ic_home_settings), null, 0));
        }
        int newDocked, newEmptySlots;
        if (lockToDock) {
            newDocked = Math.min(fresh.size(), dockSize);
            newEmptySlots = 0;
        } else {
            newDocked = 0;
            while (newDocked < fresh.size() && isDocked(fresh.get(newDocked), ranksSnap, dockedSnap)) newDocked++;
            newEmptySlots = dockRow && !reorderingSnap ? DockSlots.empty(newDocked, dockSize, fresh.size(), fillDock) : 0;
            for (int i = 0; i < newEmptySlots; i++) {
                fresh.add(newDocked + i, new Entry(Entry.EMPTY, "", new ComponentName(ctx, "empty-dock-slot-" + i),
                        null, null, null, 0));
            }
        }
        return new Prepared(fresh, tvPackages, totalCandidates, newDocked, newEmptySlots);
    }

    private static List<ResolveInfo> concat(List<ResolveInfo> a, List<ResolveInfo> b) {
        if (b.isEmpty()) return a;
        List<ResolveInfo> out = new ArrayList<>(a.size() + b.size());
        out.addAll(a);
        out.addAll(b);
        return out;
    }

    /** Applies a {@link Prepared} tile list on the main thread, preserving a matching seeded dock prefix without flicker. */
    void apply(Prepared p) {
        leanbackPackages = p.leanbackPackages;
        candidateCount = p.candidateCount;
        docked = p.docked;
        emptySlots = p.emptySlots;
        if (lockToDock) sharedDockEntries = new ArrayList<>(p.items);
        // If AppLibraryActivity seeded the exact dock prefix on Frame 0, append only the rows below it so
        // the animating dock row isn't rebound or flashed mid-entrance.
        if (!lockToDock && !items.isEmpty() && p.items.size() >= items.size() && samePrefix(items, p.items)) {
            int oldSize = items.size();
            if (p.items.size() > oldSize) {
                items.addAll(p.items.subList(oldSize, p.items.size()));
                notifyItemRangeInserted(oldSize, p.items.size() - oldSize);
            }
            return;
        }
        items.clear();
        items.addAll(p.items);
        notifyDataSetChanged();
    }

    private static boolean samePrefix(List<Entry> prefix, List<Entry> full) {
        for (int i = 0; i < prefix.size(); i++) {
            Entry a = prefix.get(i), b = full.get(i);
            if (a.kind != b.kind || !a.component.equals(b.component) || !a.label.equals(b.label)) return false;
        }
        return true;
    }

    /** How many apps there were before the dock took its dockSize (see reload). */
    private int candidateCount;

    /** Home only: there are more apps than the dock holds, so the apps grid below it has something to show. */
    boolean hasMoreAppsThanDock() {
        return lockToDock && candidateCount > dockSize;
    }

    /** A banner_* drawable bundled with the launcher, or null for none or a name that is not one. */
    private Drawable bundledBanner(String name) {
        if (name == null || !name.startsWith("banner_")) return null;
        int id = ctx.getResources().getIdentifier(name, "drawable", ctx.getPackageName());
        return id != 0 ? ctx.getDrawable(id) : null;
    }

    private Drawable loadBanner(PackageManager pm, ResolveInfo ri) {
        int id = ri.activityInfo.banner;
        if (id == 0) id = ri.activityInfo.applicationInfo.banner;
        float screenDensity = ctx.getResources().getDisplayMetrics().density;
        int maxW = Math.max(240, Math.round(DESIGN_W_DP * FOCUS_SCALE * screenDensity));
        int maxH = Math.max(144, Math.round(maxW * DESIGN_H_DP / DESIGN_W_DP));
        Drawable banner = null;
        if (id != 0) {
            try {
                Resources resources = pm.getResourcesForApplication(ri.activityInfo.applicationInfo);
                // Keep at least xhdpi detail rather than downsampling artwork before the focus zoom.
                int density = Math.max(DisplayMetrics.DENSITY_XHIGH, ctx.getResources().getDisplayMetrics().densityDpi);
                banner = decodeSampledBanner(resources, id, density, maxW, maxH);
                if (banner == null) banner = resources.getDrawableForDensity(id, density, null);
            } catch (PackageManager.NameNotFoundException | Resources.NotFoundException ignored) {
            }
        }
        if (banner == null) banner = ri.activityInfo.loadBanner(pm);
        // A square "banner" counts as none: the tile shows the app's icon and name instead of a blur.
        if (banner == null || !isBannerShaped(banner.getIntrinsicWidth(), banner.getIntrinsicHeight())) return null;
        return downsampleBannerDrawable(banner, maxW, maxH);
    }

    /** Decodes oversized raster banners (e.g. 1280x720 / 1920x1080 PNG/WebP) directly with inSampleSize so low-RAM
     *  TVs never allocate a multi-megabyte bitmap just to show a ~300px tile. Returns null for XML/9-patch/normal sizes. */
    private Drawable decodeSampledBanner(Resources resources, int id, int density, int maxW, int maxH) {
        try {
            TypedValue tv = new TypedValue();
            resources.getValueForDensity(id, density, tv, true);
            CharSequence s = tv.string;
            if (s == null) return null;
            String path = s.toString().toLowerCase(java.util.Locale.ROOT);
            boolean raster = (path.endsWith(".png") && !path.endsWith(".9.png"))
                    || path.endsWith(".jpg") || path.endsWith(".jpeg") || path.endsWith(".webp");
            if (!raster) return null;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            try (java.io.InputStream in = resources.openRawResource(id, tv)) {
                BitmapFactory.decodeStream(in, null, opts);
            }
            int w = opts.outWidth, h = opts.outHeight;
            if (w <= 0 || h <= 0) return null;
            if (!isBannerShaped(w, h)) return null;
            int sample = 1;
            while (w / (sample * 2) >= maxW && h / (sample * 2) >= maxH) sample *= 2;
            if (sample <= 1) return null;   // normal size: let getDrawableForDensity handle it
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            Bitmap bmp;
            try (java.io.InputStream in = resources.openRawResource(id, tv)) {
                bmp = BitmapFactory.decodeStream(in, null, opts);
            }
            return bmp != null ? new BitmapDrawable(ctx.getResources(), bmp) : null;
        } catch (Exception | OutOfMemoryError ignored) {
            return null;
        }
    }

    /** Scales down a BitmapDrawable whose bitmap is still significantly larger than the zoomed tile size. */
    private Drawable downsampleBannerDrawable(Drawable banner, int maxW, int maxH) {
        if (!(banner instanceof BitmapDrawable)) return banner;
        Bitmap bmp = ((BitmapDrawable) banner).getBitmap();
        if (bmp == null || bmp.isRecycled()) return banner;
        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w <= maxW * 1.25f && h <= maxH * 1.25f) return banner;
        float scale = Math.min((float) maxW / w, (float) maxH / h);
        int tw = Math.max(1, Math.round(w * scale)), th = Math.max(1, Math.round(h * scale));
        try {
            Bitmap scaled = Bitmap.createScaledBitmap(bmp, tw, th, true);
            return new BitmapDrawable(ctx.getResources(), scaled);
        } catch (OutOfMemoryError ignored) {
            return banner;
        }
    }

    /**
     * Some apps declare a small square image as their banner (Rockchip's Media Center ships a 64 px one). Cropped
     * over a 16:9 tile it is a blur. A drawable with no intrinsic size (a colour, a shape) still fills the tile.
     */
    static boolean isBannerShaped(int width, int height) {
        return width <= 0 || height <= 0 || width >= height * 1.4f;
    }

    /** Lets go of every tile and its artwork (Home is in the background and memory is short). */
    void clear() {
        items.clear();
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        if (viewType == 1) {
            View row = LayoutInflater.from(ctx).inflate(R.layout.row_app_library, parent, false);
            View button = row.findViewById(R.id.btnLibrary);
            button.setOnClickListener(v -> listener.onLibraryRequested());
            button.setOnFocusChangeListener((v, focused) -> { if (focused) listener.onLibraryFocused(); });
            button.setOnKeyListener((v, key, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (key == KeyEvent.KEYCODE_DPAD_UP) listener.onLibraryUp();
                return key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN
                        || key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT;
            });
            return new RecyclerView.ViewHolder(row) { };
        }
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_app, parent, false);
        float density = parent.getResources().getDisplayMetrics().density;
        int width = parent.getWidth() > 0 ? parent.getWidth() : parent.getMeasuredWidth();
        int inner = width - parent.getPaddingLeft() - parent.getPaddingRight();
        int w = tileWidthPx(inner, dockSize, density), h = tileHeightPx(w);
        View card = v.findViewById(R.id.card);
        ViewGroup.LayoutParams cardLp = card.getLayoutParams();
        cardLp.width = w;
        cardLp.height = h;
        card.setLayoutParams(cardLp);
        View name = v.findViewById(R.id.name);
        ViewGroup.MarginLayoutParams nameLp = (ViewGroup.MarginLayoutParams) name.getLayoutParams();
        nameLp.width = w;
        nameLp.topMargin = h + Math.round((dockRow ? 7 : 4) * density);
        if (!dockRow) {
            // Compact spacing (COMPACT_ITEM_EXTRA_DP): 4dp item padding and a 20dp name instead of 8dp and 22dp.
            nameLp.height = Math.round(20 * density);
            int pad = Math.round(4 * density);
            v.setPadding(v.getPaddingLeft(), pad, v.getPaddingRight(), pad);
        }
        name.setLayoutParams(nameLp);
        // A sideways row would stretch a match_parent item across the whole screen: give it a grid column's width.
        if (singleRow) v.getLayoutParams().width = inner / dockSize;
        if (uniformTiles) {
            // tvOS-style tile: a large centred mark, no caption inside the card.
            View icon = v.findViewById(R.id.icon);
            FrameLayout.LayoutParams iconLp = (FrameLayout.LayoutParams) icon.getLayoutParams();
            iconLp.width = iconLp.height = Math.round(h * ICON_SHARE);
            iconLp.bottomMargin = 0;
            icon.setLayoutParams(iconLp);
        }
        return new Holder(v, listener, animations, reducedMotion, restNameAlpha, focusOvershoot, plainRim, strokeOnlyRim);
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        if (isLibraryAt(position)) return;
        Holder h = (Holder) holder;
        Entry e = items.get(position);
        if (e.kind == Entry.EMPTY) {
            // A free dock slot keeps its place in the row and the band, but shows nothing and takes no focus.
            h.card.setVisibility(View.INVISIBLE);
            h.card.setFocusable(false);
            h.name.setVisibility(View.INVISIBLE);
            h.banner.setImageDrawable(null);
            h.icon.setImageDrawable(null);
            h.card.setOnClickListener(null);
            h.card.setOnLongClickListener(null);
            return;
        }
        h.card.setVisibility(View.VISIBLE);
        h.card.setFocusable(true);
        h.card.setElevation(tileShadow ? 12f * h.density : 0f);
        h.name.setText(e.name);
        // The dock has no labels, unless always_show_names asks for them (DockDecoration then makes room in the band).
        // In a single row every tile is the dock's kind: the big title above names it.
        boolean dockKind = dockRow && (singleRow || position < dockSize);
        h.name.setVisibility(dockKind && restNameAlpha == 0f ? View.INVISIBLE : View.VISIBLE);
        boolean focused = h.card.isFocused();   // a rebind after reload() can hit the focused tile
        h.name.setAlpha(focused ? 1f : restNameAlpha);
        h.card.setScaleX(focused ? focusScale() : REST_SCALE);
        h.card.setScaleY(focused ? focusScale() : REST_SCALE);
        h.card.setTranslationY(0f);
        h.card.setTranslationZ(0f);
        h.banner.setScaleX(1f);
        h.banner.setScaleY(1f);
        // A fully opaque banner covers the whole card (centerCrop), so the card's own fill under it is drawn for
        // nothing on every frame; keep it under banners with transparent parts and under icon tiles.
        h.card.setBackground(e.banner != null && e.banner.getOpacity() == PixelFormat.OPAQUE ? null : h.cardBackground);
        if (uniformTiles && e.banner == null) {
            if (e.backdrop == null) e.backdrop = backdrop(e.icon, ambientColorAt(position));
            h.card.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, e.backdrop));
        }
        if (e.banner != null) {
            h.banner.setImageDrawable(e.banner);
            h.banner.setVisibility(View.VISIBLE);
            h.icon.setVisibility(View.GONE);
            h.label.setVisibility(View.GONE);
        } else {
            h.banner.setImageDrawable(null);
            h.banner.setVisibility(View.GONE);
            h.icon.setImageDrawable(e.icon);
            h.icon.setVisibility(View.VISIBLE);
            h.label.setText(e.label);
            h.label.setVisibility(uniformTiles ? View.GONE : View.VISIBLE);
        }
        h.card.setOnClickListener(v -> launch(e, v));
        h.card.setOnLongClickListener(v -> {
            if (tileMenu) {
                int pos = h.getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION) listener.onTileLongPress(pos, v);
                return true;
            }
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + e.pkg));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                ctx.startActivity(i);
            } catch (ActivityNotFoundException ignored) {
            }
            return true;
        });
    }

    /** Opens the tile's activity by explicit component, with no extras: a card can name nothing else. */
    private void launch(Entry e, View from) {
        if (e.kind == Entry.HOME_SETTINGS) {
            ctx.startActivity(new Intent(ctx, HomeSettingsActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        Intent i = new Intent(Intent.ACTION_MAIN)
                .setComponent(e.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        // TV apps launch with the same leanback intent as from the stock launcher or the remote, so an app
        // already running resumes instead of restarting; only phone apps added from the library use plain MAIN.
        if (leanbackPackages.contains(e.pkg)) i.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        String action = launchActions.get(e.pkg);
        if (action != null) {
            // NEW_TASK only: with RESET_TASK_IF_NEEDED, Android just brings a running task of the app to the front
            // ("Activity not started"), so the screen never opens while the app is up, e.g. MagentaTV's boot-time task.
            Intent byAction = new Intent(action).setPackage(e.pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (ctx.getPackageManager().resolveActivity(byAction, 0) != null) i = byAction;
        }
        try {
            // tvOS-style: the app's window grows out of the tile (the system plays it; needs no permission).
            android.os.Bundle options = null;
            if (animations && !reducedMotion && from != null && from.getWidth() > 0) {
                options = android.app.ActivityOptions.makeScaleUpAnimation(from, 0, 0, from.getWidth(), from.getHeight()).toBundle();
                returnPkg = e.pkg;
            }
            ctx.startActivity(i, options);
            if (cinematic) LastOpened.record(ctx, e.pkg);
        } catch (Exception ex) {
            Toast.makeText(ctx, ctx.getString(R.string.cant_open, e.label), Toast.LENGTH_SHORT).show();
        }
    }

    /** The package whose tile was launched last (with the grow-out animation), for {@link #playReturn}. */
    private String returnPkg;

    /** Back on Home after an app: that tile's picture settles in, a short ease from a little smaller. The system
     *  cannot shrink another app's window back into a tile, so this is the return half of the effect. */
    void playReturn(RecyclerView list) {
        String pkg = returnPkg;
        returnPkg = null;
        if (pkg == null || !animations || reducedMotion) return;
        for (int p = 0; p < items.size(); p++) {
            if (!items.get(p).pkg.equals(pkg)) continue;
            RecyclerView.ViewHolder vh = list.findViewHolderForAdapterPosition(p);
            if (!(vh instanceof Holder)) return;
            Holder h = (Holder) vh;
            for (View part : new View[]{h.icon, h.banner, h.label}) {
                if (part.getVisibility() != View.VISIBLE) continue;
                part.setScaleX(0.84f);
                part.setScaleY(0.84f);
                part.setAlpha(0.55f);
                part.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(340)
                        .setInterpolator(new DecelerateInterpolator(1.6f)).start();
            }
            return;
        }
    }

    @Override
    public int getItemCount() {
        return items.size() + (showLibrary ? 1 : 0);
    }

    int appCount() { return items.size(); }

    boolean isLibraryAt(int position) { return showLibrary && position == items.size(); }

    @Override public int getItemViewType(int position) { return isLibraryAt(position) ? 1 : 0; }

    boolean containsPackage(String pkg) {
        for (Entry entry : items) if (entry.pkg.equals(pkg)) return true;
        return false;
    }

    @Override
    public long getItemId(int position) {
        return isLibraryAt(position) ? Long.MIN_VALUE : items.get(position).component.flattenToShortString().hashCode();
    }

    /** Uses this saved order and dock size from the next reload() (Order.ranks, Order.docked). */
    void setSavedOrder(Map<String, Integer> ranks, int docked) {
        savedRanks = ranks;
        savedDocked = docked;
    }

    /**
     * A tile in the dock: one of the first savedDocked tiles of the saved order when one was recorded, so an app
     * the owner moved into the dock stays there (#499); else a dock_apps entry.
     */
    private boolean isDocked(Entry e, Map<String, Integer> ranks, int dockedCount) {
        if (dockedCount < 0) return favourites.contains(e.pkg);
        Integer rank = ranks.get(e.component.flattenToShortString());
        return rank != null && rank < dockedCount;
    }

    /** Reorder mode on or off; takes effect at the next reload() (empty dock slots are left out while on). */
    void setReordering(boolean on) {
        reordering = on;
    }

    boolean hasEmptySlots() {
        return emptySlots > 0;
    }

    /** Tiles that can be moved: everything but the "Default home" tile, which always stays last. */
    int movableCount() {
        int n = items.size();
        return n > 0 && items.get(n - 1).kind == Entry.HOME_SETTINGS ? n - 1 : n;
    }

    /** Keys of the movable tiles in their current order, for Order (empty dock slots are not tiles). */
    List<String> movableKeys() {
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < movableCount(); i++) {
            Entry e = items.get(i);
            if (e.kind != Entry.EMPTY) keys.add(e.component.flattenToShortString());
        }
        return keys;
    }

    /** Moves one tile; the others shift by one. Stable ids keep the moved tile's view (and its focus). */
    void move(int from, int to) {
        if (from == to || from < 0 || to < 0 || from >= movableCount() || to >= movableCount()) return;
        items.add(to, items.remove(from));
        notifyItemMoved(from, to);
        // The dock row hides names by position: rebind the tiles whose side of the dock edge changed.
        if (from < dockSize || to < dockSize) {
            int lo = Math.min(from, to), hi = Math.max(from, to);
            notifyItemRangeChanged(lo, hi - lo + 1);
        }
    }

    /** Stable key for the app at a position (its component), or null. */
    String keyAt(int position) {
        return position >= 0 && position < items.size() ? items.get(position).component.flattenToShortString() : null;
    }

    /** Position of the app with this key, or -1 when it is gone. */
    int positionOf(String key) {
        if (key == null) return -1;
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).component.flattenToShortString().equals(key)) return i;
        }
        return -1;
    }

    /** Dock slots that hold an app: the whole dock unless some slots are empty. */
    int dockFilled() {
        return emptySlots > 0 ? docked : dockSize;
    }

    /** A position focus can land on: an empty dock slot gives the last dock app. */
    int focusablePosition(int position) {
        return DockSlots.focusable(position, docked, emptySlots);
    }

    String labelAt(int position) {
        return position >= 0 && position < items.size() ? items.get(position).label : "";
    }

    String packageAt(int position) {
        return position >= 0 && position < items.size() ? items.get(position).pkg : null;
    }

    /** The tile's artwork, its banner or else its icon, for the cinematic shelf's backdrop (HeroArt). */
    Drawable artworkAt(int position) {
        if (position < 0 || position >= items.size()) return null;
        Entry e = items.get(position);
        return e.banner != null ? e.banner : e.icon;
    }

    /** A focused tile's own scale: with animations off there is no zoom, so this is REST_SCALE too — every
     *  glow-sizing call site (MainActivity, AppLibraryActivity) reads this one value, not FOCUS_SCALE directly. */
    float focusScale() {
        return !animations ? REST_SCALE : FOCUS_SCALE;
    }

    /** A vivid colour sampled from the app's banner (or icon), cached per entry; a card's accent when it set one. */
    int ambientColorAt(int position) {
        if (position < 0 || position >= items.size()) return 0xFF444444;
        Entry e = items.get(position);
        if (e.ambient == 0) {
            e.ambient = uniformTiles && e.banner == null ? dominantColor(e.icon) : vividColor(e.banner != null ? e.banner : e.icon);
        }
        return e.ambient;
    }

    /** Share of the tile height the icon takes in uniform_tiles mode (onCreateViewHolder). */
    private static final float ICON_SHARE = 0.62f;

    /**
     * The colour covering most of an icon, for a card that should read as that app: a small saturated badge
     * (a red "new" corner on a blue icon) must not win, as it can with {@link #vividColor}. Grey if none.
     */
    private static int dominantColor(Drawable live) {
        if (live == null) return 0xFF6E6E73;
        Drawable d = live.getConstantState() != null ? live.getConstantState().newDrawable().mutate() : live;
        Rect saved = new Rect(d.getBounds());
        int n = 24;
        Bitmap bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        d.setBounds(0, 0, n, n);
        d.draw(new Canvas(bmp));
        d.setBounds(saved);
        float[] weight = new float[12];
        float[][] sum = new float[12][3];
        float[] hsv = new float[3];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                int p = bmp.getPixel(x, y);
                if (Color.alpha(p) < 128) continue;
                Color.colorToHSV(p, hsv);
                if (hsv[1] < 0.3f || hsv[2] < 0.25f) continue;   // white, grey and black carry no hue
                int bin = (int) (hsv[0] / 30f) % 12;
                float w = hsv[1] * hsv[2];
                weight[bin] += w;
                sum[bin][0] += Color.red(p) * w;
                sum[bin][1] += Color.green(p) * w;
                sum[bin][2] += Color.blue(p) * w;
            }
        }
        bmp.recycle();
        int best = 0;
        for (int i = 1; i < 12; i++) if (weight[i] > weight[best]) best = i;
        if (weight[best] < n * n * 0.03f) return 0xFF6E6E73;   // a monochrome icon, like a grey gear
        float w = weight[best];
        return Color.rgb((int) (sum[best][0] / w), (int) (sum[best][1] / w), (int) (sum[best][2] / w));
    }

    /**
     * The uniform tile's fill. Where the icon sits on a flat colour of its own (a white or coloured rounded
     * square), the card takes that colour, so the mark reads as filling the tile as on tvOS. Otherwise a
     * gradient of the icon's main colour, deepened so the mark stands out. The card clips the corners.
     */
    private static int[] backdrop(Drawable live, int fallback) {
        int[] plate = iconPlate(live);
        if (plate != null) return plate;
        float[] hsv = new float[3];
        Color.colorToHSV(fallback, hsv);
        // Yellow darkened turns olive: lean it to amber instead.
        if (hsv[0] > 42f && hsv[0] < 70f && hsv[1] > 0.3f) hsv[0] = 36f;
        hsv[2] = Math.min(hsv[2], 0.62f);
        int top = Color.HSVToColor(hsv);
        hsv[2] *= 0.6f;
        return new int[]{top, Color.HSVToColor(hsv)};
    }

    /**
     * The plate an icon's artwork sits on (a flat or vertically graded rounded square), carried out to the
     * card's top and bottom edges so the mark reads as filling the tile; null when the icon has no
     * opaque plate (a bare mark on transparency).
     */
    private static int[] iconPlate(Drawable live) {
        if (live == null) return null;
        Drawable d = live.getConstantState() != null ? live.getConstantState().newDrawable().mutate() : live;
        Rect saved = new Rect(d.getBounds());
        int n = 48;
        Bitmap bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        d.setBounds(0, 0, n, n);
        d.draw(new Canvas(bmp));
        d.setBounds(saved);
        // Just inside a rounded square's corners; one side may go a step further in, past a corner badge.
        // An icon padded on both sides is a small plate in the middle, which no fill would meet.
        int a = plateColor(bmp, 7, n), b = plateColor(bmp, n - 8, n);
        int topRow = 7, bottomRow = n - 8;
        if (a == 0 && b != 0) a = plateColor(bmp, topRow = 10, n);
        else if (b == 0 && a != 0) b = plateColor(bmp, bottomRow = n - 11, n);
        bmp.recycle();
        if (a == 0 || b == 0) return null;
        // The sampled rows sit at these heights of the tile; extend the line through them to its edges. A row
        // taken further in sits on artwork-side plate, so its slope is less certain: cap how far it reaches.
        float margin = (1f - ICON_SHARE) / 2f;
        float yA = margin + ICON_SHARE * topRow / n, yB = margin + ICON_SHARE * bottomRow / n;
        float t0 = -yA / (yB - yA), t1 = (1f - yA) / (yB - yA);
        if (topRow != 7 || bottomRow != n - 8) {
            t0 = Math.max(-0.35f, t0);
            t1 = Math.min(1.35f, t1);
        }
        return new int[]{mix(a, b, t0), mix(a, b, t1)};
    }

    /** {@link #plateColor(int[])} of row y, between the same insets as the row's distance from the edge. */
    private static int plateColor(Bitmap bmp, int y, int n) {
        int inset = Math.min(y, n - 1 - y);
        int[] row = new int[n - 2 * inset];
        bmp.getPixels(row, 0, row.length, inset, y, row.length, 1);
        return plateColor(row);
    }

    /** The colour most of a row shares, ignoring artwork that crosses it; 0 if the row is not mostly plate. */
    private static int plateColor(int[] row) {
        int[] r = new int[row.length], g = new int[row.length], b = new int[row.length];
        int opaque = 0;
        for (int p : row) {
            if (Color.alpha(p) < 240) continue;
            r[opaque] = Color.red(p);
            g[opaque] = Color.green(p);
            b[opaque] = Color.blue(p);
            opaque++;
        }
        if (opaque < row.length * 0.9f) return 0;
        int mr = median(r, opaque), mg = median(g, opaque), mb = median(b, opaque);
        long sr = 0, sg = 0, sb = 0;
        int close = 0;
        for (int i = 0; i < opaque; i++) {
            if (Math.abs(r[i] - mr) + Math.abs(g[i] - mg) + Math.abs(b[i] - mb) >= 48) continue;
            sr += r[i];
            sg += g[i];
            sb += b[i];
            close++;
        }
        if (close < row.length * 0.7f) return 0;
        return Color.rgb((int) (sr / close), (int) (sg / close), (int) (sb / close));
    }

    private static int median(int[] values, int count) {
        int[] sorted = Arrays.copyOf(values, count);
        Arrays.sort(sorted);
        return sorted[count / 2];
    }

    /** a + (b - a) * t per channel, clamped; t outside 0..1 extrapolates. */
    private static int mix(int a, int b, float t) {
        return Color.rgb(clamp(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                clamp(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                clamp(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    private static int clamp(float v) {
        return Math.max(0, Math.min(255, Math.round(v)));
    }

    private static int vividColor(Drawable live) {
        if (live == null) return 0xFF444444;
        // Draw a private copy: changing the bounds of the drawable an ImageView shows would blank the tile.
        Drawable d = live.getConstantState() != null ? live.getConstantState().newDrawable().mutate() : live;
        Rect saved = new Rect(d.getBounds());
        int n = 12;
        Bitmap bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        d.setBounds(0, 0, n, n);
        d.draw(c);
        d.setBounds(saved);
        int[] px = new int[n * n];
        bmp.getPixels(px, 0, n, 0, 0, n, n);
        bmp.recycle();
        float[] hsv = new float[3];
        int best = 0xFF444444;
        float bestScore = -1f;
        long r = 0, g = 0, b = 0;
        for (int p : px) {
            int pr = (p >> 16) & 0xFF, pg = (p >> 8) & 0xFF, pb = p & 0xFF;
            r += pr;
            g += pg;
            b += pb;
            int max = Math.max(pr, Math.max(pg, pb));
            int min = Math.min(pr, Math.min(pg, pb));
            float sat = max == 0 ? 0f : (max - min) / (float) max;
            float val = max / 255f;
            float score = sat * Math.min(1f, val * 1.4f);   // saturated and not too dark
            if (score > bestScore) {
                bestScore = score;
                best = p;
            }
        }
        if (bestScore < 0.25f) {   // nearly monochrome banner (e.g. white): use its average, lifted
            int avg = Color.rgb((int) (r / (n * n)), (int) (g / (n * n)), (int) (b / (n * n)));
            Color.colorToHSV(avg, hsv);
            hsv[2] = Math.max(hsv[2], 0.55f);
            return Color.HSVToColor(hsv);
        }
        Color.colorToHSV(best, hsv);
        hsv[1] = Math.min(1f, hsv[1] * 1.1f);
        hsv[2] = Math.max(0.5f, hsv[2]);
        return Color.HSVToColor(hsv);
    }

    /** Local patch: the corner radius of a tile at its layout size, in px. A focused tile (zoomed x FOCUS_SCALE)
     *  shows 46 px corners; an unfocused one (x REST_SCALE) shows 46 * REST_SCALE / FOCUS_SCALE, i.e. proportionally less. */
    /** Tile corner radius in px (Config.tileRadius, set whenever Config loads). */
    static volatile int tileRadiusPx = Config.DEFAULT_TILE_RADIUS;

    static float cornerRadius(int tileWidthPx, float density) {
        return tileRadiusPx;
    }

    /** The focused tile's edge light: a pre-baked inner glow (one shared bitmap for the grid's tile size, matching the
     *  rounded-edge falloff along a 60 degree line) under a 1dp gradient rim. Pre-baking removes BlurMaskFilter +
     *  clipPath on Android 9-12 and per-ViewHolder RuntimeShader compilation/overdraw on Android 13+, while keeping
     *  the exact same look across all Android versions. */
    private static final float RIM_DX = (float) Math.cos(Math.toRadians(60));
    private static final float RIM_DY = (float) Math.sin(Math.toRadians(60));
    private static final int[] RIM_STROKE_COLORS = {0x7AFFFFFF, 0x0DFFFFFF, 0x00FFFFFF, 0x33FFFFFF};
    private static final float[] RIM_STROKE_STOPS = {0f, 0.35f, 0.75f, 1f};

    /** Monochrome's outline: one 1dp stroke in GlassRim.SOLID (white, 15%), nothing else. */
    private static final class PlainRimDrawable extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF rect = new android.graphics.RectF();
        private final float density;

        PlainRimDrawable(float density) {
            this.density = density;
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeWidth(density);
            paint.setColor(GlassRim.SOLID);
        }

        @Override
        public void draw(android.graphics.Canvas canvas) {
            android.graphics.Rect b = getBounds();
            if (b.isEmpty()) return;
            float inset = density / 2f;
            rect.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset);
            float radius = Math.max(0f, cornerRadius(b.width(), density) - inset);
            canvas.drawRoundRect(rect, radius, radius, paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    private static final class RimDrawable extends android.graphics.drawable.Drawable {
        // Shared across every tile in the grid: all tiles have one layout size, so one ~135 KB bitmap serves them all.
        private static Bitmap cachedGlow;
        private static int cachedGlowW, cachedGlowH, cachedGlowRadiusKey, cachedGlowDensityKey;

        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint glowPaint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
        private final android.graphics.RectF rect = new android.graphics.RectF();
        private final float stroke;
        private final float density;
        private final boolean strokeOnly;
        private int shaderL = Integer.MIN_VALUE, shaderT, shaderR, shaderB;

        RimDrawable(float density, boolean strokeOnly) {
            this.density = density;
            this.strokeOnly = strokeOnly;
            stroke = 1f * density;
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeWidth(stroke);
        }

        private static Bitmap glowBitmap(int w, int h, float radius, float density) {
            if (w <= 0 || h <= 0) return null;
            int radKey = Math.round(radius * 10f);
            int densKey = Math.round(density * 100f);
            if (cachedGlow != null && !cachedGlow.isRecycled() && cachedGlowW == w && cachedGlowH == h
                    && cachedGlowRadiusKey == radKey && cachedGlowDensityKey == densKey) {
                return cachedGlow;
            }
            float halfW = w * 0.5f, halfH = h * 0.5f;
            float rad = Math.max(0f, Math.min(radius, Math.min(halfW, halfH)));
            float depth = 6f * density;
            if (depth <= 0f) return null;
            float reach = w * Math.abs(RIM_DX) + h * Math.abs(RIM_DY);
            if (reach <= 0f) return null;
            float invReachHalf = 0.5f / reach;
            float innerX = halfW - rad, innerY = halfH - rad;
            int[] pixels = new int[w * h];
            for (int y = 0; y < h; y++) {
                float py = y + 0.5f - halfH;
                float ay = Math.abs(py);
                float qy = ay - innerY;
                float my = Math.max(qy, 0f);
                float my2 = my * my;
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    float px = x + 0.5f - halfW;
                    float ax = Math.abs(px);
                    float qx = ax - innerX;
                    float d;
                    if (qx <= 0f && qy <= 0f) {
                        d = rad - Math.max(qx, qy);
                    } else {
                        float mx = Math.max(qx, 0f);
                        d = (mx == 0f || my == 0f) ? rad - (mx + my) : rad - (float) Math.sqrt(mx * mx + my2);
                    }
                    if (d < 0f || d >= depth) continue;
                    float t = 1f - d / depth;
                    float glow = t * t;
                    float g = (px * RIM_DX + py * RIM_DY) * invReachHalf + 0.5f;
                    if (g < 0f) g = 0f;
                    else if (g > 1f) g = 1f;
                    float a = g < 0.35f ? 0.40f + (0.10f - 0.40f) * (g / 0.35f)
                            : g < 0.75f ? 0.10f * (1f - (g - 0.35f) / 0.40f)
                            : 0.20f * ((g - 0.75f) / 0.25f);
                    int alpha = Math.round(glow * a * 255f);
                    if (alpha > 0) pixels[row + x] = (Math.min(255, alpha) << 24) | 0x00FFFFFF;
                }
            }
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.setPixels(pixels, 0, w, 0, 0, w, h);
            cachedGlow = bmp;
            cachedGlowW = w;
            cachedGlowH = h;
            cachedGlowRadiusKey = radKey;
            cachedGlowDensityKey = densKey;
            return bmp;
        }

        @Override
        public void draw(android.graphics.Canvas canvas) {
            android.graphics.Rect b = getBounds();
            if (b.isEmpty()) return;
            float radius = cornerRadius(b.width(), 1f);
            if (!strokeOnly) {
                Bitmap glow = glowBitmap(b.width(), b.height(), radius, density);
                if (glow != null) canvas.drawBitmap(glow, b.left, b.top, glowPaint);
            }
            if (b.left != shaderL || b.top != shaderT || b.right != shaderR || b.bottom != shaderB) {
                float cx = b.exactCenterX(), cy = b.exactCenterY();
                float reach = (b.width() * Math.abs(RIM_DX) + b.height() * Math.abs(RIM_DY)) / 2f;
                paint.setShader(new android.graphics.LinearGradient(
                        cx - RIM_DX * reach, cy - RIM_DY * reach, cx + RIM_DX * reach, cy + RIM_DY * reach,
                        RIM_STROKE_COLORS, RIM_STROKE_STOPS, android.graphics.Shader.TileMode.CLAMP));
                shaderL = b.left;
                shaderT = b.top;
                shaderR = b.right;
                shaderB = b.bottom;
            }
            float half = stroke / 2f;
            rect.set(b.left + half, b.top + half, b.right - half, b.bottom - half);
            float r = Math.max(0f, radius - half);
            canvas.drawRoundRect(rect, r, r, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); glowPaint.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter filter) { paint.setColorFilter(filter); glowPaint.setColorFilter(filter); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    static final class Holder extends RecyclerView.ViewHolder {
        private static final DecelerateInterpolator DECEL_REDUCED = new DecelerateInterpolator();
        private static final DecelerateInterpolator DECEL_FOCUS = new DecelerateInterpolator(1.5f);
        private static final OvershootInterpolator OVERSHOOT_FOCUS = new OvershootInterpolator(1.6f);
        private static final OvershootInterpolator OVERSHOOT_UNFOCUS = new OvershootInterpolator(0f);

        final View card;
        /** item_app.xml's tile_bg: the dark card behind an icon tile, or behind a banner that has transparent parts. */
        final Drawable cardBackground;
        final ImageView banner;
        final ImageView icon;
        final TextView label;
        final TextView name;
        final float density;
        final boolean animations;
        final boolean reducedMotion;
        /** Alpha of the name while the tile is not focused (always_show_names). */
        final float restNameAlpha;
        final boolean overshoot;

        Holder(View v, TileListener listener, boolean animations,
               boolean reducedMotion, float restNameAlpha, boolean overshoot, boolean plainRim, boolean strokeOnlyRim) {
            super(v);
            card = v.findViewById(R.id.card);
            cardBackground = card.getBackground();
            banner = v.findViewById(R.id.banner);
            icon = v.findViewById(R.id.icon);
            label = v.findViewById(R.id.label);
            name = v.findViewById(R.id.name);
            this.animations = animations;
            this.reducedMotion = reducedMotion;
            this.restNameAlpha = restNameAlpha;
            this.overshoot = overshoot;

            final float density = v.getResources().getDisplayMetrics().density;
            this.density = density;
            card.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    // 16dp at the design width, scaled down with the tile so small tiles keep the same shape.
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), cornerRadius(view.getWidth(), density));
                }
            });
            card.setClipToOutline(true);
            // tvOS-style rim on the focused tile: a thin stroke whose light fades down the tile.
            android.graphics.drawable.StateListDrawable rim = new android.graphics.drawable.StateListDrawable();
            rim.addState(new int[]{android.R.attr.state_focused}, plainRim ? new PlainRimDrawable(density) : new RimDrawable(density, strokeOnlyRim));
            rim.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(0));
            if (Config.tileOutline(v.getContext())) card.setForeground(rim);   // Launcher settings, "App outline"
            // Local patch: AppLibraryActivity's drop shadow (tileShadow, see onBindViewHolder) read as too
            // strong/hard-edged against its light wallpaper+wash background at the system's default shadow
            // colour — a lighter, more diffuse shadow colour instead, elevation unchanged. No effect on Home
            // (elevation stays 0 there), and harmless pre-API 28 (just keeps the system default colour).
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                card.setOutlineAmbientShadowColor(0x62000000);
                card.setOutlineSpotShadowColor(0x7E000000);
            }

            card.setOnKeyListener((view, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode != KeyEvent.KEYCODE_DPAD_UP && keyCode != KeyEvent.KEYCODE_DPAD_DOWN
                        && keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                int pos = getBindingAdapterPosition();
                return listener != null && pos != RecyclerView.NO_POSITION && listener.onTileVerticalKey(pos, keyCode);
            });

            card.setOnFocusChangeListener((view, focused) -> {
                view.animate().cancel();
                banner.animate().cancel();
                boolean showName = name.getVisibility() == View.VISIBLE;
                if (showName) name.animate().cancel();
                float s = focused ? FOCUS_SCALE : REST_SCALE;   // with animations off the zoom is the same, just instant
                if (!animations) {
                    view.setScaleX(s);
                    view.setScaleY(s);
                    view.setTranslationY(0f);
                    view.setTranslationZ(0f);
                    banner.setScaleX(1f);
                    banner.setScaleY(1f);
                    if (showName) {
                        name.setAlpha(focused ? 1f : restNameAlpha);
                        name.setTranslationY(focused ? density * 4f : -density * 6f);   // where the animated slide ends
                    }
                } else if (reducedMotion) {
                    // A short zoom with no hardware layer: building a layer for so short an animation costs more
                    // frames than it saves. The name just appears instead of fading.
                    view.animate().scaleX(s).scaleY(s)
                            .translationY(0f)
                            .translationZ(0f)
                            .setDuration(focused ? Motion.REDUCED_MS : 60)
                            .setInterpolator(DECEL_REDUCED)
                            .start();
                    if (showName) {
                        name.setAlpha(focused ? 1f : restNameAlpha);
                        // Same place as the full motion's slide ends: the layout's -6dp is only its starting point, and
                        // left there the name overlaps the zoomed tile.
                        // Only on focus: snapping it back to -6dp while it fades out would jump it up over the tile.
                        if (focused) name.setTranslationY(density * 4f);
                    }
                } else {
                    view.animate().scaleX(s).scaleY(s)
                            .translationY(0f)
                            .translationZ(0f)
                            .setDuration(focused ? 260 : 180)
                            .setInterpolator(focused && !overshoot ? DECEL_FOCUS
                                    : focused ? OVERSHOOT_FOCUS : OVERSHOOT_UNFOCUS)
                            .start();   // no withLayer(): two hardware layers per key press cost more than they save (perf plan #7)
                    if (showName) {
                        name.animate().alpha(focused ? 1f : restNameAlpha)
                                .translationY(focused ? density * 4f : -density * 6f)
                                .setDuration(220).start();
                    }
                }
                int pos = getBindingAdapterPosition();
                if (focused && listener != null && pos != RecyclerView.NO_POSITION) {
                    listener.onTileFocused(pos, view);
                }
            });
        }
    }
}
