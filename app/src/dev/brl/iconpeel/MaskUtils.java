package dev.brl.iconpeel;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;

/**
 * Bitmap and drawable helpers shared by the extractor, the cutter and the UI.
 *
 * Geometry: a canonical mask is 144x144 px and represents the full 108 dp
 * adaptive-icon layer (1 dp = 4/3 px). The visible launcher viewport is the
 * central 72 dp = 96 px. The default margin was measured from YouTube Music's
 * launcher icon (119 px logo inside a 165 px tile): the subject fills 72.1 % of
 * the viewport, i.e. 13.9 % margin per side.
 */
final class MaskUtils {
    static final int CANVAS = 144;
    static final int VIEWPORT = 96;
    static final int VIEWPORT_OFF = (CANVAS - VIEWPORT) / 2; // 24 px
    static final int SUBJECT_MAX = 128;    // stored trimmed subject resolution
    static final int DEFAULT_MARGIN_PCT = 14;
    static final int PREVIEW = 96;

    /** Launcher cut-out shapes. */
    static final int SHAPE_CIRCLE = 0;
    static final int SHAPE_SQUARE = 1;
    /** Margin kept when margin control is off: 4 % per side (inside the 66 dp safe zone). */
    static final float SAFE_MARGIN = 0.04f;

    private MaskUtils() {}

    /** Fraction of the 72 dp tile available for the subject (1 - 2 * margin per side). */
    static float usableFraction(int marginPct, boolean marginOn) {
        float e = marginOn ? marginPct / 100f : SAFE_MARGIN;
        return Math.max(0.05f, Math.min(1f, 1f - 2f * e));
    }

    static Bitmap renderDrawable(Drawable d, int size) {
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        try {
            d.setFilterBitmap(true);
        } catch (Throwable ignored) {}
        d.setBounds(0, 0, size, size);
        d.draw(new Canvas(out));
        return out;
    }

    /** Launcher-style render: adaptive layers masked by the system icon mask. */
    static Bitmap renderMasked(AdaptiveIconDrawable a, int size) {
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        a.setBounds(0, 0, size, size);
        a.draw(new Canvas(out));
        return out;
    }

    /** Background + foreground layers rendered unmasked across the full 108 dp canvas. */
    static Bitmap renderComposed(AdaptiveIconDrawable a, int size) {
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Drawable bg = a.getBackground();
        Drawable fg = a.getForeground();
        if (bg != null) {
            bg.setBounds(0, 0, size, size);
            bg.draw(c);
        }
        if (fg != null) {
            fg.setBounds(0, 0, size, size);
            fg.draw(c);
        }
        return out;
    }

    static Bitmap cropCenter(Bitmap src, int size) {
        int sw = src.getWidth(), sh = src.getHeight();
        if (sw < size || sh < size) return scale(src, size, size);
        int x = (sw - size) / 2, y = (sh - size) / 2;
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        c.drawBitmap(src, new Rect(x, y, x + size, y + size), new Rect(0, 0, size, size), p);
        return out;
    }

    static Bitmap scale(Bitmap src, int w, int h) {
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        c.drawBitmap(src, null, new Rect(0, 0, w, h), p);
        return out;
    }

    static float alphaCoverage(Bitmap b, int threshold) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        int n = 0;
        for (int p : px) if ((p >>> 24) >= threshold) n++;
        return (float) n / (w * h);
    }

    /** {x0, y0, x1, y1} (inclusive) of pixels with alpha >= threshold, or null. */
    static int[] alphaBounds(Bitmap b, int threshold) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        int x0 = w, y0 = h, x1 = -1, y1 = -1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                if ((px[row + x] >>> 24) >= threshold) {
                    if (x < x0) x0 = x;
                    if (x > x1) x1 = x;
                    if (y < y0) y0 = y;
                    if (y > y1) y1 = y;
                }
            }
        }
        return x1 < x0 ? null : new int[]{x0, y0, x1, y1};
    }

    /** White mask whose alpha is the source alpha (optionally boosted so the brightest pixel is opaque). */
    static Bitmap whiteMaskFromAlpha(Bitmap src, boolean boost) {
        int w = src.getWidth(), h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        int maxA = 0;
        for (int p : px) {
            int a = p >>> 24;
            if (a > maxA) maxA = a;
        }
        float gain = 1f;
        if (boost && maxA > 0 && maxA < 240) gain = 255f / maxA;
        for (int i = 0; i < px.length; i++) {
            int a = px[i] >>> 24;
            int na = (int) (a * gain);
            if (na > 255) na = 255;
            px[i] = na == 0 ? 0 : (na << 24) | 0x00FFFFFF;
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
    }

    /** Crops a mask to its alpha bounds and caps its size to SUBJECT_MAX. Null if empty. */
    static Bitmap trimSubject(Bitmap mask) {
        if (mask == null) return null;
        int[] b = alphaBounds(mask, 12);
        if (b == null) return null;
        int w = b[2] - b[0] + 1, h = b[3] - b[1] + 1;
        float s = Math.min(1f, (float) SUBJECT_MAX / Math.max(w, h));
        int dw = Math.max(1, Math.round(w * s)), dh = Math.max(1, Math.round(h * s));
        Bitmap out = Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        c.drawBitmap(mask, new Rect(b[0], b[1], b[2] + 1, b[3] + 1), new Rect(0, 0, dw, dh), p);
        return out;
    }

    /**
     * Places a trimmed subject in the canonical 144 px layer, centred, so it
     * respects the chosen cut-out shape and margin:
     *  - square: the bounding box fits the inset square;
     *  - circle: the farthest subject pixel stays inside the inset circle
     *    (a circular logo fills the whole usable diameter, a square logo 1/sqrt(2) of it).
     */
    static Bitmap composeMask(Bitmap subject, int shape, int marginPct, boolean marginOn) {
        Bitmap out = Bitmap.createBitmap(CANVAS, CANVAS, Bitmap.Config.ARGB_8888);
        if (subject == null || subject.isRecycled()) return out;
        int sw = subject.getWidth(), sh = subject.getHeight();
        float usable = VIEWPORT * usableFraction(marginPct, marginOn);
        float s;
        if (shape == SHAPE_CIRCLE) {
            float rmax = radialExtent(subject);
            if (rmax <= 0f) return out;
            s = (usable * 0.5f) / rmax;
        } else {
            s = usable / Math.max(sw, sh);
        }
        int dw = Math.max(1, Math.round(sw * s));
        int dh = Math.max(1, Math.round(sh * s));
        int dx = (CANVAS - dw) / 2, dy = (CANVAS - dh) / 2;
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        c.drawBitmap(subject, new Rect(0, 0, sw, sh), new Rect(dx, dy, dx + dw, dy + dh), p);
        return out;
    }

    /** Largest distance from the subject's centre to an opaque pixel (subject px units). */
    private static float radialExtent(Bitmap subject) {
        int w = subject.getWidth(), h = subject.getHeight();
        int[] px = new int[w * h];
        subject.getPixels(px, 0, w, 0, 0, w, h);
        float cx = w / 2f, cy = h / 2f;
        float max2 = 0f;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                if ((px[row + x] >>> 24) < 24) continue;
                float dx = x + 0.5f - cx, dy = y + 0.5f - cy;
                float d2 = dx * dx + dy * dy;
                if (d2 > max2) max2 = d2;
            }
        }
        return (float) Math.sqrt(max2);
    }

    static void recycle(Bitmap... bs) {
        for (Bitmap b : bs) {
            if (b != null && !b.isRecycled()) b.recycle();
        }
    }
}
