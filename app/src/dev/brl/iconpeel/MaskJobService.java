package dev.brl.iconpeel;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.PersistableBundle;
import android.util.Log;

/** Background full sync on boot / after the app is updated. */
public class MaskJobService extends JobService {
    private static final String TAG = "IconPeel";
    private static final int JOB_ID = 4242;

    static void schedule(Context c) {
        try {
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(c, MaskJobService.class))
                    .setOverrideDeadline(0)
                    .build();
            js.schedule(job);
        } catch (Throwable t) {
            Log.w(TAG, "schedule job", t);
        }
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        final Context app = getApplicationContext();
        Thread t = new Thread(() -> {
            try {
                String[] pkgs = null;
                PersistableBundle p = params.getExtras();
                if (p != null) pkgs = p.getStringArray("packages");
                if (pkgs != null && pkgs.length > 0) MaskStore.updatePackages(app, pkgs);
                else MaskStore.syncAll(app);
            } catch (Throwable t1) {
                Log.w(TAG, "mask job", t1);
            } finally {
                jobFinished(params, false);
            }
        }, "iconpeel-maskjob");
        t.setDaemon(true);
        t.start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
