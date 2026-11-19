package com.banterlore.app;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.RemoteInput;
import androidx.core.content.ContextCompat;

import com.banterlore.app.upload.SupabaseClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Handles inline direct message replies from Android push notifications (RemoteInput).
 * Strictly restricted to direct messages on the currently logged-in account.
 */
public class DirectReplyReceiver extends BroadcastReceiver {

    private static final String TAG = "DirectReplyReceiver";

    public static final String KEY_TEXT_REPLY = "key_text_reply";
    public static final String EXTRA_PARTNER_ID = "extra_partner_id";
    public static final String EXTRA_PARTNER_NAME = "extra_partner_name";
    public static final String EXTRA_NOTIFICATION_ID = "extra_notification_id";
    public static final String EXTRA_TARGET_USER_ID = "extra_target_user_id";
    public static final String EXTRA_ROUTE = "extra_route";
    public static final String ACTION_DIRECT_REPLY_SENT = "com.banterlore.app.DIRECT_REPLY_SENT";

    private static final ExecutorService REPLY_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final MediaType JSON_MEDIA_TYPE = MediaType.parse("application/json; charset=utf-8");

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;

        Bundle remoteInput = RemoteInput.getResultsFromIntent(intent);
        if (remoteInput == null) return;

        CharSequence rawReply = remoteInput.getCharSequence(KEY_TEXT_REPLY);
        final String replyText = rawReply != null ? rawReply.toString().trim() : "";
        if (TextUtils.isEmpty(replyText)) return;

        final String partnerId = intent.getStringExtra(EXTRA_PARTNER_ID);
        final String partnerName = intent.getStringExtra(EXTRA_PARTNER_NAME);
        final int notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0);
        final String targetUserId = intent.getStringExtra(EXTRA_TARGET_USER_ID);
        final String route = intent.getStringExtra(EXTRA_ROUTE);

        if (TextUtils.isEmpty(partnerId)) return;

        final Context appContext = context.getApplicationContext();
        final PendingResult pendingResult = goAsync();

        REPLY_EXECUTOR.execute(() -> {
            try {
                SupabaseClient.init(appContext);
                String currentUid = NotificationHelper.getCurrentAccountId(appContext);
                if (TextUtils.isEmpty(currentUid)) {
                    currentUid = SupabaseClient.getCurrentUserId();
                }
                OkHttpClient httpClient = new OkHttpClient.Builder()
                        .connectTimeout(15, TimeUnit.SECONDS)
                        .readTimeout(20, TimeUnit.SECONDS)
                        .writeTimeout(20, TimeUnit.SECONDS)
                        .build();

                String token = SupabaseClient.getCurrentUserToken();
                if (TextUtils.isEmpty(token)) {
                    token = refreshTokenSync(appContext, httpClient);
                }

                // Strict security check: only allow inline reply if the target account is currently logged in
                boolean isLoggedIntoTargetAccount = !TextUtils.isEmpty(currentUid)
                        && !TextUtils.isEmpty(token)
                        && (TextUtils.isEmpty(targetUserId) || targetUserId.equals(currentUid));

                if (!isLoggedIntoTargetAccount) {
                    updateReplyNotification(
                            appContext,
                            notificationId,
                            partnerName != null ? partnerName : "BanterLore",
                            "Tap to log into this account and send your message.",
                            "BanterLore • Login Required",
                            route != null ? route : ("/messages/" + partnerId),
                            targetUserId,
                            null,
                            false
                    );
                    return;
                }

                // 1. Insert the reply into direct_messages (with automatic token refresh on 401/403)
                String insertedMessageId = null;
                boolean sentOk = false;

                for (int attempt = 0; attempt < 2; attempt++) {
                    JSONObject row = new JSONObject();
                    row.put("sender_id", currentUid);
                    row.put("receiver_id", partnerId);
                    row.put("message", replyText);
                    row.put("is_read", false);

                    Request insertReq = new Request.Builder()
                            .url(SupabaseClient.SUPABASE_URL + "/rest/v1/direct_messages")
                            .addHeader("apikey", SupabaseClient.ANON_KEY)
                            .addHeader("Authorization", "Bearer " + token)
                            .addHeader("Content-Type", "application/json")
                            .addHeader("Prefer", "return=representation")
                            .post(RequestBody.create(row.toString(), JSON_MEDIA_TYPE))
                            .build();

                    int code;
                    String respStr;
                    try (Response resp = httpClient.newCall(insertReq).execute()) {
                        code = resp.code();
                        respStr = resp.body() != null ? resp.body().string() : "";
                        if (resp.isSuccessful()) {
                            sentOk = true;
                            String trimmed = respStr.trim();
                            if (trimmed.startsWith("[")) {
                                JSONArray arr = new JSONArray(trimmed);
                                if (arr.length() > 0) {
                                    insertedMessageId = arr.getJSONObject(0).optString("id", null);
                                }
                            } else if (trimmed.startsWith("{")) {
                                insertedMessageId = new JSONObject(trimmed).optString("id", null);
                            }
                            break;
                        }
                    }

                    // If SELECT policy blocked return=representation, try return=minimal
                    if (!sentOk && (respStr.contains("42501") || respStr.toLowerCase().contains("row-level security") || respStr.contains("PGRST116"))) {
                        Request minReq = new Request.Builder()
                                .url(SupabaseClient.SUPABASE_URL + "/rest/v1/direct_messages")
                                .addHeader("apikey", SupabaseClient.ANON_KEY)
                                .addHeader("Authorization", "Bearer " + token)
                                .addHeader("Content-Type", "application/json")
                                .addHeader("Prefer", "return=minimal")
                                .post(RequestBody.create(row.toString(), JSON_MEDIA_TYPE))
                                .build();
                        try (Response minResp = httpClient.newCall(minReq).execute()) {
                            if (minResp.isSuccessful()) {
                                sentOk = true;
                                break;
                            }
                        }
                    }

                    // Refresh expired access token once if needed
                    if (attempt == 0 && (code == 401 || code == 403 || respStr.toLowerCase().contains("jwt"))) {
                        String refreshed = refreshTokenSync(appContext, httpClient);
                        if (!TextUtils.isEmpty(refreshed)) {
                            token = refreshed;
                            continue;
                        }
                    }
                    break;
                }

                if (!sentOk) {
                    updateReplyNotification(
                            appContext,
                            notificationId,
                            partnerName != null ? partnerName : "Message",
                            "Could not send reply. Tap to open chat.",
                            "BanterLore • Messages",
                            route != null ? route : ("/messages/" + partnerId),
                            currentUid,
                            null,
                            false
                    );
                    return;
                }

                // 2. Mark unread messages from partnerId to currentUid as read
                try {
                    JSONObject readPatch = new JSONObject();
                    readPatch.put("is_read", true);
                    String patchUrl = SupabaseClient.SUPABASE_URL + "/rest/v1/direct_messages"
                            + "?sender_id=eq." + Uri.encode(partnerId)
                            + "&receiver_id=eq." + Uri.encode(currentUid)
                            + "&is_read=eq.false";
                    Request patchReq = new Request.Builder()
                            .url(patchUrl)
                            .addHeader("apikey", SupabaseClient.ANON_KEY)
                            .addHeader("Authorization", "Bearer " + token)
                            .addHeader("Content-Type", "application/json")
                            .patch(RequestBody.create(readPatch.toString(), JSON_MEDIA_TYPE))
                            .build();
                    httpClient.newCall(patchReq).execute().close();
                } catch (Exception ignored) {}

                // 3. Trigger send-notification Edge Function so the recipient gets push + Alert Center record
                try {
                    String senderName = SupabaseClient.getCurrentUserName();
                    if (TextUtils.isEmpty(senderName)) {
                        senderName = SupabaseClient.getCurrentUserHandle();
                    }
                    if (TextUtils.isEmpty(senderName)) {
                        senderName = "New Message";
                    }
                    String preview = replyText.length() > 140 ? replyText.substring(0, 140) + "..." : replyText;
                    JSONObject pushPayload = new JSONObject();
                    pushPayload.put("title", senderName);
                    pushPayload.put("message", preview);
                    pushPayload.put("targetType", "specific");
                    JSONArray targets = new JSONArray();
                    targets.put(partnerId);
                    pushPayload.put("targetUserIds", targets);
                    pushPayload.put("eventType", "direct_message");
                    if (!TextUtils.isEmpty(insertedMessageId)) {
                        pushPayload.put("eventId", insertedMessageId);
                    }
                    pushPayload.put("actionUrl", "/messages/" + currentUid);

                    Request fnReq = new Request.Builder()
                            .url(SupabaseClient.SUPABASE_URL + "/functions/v1/send-notification")
                            .addHeader("apikey", SupabaseClient.ANON_KEY)
                            .addHeader("Authorization", "Bearer " + token)
                            .addHeader("Content-Type", "application/json")
                            .post(RequestBody.create(pushPayload.toString(), JSON_MEDIA_TYPE))
                            .build();
                    httpClient.newCall(fnReq).execute().close();
                } catch (Exception e) {
                    Log.w(TAG, "Push dispatch for direct reply notice: " + e.getMessage());
                }

                // 4. Mark stored notification as read, notify foreground WebView, and confirm in notification shade
                NotificationHelper.markNotificationAsRead(appContext, "push_" + notificationId);
                try {
                    Intent broadcast = new Intent(ACTION_DIRECT_REPLY_SENT);
                    broadcast.setPackage(appContext.getPackageName());
                    broadcast.putExtra(EXTRA_PARTNER_ID, partnerId);
                    appContext.sendBroadcast(broadcast);
                } catch (Exception ignored) {}
                updateReplyNotification(
                        appContext,
                        notificationId,
                        partnerName != null ? partnerName : "Message Sent",
                        "You: " + replyText,
                        "BanterLore • Reply sent",
                        route != null ? route : ("/messages/" + partnerId),
                        currentUid,
                        replyText,
                        true
                );
            } catch (Exception e) {
                Log.e(TAG, "Direct reply error", e);
            } finally {
                pendingResult.finish();
            }
        });
    }

    private static String refreshTokenSync(Context context, OkHttpClient client) {
        try {
            String rt = SupabaseClient.getCurrentRefreshToken();
            if (TextUtils.isEmpty(rt)) return null;
            JSONObject payload = new JSONObject();
            payload.put("refresh_token", rt);
            Request req = new Request.Builder()
                    .url(SupabaseClient.SUPABASE_URL + "/auth/v1/token?grant_type=refresh_token")
                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                    .addHeader("Content-Type", "application/json")
                    .post(RequestBody.create(payload.toString(), JSON_MEDIA_TYPE))
                    .build();
            try (Response resp = client.newCall(req).execute()) {
                String body = resp.body() != null ? resp.body().string() : "";
                if (resp.isSuccessful() && body.trim().startsWith("{")) {
                    JSONObject json = new JSONObject(body);
                    String newAccess = json.optString("access_token", "");
                    String newRefresh = json.optString("refresh_token", rt);
                    JSONObject userObj = json.optJSONObject("user");
                    String uid = userObj != null ? userObj.optString("id", SupabaseClient.getCurrentUserId()) : SupabaseClient.getCurrentUserId();
                    if (!TextUtils.isEmpty(newAccess)) {
                        SupabaseClient.persistSession(context, uid, newAccess, null, null, newRefresh);
                        return newAccess;
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Token refresh failed in DirectReplyReceiver: " + e.getMessage());
        }
        return null;
    }

    @SuppressLint("MissingPermission")
    private static void updateReplyNotification(
            Context context,
            int notificationId,
            String title,
            String contentText,
            String subText,
            String route,
            String targetUserId,
            String repliedText,
            boolean autoDismiss
    ) {
        if (notificationId == 0) return;
        if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            return;
        }

        Intent openIntent = new Intent(context, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        openIntent.putExtra("notification_route", route);
        if (!TextUtils.isEmpty(targetUserId)) {
            openIntent.putExtra("target_user_id", targetUserId);
        }
        openIntent.setAction(Intent.ACTION_VIEW);
        openIntent.setData(Uri.parse("banterlore://open?route=" + Uri.encode(route) + "&t=" + System.currentTimeMillis()));

        PendingIntent pendingIntent = PendingIntent.getActivity(
                context,
                notificationId,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, NotificationHelper.CHANNEL_MESSAGES)
                .setSmallIcon(R.drawable.ic_stat_banterlore)
                .setColor(NotificationHelper.BRAND_COLOR_PRIMARY)
                .setContentTitle(title)
                .setContentText(contentText)
                .setSubText(subText)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT);

        if (!TextUtils.isEmpty(repliedText)) {
            builder.setRemoteInputHistory(new CharSequence[]{repliedText});
        }

        NotificationManagerCompat.from(context).notify(notificationId, builder.build());

        if (autoDismiss) {
            MAIN_HANDLER.postDelayed(() -> {
                try {
                    NotificationManagerCompat.from(context).cancel(notificationId);
                } catch (Exception ignored) {}
            }, 2500L);
        }
    }
}
