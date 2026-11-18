package com.banterlore.app;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import com.banterlore.app.upload.SupabaseClient;
import java.util.concurrent.TimeUnit;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONObject;

public class ReminderWorker extends Worker {

    public ReminderWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
        super(context, workerParams);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context appContext = getApplicationContext();
        String title = "Time for a Laugh on BanterLore";
        String message = "Fresh comedy, trending stories, and creator banter you have not watched yet are waiting for you on BanterLore.";
        String route = "/";

        try {
            SupabaseClient.init(appContext);
            String token = SupabaseClient.INSTANCE.getCurrentUserToken();
            String userId = SupabaseClient.INSTANCE.getCurrentUserId();
            if (token != null && !token.trim().isEmpty() && userId != null && !userId.trim().isEmpty()) {
                OkHttpClient client = new OkHttpClient.Builder()
                        .connectTimeout(12, TimeUnit.SECONDS)
                        .readTimeout(15, TimeUnit.SECONDS)
                        .build();
                JSONObject bodyObj = new JSONObject();
                bodyObj.put("p_watched_post_ids", new JSONArray());
                RequestBody reqBody = RequestBody.create(
                        bodyObj.toString(),
                        MediaType.parse("application/json; charset=utf-8")
                );
                Request req = new Request.Builder()
                        .url(SupabaseClient.SUPABASE_URL + "/rest/v1/rpc/sync_personal_social_alerts")
                        .addHeader("apikey", SupabaseClient.ANON_KEY)
                        .addHeader("Authorization", "Bearer " + token)
                        .post(reqBody)
                        .build();
                try (Response resp = client.newCall(req).execute()) {
                    if (resp.isSuccessful() && resp.body() != null) {
                        JSONObject resJson = new JSONObject(resp.body().string());
                        JSONArray created = resJson.optJSONArray("created");
                        if (created != null && created.length() > 0) {
                            for (int i = 0; i < created.length(); i++) {
                                JSONObject item = created.optJSONObject(i);
                                if (item == null) continue;
                                String evType = item.optString("event_type", "");
                                if ("daily_highlight".equals(evType) || i == 0) {
                                    title = item.optString("title", title);
                                    message = item.optString("message", message);
                                    String candidateRoute = item.optString("action_url", "/");
                                    if ("daily_highlight".equals(evType)
                                            && (candidateRoute.trim().isEmpty()
                                                || "/notifications".equals(candidateRoute.trim())
                                                || "/notifications/link".equals(candidateRoute.trim()))) {
                                        candidateRoute = "/";
                                    }
                                    route = candidateRoute;
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}

        NotificationHelper.showNotification(
                appContext,
                title,
                message,
                1002,
                route,
                "inspiration",
                null
        );
        return Result.success();
    }
}