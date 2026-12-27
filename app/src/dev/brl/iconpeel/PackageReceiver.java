package dev.brl.iconpeel;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;

/** Keeps the mask store up to date when apps are installed, updated or removed. */
public class PackageReceiver extends BroadcastReceiver {
    private static final String TAG = "IconPeel";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        Uri data = intent.getData();
        if (action == null || data == null) return;
        final String pkg = data.getSchemeSpecificPart();
        if (pkg == null || pkg.isEmpty()) return;
        final Context app = context.getApplicationContext();
        if (pkg.equals(app.getPackageName())) return;
        // During an update the old package is removed with EXTRA_REPLACING=true;
        // PACKAGE_ADDED / PACKAGE_REPLACED that follows handles it.
        if (Intent.ACTION_PACKAGE_REMOVED.equals(action)
                && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
            return;
        }
        final PendingResult pr = goAsync();
        Thread t = new Thread(() -> {
            try {
                MaskStore.updatePackages(app, new String[]{pkg});
            } catch (Throwable t1) {
                Log.w(TAG, "package receiver " + pkg, t1);
            } finally {
                try {
                    pr.finish();
                } catch (Throwable ignored) {}
            }
        }, "iconpeel-pkg");
        t.setDaemon(true);
        t.start();
    }
}
