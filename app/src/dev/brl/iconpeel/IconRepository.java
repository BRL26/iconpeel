package dev.brl.iconpeel;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Handler;
import android.os.Looper;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Keeps the extracted list in memory for the process lifetime and runs extraction on one worker. */
final class IconRepository {
    interface Listener {
        void onEntryDone(IconEntry e);

        void onFinished();
    }

    private static IconRepository instance;

    static synchronized IconRepository get() {
        if (instance == null) instance = new IconRepository();
        return instance;
    }

    final List<IconEntry> entries = new ArrayList<>();
    final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "iconpeel-io");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "iconpeel-extract");
        t.setDaemon(true);
        return t;
    });
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Listener listener;
    private boolean started;
    volatile boolean finished;
    volatile int doneCount;

    void setListener(Listener l) {
        listener = l;
    }

    /** Must be called on the main thread. */
    void startOnce(Context appContext) {
        if (started) return;
        started = true;
        Context ctx = appContext.getApplicationContext();
        PackageManager pm = ctx.getPackageManager();
        List<ResolveInfo> ris;
        try {
            ris = pm.queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        } catch (Throwable t) {
            ris = new ArrayList<>();
        }
        Set<String> seen = new HashSet<>();
        List<IconEntry> list = new ArrayList<>();
        for (ResolveInfo ri : ris) {
            ActivityInfo ai = ri.activityInfo;
            if (ai == null) continue;
            String key = ai.packageName + "/" + ai.name;
            if (!seen.add(key)) continue;
            String name;
            try {
                CharSequence cs = ri.loadLabel(pm);
                name = cs != null ? cs.toString().trim() : "";
            } catch (Throwable t) {
                name = "";
            }
            if (name.isEmpty()) name = ai.packageName;
            list.add(new IconEntry(ai.packageName, ai.name, name, ai));
        }
        final Collator collator = Collator.getInstance();
        Collections.sort(list, (a, b) -> {
            int c = collator.compare(a.label, b.label);
            return c != 0 ? c : a.packageName.compareTo(b.packageName);
        });
        entries.clear();
        entries.addAll(list);

        worker.execute(() -> {
            IconExtractor extractor = new IconExtractor(pm);
            for (final IconEntry e : entries) {
                try {
                    extractor.extract(e);
                } catch (Throwable ignored) {
                    e.done = true;
                }
                doneCount++;
                main.post(() -> {
                    Listener l = listener;
                    if (l != null) l.onEntryDone(e);
                });
            }
            finished = true;
            main.post(() -> {
                Listener l = listener;
                if (l != null) l.onFinished();
            });
        });
    }
}
