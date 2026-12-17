package com.serienstream.app;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

/** Every 15 minutes (the Android minimum): fetch what other devices watched and refresh the home row. */
@androidx.annotation.RequiresApi(26)
public class HomeRowJob extends JobService {
    private static final int ID = 1;

    public static void schedule(Context c) {
        JobScheduler scheduler = c.getSystemService(JobScheduler.class);
        if (scheduler.getPendingJob(ID) != null) return;
        scheduler.schedule(new JobInfo.Builder(ID, new ComponentName(c, HomeRowJob.class))
                .setPeriodic(15 * 60 * 1000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true) // survives a reboot
                .build());
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        // update the row even when the sync server is away: local history still counts
        Sync.run(ok -> HomeRow.update(this, () -> jobFinished(params, false)));
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) { return false; }
}
