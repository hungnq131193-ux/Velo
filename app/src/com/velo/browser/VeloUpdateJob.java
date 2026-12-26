package com.velo.browser;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;

/**
 * (1.3.9) Looks for a new version twice a day while Velo is closed and tells the user in the notification bar.
 * Android runs it together with other jobs when there is a network and the battery is not low: one small request,
 * no service, no alarm that wakes the phone.
 */
public final class VeloUpdateJob extends JobService {

    private static final int JOB_ID = 1390;
    private static final long EVERY_MS = 12L * 3600L * 1000L;

    /** Cheap to call on every start: an existing schedule is left alone, or it would never come due. */
    static void schedule(Context ctx) {
        JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) {
            return;
        }
        try {
            if (js.getPendingJob(JOB_ID) != null) {
                return;
            }
            JobInfo.Builder b = new JobInfo.Builder(JOB_ID, new ComponentName(ctx, VeloUpdateJob.class))
                    .setPeriodic(EVERY_MS, EVERY_MS / 2L)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                b.setRequiresBatteryNotLow(true);
            }
            js.schedule(b.build());
        } catch (RuntimeException e) {
            VeloLog.w("VeloUpdateJob", "not scheduled", e);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        VeloApp.startedInBackground(); // no ad-block lists for a version check
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        VeloExecutors.net(new Runnable() {
            @Override
            public void run() {
                try {
                    VeloUpdateManager.checkInBackground(getApplicationContext());
                } finally {
                    jobFinished(params, false);
                }
            }
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false; // the next period comes anyway
    }
}
