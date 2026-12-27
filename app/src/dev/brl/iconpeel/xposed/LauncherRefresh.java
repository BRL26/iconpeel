package dev.brl.iconpeel.xposed;

import android.content.pm.LauncherApps;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;

import java.util.ArrayList;
import java.util.Map;

/**
 * In the launcher process: asks the launcher's own LauncherApps.Callback to
 * refresh the apps whose mask or style changed, so icons update without a
 * restart.
 */
final class LauncherRefresh implements MaskClient.Listener {
    private static volatile LauncherApps.Callback callback;
    private static volatile Handler callbackHandler;

    static void capture(Object cb, Handler handler) {
        if (cb instanceof LauncherApps.Callback) {
            callback = (LauncherApps.Callback) cb;
            callbackHandler = handler;
        }
    }

    @Override
    public void onIndexChanged(Map<String, MaskClient.Spec> oldIdx, Map<String, MaskClient.Spec> newIdx) {
        if (oldIdx == null || newIdx == null) return; // initial load
        final LauncherApps.Callback cb = callback;
        if (cb == null) return;
        final ArrayList<String> pkgs = new ArrayList<>();
        for (Map.Entry<String, MaskClient.Spec> e : newIdx.entrySet()) {
            MaskClient.Spec old = oldIdx.get(e.getKey());
            if (old == null || !old.raw.equals(e.getValue().raw)) pkgs.add(e.getKey());
        }
        if (pkgs.isEmpty()) return;
        Runnable r = () -> {
            UserHandle user = UserHandle.getUserHandleForUid(android.os.Process.myUid());
            for (String p : pkgs) {
                try {
                    cb.onPackageChanged(p, user);
                } catch (Throwable ignored) {}
            }
        };
        Handler h = callbackHandler;
        if (h != null) h.post(r);
        else new Handler(Looper.getMainLooper()).post(r);
    }
}
