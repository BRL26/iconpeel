package dev.brl.iconpeel.xposed;

import android.graphics.Bitmap;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;

/**
 * Builds the replacement icon for a package: an AdaptiveIconDrawable whose
 * background follows the resolved effect (solid tile, translucent glass tile,
 * or transparent for Clear) and whose foreground is the extracted subject mask
 * tinted with the resolved color. Launchers apply their own shape/cut-out and
 * badges, so translucency/clear are composited by the launcher.
 */
final class ThemedIconFactory {
    static final int TILE = 0xFF1B1C22;
    static final int TINT = 0xFFF2F2F3;
    static final int EFFECT_CLEAR = 2;

    private static final ThreadLocal<Boolean> BUSY = new ThreadLocal<>();

    private ThemedIconFactory() {}

    static Drawable wrap(String pkg, Drawable original) {
        if (pkg == null || pkg.isEmpty()) return null;
        if (original instanceof ThemedAdaptiveIconDrawable) return null;
        if (Boolean.TRUE.equals(BUSY.get())) return null;
        MaskClient.Spec spec;
        Bitmap mask;
        BUSY.set(Boolean.TRUE);
        try {
            spec = MaskClient.getSpec(pkg);
            mask = spec == null ? null : MaskClient.getMask(pkg);
        } catch (Throwable t) {
            spec = null;
            mask = null;
        } finally {
            BUSY.remove();
        }
        if (spec == null || mask == null || mask.isRecycled()) return null;
        try {
            Drawable bg;
            if (spec.effect == EFFECT_CLEAR
                    || ((spec.bgTop >>> 24) == 0 && (spec.bgBottom >>> 24) == 0)) {
                bg = new ColorDrawable(0);
            } else if (spec.bgTop == spec.bgBottom) {
                bg = new ColorDrawable(spec.bgTop);
            } else {
                bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{spec.bgTop, spec.bgBottom});
            }
            Drawable fg = new MaskDrawable(mask, spec.fg);
            return new ThemedAdaptiveIconDrawable(bg, fg);
        } catch (Throwable t) {
            return null;
        }
    }
}
