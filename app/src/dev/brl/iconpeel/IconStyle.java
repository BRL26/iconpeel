package dev.brl.iconpeel;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;

/**
 * Icon effect (background style) and color resolution shared by the UI, the
 * provider index and the injected module.
 *
 * Effects: Solid dark tile, Translucent frosted glass (the real Nothing
 * "container_frosted_backdrop" tint; the launcher composites the alpha over the
 * live wallpaper), Clear (subject only).
 * Colors:  Auto (Nothing neutral ink; the icon's accent on Clear),
 *          Material (Material You system palette), Custom (user color).
 * A per-app override of the effect can be stored as prefs "fx_<pkg>".
 */
final class IconStyle {
    static final int SOLID = 0;
    static final int TRANSLUCENT = 1;
    static final int CLEAR = 2;

    static final int AUTO = 0;
    static final int MATERIAL = 1;
    static final int CUSTOM = 2;

    static final int TILE = 0xFF1B1C22;
    static final int LIGHT = 0xFFF2F2F3;
    /** Fallbacks for Nothing OS's container_frosted_backdrop token (dark / light). */
    static final int GLASS_DARK = 0x66000000;
    static final int GLASS_LIGHT = 0x66FFFFFF;

    static final String KEY_EFFECT = "effect";
    static final String KEY_COLOR_MODE = "color_mode";
    static final String KEY_CUSTOM_COLOR = "custom_color";

    private IconStyle() {}

    static int globalEffect(Context c) {
        int e = MaskStore.prefs(c).getInt(KEY_EFFECT, SOLID);
        return (e == SOLID || e == TRANSLUCENT || e == CLEAR) ? e : SOLID;
    }

    static boolean hasOverride(Context c, String pkg) {
        return MaskStore.prefs(c).contains("fx_" + pkg);
    }

    static int effectFor(Context c, String pkg) {
        SharedPreferences p = MaskStore.prefs(c);
        String k = "fx_" + pkg;
        if (p.contains(k)) {
            int e = p.getInt(k, SOLID);
            if (e == SOLID || e == TRANSLUCENT || e == CLEAR) return e;
        }
        return globalEffect(c);
    }

    static int colorMode(Context c) {
        int m = MaskStore.prefs(c).getInt(KEY_COLOR_MODE, AUTO);
        return (m == AUTO || m == MATERIAL || m == CUSTOM) ? m : AUTO;
    }

    static int customColor(Context c) {
        int col = MaskStore.prefs(c).getInt(KEY_CUSTOM_COLOR, LIGHT);
        return (col >>> 24) == 0 ? (col | 0xFF000000) : col;
    }

    static boolean isNight(Context c) {
        return (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private static int sysColor(Context c, int resId, int fallback) {
        try {
            return c.getColor(resId);
        } catch (Throwable t) {
            return fallback;
        }
    }

    /** Nothing OS frosted glass tint (with its alpha), like the native widgets. */
    static int frosted(Context c) {
        try {
            Context pc = c.createPackageContext("com.nothing.dynamiccolor", Context.CONTEXT_IGNORE_SECURITY);
            Resources r = pc.getResources();
            int id = r.getIdentifier("container_frosted_backdrop", "color", "com.nothing.dynamiccolor");
            if (id != 0) return r.getColor(id, pc.getTheme());
        } catch (Throwable ignored) {}
        return isNight(c) ? GLASS_DARK : GLASS_LIGHT;
    }

    /** {bgTop, bgBottom}; both 0 for a clear background. */
    static int[] background(Context c, int effect, int mode) {
        if (effect == CLEAR) return new int[]{0, 0};
        if (effect == TRANSLUCENT) {
            int glass = frosted(c);
            return new int[]{glass, glass};
        }
        if (mode == MATERIAL) {
            boolean night = isNight(c);
            int surf = sysColor(c, night ? android.R.color.system_neutral1_900
                    : android.R.color.system_neutral1_50, TILE);
            int opaque = surf | 0xFF000000;
            return new int[]{opaque, opaque};
        }
        return new int[]{TILE, TILE};
    }

    static int foreground(Context c, int effect, int mode, int accent) {
        if (mode == CUSTOM) return customColor(c);
        if (mode == MATERIAL) {
            boolean night = isNight(c);
            return sysColor(c, night ? android.R.color.system_accent1_200
                    : android.R.color.system_accent1_600, LIGHT);
        }
        // AUTO: Nothing's neutral ink (light glyph in dark mode, dark glyph in light mode)
        if (effect == CLEAR && accent != 0) return accent;
        boolean night = isNight(c);
        return sysColor(c, night ? android.R.color.system_neutral1_50
                : android.R.color.system_neutral1_900, night ? LIGHT : 0xFF1B1C22);
    }

    /** {effect, fg, bgTop, bgBottom} for one package. */
    static int[] spec(Context c, String pkg, int accent) {
        int effect = effectFor(c, pkg);
        int mode = colorMode(c);
        int fg = foreground(c, effect, mode, accent);
        int[] bg = background(c, effect, mode);
        return new int[]{effect, fg, bg[0], bg[1]};
    }
}
