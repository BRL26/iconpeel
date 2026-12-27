package dev.brl.iconpeel.xposed;

import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;

/** Marker subclass so hooks never wrap our own icon twice. */
final class ThemedAdaptiveIconDrawable extends AdaptiveIconDrawable {
    ThemedAdaptiveIconDrawable(Drawable background, Drawable foreground) {
        super(background, foreground);
    }
}
