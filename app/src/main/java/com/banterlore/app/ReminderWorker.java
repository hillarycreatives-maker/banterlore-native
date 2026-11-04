package com.banterlore.app;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

public class ReminderWorker extends Worker {

    public ReminderWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
        super(context, workerParams);
    }

    @NonNull
    @Override
    public Result doWork() {
        NotificationHelper.showNotification(
                getApplicationContext(),
                "Time for a laugh! 🎭",
                "New jokes, memes, and banter are waiting for you inside BanterLore.",
                1002
        );
        return Result.success();
    }
}