package dev.brl.iconpeel;

import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.util.Log;

/** Loads an app's icon layers, finds the subject and stores the trimmed mask on the entry. */
final class IconExtractor {
    private static final String TAG = "IconPeel";

    enum Method {
        MONOCHROME("Monochrome layer", 0xFFE53935),
        FOREGROUND("Foreground layer", 0xFF64B5F6),
        CUT("Contrast cut", 0xFF66BB6A),
        CUT_LOW("Weak contrast cut", 0xFFFFB74D),
        SILHOUETTE("Icon shape (no background)", 0xFFB39DDB),
        FALLBACK("No subject found", 0xFF8E9099);

        final String title;
        final int color;

        Method(String title, int color) {
            this.title = title;
            this.color = color;
        }
    }

    static final int LAYER = 384;   // full 108 dp layer
    static final int VP = 256;      // 72 dp visible viewport

    private final IconCutter cutter = new IconCutter();
    private final PackageManager pm;

    IconExtractor(PackageManager pm) {
        this.pm = pm;
    }

    void extract(IconEntry e) {
        try {
            doExtract(e);
        } catch (Throwable t) {
            Log.w(TAG, "extract failed " + e.packageName, t);
        } finally {
            if (e.method == null) e.method = Method.FALLBACK;
            e.done = true;
        }
    }

    private void doExtract(IconEntry e) {
        Drawable icon = null;
        try {
            icon = loadIcon(e);
        } catch (Throwable t) {
            Log.w(TAG, "load " + e.packageName, t);
        }
        if (icon == null) {
            try {
                icon = pm.getDefaultActivityIcon();
            } catch (Throwable ignored) {}
        }
        if (icon == null) return;

        AdaptiveIconDrawable adaptive = asAdaptive(icon);
        try {
            e.original = adaptive != null ? MaskUtils.renderMasked(adaptive, MaskUtils.PREVIEW)
                    : MaskUtils.renderDrawable(icon, MaskUtils.PREVIEW);
        } catch (Throwable t) {
            Log.w(TAG, "preview " + e.packageName, t);
        }
        try {
            e.accent = accentColor(e.original);
        } catch (Throwable ignored) {}

        if (adaptive != null) {
            if (extractAdaptive(e, adaptive)) return;
            try {
                Bitmap masked = MaskUtils.renderMasked(adaptive, VP);
                Bitmap subject = trim(MaskUtils.whiteMaskFromAlpha(masked, true));
                MaskUtils.recycle(masked);
                finish(e, Method.FALLBACK, subject, 0f, 0f, null, null);
            } catch (Throwable ignored) {}
            return;
        }
        if (!extractLegacy(e, icon)) {
            Bitmap raw = null;
            try {
                raw = MaskUtils.renderDrawable(icon, VP);
                Bitmap subject = trim(MaskUtils.whiteMaskFromAlpha(raw, true));
                finish(e, Method.FALLBACK, subject, 0f, 0f, null, null);
            } catch (Throwable t) {
                Log.w(TAG, "fallback " + e.packageName, t);
            } finally {
                MaskUtils.recycle(raw);
            }
        }
    }

    private boolean extractAdaptive(IconEntry e, AdaptiveIconDrawable a) {
        // 1. monochrome layer: strip it down to the subject
        Drawable mono = null;
        try {
            mono = a.getMonochrome();
        } catch (Throwable ignored) {}
        if (mono != null) {
            Bitmap layer = null, vp = null;
            try {
                layer = MaskUtils.renderDrawable(mono, LAYER);
                vp = MaskUtils.cropCenter(layer, VP);
                float cov = MaskUtils.alphaCoverage(vp, 128);
                if (cov >= 0.004f) {
                    Bitmap subject = null;
                    float conf = 1f;
                    if (cov <= 0.82f) {
                        subject = trim(MaskUtils.whiteMaskFromAlpha(vp, true));
                    } else {
                        // mono layer carries an opaque background: cut the subject out of it
                        IconCutter.Result r = cutter.cut(vp);
                        conf = r.confidence;
                        cov = r.coverage;
                        if (r.ok) subject = trimCut(r);
                        else MaskUtils.recycle(r.mask, r.fallback);
                    }
                    if (subject != null) {
                        finish(e, Method.MONOCHROME, subject, conf, cov, layer, "Monochrome layer");
                        return true;
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "mono " + e.packageName, t);
            } finally {
                MaskUtils.recycle(vp, layer);
            }
        }

        // 2. foreground layer
        Drawable fg = null;
        try {
            fg = a.getForeground();
        } catch (Throwable ignored) {}
        if (fg != null) {
            Bitmap layer = null, vp = null;
            try {
                layer = MaskUtils.renderDrawable(fg, LAYER);
                vp = MaskUtils.cropCenter(layer, VP);
                float cov = MaskUtils.alphaCoverage(vp, 128);
                if (cov >= 0.008f) {
                    boolean plate = isPlateLike(vp, cov);
                    if (!plate && cov <= 0.80f) {
                        Bitmap subject = trim(MaskUtils.whiteMaskFromAlpha(vp, true));
                        if (subject != null) {
                            finish(e, Method.FOREGROUND, subject, 0.95f, cov, layer, "Foreground layer");
                            return true;
                        }
                    }
                    IconCutter.Result r = cutter.cut(vp);
                    if (r.ok) {
                        Bitmap subject = trimCut(r);
                        if (subject != null) {
                            Method m = r.confidence >= 0.58f ? Method.CUT : Method.CUT_LOW;
                            finish(e, m, subject, r.confidence, r.coverage, layer, "Foreground layer");
                            return true;
                        }
                    } else {
                        MaskUtils.recycle(r.mask, r.fallback);
                    }
                    if (!plate && cov <= 0.80f) {
                        // cut failed but the layer still sits on transparency
                        Bitmap subject = trim(MaskUtils.whiteMaskFromAlpha(vp, true));
                        if (subject != null) {
                            finish(e, Method.FOREGROUND, subject, 0.85f, cov, layer, "Foreground layer");
                            return true;
                        }
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "fg " + e.packageName, t);
            } finally {
                MaskUtils.recycle(vp, layer);
            }
        }

        // 3. composed icon (background + foreground) contrast cut in the visible viewport
        Bitmap composed = null, vp = null;
        try {
            composed = MaskUtils.renderComposed(a, LAYER);
            vp = MaskUtils.cropCenter(composed, VP);
            IconCutter.Result r = cutter.cut(vp);
            if (r.ok) {
                Bitmap subject = trimCut(r);
                if (subject != null) {
                    Method m = r.confidence >= 0.58f ? Method.CUT : Method.CUT_LOW;
                    finish(e, m, subject, r.confidence, r.coverage, null, null);
                    return true;
                }
            } else {
                MaskUtils.recycle(r.mask, r.fallback);
            }
            // 4. nothing separable: launcher-shaped silhouette
            Bitmap masked = MaskUtils.renderMasked(a, VP);
            Bitmap subject = trim(MaskUtils.whiteMaskFromAlpha(masked, true));
            MaskUtils.recycle(masked);
            finish(e, Method.FALLBACK, subject, 0f, 0f, null, null);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "composed " + e.packageName, t);
            return false;
        } finally {
            MaskUtils.recycle(composed, vp);
        }
    }

    private boolean extractLegacy(IconEntry e, Drawable icon) {
        Bitmap raw = null;
        try {
            raw = MaskUtils.renderDrawable(icon, VP);
            float cov = MaskUtils.alphaCoverage(raw, 128);
            if (cov >= 0.008f) {
                boolean plate = isPlateLike(raw, cov);
                if (!plate && cov <= 0.80f) {
                    // already just a shape on transparency
                    Bitmap subject = trim(MaskUtils.whiteMaskFromAlpha(raw, true));
                    if (subject != null) {
                        finish(e, Method.SILHOUETTE, subject, 0.85f, cov, raw, "Icon shape");
                        return true;
                    }
                }
                IconCutter.Result r = cutter.cut(raw);
                if (r.ok) {
                    Bitmap subject = trimCut(r);
                    if (subject != null) {
                        Method m = r.confidence >= 0.58f ? Method.CUT : Method.CUT_LOW;
                        finish(e, m, subject, r.confidence, r.coverage, null, null);
                        return true;
                    }
                } else {
                    MaskUtils.recycle(r.mask, r.fallback);
                }
                if (!plate && cov <= 0.75f) {
                    Bitmap subject = trim(MaskUtils.whiteMaskFromAlpha(raw, true));
                    if (subject != null) {
                        finish(e, Method.SILHOUETTE, subject, 0.70f, cov, raw, "Icon shape");
                        return true;
                    }
                }
            }
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "legacy " + e.packageName, t);
            return false;
        } finally {
            MaskUtils.recycle(raw);
        }
    }

    private void finish(IconEntry e, Method method, Bitmap subject, float conf, float cov,
                        Bitmap layer, String layerLabel) {
        e.method = method;
        e.subject = subject;
        e.confidence = conf;
        e.coverage = cov;
        e.layerLabel = layerLabel;
        e.layer = (layer != null && layerLabel != null)
                ? MaskUtils.scale(layer, MaskUtils.PREVIEW, MaskUtils.PREVIEW) : null;
    }

    /** Dominant saturated colour of the original icon, brightened for dark tiles. */
    static int accentColor(Bitmap b) {
        if (b == null || b.isRecycled()) return 0xFFF2F2F3;
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        float[] hsv = new float[3];
        final int BINS = 36;
        double[] wsum = new double[BINS];
        double[][] rgb = new double[BINS][3];
        for (int p : px) {
            if ((p >>> 24) < 128) continue;
            int r = (p >> 16) & 255, g = (p >> 8) & 255, bl = p & 255;
            Color.RGBToHSV(r, g, bl, hsv);
            if (hsv[1] < 0.28f || hsv[2] < 0.25f) continue;
            int bin = Math.min(BINS - 1, (int) (hsv[0] / 360f * BINS));
            double wgt = hsv[1] * (0.35 + 0.65 * hsv[2]);
            wsum[bin] += wgt;
            rgb[bin][0] += r * wgt;
            rgb[bin][1] += g * wgt;
            rgb[bin][2] += bl * wgt;
        }
        int best = -1;
        double bw = 0;
        for (int i = 0; i < BINS; i++) {
            if (wsum[i] > bw) {
                bw = wsum[i];
                best = i;
            }
        }
        if (best < 0 || bw <= 0) return 0xFFF2F2F3;
        int r = (int) Math.round(rgb[best][0] / bw);
        int g = (int) Math.round(rgb[best][1] / bw);
        int bl = (int) Math.round(rgb[best][2] / bw);
        Color.RGBToHSV(r, g, bl, hsv);
        hsv[1] = Math.max(0.45f, Math.min(1f, hsv[1] * 1.20f));
        hsv[2] = Math.max(0.82f, hsv[2]);
        return Color.HSVToColor(hsv);
    }

    private static Bitmap trim(Bitmap mask) {
        Bitmap s = MaskUtils.trimSubject(mask);
        MaskUtils.recycle(mask);
        return s;
    }

    private static Bitmap trimCut(IconCutter.Result r) {
        Bitmap s = MaskUtils.trimSubject(r.mask);
        MaskUtils.recycle(r.mask, r.fallback);
        return s;
    }

    private static boolean isPlateLike(Bitmap bmp, float cov) {
        int[] b = MaskUtils.alphaBounds(bmp, 128);
        if (b == null) return false;
        int w = bmp.getWidth(), h = bmp.getHeight();
        float bw = b[2] - b[0] + 1, bh = b[3] - b[1] + 1;
        float fill = cov * w * h / Math.max(1f, bw * bh);
        return bw >= w * 0.68f && bh >= h * 0.68f && fill >= 0.68f;
    }

    private Drawable loadIcon(IconEntry e) {
        ActivityInfo ai = e.activityInfo;
        if (ai == null) return null;
        ApplicationInfo app = ai.applicationInfo;
        int resId = ai.icon != 0 ? ai.icon : (app != null ? app.icon : 0);
        if (resId != 0 && app != null) {
            Resources res = null;
            try {
                res = pm.getResourcesForApplication(app);
            } catch (Throwable ignored) {}
            if (res != null) {
                Resources.Theme theme = null;
                if (app.theme != 0) {
                    try {
                        theme = res.newTheme();
                        theme.applyStyle(app.theme, true);
                    } catch (Throwable ignored) {
                        theme = null;
                    }
                }
                try {
                    Drawable d = res.getDrawable(resId, theme);
                    if (d != null) return d;
                } catch (Throwable ignored) {}
                try {
                    Drawable d = res.getDrawable(resId, null);
                    if (d != null) return d;
                } catch (Throwable ignored) {}
            }
        }
        try {
            return ai.loadIcon(pm);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static AdaptiveIconDrawable asAdaptive(Drawable d) {
        int depth = 0;
        while (d != null && depth++ < 8) {
            if (d instanceof AdaptiveIconDrawable) return (AdaptiveIconDrawable) d;
            if (d instanceof DrawableWrapper) d = ((DrawableWrapper) d).getDrawable();
            else return null;
        }
        return null;
    }
}
