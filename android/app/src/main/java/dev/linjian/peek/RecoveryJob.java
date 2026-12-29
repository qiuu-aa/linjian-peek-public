package dev.linjian.peek;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.app.job.JobParameters;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

public final class RecoveryJob extends JobService {
    private static final int ID = 40615;

    private static boolean enabled(Context ctx) {
        return !AppPrefs.get(ctx).getBoolean("user_stopped", true)
                && !AppPrefs.server(ctx).isEmpty() && !AppPrefs.token(ctx).isEmpty();
    }

    static void schedule(Context ctx) {
        if (!enabled(ctx)) return;
        try {
            JobScheduler scheduler = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            for (JobInfo job : scheduler.getAllPendingJobs()) if (job.getId() == ID) return;
            JobInfo job = new JobInfo.Builder(ID, new ComponentName(ctx, RecoveryJob.class))
                    .setPeriodic(15 * 60_000L).setPersisted(true).build();
            if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) DebugState.append(ctx, "系统暂未接受服务自检");
        } catch (RuntimeException e) { DebugState.append(ctx, "服务自检登记失败：" + ScreenshotService.shortMsg(e)); }
    }

    static void stop(Context ctx) {
        AppPrefs.get(ctx).edit().putBoolean("user_stopped", true).apply();
        ((JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE)).cancel(ID);
    }

    static void onOpen(Context ctx) {
        if (!enabled(ctx)) return;
        schedule(ctx);
        recover(ctx);
    }

    static void recover(Context ctx) {
        if (CompanionService.isRunning() || !enabled(ctx)) return;
        try {
            Intent intent = new Intent(ctx, CompanionService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(intent);
            else ctx.startService(intent);
        } catch (RuntimeException e) {
            DebugState.append(ctx, "服务暂时无法恢复：" + ScreenshotService.shortMsg(e));
        }
    }

    @Override public boolean onStartJob(JobParameters params) {
        recover(this);
        return false;
    }

    @Override public boolean onStopJob(JobParameters params) { return false; }
}
