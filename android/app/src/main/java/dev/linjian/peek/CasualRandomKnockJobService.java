package dev.linjian.peek;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Finish any one-shot job left behind by a previous installation. */
public final class CasualRandomKnockJobService extends JobService {
    @Override public boolean onStartJob(JobParameters params) {
        return false;
    }
    @Override public boolean onStopJob(JobParameters params) { return false; }
}
