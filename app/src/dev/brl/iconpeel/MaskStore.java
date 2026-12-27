package dev.brl.iconpeel;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;

/**
 * Publishes the extracted subjects/masks for the injected icon module and keeps
 * them in sync with installed apps and the current margin/shape settings.
 *
 * Storage (app private, read through MasksProvider):
 *   files/masks/<pkg>.png      composed 144 px mask for the current settings
 *   files/masks/index.txt      <pkg>=<crc32 of mask png>
 *   files/subjects/<pkg>.png   trimmed subject (white + alpha), reused when
 *                              only the margin or shape changes
 *   prefs iconpeel/mask_version  bumped on every visible change; hooked
 *                              processes watch the provider URI and invalidate
 */
final class MaskStore {
    private static final String TAG = "IconPeel";
    static final String PROVIDER_AUTHORITY = "dev.brl.iconpeel.masks";
    static final String OWN = "dev.brl.iconpeel";
    static final String PREFS = "iconpeel";
    static final String META_PREFS = "iconpeel_masks";
    static final String KEY_VERSION = "mask_version";
    static final String KEY_FORCE = "mask_force";
    static final int EXTRACT_VERSION = 2;
    static final Uri BASE_URI = Uri.parse("content://" + PROVIDER_AUTHORITY);

    private static final Object LOCK = new Object();

    private MaskStore() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static SharedPreferences meta(Context c) {
        return c.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE);
    }

    static File masksDir(Context c) {
        File d = new File(c.getFilesDir(), "masks");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    static File subjectsDir(Context c) {
        File d = new File(c.getFilesDir(), "subjects");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    static File maskFile(Context c, String pkg) {
        return new File(masksDir(c), pkg + ".png");
    }

    static File subjectFile(Context c, String pkg) {
        return new File(subjectsDir(c), pkg + ".png");
    }

    static File indexFile(Context c) {
        return new File(masksDir(c), "index.txt");
    }

    static int version(Context c) {
        return prefs(c).getInt(KEY_VERSION, 0);
    }

    static int forceGen(Context c) {
        return prefs(c).getInt(KEY_FORCE, 0);
    }

    static int shape(Context c) {
        int s = prefs(c).getInt("shape", MaskUtils.SHAPE_CIRCLE);
        return s == MaskUtils.SHAPE_SQUARE ? MaskUtils.SHAPE_SQUARE : MaskUtils.SHAPE_CIRCLE;
    }

    static boolean marginOn(Context c) {
        return prefs(c).getBoolean("margin_on", false);
    }

    static int marginPct(Context c) {
        int p = prefs(c).getInt("margin_pct", MaskUtils.DEFAULT_MARGIN_PCT);
        return p < 0 ? 0 : (p > 30 ? 30 : p);
    }

    private static String settingsSig(Context c) {
        return shape(c) + ":" + (marginOn(c) ? 1 : 0) + ":" + marginPct(c);
    }

    // ------------------------------------------------------------ index

    static Map<String, String> readIndex(Context c) {
        synchronized (LOCK) {
            Map<String, String> out = new LinkedHashMap<>();
            File f = indexFile(c);
            if (!f.isFile()) return out;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    int eq = line.indexOf('=');
                    if (eq > 0) out.put(line.substring(0, eq), line.substring(eq + 1));
                }
            } catch (Throwable ignored) {}
            return out;
        }
    }

    private static void writeIndex(Context c, Map<String, String> idx) {
        StringBuilder sb = new StringBuilder(idx.size() * 24);
        for (Map.Entry<String, String> e : idx.entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        writeBytes(indexFile(c), sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static int accentFromMeta(String m) {
        if (m == null) return IconStyle.LIGHT;
        String[] p = m.split(":");
        if (p.length >= 4) {
            try {
                return (int) Long.parseLong(p[3], 16);
            } catch (Throwable ignored) {}
        }
        return IconStyle.LIGHT;
    }

    static Bundle indexBundle(Context c) {
        Map<String, String> idx = readIndex(c);
        Bundle b = new Bundle();
        b.putInt("version", version(c));
        int force = forceGen(c);
        SharedPreferences mp = meta(c);
        String[] arr = new String[idx.size()];
        int i = 0;
        for (Map.Entry<String, String> e : idx.entrySet()) {
            String pkg = e.getKey();
            int accent = accentFromMeta(mp.getString(pkg, null));
            int[] spec = IconStyle.spec(c, pkg, accent);
            // The force generation and the resolved style are part of the stamp
            // so hooked processes and the launcher refresh when any of them change.
            arr[i++] = pkg + "=" + e.getValue() + "@" + force
                    + "|" + spec[0]
                    + "|" + Integer.toHexString(spec[1])
                    + "|" + Integer.toHexString(spec[2])
                    + "|" + Integer.toHexString(spec[3]);
        }
        b.putStringArray("entries", arr);
        return b;
    }

    /**
     * Re-applies everything even when unchanged: bumps the force generation and
     * the version so hooked processes drop their caches and the launcher reloads.
     */
    static void styleChanged(Context c) {
        synchronized (LOCK) {
            prefs(c).edit()
                    .putInt(KEY_FORCE, forceGen(c) + 1)
                    .putInt(KEY_VERSION, version(c) + 1)
                    .commit();
            try {
                c.getContentResolver().notifyChange(BASE_URI, null);
            } catch (Throwable t) {
                Log.w(TAG, "notifyChange", t);
            }
        }
    }

    static void forceApply(Context c) {
        styleChanged(c);
    }

    private static void bumpVersion(Context c) {
        int v = version(c) + 1;
        prefs(c).edit().putInt(KEY_VERSION, v).commit();
        try {
            c.getContentResolver().notifyChange(BASE_URI, null);
        } catch (Throwable t) {
            Log.w(TAG, "notifyChange", t);
        }
    }

    // ------------------------------------------------------------ file helpers

    private static void writeBytes(File f, byte[] data) {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(data);
            }
            if (!tmp.renameTo(f)) {
                try (FileOutputStream out = new FileOutputStream(f)) {
                    out.write(data);
                }
                tmp.delete();
            }
        } catch (Throwable t) {
            Log.w(TAG, "write " + f.getName(), t);
            tmp.delete();
        }
    }

    private static byte[] pngBytes(Bitmap bmp) {
        if (bmp == null) return null;
        ByteArrayOutputStream bos = new ByteArrayOutputStream(4096);
        if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, bos)) return null;
        return bos.toByteArray();
    }

    private static String stamp(byte[] bytes) {
        CRC32 crc = new CRC32();
        crc.update(bytes);
        return Long.toHexString(crc.getValue());
    }

    private static long versionCode(Context c, String pkg) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(pkg, 0);
            return pi.getLongVersionCode();
        } catch (Throwable t) {
            return -1;
        }
    }

    private static boolean deletePkg(Context c, String pkg, Map<String, String> idx) {
        boolean changed = false;
        File m = maskFile(c, pkg);
        if (m.exists() && m.delete()) changed = true;
        File s = subjectFile(c, pkg);
        if (s.exists() && s.delete()) changed = true;
        if (idx.remove(pkg) != null) changed = true;
        if (meta(c).contains(pkg)) {
            meta(c).edit().remove(pkg).commit();
            changed = true;
        }
        return changed;
    }

    // ------------------------------------------------------------ publishing

    /**
     * Writes a trimmed subject (when requested) and its composed mask, updating
     * the index and metadata. Returns true if the mask changed.
     */
    private static boolean publishSubject(Context c, String pkg, Bitmap subject, IconEntry e,
                                          Map<String, String> idx, boolean writeSubject) {
        long vc = versionCode(c, pkg);
        if (vc < 0) return false;
        String method = e != null && e.method != null ? e.method.name() : "?";
        int accent = e != null && e.accent != 0 ? e.accent
                : accentFromMeta(meta(c).getString(pkg, null));
        String metaVal = vc + ":" + EXTRACT_VERSION + ":" + method + ":" + Integer.toHexString(accent);
        boolean metaChanged = !metaVal.equals(meta(c).getString(pkg, null));
        if (writeSubject) {
            File sf = subjectFile(c, pkg);
            if (!sf.isFile() || metaChanged) {
                byte[] sp = pngBytes(subject);
                if (sp != null) writeBytes(sf, sp);
            }
        }
        Bitmap mask = MaskUtils.composeMask(subject, shape(c), marginPct(c), marginOn(c));
        byte[] png = pngBytes(mask);
        mask.recycle();
        if (png == null) return false;
        String st = stamp(png);
        boolean changed = false;
        File mf = maskFile(c, pkg);
        if (!st.equals(idx.get(pkg)) || !mf.isFile()) {
            writeBytes(mf, png);
            idx.put(pkg, st);
            changed = true;
        }
        if (metaChanged) meta(c).edit().putString(pkg, metaVal).commit();
        return changed;
    }

    /** Rebuilds every mask from its stored subject after a margin/shape change. */
    private static boolean rebuildFromSubjects(Context c, Map<String, String> idx) {
        boolean changed = false;
        File[] files = subjectsDir(c).listFiles();
        if (files == null) return false;
        int sh = shape(c);
        int mp = marginPct(c);
        boolean mo = marginOn(c);
        for (File f : files) {
            String name = f.getName();
            if (!name.endsWith(".png")) continue;
            String pkg = name.substring(0, name.length() - 4);
            Bitmap subject = null, mask = null;
            try {
                subject = BitmapFactory.decodeFile(f.getAbsolutePath());
                if (subject == null) continue;
                mask = MaskUtils.composeMask(subject, sh, mp, mo);
                byte[] png = pngBytes(mask);
                if (png == null) continue;
                String st = stamp(png);
                if (!st.equals(idx.get(pkg)) || !maskFile(c, pkg).isFile()) {
                    writeBytes(maskFile(c, pkg), png);
                    idx.put(pkg, st);
                    changed = true;
                }
            } catch (Throwable t) {
                Log.w(TAG, "rebuild " + pkg, t);
            } finally {
                MaskUtils.recycle(subject, mask);
            }
        }
        return changed;
    }

    private static boolean needsExtract(Context c, String pkg) {
        String m = meta(c).getString(pkg, null);
        long vc = versionCode(c, pkg);
        if (vc < 0) return false;
        if (m == null || !m.startsWith(vc + ":" + EXTRACT_VERSION + ":")) return true;
        return !maskFile(c, pkg).isFile() || !subjectFile(c, pkg).isFile();
    }

    private static boolean extractAndPublish(Context c, IconExtractor extractor, String pkg,
                                             ActivityInfo ai, Map<String, String> idx) {
        long vc = versionCode(c, pkg);
        if (vc < 0) return false;
        IconEntry e = new IconEntry(pkg, ai.name, pkg, ai);
        try {
            extractor.extract(e);
        } catch (Throwable t) {
            Log.w(TAG, "extract " + pkg, t);
            e.done = true;
        }
        boolean changed = false;
        if (e.subject == null) {
            if (deletePkg(c, pkg, idx)) changed = true;
            meta(c).edit().putString(pkg, vc + ":" + EXTRACT_VERSION + ":FAIL").commit();
        } else {
            changed = publishSubject(c, pkg, e.subject, e, idx, true);
        }
        MaskUtils.recycle(e.original, e.layer, e.subject, e.mask);
        e.original = null;
        e.layer = null;
        e.subject = null;
        e.mask = null;
        return changed;
    }

    private static List<ResolveInfo> launchable(PackageManager pm, String pkg) {
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        if (pkg != null) i.setPackage(pkg);
        try {
            List<ResolveInfo> ris = pm.queryIntentActivities(i, 0);
            return ris != null ? ris : new ArrayList<ResolveInfo>();
        } catch (Throwable t) {
            return new ArrayList<ResolveInfo>();
        }
    }

    private static ActivityInfo pick(ResolveInfo ri) {
        if (ri == null) return null;
        ActivityInfo ai = ri.activityInfo;
        if (ai == null || ai.packageName == null) return null;
        return ai;
    }

    // ------------------------------------------------------------ public entry points

    /**
     * Called from the UI with already-extracted entries: publishes them using
     * the current settings. Does not re-extract.
     */
    static boolean publishEntries(Context c, List<IconEntry> entries) {
        synchronized (LOCK) {
            Map<String, String> idx = readIndex(c);
            boolean changed = false;
            Set<String> seen = new HashSet<>();
            if (entries != null) {
                for (IconEntry e : entries) {
                    if (e == null || e.packageName == null) continue;
                    if (!seen.add(e.packageName)) continue;
                    if (!e.done || e.subject == null) continue;
                    try {
                        if (publishSubject(c, e.packageName, e.subject, e, idx, true)) changed = true;
                    } catch (Throwable t) {
                        Log.w(TAG, "publish " + e.packageName, t);
                    }
                }
            }
            String sig = settingsSig(c);
            if (!sig.equals(meta(c).getString("settings", null))) {
                meta(c).edit().putString("settings", sig).commit();
            }
            if (changed) {
                writeIndex(c, idx);
                bumpVersion(c);
            }
            return changed;
        }
    }

    /** Full sync: rebuild on settings change, extract new/changed apps, drop stale masks. */
    static boolean syncAll(Context c) {
        synchronized (LOCK) {
            Map<String, String> idx = readIndex(c);
            boolean changed = false;
            String sig = settingsSig(c);
            SharedPreferences mp = meta(c);
            if (!sig.equals(mp.getString("settings", null))) {
                changed |= rebuildFromSubjects(c, idx);
                mp.edit().putString("settings", sig).commit();
            }

            PackageManager pm = c.getPackageManager();
            Map<String, ActivityInfo> perPkg = new LinkedHashMap<>();
            List<ResolveInfo> ris = launchable(pm, null);
            for (ResolveInfo ri : ris) {
                ActivityInfo ai = pick(ri);
                if (ai == null) continue;
                if (!perPkg.containsKey(ai.packageName)) perPkg.put(ai.packageName, ai);
            }

            IconExtractor extractor = new IconExtractor(pm);
            for (Map.Entry<String, ActivityInfo> en : perPkg.entrySet()) {
                String pkg = en.getKey();
                if (needsExtract(c, pkg)) {
                    if (extractAndPublish(c, extractor, pkg, en.getValue(), idx)) changed = true;
                }
            }

            // stale packages (uninstalled or no longer launchable)
            for (String pkg : new ArrayList<>(idx.keySet())) {
                if (!perPkg.containsKey(pkg)) {
                    if (deletePkg(c, pkg, idx)) changed = true;
                }
            }
            File[] masks = masksDir(c).listFiles();
            if (masks != null) {
                for (File f : masks) {
                    String n = f.getName();
                    if (!n.endsWith(".png")) continue;
                    String pkg = n.substring(0, n.length() - 4);
                    if (!perPkg.containsKey(pkg)) {
                        if (f.delete()) changed = true;
                        idx.remove(pkg);
                        File sf = subjectFile(c, pkg);
                        if (sf.exists()) sf.delete();
                        if (meta(c).contains(pkg)) meta(c).edit().remove(pkg).commit();
                    }
                }
            }
            File[] subs = subjectsDir(c).listFiles();
            if (subs != null) {
                for (File f : subs) {
                    String n = f.getName();
                    if (!n.endsWith(".png")) continue;
                    String pkg = n.substring(0, n.length() - 4);
                    if (!perPkg.containsKey(pkg)) {
                        f.delete();
                        File mf = maskFile(c, pkg);
                        if (mf.exists()) mf.delete();
                        idx.remove(pkg);
                    }
                }
            }

            if (changed) {
                writeIndex(c, idx);
                bumpVersion(c);
            }
            return changed;
        }
    }

    /** Re-extracts (or drops) the given packages, e.g. after install/update/removal. */
    static boolean updatePackages(Context c, String[] pkgs) {
        if (pkgs == null) return false;
        synchronized (LOCK) {
            Map<String, String> idx = readIndex(c);
            boolean changed = false;
            String sig = settingsSig(c);
            SharedPreferences mp = meta(c);
            if (!sig.equals(mp.getString("settings", null))) {
                changed |= rebuildFromSubjects(c, idx);
                mp.edit().putString("settings", sig).commit();
            }
            PackageManager pm = c.getPackageManager();
            IconExtractor extractor = new IconExtractor(pm);
            for (String pkg : pkgs) {
                if (pkg == null || pkg.isEmpty()) continue;
                List<ResolveInfo> ris = launchable(pm, pkg);
                ActivityInfo ai = null;
                for (ResolveInfo ri : ris) {
                    ai = pick(ri);
                    if (ai != null) break;
                }
                if (ai == null) {
                    if (deletePkg(c, pkg, idx)) changed = true;
                    continue;
                }
                if (extractAndPublish(c, extractor, pkg, ai, idx)) changed = true;
            }
            if (changed) {
                writeIndex(c, idx);
                bumpVersion(c);
            }
            return changed;
        }
    }
}
