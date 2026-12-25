package com.planner.app;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Раз в сутки: есть ли новая версия в Google Play (см. UpdateChecker). */
public class UpdateJob extends JobService {

    @Override
    public boolean onStartJob(final JobParameters params) {
        UpdateChecker.check(this, (available, code) -> jobFinished(params, false));
        return true;   // ответ Play придёт асинхронно
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;   // не успели — пусть система повторит
    }
}
