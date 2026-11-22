package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import androidx.dynamicanimation.animation.FloatPropertyCompat;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import java.util.ArrayList;
import java.util.List;

/**
 * The white focus plate of the quick settings grid (the menu under the clock and avatar button), after the Spring dropdown
 * of designbookmark.com: one rounded rectangle that glides from tile to tile. Its four edges are springs; the edges facing
 * the move are stiff (620 / 36) and the ones behind soft (200 / 20), so it stretches towards the next tile and then catches up.
 *
 * The tiles draw their own glass and wash, and the plate has to sit above those and below their icon and label. So every tile
 * holds one of these views (between its wash and its content), and each draws only its own share of the one shared rectangle
 * (the part inside the tile, a few dp over into the gaps), in the tile's own coordinates. Together they make one plate.
 */
public class QuickPlate extends View {

    /** The plate's state, shared by every tile's view. */
    static final class Shared {
        private static final FloatPropertyCompat<Shared> LEFT = prop("left", s -> s.left, (s, v) -> s.left = v);
        private static final FloatPropertyCompat<Shared> TOP = prop("top", s -> s.top, (s, v) -> s.top = v);
        private static final FloatPropertyCompat<Shared> RIGHT = prop("right", s -> s.right, (s, v) -> s.right = v);
        private static final FloatPropertyCompat<Shared> BOTTOM = prop("bottom", s -> s.bottom, (s, v) -> s.bottom = v);
        private static final FloatPropertyCompat<Shared> ALPHA = prop("alpha", s -> s.alpha, (s, v) -> s.alpha = v);

        interface Get { float get(Shared s); }
        interface Set { void set(Shared s, float v); }

        private static FloatPropertyCompat<Shared> prop(String name, Get get, Set set) {
            return new FloatPropertyCompat<Shared>(name) {
                @Override public float getValue(Shared s) { return get.get(s); }
                @Override public void setValue(Shared s, float v) { set.set(s, v); s.changed(); }
            };
        }

        float left, top, right, bottom, alpha;
        private final SpringAnimation sl, st, sr, sb, sa;
        private final List<QuickPlate> views = new ArrayList<>();
        private boolean placed;
        private boolean instant;
        Shared(boolean instant) {
            this.instant = instant;
            sl = spring(LEFT); st = spring(TOP); sr = spring(RIGHT); sb = spring(BOTTOM);
            sa = new SpringAnimation(this, ALPHA).setSpring(new SpringForce().setStiffness(400f).setDampingRatio(0.85f));
            sa.setMinimumVisibleChange(0.002f);
        }

        private SpringAnimation spring(FloatPropertyCompat<Shared> property) {
            SpringAnimation a = new SpringAnimation(this, property).setSpring(new SpringForce().setStiffness(LEAD_K).setDampingRatio(LEAD_Z));
            a.setMinimumVisibleChange(0.25f);
            return a;
        }

        void add(QuickPlate view) {
            views.add(view);
        }

        private void changed() {
            for (QuickPlate v : views) v.invalidate();
        }

        private static void tune(SpringAnimation a, float stiffness, float damping) {
            a.getSpring().setStiffness(stiffness).setDampingRatio(damping);
        }

        /** Moves the plate to a tile's rectangle (in the grid's coordinates); the first time it appears there. */
        void moveTo(RectF r) {
            if (!placed || instant) {
                placed = true;
                cancel();
                left = r.left; top = r.top; right = r.right; bottom = r.bottom;
                fade(1f);
                changed();
                return;
            }
            glide(r);
        }

        private void glide(RectF r) {
            float dx = r.centerX() - (left + right) / 2f, dy = r.centerY() - (top + bottom) / 2f;
            boolean horizontal = Math.abs(dx) >= 1f;
            boolean vertical = Math.abs(dy) >= 1f;
            // The leading edge of each axis is stiff, the trailing one soft.
            tune(dx > 0 ? sr : sl, horizontal ? LEAD_K : 400f, horizontal ? LEAD_Z : 0.9f);
            tune(dx > 0 ? sl : sr, horizontal ? TRAIL_K : 400f, horizontal ? TRAIL_Z : 0.9f);
            tune(dy > 0 ? sb : st, vertical ? LEAD_K : 400f, vertical ? LEAD_Z : 0.9f);
            tune(dy > 0 ? st : sb, vertical ? TRAIL_K : 400f, vertical ? TRAIL_Z : 0.9f);
            sl.animateToFinalPosition(r.left);
            st.animateToFinalPosition(r.top);
            sr.animateToFinalPosition(r.right);
            sb.animateToFinalPosition(r.bottom);
        }

        private void cancel() {
            sl.cancel(); st.cancel(); sr.cancel(); sb.cancel();
        }

        private void fade(float to) {
            if (instant) {
                sa.cancel();
                alpha = to;
                changed();
            } else {
                sa.animateToFinalPosition(to);
            }
        }
    }

    /** Opaque: the tiles each draw their share and the shares overlap a little, which a see-through plate would show as a seam. */
    /** The springs, tuned down from the Spring dropdown's own (620/0.72 and 200/0.71): nearly critically damped, so no bounce
     *  and only a light stretch between the leading and trailing edges. */
    private static final float LEAD_K = 700f, LEAD_Z = 0.95f, TRAIL_K = 420f, TRAIL_Z = 0.92f;
    private static final float FILL_ALPHA = 1f;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix inverse = new Matrix();
    private Shared shared;
    private View tile, slot, panel;
    private float radius = 42f, overlap, overlapTop;

    public QuickPlate(Context context, AttributeSet attrs) {
        super(context, attrs);
        paint.setColor(0xFFFFFFFF);
        overlap = 6f * context.getResources().getDisplayMetrics().density;
        overlapTop = overlap;
        setWillNotDraw(false);
    }

    /** @param tile the tile this view lives in (its transform, the focus zoom, is undone when drawing)
     *  @param slot the tile's parent, which never scales: where the tile really is
     *  @param panel the grid, whose coordinates the shared plate is in */
    void attach(Shared shared, View tile, View slot, View panel) {
        this.shared = shared;
        this.tile = tile;
        this.slot = slot;
        this.panel = panel;
        shared.add(this);
    }

    /** The tile's rectangle in the grid's coordinates as it is when focused (zoomed by `zoom` about its pivot). */
    static RectF focusedRect(View tile, View slot, View panel, float zoom) {
        int[] a = new int[2], b = new int[2];
        slot.getLocationOnScreen(a);
        panel.getLocationOnScreen(b);
        RectF r = new RectF(0, 0, tile.getWidth(), tile.getHeight());
        Matrix m = new Matrix();
        m.setScale(zoom, zoom, tile.getPivotX(), tile.getPivotY());
        m.mapRect(r);
        r.offset(a[0] - b[0], a[1] - b[1]);
        return r;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (shared == null || shared.alpha <= 0.002f || shared.right <= shared.left) return;
        int[] a = new int[2], b = new int[2];
        slot.getLocationOnScreen(a);
        panel.getLocationOnScreen(b);
        if (!tile.getMatrix().invert(inverse)) return;
        paint.setAlpha(Math.round(255f * FILL_ALPHA * Math.min(1f, shared.alpha)));
        canvas.save();
        // Only this tile's share, a little over its edges into the gaps; in the tile's own (zoomed) coordinates.
        canvas.clipRect(-overlap, -overlapTop, getWidth() + overlap, getHeight() + overlap);
        canvas.concat(inverse);
        canvas.translate(-(a[0] - b[0]), -(a[1] - b[1]));
        canvas.drawRoundRect(shared.left, shared.top, shared.right, shared.bottom, radius, radius, paint);
        canvas.restore();
    }
}
