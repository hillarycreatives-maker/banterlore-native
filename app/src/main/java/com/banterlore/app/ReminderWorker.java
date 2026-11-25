package com.banterlore.app;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

/**
 * Legacy 10-hour "Time for a Laugh" reminder worker — intentionally disabled
 * so users are never bothered by generic periodic reminders.
 */
public class ReminderWorker extends Worker {

    public ReminderWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
        super(context, workerParams);
    }

    @NonNull
    @Override
    public Result doWork() {
        ReminderScheduler.cancelReminder(getApplicationContext());
        return Result.success();
    }
}