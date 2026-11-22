package com.gathin.tvhome;

import android.graphics.Bitmap;

/**
 * Experimental "glisse" glass without a GPU shader (Android 12 and 12L, where RenderEffect exists but RuntimeShader
 * does not): the same edge refraction as {@link GlisseShader}, computed once on the CPU into a bitmap. The wallpaper
 * is first turned into a small, blurred, slightly more vivid copy ({@link #soft}); {@link #bake} then fills a glass
 * panel's bitmap from it, bending the pixels in the rim by Snell's law (n = 1.5) with a little colour dispersion and
 * a lit edge. Static wallpapers only: a panel is baked again when it moves or the wallpaper changes, not per frame.
 */
final class GlisseBake {
    private GlisseBake() { }

    /** The blurred copy is at most this wide: the blur is soft anyway, and the bake reads it per pixel. */
    private static final int SOFT_WIDTH = 480;

    /** A blurred copy of a wallpaper together with how it maps back. */
    static final class Soft {
        final Bitmap bitmap;
        final int[] pixels;
        /** Soft pixels per wallpaper pixel. */
        final float factor;
        final Bitmap source;
        final float sigmaPx;
        Soft(Bitmap bitmap, int[] pixels, float factor, Bitmap source, float sigmaPx) {
            this.bitmap = bitmap; this.pixels = pixels; this.factor = factor; this.source = source; this.sigmaPx = sigmaPx;
        }
    }

    private static Soft cached;

    /** The soft copy of a wallpaper for a blur of sigmaPx screen pixels; kept for the next call with the same picture.
     *  Null when the bitmap cannot be read. screenScale is the wallpaper's own scale to the screen (CENTER_CROP). */
    static synchronized Soft soft(Bitmap wallpaper, float sigmaPx, float screenScale) {
        if (wallpaper == null || wallpaper.isRecycled()) return null;
        if (cached != null && cached.source == wallpaper && cached.sigmaPx == sigmaPx) return cached;
        try {
            Bitmap readable = wallpaper.getConfig() == Bitmap.Config.HARDWARE
                    ? wallpaper.copy(Bitmap.Config.ARGB_8888, false) : wallpaper;
            if (readable == null) return null;
            float factor = Math.min(1f, SOFT_WIDTH / (float) readable.getWidth());
            int w = Math.max(2, Math.round(readable.getWidth() * factor)), h = Math.max(2, Math.round(readable.getHeight() * factor));
            Bitmap small = Bitmap.createScaledBitmap(readable, w, h, true);
            if (readable != wallpaper) readable.recycle();
            int[] px = new int[w * h];
            small.getPixels(px, 0, w, 0, 0, w, h);
            // The blur's sigma is in screen pixels; the soft copy is factor * (1 / screenScale) of the screen.
            int radius = Math.max(0, Math.round(sigmaPx * factor / Math.max(0.01f, screenScale)));
            if (radius > 0) {
                for (int pass = 0; pass < 3; pass++) {
                    boxBlur(px, w, h, radius, true);
                    boxBlur(px, w, h, radius, false);
                }
            }
            vivid(px);
            cached = new Soft(small, px, factor, wallpaper, sigmaPx);
            return cached;
        } catch (RuntimeException | OutOfMemoryError e) {
            android.util.Log.w("GlisseBake", "cannot prepare the wallpaper: " + e);
            return null;
        }
    }

    /** The same lift as the live blur layers: saturation 1.1, then 16 levels of white. */
    private static void vivid(int[] px) {
        float[] hsv = new float[3];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            float lum = 0.213f * r + 0.715f * g + 0.072f * b;
            r = clamp(Math.round(lum + (r - lum) * 1.1f) + 16);
            g = clamp(Math.round(lum + (g - lum) * 1.1f) + 16);
            b = clamp(Math.round(lum + (b - lum) * 1.1f) + 16);
            px[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
        }
    }

    private static int clamp(int v) { return v < 0 ? 0 : Math.min(v, 255); }

    /** One running-sum box blur pass along rows (horizontal) or columns, edges clamped. */
    private static void boxBlur(int[] px, int w, int h, int r, boolean horizontal) {
        int length = horizontal ? w : h, lines = horizontal ? h : w, stride = horizontal ? 1 : w;
        int[] line = new int[length];
        int window = 2 * r + 1;
        for (int l = 0; l < lines; l++) {
            int base = horizontal ? l * w : l;
            for (int i = 0; i < length; i++) line[i] = px[base + i * stride];
            int sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int c = line[Math.max(0, Math.min(length - 1, i))];
                sr += (c >> 16) & 255; sg += (c >> 8) & 255; sb += c & 255;
            }
            for (int i = 0; i < length; i++) {
                px[base + i * stride] = 0xFF000000 | ((sr / window) << 16) | ((sg / window) << 8) | (sb / window);
                int add = line[Math.min(length - 1, i + r + 1)], drop = line[Math.max(0, i - r)];
                sr += ((add >> 16) & 255) - ((drop >> 16) & 255);
                sg += ((add >> 8) & 255) - ((drop >> 8) & 255);
                sb += (add & 255) - (drop & 255);
            }
        }
    }

    /** Snell's law through a squircle bezel, as in GlisseShader.bezel: t is 0 at the rim and 1 where the bezel ends;
     *  the result is the sideways shift as a fraction of the strongest one. */
    static float bezel(float t) {
        double u = Math.max(0, Math.min(1, 1 - t));
        double u3 = u * u * u;
        double inner = Math.max(1 - u3 * u, 0.0001);
        double slope = u3 * Math.pow(inner, -0.75);
        double theta = Math.atan(Math.min(slope, 60));
        double refracted = Math.asin(Math.sin(theta) / 1.5);
        return (float) Math.max(0, Math.min(1, Math.tan(theta - refracted) / 1.118));
    }

    /**
     * A w x h panel of the soft copy, its rim refracted. (originX, originY) is the panel's top-left corner in
     * wallpaper pixels and wallpaperPerPanel how many wallpaper pixels one panel pixel covers (1 / screenScale);
     * edgePx is the rim's width and shiftPx its strongest shift, in panel pixels.
     */
    static Bitmap bake(Soft soft, float originX, float originY, float wallpaperPerPanel, int w, int h, float radius,
                       float edgePx, float shiftPx, float dispersion, float rim) {
        if (soft == null || w <= 0 || h <= 0) return null;
        int sw = soft.bitmap.getWidth(), sh = soft.bitmap.getHeight();
        float k = soft.factor * wallpaperPerPanel;           // soft pixels per panel pixel
        float ox = originX * soft.factor, oy = originY * soft.factor;
        int[] out = new int[w * h];
        float halfW = w / 2f, halfH = h / 2f;
        float rad = Math.max(0f, Math.min(radius, Math.min(halfW, halfH)));
        float gradRadius = Math.min(rad * 1.5f, Math.min(halfW, halfH));
        float edge = Math.max(edgePx, 1f);
        // The bezel curve in a table: it is evaluated for every pixel of the rim.
        float[] table = new float[65];
        for (int i = 0; i < table.length; i++) table[i] = bezel(i / 64f);
        float lx = -0.7071f, ly = -0.7071f;
        for (int y = 0; y < h; y++) {
            float py = y + 0.5f - halfH;
            for (int x = 0; x < w; x++) {
                float px = x + 0.5f - halfW;
                float cx = Math.abs(px) - (halfW - rad), cy = Math.abs(py) - (halfH - rad);
                float outside = (float) Math.hypot(Math.max(cx, 0f), Math.max(cy, 0f)) - rad;
                float sd = outside + Math.min(Math.max(cx, cy), 0f);
                if (-sd >= edge) {
                    out[y * w + x] = sample(soft.pixels, sw, sh, ox + (x + 0.5f) * k, oy + (y + 0.5f) * k);
                    continue;
                }
                float depth = Math.min(sd, 0f);
                // The outward normal of the rounded rectangle, the same as the shader's gradSdRoundedRect.
                float gcx = Math.abs(px) - (halfW - gradRadius), gcy = Math.abs(py) - (halfH - gradRadius);
                float gx, gy;
                if (gcx >= 0f || gcy >= 0f) {
                    float mx = Math.max(gcx, 0f), my = Math.max(gcy, 0f);
                    float len = (float) Math.hypot(mx, my);
                    gx = len > 0f ? Math.signum(px) * mx / len : 0f;
                    gy = len > 0f ? Math.signum(py) * my / len : 0f;
                } else if (gcx >= gcy) { gx = Math.signum(px); gy = 0f; } else { gx = 0f; gy = Math.signum(py); }
                float len = (float) Math.hypot(gx, gy);
                if (len > 0f) { gx /= len; gy /= len; }
                float t = Math.min(1f, -depth / edge) * 64f;
                int i0 = (int) t;
                float shift = (table[i0] + (table[Math.min(64, i0 + 1)] - table[i0]) * (t - i0)) * shiftPx;
                float sx = (x + 0.5f) , sy = (y + 0.5f);
                int cg = sample(soft.pixels, sw, sh, ox + (sx - shift * gx) * k, oy + (sy - shift * gy) * k);
                int cr = sample(soft.pixels, sw, sh, ox + (sx - shift * (1f + 0.11f * dispersion) * gx) * k, oy + (sy - shift * (1f + 0.11f * dispersion) * gy) * k);
                int cb = sample(soft.pixels, sw, sh, ox + (sx - shift * (1f - 0.11f * dispersion) * gx) * k, oy + (sy - shift * (1f - 0.11f * dispersion) * gy) * k);
                int r = (cr >> 16) & 255, g = (cg >> 8) & 255, b = cb & 255;
                float facing = gx * lx + gy * ly;
                float edgeGlow = 1f - smooth(0f, Math.max(edge * 0.35f, 1.5f), -depth);
                int lift = Math.round(255f * edgeGlow * rim * (Math.max(facing, 0f) * 0.27f + Math.max(-facing, 0f) * 0.083f));
                out[y * w + x] = 0xFF000000 | (clamp(r + lift) << 16) | (clamp(g + lift) << 8) | clamp(b + lift);
            }
        }
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bitmap.setPixels(out, 0, w, 0, 0, w, h);
        return bitmap;
    }

    private static float smooth(float a, float b, float v) {
        float t = Math.max(0f, Math.min(1f, (v - a) / (b - a)));
        return t * t * (3f - 2f * t);
    }

    /** Bilinear sample at a soft-pixel position (edges clamped). */
    private static int sample(int[] px, int w, int h, float x, float y) {
        x -= 0.5f; y -= 0.5f;
        int x0 = (int) Math.floor(x), y0 = (int) Math.floor(y);
        float fx = x - x0, fy = y - y0;
        int xa = Math.max(0, Math.min(w - 1, x0)), xb = Math.max(0, Math.min(w - 1, x0 + 1));
        int ya = Math.max(0, Math.min(h - 1, y0)), yb = Math.max(0, Math.min(h - 1, y0 + 1));
        int c00 = px[ya * w + xa], c10 = px[ya * w + xb], c01 = px[yb * w + xa], c11 = px[yb * w + xb];
        int r = mix(c00 >> 16, c10 >> 16, c01 >> 16, c11 >> 16, fx, fy);
        int g = mix(c00 >> 8, c10 >> 8, c01 >> 8, c11 >> 8, fx, fy);
        int b = mix(c00, c10, c01, c11, fx, fy);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static int mix(int a, int b, int c, int d, float fx, float fy) {
        float top = (a & 255) + ((b & 255) - (a & 255)) * fx, bottom = (c & 255) + ((d & 255) - (c & 255)) * fx;
        return Math.round(top + (bottom - top) * fy);
    }

    /** How a CENTER_CROP wallpaper maps onto the screen, for a panel whose top-left corner is at (x, y) on it:
     *  {originX, originY, wallpaperPerScreenPixel, screenPerWallpaperPixel}. Done through the drawable's intrinsic
     *  size, as ImageView does (a wallpaper decoded with inScaled is not as many intrinsic units as pixels). */
    static float[] mapping(android.content.Context ctx, Bitmap wallpaper, float screenW, float screenH, float x, float y) {
        android.graphics.drawable.BitmapDrawable d = new android.graphics.drawable.BitmapDrawable(ctx.getResources(), wallpaper);
        float iw = Math.max(1, d.getIntrinsicWidth()), ih = Math.max(1, d.getIntrinsicHeight());
        float scale = Math.max(screenW / iw, screenH / ih);
        float cropX = (iw * scale - screenW) / 2f, cropY = (ih * scale - screenH) / 2f;
        float pxPerUnit = wallpaper.getWidth() / iw;
        return new float[]{(x + cropX) / scale * pxPerUnit, (y + cropY) / scale * pxPerUnit, pxPerUnit / scale, scale / pxPerUnit};
    }
}
