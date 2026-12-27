package dev.brl.iconpeel.xposed;

import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * Per-process cache of the masks and styles published by Icon Peel.
 * Index entries are "pkg=crc@force|effect|fg|bgTop|bgBottom"; a small LRU keeps
 * decoded masks. The index is fetched once and refreshed when the provider URI
 * changes.
 */
final class MaskClient {
    static final String TAG = "IconPeelX";
    static final String AUTHORITY = "dev.brl.iconpeel.masks";
    static final Uri BASE = Uri.parse("content://" + AUTHORITY);
    static final String OWN = "dev.brl.iconpeel";

    static final class Spec {
        final String raw;
        final int effect;
        final int fg;
        final int bgTop;
        final int bgBottom;

        Spec(String raw, int effect, int fg, int bgTop, int bgBottom) {
            this.raw = raw;
            this.effect = effect;
            this.fg = fg;
            this.bgTop = bgTop;
            this.bgBottom = bgBottom;
        }
    }

    interface Listener {
        void onIndexChanged(Map<String, Spec> oldIdx, Map<String, Spec> newIdx);
    }

    private static final Object LOCK = new Object();
    private static volatile Map<String, Spec> index;
    private static volatile int version = -1;
    private static volatile boolean dirty = true;
    private static boolean observerRegistered;
    private static long lastFail;
    private static Listener listener;
    private static Context app;
    private static final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(3 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value == null ? 0 : value.getByteCount();
        }
    };

    private MaskClient() {}

    static void setListener(Listener l) {
        listener = l;
    }

    static Context appContext() {
        Context a = app;
        if (a != null) return a;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method cur = at.getMethod("currentApplication");
            Object v = cur.invoke(null);
            if (v instanceof Context) {
                app = (Context) v;
                return app;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void registerObserverLocked(final Context ctx) {
        if (observerRegistered || ctx == null) return;
        try {
            ContentObserver obs = new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override
                public void onChange(boolean selfChange) {
                    onChange(selfChange, null);
                }

                @Override
                public void onChange(boolean selfChange, Uri uri) {
                    dirty = true;
                    Context c = app;
                    if (c != null && listener != null) {
                        try {
                            ensureIndex(c, false);
                        } catch (Throwable ignored) {}
                    }
                }
            };
            ctx.getContentResolver().registerContentObserver(BASE, false, obs);
            observerRegistered = true;
        } catch (Throwable ignored) {}
    }

    private static Spec parseSpec(String value) {
        if (value == null) return null;
        String[] parts = value.split("\\|");
        int effect = 0;
        int fg = 0xFFF2F2F3;
        int bgTop = 0xFF1B1C22;
        int bgBottom = 0xFF1B1C22;
        if (parts.length >= 5) {
            try {
                effect = Integer.parseInt(parts[1]);
                fg = (int) Long.parseLong(parts[2], 16);
                bgTop = (int) Long.parseLong(parts[3], 16);
                bgBottom = (int) Long.parseLong(parts[4], 16);
            } catch (Throwable ignored) {}
        }
        return new Spec(value, effect, fg, bgTop, bgBottom);
    }

    private static boolean sameMaps(Map<String, Spec> a, Map<String, Spec> b) {
        if (a == b) return true;
        if (a == null || b == null || a.size() != b.size()) return false;
        for (Map.Entry<String, Spec> e : a.entrySet()) {
            Spec o = b.get(e.getKey());
            if (o == null || !o.raw.equals(e.getValue().raw)) return false;
        }
        return true;
    }

    static boolean ensureIndex(Context ctx, boolean force) {
        if (ctx == null) return false;
        if (!force && !dirty && index != null) return true;
        Map<String, Spec> prev;
        Map<String, Spec> next;
        Listener l;
        boolean mapsChanged;
        synchronized (LOCK) {
            if (!force && !dirty && index != null) return true;
            long now = System.currentTimeMillis();
            if (!force && now - lastFail < 2000) return index != null;
            try {
                Bundle b = ctx.getContentResolver().call(BASE, "index", null, null);
                if (b == null) {
                    lastFail = now;
                    return index != null;
                }
                int ver = b.getInt("version", 0);
                String[] arr = b.getStringArray("entries");
                HashMap<String, Spec> n = new HashMap<>();
                if (arr != null) {
                    for (String s : arr) {
                        int eq = s == null ? -1 : s.indexOf('=');
                        if (eq <= 0) continue;
                        String pkg = s.substring(0, eq);
                        Spec spec = parseSpec(s.substring(eq + 1));
                        if (spec != null) n.put(pkg, spec);
                    }
                }
                prev = index;
                next = n;
                mapsChanged = !sameMaps(prev, next);
                index = next;
                version = ver;
                dirty = false;
                if (mapsChanged) cache.evictAll();
                if (!observerRegistered) registerObserverLocked(ctx);
                l = listener;
            } catch (Throwable t) {
                lastFail = now;
                return index != null;
            }
        }
        if (mapsChanged && l != null) {
            try {
                l.onIndexChanged(prev, next);
            } catch (Throwable t) {
                Log.w(TAG, "index listener", t);
            }
        }
        return true;
    }

    static int currentVersion() {
        Context c = appContext();
        if (c != null) ensureIndex(c, false);
        return version < 0 ? 0 : version;
    }

    static boolean isActive() {
        Context c = appContext();
        if (c == null) return false;
        if (!ensureIndex(c, false)) return false;
        Map<String, Spec> idx = index;
        return idx != null && !idx.isEmpty();
    }

    static Spec getSpec(String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        Context c = appContext();
        if (c == null) return null;
        Map<String, Spec> idx = index;
        if (dirty || idx == null) {
            ensureIndex(c, false);
            idx = index;
        }
        return idx == null ? null : idx.get(pkg);
    }

    static Bitmap getMask(String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        Context c = appContext();
        if (c == null) return null;
        Map<String, Spec> idx = index;
        if (dirty || idx == null) {
            ensureIndex(c, false);
            idx = index;
        }
        if (idx == null || !idx.containsKey(pkg)) return null;
        Bitmap b = cache.get(pkg);
        if (b != null && !b.isRecycled()) return b;
        try (InputStream in = c.getContentResolver().openInputStream(
                Uri.parse("content://" + AUTHORITY + "/" + pkg))) {
            if (in == null) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            b = BitmapFactory.decodeStream(in, null, o);
            if (b != null && !b.isRecycled()) {
                cache.put(pkg, b);
                return b;
            }
        } catch (Throwable ignored) {}
        return null;
    }
}
