package dev.brl.iconpeel.xposed;

import android.app.ActivityManager;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ComponentInfo;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageItemInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * libxposed API 102 module embedded in the Icon Peel APK.
 *
 * System-wide icon replacement:
 *  - every app process: ApplicationPackageManager.loadUnbadgedItemIcon (the
 *    chokepoint behind PackageItemInfo.loadIcon/loadUnbadgedIcon, PM.getApplicationIcon,
 *    getActivityIcon, Settings, share sheet, SystemUI notification icons) and
 *    LauncherActivityInfo.getIcon(int);
 *  - launcher: IconProvider.getIcon(...) / getAppDefinedIcon(...), recents via
 *    TaskIconCache.getIcon(TaskDescription,int) -> null (falls back to the app
 *    icon path), IconProvider.getStateForApp appends the mask version so the
 *    persisted icon cache goes stale on every publish, and LauncherApps
 *    callbacks are captured to refresh icons when masks change;
 *  - system_server: AppsFilterBase.shouldFilterApplication lets all processes
 *    see and query Icon Peel's mask provider.
 */
public final class IconPeelModule extends XposedModule {
    private static final String TAG = "IconPeelX";
    private static final String OWN = "dev.brl.iconpeel";
    private static final AtomicBoolean APP_HOOKED = new AtomicBoolean(false);

    private static final ConcurrentHashMap<Class<?>, Method> APPEND_METHODS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, Method> PKG_NAME_METHODS = new ConcurrentHashMap<>();

    @Override
    public void onSystemServerStarting(XposedModuleInterface.SystemServerStartingParam param) {
        try {
            ClassLoader cl = param.getClassLoader();
            Class<?> af = Class.forName("com.android.server.pm.AppsFilterBase", false, cl);
            for (Method m : af.getDeclaredMethods()) {
                if (!"shouldFilterApplication".equals(m.getName()) || m.getParameterCount() < 4) continue;
                m.setAccessible(true);
                hook(m, chain -> {
                    Object r = chain.proceed();
                    try {
                        if (Boolean.TRUE.equals(r)) {
                            Object target = chain.getArg(3);
                            if (target != null && OWN.equals(packageNameOf(target))) return Boolean.FALSE;
                        }
                    } catch (Throwable ignored) {}
                    return r;
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "system hooks", t);
        }
    }

    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam param) {
        try {
            if (!param.isFirstPackage()) return;
            if (android.os.Process.myUid() == 1000) return; // system_server handled above
            final String pkg = param.getPackageName();
            if (pkg == null || OWN.equals(pkg)) return;
            if (!APP_HOOKED.compareAndSet(false, true)) return;
            ClassLoader cl = param.getClassLoader();
            installAppHooks(cl);
            if (isLauncher(pkg)) installLauncherHooks(cl);
        } catch (Throwable t) {
            Log.w(TAG, "onPackageReady", t);
        }
    }

    private static boolean isLauncher(String pkg) {
        return "com.nothing.launcher".equals(pkg)
                || "com.android.launcher3".equals(pkg)
                || "app.lawnchair".equals(pkg)
                || pkg.contains("launcher");
    }

    // ------------------------------------------------------------ hooks

    private void hook(Method m, XposedInterface.Hooker hooker) {
        if (m == null) return;
        try {
            hook(m).intercept(hooker);
        } catch (Throwable t) {
            Log.w(TAG, "hook " + m, t);
        }
    }

    private void installAppHooks(ClassLoader cl) {
        try {
            Class<?> apm = Class.forName("android.app.ApplicationPackageManager", false, cl);
            Method m = declared(apm, "loadUnbadgedItemIcon", PackageItemInfo.class, ApplicationInfo.class);
            hook(m, chain -> {
                Object r = chain.proceed();
                try {
                    if (r instanceof Drawable) {
                        String p = null;
                        Object a0 = chain.getArg(0);
                        if (a0 instanceof PackageItemInfo) p = ((PackageItemInfo) a0).packageName;
                        if (p == null) {
                            Object a1 = chain.getArg(1);
                            if (a1 instanceof ApplicationInfo) p = ((ApplicationInfo) a1).packageName;
                        }
                        Drawable themed = ThemedIconFactory.wrap(p, (Drawable) r);
                        if (themed != null) return themed;
                    }
                } catch (Throwable ignored) {}
                return r;
            });
        } catch (Throwable t) {
            Log.w(TAG, "app hooks", t);
        }
        try {
            Method m = declared(LauncherActivityInfo.class, "getIcon", int.class);
            hook(m, chain -> {
                Object r = chain.proceed();
                try {
                    if (r instanceof Drawable) {
                        Object t0 = chain.getThisObject();
                        String p = null;
                        if (t0 instanceof LauncherActivityInfo) {
                            ActivityInfo ai = ((LauncherActivityInfo) t0).getActivityInfo();
                            if (ai != null) p = ai.packageName;
                        }
                        Drawable themed = ThemedIconFactory.wrap(p, (Drawable) r);
                        if (themed != null) return themed;
                    }
                } catch (Throwable ignored) {}
                return r;
            });
        } catch (Throwable t) {
            Log.w(TAG, "launcher activity icon hook", t);
        }
    }

    private void installLauncherHooks(ClassLoader cl) {
        MaskClient.setListener(new LauncherRefresh());
        // The Nothing icon pipeline renders adaptive icons full-bleed: it fills the
        // bitmap black first and clears the alpha, which turns our translucent/clear
        // backgrounds opaque. Re-render our icon onto transparency (like the icon
        // pack path does) after the factory returns.
        try {
            Class<?> bif = Class.forName("com.android.launcher3.icons.BaseIconFactory", false, cl);
            Class<?> opts = Class.forName("com.android.launcher3.icons.BaseIconFactory$IconOptions", false, cl);
            Method m = declared(bif, "createBadgedIconBitmap", Drawable.class, opts);
            m.setAccessible(true);
            hook(m, chain -> {
                Object r = chain.proceed();
                try {
                    Object d = chain.getArg(0);
                    if (d instanceof ThemedAdaptiveIconDrawable && r != null) {
                        Object b = r.getClass().getField("icon").get(r);
                        if (b instanceof Bitmap) {
                            Bitmap bmp = (Bitmap) b;
                            int w = bmp.getWidth(), h = bmp.getHeight();
                            if (w > 0 && h > 0 && bmp.isMutable()) {
                                Canvas c = new Canvas(bmp);
                                c.drawColor(0, PorterDuff.Mode.CLEAR);
                                Drawable bg = ((ThemedAdaptiveIconDrawable) d).getBackground();
                                Drawable fg = ((ThemedAdaptiveIconDrawable) d).getForeground();
                                if (bg != null) {
                                    bg.setBounds(0, 0, w, h);
                                    bg.draw(c);
                                }
                                if (fg != null) {
                                    fg.setBounds(0, 0, w, h);
                                    fg.draw(c);
                                }
                                bmp.setHasAlpha(true);
                            }
                        }
                    }
                } catch (Throwable ignored) {}
                return r;
            });
        } catch (Throwable t) {
            Log.w(TAG, "icon factory hook", t);
        }
        try {
            Class<?> ip = Class.forName("com.android.launcher3.icons.IconProvider", false, cl);
            for (Method m : ip.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers())) continue;
                String n = m.getName();
                Class<?>[] pt = m.getParameterTypes();
                if ("getIcon".equals(n) && pt.length == 2 && pt[1] == int.class
                        && (pt[0] == ComponentInfo.class || pt[0] == ApplicationInfo.class)) {
                    m.setAccessible(true);
                    hook(m, chain -> {
                        Object r = chain.proceed();
                        try {
                            if (r instanceof Drawable) {
                                Object a0 = chain.getArg(0);
                                String p = a0 instanceof PackageItemInfo ? ((PackageItemInfo) a0).packageName : null;
                                if (p == null && a0 instanceof ApplicationInfo) p = ((ApplicationInfo) a0).packageName;
                                Drawable themed = ThemedIconFactory.wrap(p, (Drawable) r);
                                if (themed != null) return themed;
                            }
                        } catch (Throwable ignored) {}
                        return r;
                    });
                } else if ("getIcon".equals(n) && pt.length == 4
                        && pt[0] == PackageItemInfo.class && pt[1] == ApplicationInfo.class
                        && pt[2] == int.class && pt[3] == java.util.function.Supplier.class) {
                    // The internal path also builds the live clock/calendar drawables
                    // (ClockDrawableWrapper); replace those too so the clock is themed.
                    m.setAccessible(true);
                    hook(m, chain -> {
                        Object r = chain.proceed();
                        try {
                            if (r instanceof Drawable) {
                                Object a0 = chain.getArg(0);
                                String p = a0 instanceof PackageItemInfo ? ((PackageItemInfo) a0).packageName : null;
                                if (p == null) {
                                    Object a1 = chain.getArg(1);
                                    if (a1 instanceof ApplicationInfo) p = ((ApplicationInfo) a1).packageName;
                                }
                                Drawable themed = ThemedIconFactory.wrap(p, (Drawable) r);
                                if (themed != null) return themed;
                            }
                        } catch (Throwable ignored) {}
                        return r;
                    });
                } else if ("getAppDefinedIcon".equals(n) && pt.length == 2 && pt[0] == ApplicationInfo.class) {
                    m.setAccessible(true);
                    hook(m, chain -> {
                        Object r = chain.proceed();
                        try {
                            if (r instanceof Drawable) {
                                Object a0 = chain.getArg(0);
                                String p = a0 instanceof ApplicationInfo ? ((ApplicationInfo) a0).packageName : null;
                                Drawable themed = ThemedIconFactory.wrap(p, (Drawable) r);
                                if (themed != null) return themed;
                            }
                        } catch (Throwable ignored) {}
                        return r;
                    });
                } else if ("getStateForApp".equals(n) && pt.length == 1 && pt[0] == ApplicationInfo.class) {
                    hook(m, chain -> {
                        Object r = chain.proceed();
                        try {
                            if (r != null) {
                                int v = MaskClient.currentVersion();
                                if (v > 0) {
                                    if (r instanceof String) return r + ";iconpeel=" + v;
                                    Object appended = appendPersisted(r, "iconpeel=" + v);
                                    if (appended != null) return appended;
                                }
                            }
                        } catch (Throwable ignored) {}
                        return r;
                    });
                }
            }
        } catch (ClassNotFoundException ignored) {
        } catch (Throwable t) {
            Log.w(TAG, "launcher icon provider hooks", t);
        }
        try {
            Class<?> tic = Class.forName("com.android.quickstep.TaskIconCache", false, cl);
            for (Method m : tic.getDeclaredMethods()) {
                if (!"getIcon".equals(m.getName()) || m.getParameterCount() != 2) continue;
                if (m.getParameterTypes()[0] != ActivityManager.TaskDescription.class) continue;
                m.setAccessible(true);
                hook(m, chain -> {
                    try {
                        if (MaskClient.isActive()) return null;
                    } catch (Throwable ignored) {}
                    return chain.proceed();
                });
            }
        } catch (ClassNotFoundException ignored) {
        } catch (Throwable t) {
            Log.w(TAG, "task icon hook", t);
        }
        try {
            for (Method m : LauncherApps.class.getDeclaredMethods()) {
                if (!"registerCallback".equals(m.getName())) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length < 1 || pt[0] != LauncherApps.Callback.class) continue;
                m.setAccessible(true);
                hook(m, chain -> {
                    Object r = chain.proceed();
                    try {
                        Object cb = chain.getArg(0);
                        Object h = pt.length >= 2 ? chain.getArg(1) : null;
                        LauncherRefresh.capture(cb, h instanceof Handler ? (Handler) h : null);
                    } catch (Throwable ignored) {}
                    return r;
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "launcher callback hook", t);
        }
    }

    // ------------------------------------------------------------ reflection helpers

    private static Method declared(Class<?> c, String name, Class<?>... params) {
        try {
            Method m = c.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object appendPersisted(Object state, String tag) {
        Class<?> c = state.getClass();
        Method m = APPEND_METHODS.get(c);
        if (m == null) {
            try {
                m = c.getMethod("withAdditionalValues", String[].class);
                m.setAccessible(true);
                APPEND_METHODS.put(c, m);
            } catch (Throwable t) {
                return null;
            }
        }
        try {
            return m.invoke(state, (Object) new String[]{tag});
        } catch (Throwable t) {
            return null;
        }
    }

    private static String packageNameOf(Object state) {
        if (state == null) return null;
        Class<?> c = state.getClass();
        Method m = PKG_NAME_METHODS.get(c);
        if (m == null) {
            try {
                m = c.getMethod("getPackageName");
                m.setAccessible(true);
                PKG_NAME_METHODS.put(c, m);
            } catch (Throwable t) {
                return null;
            }
        }
        try {
            Object v = m.invoke(state);
            return v instanceof String ? (String) v : null;
        } catch (Throwable t) {
            return null;
        }
    }
}
