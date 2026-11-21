package com.banterlore.app;

import android.content.Context;
import android.text.TextUtils;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

/**
 * Fires scheduled Upcoming Livestream "Remind Me" push notifications reliably
 * via WorkManager even when the app has been backgrounded or closed.
 */
public class LiveReminderWorker extends Worker {

    public static final String KEY_REMINDER_ID = "reminder_id";
    public static final String KEY_TITLE = "title";
    public static final String KEY_MESSAGE = "message";
    public static final String KEY_ROUTE = "route";
    public static final String KEY_IMAGE_URL = "image_url";
    public static final String KEY_USER_ID = "user_id";

    public LiveReminderWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
        super(context, workerParams);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context appContext = getApplicationContext();
        String reminderId = getInputData().getString(KEY_REMINDER_ID);
        String title = getInputData().getString(KEY_TITLE);
        String message = getInputData().getString(KEY_MESSAGE);
        String route = getInputData().getString(KEY_ROUTE);
        String imageUrl = getInputData().getString(KEY_IMAGE_URL);
        String userId = getInputData().getString(KEY_USER_ID);

        if (TextUtils.isEmpty(reminderId)) {
            return Result.success();
        }
        String dedupKey = "live_rem_fired_" + reminderId.trim();
        if (NotificationHelper.wasAlreadyNotified(appContext, dedupKey)) {
            return Result.success();
        }
        NotificationHelper.markAsNotified(appContext, dedupKey);

        int nid = Math.abs(("live_rem_" + reminderId.trim()).hashCode());
        String safeTitle = !TextUtils.isEmpty(title) ? title : "Upcoming Livestream Starting";
        String safeMessage = !TextUtils.isEmpty(message) ? message : "A livestream you set a reminder for is starting now.";
        String safeRoute = !TextUtils.isEmpty(route) ? route : "/live";

        NotificationHelper.showNotification(
                appContext,
                safeTitle,
                safeMessage,
                nid,
                safeRoute,
                "live",
                !TextUtils.isEmpty(imageUrl) ? imageUrl : null,
                !TextUtils.isEmpty(userId) ? userId : NotificationHelper.getCurrentAccountId(appContext),
                null,
                null,
                null
        );
        return Result.success();
    }
}
