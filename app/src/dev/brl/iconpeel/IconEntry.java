package dev.brl.iconpeel;

import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;

/** One launcher app and its extracted result. Result fields are filled once by the worker. */
final class IconEntry {
    final String packageName;
    final String activityName;
    final String label;
    final ActivityInfo activityInfo;

    volatile boolean done;
    volatile IconExtractor.Method method;
    volatile float confidence;
    volatile float coverage;
    volatile String layerLabel;
    volatile Bitmap original;   // launched-style icon preview (PREVIEW px)
    volatile Bitmap layer;      // source layer preview (mono / foreground / icon shape), nullable
    volatile Bitmap subject;    // trimmed subject mask (white + alpha), max SUBJECT_MAX px
    volatile Bitmap mask;       // composed 144 px mask for the current margin setting
    volatile int accent = 0xFFF2F2F3; // dominant color of the original icon (for Clear + Auto)

    IconEntry(String packageName, String activityName, String label, ActivityInfo activityInfo) {
        this.packageName = packageName;
        this.activityName = activityName;
        this.label = label;
        this.activityInfo = activityInfo;
    }
}
