package com.gathin.tvhome;

import android.graphics.drawable.GradientDrawable;
import android.view.View;

/**
 * Local patch: the red dot that leads to a waiting update (AppUpdater.hasUpdate): on Home's clock pill, on the quick
 * panel's Home screen tile, and on About's icon chip in Launcher settings. Drawn in the view's overlay, so no layout changes,
 * and placed again whenever the view is laid out.
 */
final class UpdateBadge {
    private static final int RED = 0xFFFF3B30;
    private static final int TAG = R.id.update_badge;

    private interface Place {
        /** The dot's centre in the view's own coordinates: {x, y}. */
        float[] of(View view, float size);
    }

    private UpdateBadge() {}

    /** At the view's top end corner, inset by inset dp from both edges. */
    static void corner(View view, boolean on, float sizeDp, float insetDp) {
        float d = view.getResources().getDisplayMetrics().density;
        set(view, on, sizeDp, (v, size) -> {
            boolean rtl = v.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            float x = rtl ? insetDp * d + size / 2f : v.getWidth() - insetDp * d - size / 2f;
            return new float[]{x, insetDp * d + size / 2f};
        });
    }

    /** At the view's end edge, insetDp in from it, centred vertically. */
    static void endCentre(View view, boolean on, float sizeDp, float insetDp) {
        float d = view.getResources().getDisplayMetrics().density;
        set(view, on, sizeDp, (v, size) -> {
            boolean rtl = v.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            float x = rtl ? insetDp * d + size / 2f : v.getWidth() - insetDp * d - size / 2f;
            return new float[]{x, v.getHeight() / 2f};
        });
    }

    /** On the top end corner of child (a view inside host), drawn in host's overlay so it may stand out over the
     *  child's edge; its centre is inset dp inside that corner. */
    static void onChildCorner(View host, View child, boolean on, float sizeDp, float insetDp) {
        float d = host.getResources().getDisplayMetrics().density;
        set(host, on, sizeDp, (v, size) -> {
            boolean rtl = v.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            float x = rtl ? child.getLeft() + insetDp * d : child.getRight() - insetDp * d;
            return new float[]{x, child.getTop() + insetDp * d};
        });
    }

    private static final class Holder implements View.OnLayoutChangeListener {
        final GradientDrawable dot = new GradientDrawable();
        Place place;
        float size;

        Holder() {
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(RED);
        }

        void apply(View v) {
            if (v.getWidth() <= 0) return;
            float[] c = place.of(v, size);
            int r = Math.round(size / 2f);
            dot.setBounds(Math.round(c[0]) - r, Math.round(c[1]) - r, Math.round(c[0]) + r, Math.round(c[1]) + r);
            v.invalidate();
        }

        @Override
        public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
            apply(v);
        }
    }

    private static void set(View view, boolean on, float sizeDp, Place place) {
        Holder holder = (Holder) view.getTag(TAG);
        if (!on) {
            if (holder != null) {
                view.getOverlay().remove(holder.dot);
                view.removeOnLayoutChangeListener(holder);
                view.setTag(TAG, null);
            }
            return;
        }
        if (holder == null) {
            holder = new Holder();
            view.setTag(TAG, holder);
            view.getOverlay().add(holder.dot);
            view.addOnLayoutChangeListener(holder);
        }
        holder.place = place;
        holder.size = sizeDp * view.getResources().getDisplayMetrics().density;
        holder.apply(view);
    }
}
