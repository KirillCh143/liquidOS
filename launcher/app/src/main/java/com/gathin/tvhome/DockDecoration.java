package com.gathin.tvhome;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

/** Draws the tvOS style lighter band behind the first (dock) row and adds a gap below it. */
public class DockDecoration extends RecyclerView.ItemDecoration {

    private final int dockSize;
    private final float density;
    private final Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    /** Extra band below the tiles for their names (always_show_names), in px. */
    private final float namesRoom;
    /** Light glass like the top bar's pills (config.xml dock_glass): a white tint that fades downwards. */
    private final boolean lightGlass;
    /** Padding all round the tiles equal to the gap between them (config.xml dock_even_padding). */
    private final boolean evenPadding;
    /** The band's top and bottom the glass gradient was made for; it is remade when they move. */
    private float shaderTop = Float.NaN, shaderBottom = Float.NaN;
    /** single_row: the tiles after the dock share its row, so they take the same offsets to stay level with it. */
    private final boolean singleRow;
    /** dock_band_all: in a single row, the band runs behind every app instead of the dock apps only. */
    private final boolean bandAll;
    /** Local patch: reports the band's rect each draw, so WallpaperPlayer's blur layer (see there) can be
     *  clipped to match it. Null keeps the dock exactly as before (no blur support, or it's off). */
    private final MaskListener maskListener;
    /** The "Frosted ice" backdrop's white outline (GlassRim), off by default. */
    private Paint rim;
    private final int opacity;
    /** Monochrome: 100% opacity is a solid light band. */
    private boolean solidAtFull;

    void setSolidAtFull(boolean on) {
        solidAtFull = on;
        shaderTop = Float.NaN;
    }
    private final RectF rimShaderRect = new RectF();

    private boolean rimSolid;

    /** The Monochrome backdrop's outline: GlassRim.SOLID, no gradient. */
    void setSolidRim(boolean on) {
        if (!on) return;
        rim = GlassRim.strokePaint(density);
        rim.setColor(GlassRim.SOLID);
        rimSolid = true;
    }

    void setRim(boolean on) {
        rim = on ? GlassRim.strokePaint(density) : null;
        rimShaderRect.setEmpty();
    }

    /** Local patch (see WallpaperPlayer.setDockMask): the dock band's rect and corner radius, in the
     *  RecyclerView's own coordinates, reported after every draw. */
    interface MaskListener {
        void onDockRect(float left, float top, float right, float bottom, float radius);
    }

    /**
     * @param translucent the cinematic shelf's band: the artwork and the glow show through it.
     * @param names       the dock tiles show their names, so the band reaches down over them.
     * @param opacity     the plain band's opacity in percent (dock_opacity), so a wallpaper can show through it.
     * @param lightGlass  a light frosted band like the pills, for a sky or wallpaper behind it.
     * @param evenPadding the band's padding is the gap between the tiles on all four sides (dock_even_padding).
     * @param singleRow   every app sits in the dock's row (single_row); the band covers the dock apps only, unless bandAll.
     * @param bandAll     with singleRow, the band runs behind every app in the row (dock_band_all).
     * @param maskListener local patch: told the band's rect after every draw, for the blurred wallpaper layer; null if unused.
     */
    DockDecoration(int dockSize, float density, boolean translucent, boolean names, int opacity, boolean lightGlass,
                   boolean evenPadding, boolean singleRow, boolean bandAll, MaskListener maskListener) {
        this.dockSize = dockSize;
        this.singleRow = singleRow;
        this.bandAll = singleRow && bandAll;
        this.density = density;
        this.namesRoom = names ? 22 * density : 0;
        this.lightGlass = lightGlass;
        this.opacity = opacity;
        this.evenPadding = evenPadding;
        this.maskListener = maskListener;
        band.setColor(translucent ? 0x8C121014 : (Math.round(opacity * 2.55f) << 24) | (Config.dark(Config.PART_DOCK) ? 0x000000 : 0x141416));
    }

    /** Concentric corners: the band's radius is the tiles' radius plus the band's padding around them, but never more
     *  than twice the tiles' radius, so square tiles (radius 0) give a square band instead of one rounded by the padding. */
    static float radiusPx(float tileRadiusPx, float paddingPx) {
        return tileRadiusPx + Math.min(paddingPx, tileRadiusPx);
    }

    /**
     * The band's corner radius so that it is concentric with the FOCUSED tile's corners, not the resting ones: a focused
     * tile is zoomed (AppAdapter.FOCUS_SCALE), so its corners are tileRadius * zoom, and it also reaches closer to the
     * band's edge by half of its growth. The radius is the focused corner's radius plus the gap left between the zoomed
     * tile and the band (the smaller of the side and top gaps), never more than twice the focused radius.
     *
     * @param sidePadPx   the band's padding at the sides, around the resting tile
     * @param vertPadPx   the band's padding above and below the resting tile
     */
    static float focusedRadiusPx(float tileRadiusPx, float zoom, int tileWidthPx, int tileHeightPx, float sidePadPx, float vertPadPx) {
        float focused = tileRadiusPx * zoom;
        float gapSide = sidePadPx - (zoom - 1f) * tileWidthPx / 2f;
        float gapVert = vertPadPx - (zoom - 1f) * tileHeightPx / 2f;
        float gap = Math.max(0f, Math.min(gapSide, gapVert));
        return focused + Math.min(gap, focused);
    }

    /**
     * The band's padding on every side for dock_even_padding: the gap between two dock tiles (a cell minus its tile, as
     * AppAdapter.tileWidthPx lays them out), capped by the room the grid leaves at its edges.
     */
    static float evenPaddingPx(int innerWidthPx, int columns, int tileWidthPx, float roomPx) {
        float gap = columns > 0 ? innerWidthPx / (float) columns - tileWidthPx : 0f;
        return Math.max(0f, Math.min(gap, roomPx));
    }

    @Override
    public void getItemOffsets(@NonNull Rect outRect, @NonNull View view, @NonNull RecyclerView parent,
                               @NonNull RecyclerView.State state) {
        int pos = parent.getChildAdapterPosition(view);
        if (pos >= 0 && (singleRow || pos < dockSize)) {
            outRect.top = (int) (6 * density);
            outRect.bottom = (int) (12 * density);
        }
    }

    @Override
    public void onDraw(@NonNull Canvas c, @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
        boolean any = false;
        int cardWidth = 0, cardHeight = 0;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            int pos = parent.getChildAdapterPosition(child);
            if (pos < 0 || (!bandAll && pos >= dockSize)) continue;
            RecyclerView.ViewHolder vh = parent.getChildViewHolder(child);
            View card = vh instanceof AppAdapter.Holder ? ((AppAdapter.Holder) vh).card : child.findViewById(R.id.card);
            if (card == null) continue;
            float l = child.getLeft() + card.getLeft();
            float t = child.getTop() + card.getTop() + child.getTranslationY();
            float r = l + card.getWidth();
            float b = t + card.getHeight();
            cardWidth = card.getWidth();
            cardHeight = card.getHeight();
            if (!any) {
                rect.set(l, t, r, b);
                any = true;
            } else {
                rect.union(l, t, r, b);
            }
        }
        if (!any) {
            if (maskListener != null) maskListener.onDockRect(0, 0, 0, 0, 0);
            return;
        }
        float pad = 15.55f * density;   // local patch: band height ~216px at 2x
        // The band can only draw inside the grid, and the first and last dock tiles sit 12dp in from its
        // edges: a full 14dp at the sides sliced the rounded ends flat (#454). Keep the sides inside the
        // grid; the top and bottom have room.
        // 22dp at the sides (the grid's 10dp padding makes room): a focused first or last tile grows about 7dp
        // outwards and still keeps about the band's top margin from its rounded end.
        float sidePad = 26.5f * density;   // local patch: wider band
        float side = Math.max(0f, Math.min(sidePad, Math.min(rect.left, parent.getWidth() - rect.right) - density));
        float radius = AppAdapter.cornerRadius(cardWidth, density);
        if (evenPadding) {
            // The same padding on all four sides, so the band's corners are concentric with the tiles' everywhere.
            int inner = parent.getWidth() - parent.getPaddingLeft() - parent.getPaddingRight();
            // A single row's tiles can run off the screen, so only its top limits the padding; its ends are clamped below.
            float room = (singleRow ? rect.top : Math.min(rect.top, Math.min(rect.left, parent.getWidth() - rect.right))) - density;
            float even = evenPaddingPx(inner, dockSize, cardWidth, room);
            rect.inset(-even, -pad);   // the sides are even with the gap; the height stays fixed, as before
            // 6 px more above and below are added just below; the radius follows the focused (zoomed) tile.
            radius = focusedRadiusPx(radius, AppAdapter.FOCUS_SCALE, cardWidth, cardHeight, even, pad + 6f);
        } else {
            // dock_even_padding off: the band as before, with its fixed 26 dp corners.
            rect.inset(singleRow ? -sidePad : -side, -pad);
            radius = 60f;   // local patch: 60 px (was 26dp), whatever the density
        }
        // Local patch: the band 12px taller than the tiles alone would make it, 6px top and bottom.
        rect.top -= 6f;
        rect.bottom += 6f;
        if (singleRow) {
            // Tiles past the screen's edge: the band stops at the grid's edge with its rounded end instead of being
            // sliced square there.
            rect.left = Math.max(rect.left, density);
            rect.right = Math.min(rect.right, parent.getWidth() - density);
        }
        rect.bottom += namesRoom;
        if (lightGlass && (rect.top != shaderTop || rect.bottom != shaderBottom)) {
            // Past the pills' own glass (pill_bg: white, 18% fading to 8%) — pushed brighter still, tuned
            // on a real TV.
            band.setShader(new LinearGradient(0, rect.top, 0, rect.bottom,
                    (Config.lightWashAlpha(0x52, opacity, solidAtFull) << 24) | 0xFFFFFF, (Config.lightWashAlpha(0x2E, opacity, solidAtFull) << 24) | 0xFFFFFF,
                    Shader.TileMode.CLAMP));
            if (solidAtFull) band.setAlpha(255);   // the gradient carries the opacity itself
            shaderTop = rect.top;
            shaderBottom = rect.bottom;
        }
        c.drawRoundRect(rect, radius, radius, band);
        if (rim != null) {
            float inset = rim.getStrokeWidth() / 2f;
            if (!rimSolid && !rimShaderRect.equals(rect)) {
                rim.setShader(GlassRim.shader(rect, 220f));
                rimShaderRect.set(rect);
            }
            c.drawRoundRect(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset,
                    radius - inset, radius - inset, rim);
        }
        if (maskListener != null) maskListener.onDockRect(rect.left, rect.top, rect.right, rect.bottom, radius);
    }
}
