package com.kungurai.sync;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.os.Handler;
import android.os.Looper;

/** Job владеет своей попыткой; остановленный job не может закончить новый запуск. */
public class UploadJob extends JobService {
    private final Handler main = new Handler(Looper.getMainLooper());
    private Run active;

    private static final class Run {
        final JobParameters params;
        volatile boolean stopped;
        Thread worker;
        Run(JobParameters params) { this.params = params; }
    }

    @Override public boolean onStartJob(JobParameters params) {
        if (active != null) {
            if (!active.stopped && active.params.getJobId() != params.getJobId()) {
                return false; // другой job ID уже разбирает общую очередь
            }
            stop(active);
        }
        Run run = new Run(params);
        active = run;
        Uploader.jobStarted();
        run.worker = new Thread(() -> {
            boolean done = false;
            try { if (!run.stopped) done = Uploader.uploadAll(getApplicationContext()); }
            finally {
                final boolean retry = !done;
                main.post(() -> {
                    if (active != run || run.stopped) return;
                    active = null;
                    Uploader.finishJob(getApplicationContext(), this, run.params, retry);
                });
            }
        }, "kungur-upload-job");
        run.worker.start();
        return true;
    }

    private void stop(Run run) {
        run.stopped = true;
        if (run.worker != null) run.worker.interrupt();
        Uploader.jobStopped();
        if (active == run) active = null;
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (active != null && active.params.getJobId() == params.getJobId()) stop(active);
        return true;
    }

    @Override public void onDestroy() {
        if (active != null) stop(active);
        super.onDestroy();
    }
}
