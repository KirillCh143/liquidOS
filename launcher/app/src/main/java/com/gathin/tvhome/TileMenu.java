package com.gathin.tvhome;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.dynamicanimation.animation.FloatPropertyCompat;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

/**
 * Local patch: the menu that opens when OK is held on an app, on Home and in the apps grid. A large rounded glass
 * panel; the row that has focus is filled with the accent colour. It follows the context menu's own colour scheme
 * (Config.PART_CONTEXT: light, dark, or its own choice in the mixed scheme) and the current backdrop:
 * Monochrome is a flat panel, Frosted ice blurs the wallpaper behind it, Liquid glass adds the refraction at the edges.
 */
final class TileMenu {
    /** The focused row's fill, white like the pills' focus. */
    static final int FOCUS_FILL = 0xF5FFFFFF;
    /** Text and icon on that white. */
    static final int ON_FOCUS = 0xFF111114;
    /** Uninstall, the same red as the Power label. */
    static final int DANGER = 0xFFED3B30;
    /** The same red, a little deeper so it reads on a light glass panel. */
    static final int DANGER_ON_LIGHT = 0xFFD5281C;
    static final float RADIUS_DP = 24f;
    /** The space between the panel's edge and its rows. */
    static final float PADDING_DP = 6f;

    final FrameLayout panel;
    /** Where the wallpaper slice goes (MainActivity.applyGlass); null with Monochrome or when no wallpaper is available. */
    final ImageView glass;
    private final LinearLayout rows;
    /** Holds the highlight plate and the rows; the opening morph scales this, so both move together. */
    private final FrameLayout content;
    private final Plate plate;
    /** The row that has focus, and whether the plate has been put under one yet. */
    private View focusedRow;
    private boolean plateReady;
    private final Context context;
    /** The panel is dark under the dock's own rules (dark scheme, or dock_glass off), so its text is light. */
    private final boolean onDark;
    private final float density;
    /** The opening morph's wash layer (the panel's tint), faded in with the glass. */
    private View wash;
    /** How far the opening has got, 0 (a small corner of glass) to 1 (the whole menu). 1 whenever it is not animating. */
    private float morph = 1f;
    private SpringAnimation spring;
    /** The menu is closing: its rows go first, then the glass shrinks back into the corner. */
    private boolean leaving, closing;
    /** Reduced motion or animations off: no morph, in or out. */
    private boolean instant;
    /** The size of the corner square the menu grows from. */
    private static final float START_DP = 40f;
    /** Which corner it grows from (and shrinks back into): the side facing the tile, and the top or bottom edge the menu is
     *  lined up with. Bottom-left by default. */
    private boolean originRight, originBottom = true;

    /** @param right the menu opened to the left of its tile, so it grows from its right side
     *  @param bottom the menu's bottom is level with the tile's bottom (else its top is level with the tile's top) */
    void setOrigin(boolean right, boolean bottom) {
        originRight = right;
        originBottom = bottom;
    }

    private static final FloatPropertyCompat<TileMenu> MORPH = new FloatPropertyCompat<TileMenu>("morph") {
        @Override public float getValue(TileMenu menu) { return menu.morph; }
        @Override public void setValue(TileMenu menu, float value) { menu.setMorph(value); }
    };

    /**
     * @param backdrop Config.BACKDROP_COLOR, BACKDROP_BLUR or BACKDROP_LIQUID, as it is really drawn
     * @param withGlass the caller draws a wallpaper slice behind the panel; if not, a firmer wash stands in for it
     */
    TileMenu(Context context, String backdrop, boolean withGlass) {
        this.context = context;
        this.density = context.getResources().getDisplayMetrics().density;
        // The same wash as the dock band and the pills (MainActivity.restWash): the dock's own opacity setting, scheme
        // and backdrop, nothing of its own. Only the scheme part is the context menu's.
        Config cfg = Config.load(context);
        boolean dark = Config.dark(context, Config.PART_CONTEXT);
        boolean lightGlass = Config.dockLightGlass(cfg, dark);
        this.onDark = !lightGlass;
        final float radius = RADIUS_DP * density;
        panel = new SizedByRows(context);
        // No elevation: the popup window clips its shadow to a rectangle, a dark box around the rounded corners.
        panel.setClipToOutline(true);
        panel.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                // While opening, the clip is a rectangle growing from the bottom-left corner; the glass slice and the
                // wash inside it stay put, so they are uncovered rather than scaled.
                float w = view.getWidth(), h = view.getHeight();
                float t = Math.max(0f, Math.min(1f, morph));
                float start = START_DP * density;
                float cw = t >= 1f ? w : Math.min(w, start + (w - start) * t);
                float ch = t >= 1f ? h : Math.min(h, start + (h - start) * t);
                float left = originRight ? w - cw : 0f, top = originBottom ? h - ch : 0f;
                outline.setRoundRect(Math.round(left), Math.round(top), Math.round(left + cw), Math.round(top + ch),
                        Math.min(radius, Math.min(cw, ch) / 2f));
            }
        });
        boolean flat = Config.BACKDROP_COLOR.equals(backdrop);
        if (withGlass && !flat) {
            glass = new ImageView(context);
            glass.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            panel.addView(glass, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            glass = null;
        }
        wash = new View(context);
        wash.setBackground(washDrawable(backdrop, withGlass, radius, Config.menuOpacity(context, cfg.dockOpacity), lightGlass, dark));
        panel.addView(wash, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        rows = new LinearLayout(context);
        rows.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(PADDING_DP * density);
        rows.setPadding(pad, pad, pad, pad);
        content = new FrameLayout(context);
        plate = new Plate(context, (RADIUS_DP - PADDING_DP) * density);
        content.addView(plate, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        content.addView(rows, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(content, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // The plate is first put under the focused row when the rows have their places.
        content.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (focusedRow != null && (!plateReady || ol != l || ot != t || or != r || ob != b)) movePlate(focusedRow, true);
        });
    }

    /** A panel as big as its rows (the last child) alone: the glass and wash layers fill it, and must not size it. */
    private static final class SizedByRows extends FrameLayout {
        SizedByRows(Context context) {
            super(context);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            View content = getChildAt(getChildCount() - 1);
            content.measure(getChildMeasureSpec(widthSpec, 0, content.getLayoutParams().width),
                    getChildMeasureSpec(heightSpec, 0, content.getLayoutParams().height));
            int width = MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY
                    ? MeasureSpec.getSize(widthSpec) : content.getMeasuredWidth();
            int height = content.getMeasuredHeight();
            if (content.getMeasuredWidth() != width) {
                content.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
            }
            for (int i = 0; i < getChildCount() - 1; i++) {
                getChildAt(i).measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
            }
            setMeasuredDimension(width, height);
        }
    }

    private Drawable washDrawable(String backdrop, boolean withGlass, float radius, int opacityPercent, boolean lightGlass, boolean dark) {
        boolean flat = Config.BACKDROP_COLOR.equals(backdrop);
        GradientDrawable d = new GradientDrawable();
        float k = Math.max(0, Math.min(100, opacityPercent)) / 100f;
        if (lightGlass) {
            d.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
            d.setColors(new int[]{(Config.lightWashAlpha(0x52, opacityPercent, flat) << 24) | 0xFFFFFF,
                    (Config.lightWashAlpha(0x2E, opacityPercent, flat) << 24) | 0xFFFFFF});
        } else {
            d.setColor((Math.round(255 * k) << 24) | (dark ? 0x000000 : 0x141416));
        }
        d.setCornerRadius(radius);
        if (flat) return GlassRim.solidOver(d, radius, density);                    // Monochrome: plain, 1dp outline
        if (Config.BACKDROP_BLUR.equals(backdrop)) return GlassRim.over(d, radius, density);   // Frosted ice: gradient outline
        return withGlass ? d : GlassRim.over(d, radius, density);                   // Liquid glass refracts its own edge
    }

    private int textColor() {
        return onDark ? Color.WHITE : 0xFF1C1212;
    }

    /** One row: icon and name. OK-up right after the menu opened (the end of the long press) must not activate it. */
    View addRow(PopupWindow popup, int title, int iconRes, boolean danger, Runnable action) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Math.round(40 * density));
        int side = Math.round(12 * density);
        row.setPadding(side, 0, side, 0);
        row.setFocusable(true);
        row.setClickable(true);
        // The focus fill is the one plate that glides between the rows (movePlate), not a background of each row.
        row.setBackground(null);
        row.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                focusedRow = v;
                movePlate(v, false);
            }
        });
        ColorStateList colors = new ColorStateList(
                new int[][]{{android.R.attr.state_focused}, {}},
                new int[]{danger ? DANGER_ON_LIGHT : ON_FOCUS, danger ? (onDark ? DANGER : DANGER_ON_LIGHT) : textColor()});
        if (iconRes != 0) {
            ImageView icon = new ImageView(context);
            icon.setImageResource(iconRes);
            icon.setImageTintList(colors);
            icon.setDuplicateParentStateEnabled(true);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            int size = Math.round(18 * density);
            row.addView(icon, new LinearLayout.LayoutParams(size, size));
        }
        TextView text = new TextView(context);
        text.setText(title);
        text.setTextSize(15);
        text.setSingleLine(true);
        text.setTextColor(colors);
        text.setTypeface(UiFont.themed(context, R.attr.uiFontMedium, R.string.font_medium));
        text.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textParams.setMarginStart(iconRes != 0 ? Math.round(10 * density) : 0);
        row.addView(text, textParams);
        row.setOnClickListener(v -> {
            if (closing) return;   // the menu is already on its way out
            popup.dismiss();
            action.run();
        });
        final boolean[] pressed = {false};
        row.setOnKeyListener((v, code, event) -> {
            if (closing) return true;   // keys do nothing while the menu folds away
            if (code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) pressed[0] = true;
                return true;
            }
            boolean activate = pressed[0];
            pressed[0] = false;
            if (activate) {
                popup.dismiss();
                action.run();
            }
            return true;
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Math.round(1 * density);
        rows.addView(row, lp);
        return row;
    }

    /** A thin line across the panel, to set the last row (Uninstall) apart. */
    void addDivider() {
        View line = new View(context);
        line.setBackgroundColor(onDark ? 0x26000000 : 0x2EFFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(density)));
        lp.setMargins(Math.round(8 * density), Math.round(4 * density), Math.round(8 * density), Math.round(5 * density));
        rows.addView(line, lp);
    }

    /**
     * Moves the focus plate under a row, after the Spring dropdown of designbookmark.com: the plate's top and bottom edges
     * each run on their own spring. The edge facing the move is stiffer and the one behind it softer, so the plate
     * stretches a little towards the new row and then catches up, which is what shows the selection moving.
     * snap: no animation (the first placement, a re-layout, reduced motion).
     */
    private void movePlate(View row, boolean snap) {
        float top = row.getTop(), bottom = row.getBottom();
        float left = row.getLeft(), right = row.getRight();
        if (row.getHeight() <= 0) return;   // not laid out yet; the layout listener comes back
        plate.setSides(left, right);
        if (snap || !plateReady || instant || !Config.animationsOn(context)) {
            plateReady = true;
            plate.snap(top, bottom);
            return;
        }
        plate.glide(top, bottom);
    }

    /** The one rounded plate drawn under the focused row. */
    private static final class Plate extends View {
        private static final FloatPropertyCompat<Plate> TOP = new FloatPropertyCompat<Plate>("top") {
            @Override public float getValue(Plate p) { return p.top; }
            @Override public void setValue(Plate p, float v) { p.top = v; p.invalidate(); }
        };
        private static final FloatPropertyCompat<Plate> BOTTOM = new FloatPropertyCompat<Plate>("bottom") {
            @Override public float getValue(Plate p) { return p.bottom; }
            @Override public void setValue(Plate p, float v) { p.bottom = v; p.invalidate(); }
        };
        /** The same springs as the quick settings grid's plate (QuickPlate): nearly critically damped, a light stretch. */
        private static final float LEAD_K = 700f, LEAD_Z = 0.95f, TRAIL_K = 420f, TRAIL_Z = 0.92f;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float radius, minHeight;
        private float top, bottom, left, right, targetTop = Float.NaN;
        private final SpringAnimation topSpring, bottomSpring;

        Plate(Context context, float radius) {
            super(context);
            this.radius = radius;
            this.minHeight = 16f * context.getResources().getDisplayMetrics().density;
            paint.setColor(FOCUS_FILL);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            topSpring = new SpringAnimation(this, TOP).setSpring(new SpringForce().setStiffness(LEAD_K).setDampingRatio(LEAD_Z));
            bottomSpring = new SpringAnimation(this, BOTTOM).setSpring(new SpringForce().setStiffness(LEAD_K).setDampingRatio(LEAD_Z));
            topSpring.setMinimumVisibleChange(0.25f);
            bottomSpring.setMinimumVisibleChange(0.25f);
        }

        void setSides(float l, float r) {
            if (left != l || right != r) { left = l; right = r; invalidate(); }
        }

        void snap(float t, float b) {
            topSpring.cancel();
            bottomSpring.cancel();
            top = t;
            bottom = b;
            targetTop = t;
            invalidate();
        }

        void glide(float t, float b) {
            boolean down = !Float.isNaN(targetTop) && t > targetTop;
            // The leading edge (the bottom going down, the top going up) is stiff, the trailing one soft.
            tune(down ? bottomSpring : topSpring, LEAD_K, LEAD_Z);
            tune(down ? topSpring : bottomSpring, TRAIL_K, TRAIL_Z);
            targetTop = t;
            topSpring.animateToFinalPosition(t);
            bottomSpring.animateToFinalPosition(b);
        }

        private static void tune(SpringAnimation animation, float stiffness, float damping) {
            animation.getSpring().setStiffness(stiffness).setDampingRatio(damping);
        }

        /** The plate takes the size it is given and asks for none, so it can never stretch the panel. */
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY ? MeasureSpec.getSize(widthSpec) : 0,
                    MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY ? MeasureSpec.getSize(heightSpec) : 0);
        }

        @Override protected void onDraw(Canvas canvas) {
            if (right <= left) return;
            float t = Math.min(top, bottom - minHeight);
            canvas.drawRoundRect(left, t, right, Math.max(bottom, t + minHeight), radius, radius, paint);
        }
    }

    /**
     * The opening animation, after the menu of github.com/0kzh/glisse: one spring (stiffness 600, damping about 0.94) moves
     * the morph from 0 to 1. The glass grows from a small square at the bottom-left corner to the whole panel, fading in
     * over the first fifth; the rows scale from 0.5 to 1 about that corner, fading in between 15% and 75% and coming out
     * of a 6 px blur (Android 12 and newer). With reduced motion or animations off the menu just fades in.
     * Call it right after the popup is shown.
     */
    void open(boolean reduced) {
        if (spring != null) spring.cancel();
        instant = reduced || !Config.animationsOn(context);
        if (instant) {
            setMorph(1f);
            panel.setAlpha(0f);
            panel.animate().alpha(1f).setDuration(reduced ? Motion.REDUCED_MS : 0).start();
            return;
        }
        setMorph(0f);
        spring = new SpringAnimation(this, MORPH, 1f);
        spring.setStartValue(0f);
        spring.setSpring(new SpringForce(1f).setStiffness(600f).setDampingRatio(0.94f));
        spring.setMinimumVisibleChange(1f / 1000f);
        spring.addEndListener((animation, canceled, value, velocity) -> { if (!canceled) setMorph(1f); });
        panel.post(spring::start);
    }

    /**
     * The closing animation, the opening backwards on a firmer spring (stiffness 900, damping about 0.95): the rows are gone
     * by the time the morph is a little over half way back, then the glass shrinks into the bottom-left corner.
     *
     * @param done run when the menu has shrunk away, and then the popup can be dismissed
     * @return false when there is nothing to animate (reduced motion, animations off): dismiss at once
     */
    boolean close(Runnable done) {
        if (instant) return false;
        if (closing) return true;
        closing = true;
        leaving = true;
        if (spring != null) spring.cancel();
        spring = new SpringAnimation(this, MORPH, 0f);
        spring.setStartValue(morph);
        spring.setSpring(new SpringForce(0f).setStiffness(900f).setDampingRatio(0.95f));
        spring.setMinimumVisibleChange(1f / 1000f);
        final boolean[] finished = {false};
        final Runnable finish = () -> {
            if (finished[0]) return;
            finished[0] = true;
            done.run();
        };
        spring.addEndListener((animation, canceled, value, velocity) -> finish.run());
        spring.start();
        // A window that is no longer drawn (the activity stopped) never runs the spring: dismiss anyway.
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(finish, 450);
        return true;
    }

    /** Lets the popup's dismiss() play the closing animation first. */
    void bind(PopupWindow popup) {
        if (popup instanceof MorphPopup) ((MorphPopup) popup).menu = this;
    }

    /** A popup that closes its TileMenu with the closing animation; without one it is an ordinary PopupWindow. */
    static final class MorphPopup extends PopupWindow {
        private TileMenu menu;

        MorphPopup(View content, int width, int height, boolean focusable) {
            super(content, width, height, focusable);
        }

        @Override public void dismiss() {
            if (menu == null || !isShowing()) {
                super.dismiss();
                return;
            }
            if (!menu.close(() -> MorphPopup.super.dismiss())) super.dismiss();
        }
    }

    private static float clamp(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private void setMorph(float t) {
        morph = t;
        panel.invalidateOutline();
        boolean done = t >= 1f;
        t = Math.max(0f, t);
        float scale = 0.5f + 0.5f * Math.min(t, 1f);
        float surface = clamp(t / 0.2f);
        wash.setAlpha(done ? 1f : surface);
        if (glass != null) glass.setAlpha(done ? 1f : surface);
        content.setPivotX(originRight ? content.getWidth() : 0f);
        content.setPivotY(originBottom ? content.getHeight() : 0f);
        content.setScaleX(done ? 1f : scale);
        content.setScaleY(done ? 1f : scale);
        content.setAlpha(done ? 1f : leaving ? clamp((t - 0.55f) / 0.45f) : clamp((t - 0.15f) / 0.6f));
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            float blur = done ? 0f : 6f * density * (1f - Math.min(t, 1f));
            content.setRenderEffect(blur > 0.5f
                    ? android.graphics.RenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.CLAMP) : null);
        }
    }

    View firstRow() {
        for (int i = 0; i < rows.getChildCount(); i++) {
            if (rows.getChildAt(i).isFocusable()) return rows.getChildAt(i);
        }
        return null;
    }
}
