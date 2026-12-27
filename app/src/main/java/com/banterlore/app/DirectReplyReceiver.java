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
import androidx.core.app.Person;
import androidx.core.app.RemoteInput;
import androidx.core.content.ContextCompat;

import com.banterlore.app.upload.SupabaseClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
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
 * Mirrors the web client's sendDmRow() logic:
 *  - refreshes expired JWTs automatically
 *  - resolves both auth.uid() and profiles.id candidates for sender & recipient
 *  - sends recipient_id alongside receiver_id (and falls back cleanly if column/FK differs)
 *  - falls back to Prefer: return=minimal if SELECT RLS blocks RETURNING
 *  - marks the thread read via SECURITY DEFINER RPC mark_dm_thread_read + PATCH fallback
 *  - triggers send-notification so the recipient receives an instant FCM push + Alert Center entry
 */
public class DirectReplyReceiver extends BroadcastReceiver {

    private static final String TAG = "DirectReplyReceiver";

    public static final String KEY_TEXT_REPLY = "key_text_reply";
    public static final String EXTRA_PARTNER_ID = "extra_partner_id";
    public static final String EXTRA_PARTNER_NAME = "extra_partner_name";
    public static final String EXTRA_NOTIFICATION_ID = "extra_notification_id";
    public static final String EXTRA_TARGET_USER_ID = "extra_target_user_id";
    public static final String EXTRA_ROUTE = "extra_route";
    public static final String EXTRA_REPLY_TEXT = "extra_reply_text";
    public static final String EXTRA_REPLY_MODE = "extra_reply_mode";
    public static final String EXTRA_POST_ID = "extra_post_id";
    public static final String EXTRA_COMMENT_ID = "extra_comment_id";
    public static final String EXTRA_ACTOR_ID = "extra_actor_id";
    public static final String EXTRA_GROUP_ID = "extra_group_id";
    public static final String ACTION_DIRECT_REPLY_SENT = "com.banterlore.app.DIRECT_REPLY_SENT";
    public static final String ACTION_COMMENT_REPLY = "com.banterlore.app.ACTION_COMMENT_REPLY";
    public static final String ACTION_GROUP_REPLY = "com.banterlore.app.ACTION_GROUP_REPLY";
    public static final String ACTION_FOLLOW_BACK = "com.banterlore.app.ACTION_FOLLOW_BACK";

    private static final ExecutorService REPLY_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final MediaType JSON_MEDIA_TYPE = MediaType.parse("application/json; charset=utf-8");

    private static final class InsertAttemptResult {
        final boolean success;
        final boolean authFailed;
        final String messageId;
        final String usedSenderId;
        final String usedReceiverId;

        InsertAttemptResult(boolean success, boolean authFailed, String messageId, String usedSenderId, String usedReceiverId) {
            this.success = success;
            this.authFailed = authFailed;
            this.messageId = messageId;
            this.usedSenderId = usedSenderId;
            this.usedReceiverId = usedReceiverId;
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;

        final int notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0);
        final String targetUserId = intent.getStringExtra(EXTRA_TARGET_USER_ID);
        final String route = intent.getStringExtra(EXTRA_ROUTE);
        final String partnerName = intent.getStringExtra(EXTRA_PARTNER_NAME);

        // Handle Follow Back button (no RemoteInput required)
        if (ACTION_FOLLOW_BACK.equals(intent.getAction())) {
            final String actorId = intent.getStringExtra(EXTRA_ACTOR_ID);
            if (TextUtils.isEmpty(actorId)) return;
            final Context appContext = context.getApplicationContext();
            final PendingResult pendingResult = goAsync();
            REPLY_EXECUTOR.execute(() -> {
                try {
                    handleFollowBack(appContext, notificationId, actorId, partnerName, targetUserId, route);
                } catch (Exception e) {
                    Log.e(TAG, "Follow Back action error", e);
                } finally {
                    pendingResult.finish();
                }
            });
            return;
        }

        Bundle remoteInput = RemoteInput.getResultsFromIntent(intent);
        if (remoteInput == null) return;

        CharSequence rawReply = remoteInput.getCharSequence(KEY_TEXT_REPLY);
        final String replyText = rawReply != null ? rawReply.toString().trim() : "";
        if (TextUtils.isEmpty(replyText)) return;

        boolean isGroupReply = ACTION_GROUP_REPLY.equals(intent.getAction());
        if (isGroupReply) {
            final String groupId = intent.getStringExtra(EXTRA_GROUP_ID);
            if (TextUtils.isEmpty(groupId)) return;
            final Context appContext = context.getApplicationContext();
            final PendingResult pendingResult = goAsync();
            REPLY_EXECUTOR.execute(() -> {
                try {
                    handleGroupReply(appContext, notificationId, groupId, partnerName, targetUserId, route, replyText);
                } catch (Exception e) {
                    Log.e(TAG, "Group inline reply error", e);
                } finally {
                    pendingResult.finish();
                }
            });
            return;
        }

        boolean isCommentReply = ACTION_COMMENT_REPLY.equals(intent.getAction())
                || "comment".equals(intent.getStringExtra(EXTRA_REPLY_MODE));
        if (isCommentReply) {
            final String postId = intent.getStringExtra(EXTRA_POST_ID);
            final String commentId = intent.getStringExtra(EXTRA_COMMENT_ID);
            final String actorId = intent.getStringExtra(EXTRA_ACTOR_ID);
            if (TextUtils.isEmpty(postId)) return;
            final Context appContext = context.getApplicationContext();
            final PendingResult pendingResult = goAsync();
            REPLY_EXECUTOR.execute(() -> {
                try {
                    handleCommentReply(appContext, notificationId, postId, commentId, actorId, partnerName, targetUserId, route, replyText);
                } catch (Exception e) {
                    Log.e(TAG, "Comment inline reply error", e);
                } finally {
                    pendingResult.finish();
                }
            });
            return;
        }

        final String partnerId = intent.getStringExtra(EXTRA_PARTNER_ID);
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

                // Resolve auth.uid() and profiles.id candidates for both sender and recipient
                List<String> senderCandidates = resolveUserIdCandidates(httpClient, token, currentUid);
                List<String> receiverCandidates = resolveUserIdCandidates(httpClient, token, partnerId);

                // If profile lookup failed due to expired JWT, refresh token proactively and retry resolution
                if (senderCandidates.size() == 1 && !TextUtils.isEmpty(SupabaseClient.getCurrentRefreshToken())) {
                    String maybeRefreshed = refreshTokenIfExpired(appContext, httpClient, token);
                    if (!TextUtils.isEmpty(maybeRefreshed) && !maybeRefreshed.equals(token)) {
                        token = maybeRefreshed;
                        senderCandidates = resolveUserIdCandidates(httpClient, token, currentUid);
                        receiverCandidates = resolveUserIdCandidates(httpClient, token, partnerId);
                    }
                }

                // 1. Insert the reply into direct_messages (mirrors sendDmRow() in DirectMessages.tsx)
                InsertAttemptResult insertRes = tryInsertDirectMessage(
                        httpClient, token, senderCandidates, receiverCandidates, replyText
                );

                // If auth failed (401/403/JWT expired), refresh token once and retry full candidate matrix
                if (!insertRes.success && insertRes.authFailed) {
                    String refreshed = refreshTokenSync(appContext, httpClient);
                    if (!TextUtils.isEmpty(refreshed)) {
                        token = refreshed;
                        senderCandidates = resolveUserIdCandidates(httpClient, token, currentUid);
                        receiverCandidates = resolveUserIdCandidates(httpClient, token, partnerId);
                        insertRes = tryInsertDirectMessage(
                                httpClient, token, senderCandidates, receiverCandidates, replyText
                        );
                    }
                }

                if (!insertRes.success) {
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

                final String insertedMessageId = insertRes.messageId;
                final String canonicalPartnerAuthUid = !receiverCandidates.isEmpty() ? receiverCandidates.get(0) : partnerId;

                // 2. Confirm immediately in the notification shade & foreground WebView so the
                // RemoteInput spinner stops right away without waiting on secondary push calls.
                NotificationHelper.markDmPartnerRepliedNow(appContext, partnerId);
                NotificationHelper.markNotificationAsRead(appContext, "push_" + notificationId);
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
                try {
                    Intent broadcast = new Intent(ACTION_DIRECT_REPLY_SENT);
                    broadcast.setPackage(appContext.getPackageName());
                    broadcast.putExtra(EXTRA_PARTNER_ID, partnerId);
                    broadcast.putExtra(EXTRA_REPLY_TEXT, replyText);
                    appContext.sendBroadcast(broadcast);
                } catch (Exception ignored) {}

                // 3. Mark unread messages from partnerId to currentUid as read (RPC + fallback PATCH)
                markThreadRead(httpClient, token, partnerId, receiverCandidates, senderCandidates);

                // 4. Trigger send-notification Edge Function so the recipient gets FCM push + Alert Center record
                try {
                    String senderName = SupabaseClient.getCurrentUserName();
                    if (TextUtils.isEmpty(senderName)) {
                        senderName = SupabaseClient.getCurrentUserHandle();
                    }
                    if (TextUtils.isEmpty(senderName)) {
                        senderName = fetchOwnDisplayName(httpClient, token, currentUid);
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
                    targets.put(canonicalPartnerAuthUid);
                    pushPayload.put("targetUserIds", targets);
                    pushPayload.put("eventType", "direct_message");
                    if (!TextUtils.isEmpty(insertedMessageId)) {
                        pushPayload.put("eventId", insertedMessageId);
                    }
                    pushPayload.put("actionUrl", "/messages/" + currentUid);
                    pushPayload.put("dispatchFcm", true);

                    Request fnReq = new Request.Builder()
                            .url(SupabaseClient.SUPABASE_URL + "/functions/v1/send-notification")
                            .addHeader("apikey", SupabaseClient.ANON_KEY)
                            .addHeader("Authorization", "Bearer " + token)
                            .addHeader("Content-Type", "application/json")
                            .post(RequestBody.create(pushPayload.toString(), JSON_MEDIA_TYPE))
                            .build();
                    try (Response fnResp = httpClient.newCall(fnReq).execute()) {
                        if (!fnResp.isSuccessful()) {
                            String errBody = fnResp.body() != null ? fnResp.body().string() : "";
                            Log.w(TAG, "send-notification returned " + fnResp.code() + ": " + errBody);
                        }
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Push dispatch for direct reply notice: " + e.getMessage());
                }
            } catch (Exception e) {
                Log.e(TAG, "Direct reply error", e);
            } finally {
                pendingResult.finish();
            }
        });
    }

    private static void handleCommentReply(
            Context appContext,
            int notificationId,
            String postId,
            String commentId,
            String actorId,
            String notifTitle,
            String targetUserId,
            String route,
            String replyText
    ) {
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
        token = refreshTokenIfExpired(appContext, httpClient, token);

        String fallbackRoute = !TextUtils.isEmpty(route)
                ? route
                : ("/post/" + postId + (!TextUtils.isEmpty(commentId) ? ("?comment=" + Uri.encode(commentId) + "&openComments=1") : "?openComments=1"));

        List<String> senderCandidates = !TextUtils.isEmpty(currentUid) && !TextUtils.isEmpty(token)
                ? resolveUserIdCandidates(httpClient, token, currentUid)
                : new ArrayList<>();
        boolean matchesTargetAccount = TextUtils.isEmpty(targetUserId)
                || (!TextUtils.isEmpty(currentUid) && targetUserId.equals(currentUid))
                || senderCandidates.contains(targetUserId);

        boolean isLoggedIntoTargetAccount = !TextUtils.isEmpty(currentUid)
                && !TextUtils.isEmpty(token)
                && matchesTargetAccount;

        if (!isLoggedIntoTargetAccount) {
            updateReplyNotification(
                    appContext,
                    notificationId,
                    notifTitle != null ? notifTitle : "BanterLore",
                    "Tap to log into this account and post your reply.",
                    "BanterLore • Login Required",
                    fallbackRoute,
                    targetUserId,
                    null,
                    false,
                    NotificationHelper.CHANNEL_SOCIAL
            );
            return;
        }

        if (senderCandidates.isEmpty()) {
            senderCandidates = resolveUserIdCandidates(httpClient, token, currentUid);
        }
        boolean isSongTarget = !TextUtils.isEmpty(fallbackRoute)
                && (fallbackRoute.startsWith("/song/") || fallbackRoute.contains("type=song"));
        InsertAttemptResult insertRes = tryInsertCommentReply(httpClient, token, senderCandidates, postId, commentId, replyText, isSongTarget);
        if (!insertRes.success && insertRes.authFailed) {
            String refreshed = refreshTokenSync(appContext, httpClient);
            if (!TextUtils.isEmpty(refreshed)) {
                token = refreshed;
                senderCandidates = resolveUserIdCandidates(httpClient, token, currentUid);
                insertRes = tryInsertCommentReply(httpClient, token, senderCandidates, postId, commentId, replyText, isSongTarget);
            }
        }

        if (!insertRes.success) {
            updateReplyNotification(
                    appContext,
                    notificationId,
                    notifTitle != null ? notifTitle : "Comment",
                    "Could not post reply. Tap to open comments.",
                    "BanterLore • Comments",
                    fallbackRoute,
                    currentUid,
                    null,
                    false,
                    NotificationHelper.CHANNEL_SOCIAL
            );
            return;
        }

        String focusCmtId = !TextUtils.isEmpty(insertRes.messageId) ? insertRes.messageId : commentId;
        String successRoute = "/post/" + postId
                + (!TextUtils.isEmpty(focusCmtId) ? ("?comment=" + Uri.encode(focusCmtId) + "&openComments=1") : "?openComments=1");

        NotificationHelper.markNotificationAsRead(appContext, "push_" + notificationId);
        updateReplyNotification(
                appContext,
                notificationId,
                notifTitle != null ? notifTitle : "Reply posted",
                "Reply posted: " + replyText,
                "BanterLore • Reply posted",
                successRoute,
                currentUid,
                replyText,
                true,
                NotificationHelper.CHANNEL_SOCIAL
        );

        // Notify the commenter (or post author if actorId was absent) via send-notification
        try {
            String recipientId = !TextUtils.isEmpty(actorId) ? actorId.trim() : null;
            if (TextUtils.isEmpty(recipientId) && !TextUtils.isEmpty(commentId)) {
                recipientId = fetchRowOwnerId(httpClient, token, "comments", commentId);
            }
            if (TextUtils.isEmpty(recipientId)) {
                recipientId = fetchRowOwnerId(httpClient, token, "user_posts", postId);
            }
            if (!TextUtils.isEmpty(recipientId) && !senderCandidates.contains(recipientId)) {
                List<String> recipientCandidates = resolveUserIdCandidates(httpClient, token, recipientId);
                String canonicalRecipientUid = !recipientCandidates.isEmpty() ? recipientCandidates.get(0) : recipientId;
                if (!senderCandidates.contains(canonicalRecipientUid)) {
                    String senderName = SupabaseClient.getCurrentUserName();
                    if (TextUtils.isEmpty(senderName)) senderName = SupabaseClient.getCurrentUserHandle();
                    if (TextUtils.isEmpty(senderName)) senderName = fetchOwnDisplayName(httpClient, token, currentUid);
                    if (TextUtils.isEmpty(senderName)) senderName = "Someone";

                    String preview = replyText.length() > 140 ? replyText.substring(0, 140) + "..." : replyText;
                    String actionUrl = "/post/" + postId
                            + "?actor=" + Uri.encode(currentUid)
                            + (!TextUtils.isEmpty(focusCmtId) ? ("&comment=" + Uri.encode(focusCmtId)) : "")
                            + "&openComments=1";

                    JSONObject pushPayload = new JSONObject();
                    pushPayload.put("title", senderName + " replied to your comment");
                    pushPayload.put("message", "\"" + preview + "\"");
                    pushPayload.put("targetType", "specific");
                    JSONArray targets = new JSONArray();
                    targets.put(canonicalRecipientUid);
                    pushPayload.put("targetUserIds", targets);
                    pushPayload.put("eventType", "comment_reply");
                    if (!TextUtils.isEmpty(focusCmtId)) {
                        pushPayload.put("eventId", focusCmtId);
                    }
                    pushPayload.put("actionUrl", actionUrl);
                    pushPayload.put("dispatchFcm", true);

                    Request fnReq = new Request.Builder()
                            .url(SupabaseClient.SUPABASE_URL + "/functions/v1/send-notification")
                            .addHeader("apikey", SupabaseClient.ANON_KEY)
                            .addHeader("Authorization", "Bearer " + token)
                            .addHeader("Content-Type", "application/json")
                            .post(RequestBody.create(pushPayload.toString(), JSON_MEDIA_TYPE))
                            .build();
                    try (Response fnResp = httpClient.newCall(fnReq).execute()) {
                        if (!fnResp.isSuccessful()) {
                            String errBody = fnResp.body() != null ? fnResp.body().string() : "";
                            Log.w(TAG, "comment reply send-notification returned " + fnResp.code() + ": " + errBody);
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Push dispatch for comment reply notice: " + e.getMessage());
        }
    }

    private static InsertAttemptResult tryInsertCommentReply(
            OkHttpClient httpClient,
            String token,
            List<String> senderCandidates,
            String postId,
            String parentCommentId,
            String replyText,
            boolean isSongTarget
    ) {
        boolean sawAuthFailure = false;
        String[] postColumns = isSongTarget
                ? new String[]{"song_id", "media_id", "post_id"}
                : new String[]{"media_id", "post_id"};
        boolean[] includeParentOptions = !TextUtils.isEmpty(parentCommentId)
                ? new boolean[]{true, false}
                : new boolean[]{false};

        for (boolean includeParent : includeParentOptions) {
            for (String col : postColumns) {
                for (String uId : senderCandidates) {
                    try {
                        JSONObject row = new JSONObject();
                        row.put(col, postId);
                        if (isSongTarget && !"post_id".equals(col)) {
                            row.put("post_id", JSONObject.NULL);
                        }
                        row.put("user_id", uId);
                        row.put("content", replyText);
                        if (includeParent) {
                            row.put("parent_id", parentCommentId);
                        }

                        Request insertReq = new Request.Builder()
                                .url(SupabaseClient.SUPABASE_URL + "/rest/v1/comments")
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
                                String insertedId = extractInsertedId(respStr);
                                return new InsertAttemptResult(true, false, insertedId, uId, postId);
                            }
                        }

                        String lower = respStr.toLowerCase();
                        Log.w(TAG, "Comment insert failed (col=" + col + ", parent=" + includeParent
                                + ", code=" + code + "): " + respStr);

                        if (code == 401 || lower.contains("jwt") || lower.contains("expired")) {
                            sawAuthFailure = true;
                            return new InsertAttemptResult(false, true, null, uId, postId);
                        }

                        if (lower.contains("row-level security") || respStr.contains("42501") || respStr.contains("PGRST116")) {
                            Request minReq = new Request.Builder()
                                    .url(SupabaseClient.SUPABASE_URL + "/rest/v1/comments")
                                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                                    .addHeader("Authorization", "Bearer " + token)
                                    .addHeader("Content-Type", "application/json")
                                    .addHeader("Prefer", "return=minimal")
                                    .post(RequestBody.create(row.toString(), JSON_MEDIA_TYPE))
                                    .build();
                            try (Response minResp = httpClient.newCall(minReq).execute()) {
                                if (minResp.isSuccessful()) {
                                    return new InsertAttemptResult(true, false, null, uId, postId);
                                }
                                if (minResp.code() == 401) {
                                    sawAuthFailure = true;
                                }
                            }
                        }

                        // If column doesn't exist, move to next column name immediately
                        if (respStr.contains("PGRST204") || respStr.contains("42703") || lower.contains("could not find the '" + col + "'")) {
                            break;
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "Comment insert exception: " + e.getMessage());
                    }
                }
            }
        }
        return new InsertAttemptResult(false, sawAuthFailure, null, null, null);
    }

    private static String fetchRowOwnerId(OkHttpClient client, String token, String table, String rowId) {
        if (TextUtils.isEmpty(rowId)) return null;
        try {
            String url = SupabaseClient.SUPABASE_URL + "/rest/v1/" + table
                    + "?id=eq." + Uri.encode(rowId) + "&select=user_id&limit=1";
            Request req = new Request.Builder()
                    .url(url)
                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                    .addHeader("Authorization", "Bearer " + token)
                    .get()
                    .build();
            try (Response resp = client.newCall(req).execute()) {
                String body = resp.body() != null ? resp.body().string() : "";
                if (resp.isSuccessful() && body.trim().startsWith("[")) {
                    JSONArray arr = new JSONArray(body);
                    if (arr.length() > 0) {
                        String u = arr.getJSONObject(0).optString("user_id", "").trim();
                        if (!TextUtils.isEmpty(u)) return u;
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static InsertAttemptResult tryInsertDirectMessage(
            OkHttpClient httpClient,
            String token,
            List<String> senderCandidates,
            List<String> receiverCandidates,
            String replyText
    ) {
        boolean sawAuthFailure = false;

        // Pass 1: Include recipient_id (mirrors sendDmRow primary path)
        // Pass 2: Omit recipient_id (in case schema does not have recipient_id or FK differs)
        boolean[] includeRecipientOptions = new boolean[]{true, false};
        for (boolean includeRecipientId : includeRecipientOptions) {
            for (String sId : senderCandidates) {
                for (String rId : receiverCandidates) {
                    try {
                        JSONObject row = new JSONObject();
                        row.put("sender_id", sId);
                        row.put("receiver_id", rId);
                        if (includeRecipientId) {
                            row.put("recipient_id", rId);
                        }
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
                                String insertedId = extractInsertedId(respStr);
                                return new InsertAttemptResult(true, false, insertedId, sId, rId);
                            }
                        }

                        String lower = respStr.toLowerCase();
                        Log.w(TAG, "DM insert failed (recipient_id=" + includeRecipientId
                                + ", code=" + code + "): " + respStr);

                        if (code == 401 || lower.contains("jwt") || lower.contains("expired")) {
                            sawAuthFailure = true;
                            return new InsertAttemptResult(false, true, null, sId, rId);
                        }

                        // If SELECT RLS blocked return=representation, try return=minimal immediately
                        if (lower.contains("row-level security") || respStr.contains("42501") || respStr.contains("PGRST116")) {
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
                                    return new InsertAttemptResult(true, false, null, sId, rId);
                                }
                                if (minResp.code() == 401) {
                                    sawAuthFailure = true;
                                }
                            }
                        }

                        // If recipient_id column doesn't exist, jump straight to Pass 2 (without recipient_id)
                        if (includeRecipientId && (lower.contains("recipient_id") || respStr.contains("PGRST204"))) {
                            break;
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "DM insert exception: " + e.getMessage());
                    }
                }
            }
        }

        return new InsertAttemptResult(false, sawAuthFailure, null, null, null);
    }

    private static String extractInsertedId(String respStr) {
        if (TextUtils.isEmpty(respStr)) return null;
        try {
            String trimmed = respStr.trim();
            if (trimmed.startsWith("[")) {
                JSONArray arr = new JSONArray(trimmed);
                if (arr.length() > 0) {
                    return arr.getJSONObject(0).optString("id", null);
                }
            } else if (trimmed.startsWith("{")) {
                return new JSONObject(trimmed).optString("id", null);
            }
        } catch (Exception ignored) {}
        return null;
    }

    /**
     * Returns [authUserId, profileId] (deduped, preserving auth.users.id first when known).
     */
    private static List<String> resolveUserIdCandidates(OkHttpClient client, String token, String rawId) {
        Set<String> ids = new LinkedHashSet<>();
        if (TextUtils.isEmpty(rawId)) return new ArrayList<>();
        try {
            String url = SupabaseClient.SUPABASE_URL + "/rest/v1/profiles"
                    + "?select=id,user_id"
                    + "&or=(user_id.eq." + Uri.encode(rawId) + ",id.eq." + Uri.encode(rawId) + ")"
                    + "&limit=1";
            Request req = new Request.Builder()
                    .url(url)
                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                    .addHeader("Authorization", "Bearer " + token)
                    .get()
                    .build();
            try (Response resp = client.newCall(req).execute()) {
                String body = resp.body() != null ? resp.body().string() : "";
                if (resp.isSuccessful() && body.trim().startsWith("[")) {
                    JSONArray arr = new JSONArray(body);
                    if (arr.length() > 0) {
                        JSONObject prof = arr.getJSONObject(0);
                        String uId = prof.optString("user_id", "");
                        String pId = prof.optString("id", "");
                        if (!TextUtils.isEmpty(uId)) ids.add(uId);
                        ids.add(rawId);
                        if (!TextUtils.isEmpty(pId)) ids.add(pId);
                        return new ArrayList<>(ids);
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Profile ID resolution warning: " + e.getMessage());
        }
        ids.add(rawId);
        return new ArrayList<>(ids);
    }

    private static String fetchOwnDisplayName(OkHttpClient client, String token, String userId) {
        try {
            String url = SupabaseClient.SUPABASE_URL + "/rest/v1/profiles"
                    + "?select=display_name,username"
                    + "&or=(user_id.eq." + Uri.encode(userId) + ",id.eq." + Uri.encode(userId) + ")"
                    + "&limit=1";
            Request req = new Request.Builder()
                    .url(url)
                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                    .addHeader("Authorization", "Bearer " + token)
                    .get()
                    .build();
            try (Response resp = client.newCall(req).execute()) {
                String body = resp.body() != null ? resp.body().string() : "";
                if (resp.isSuccessful() && body.trim().startsWith("[")) {
                    JSONArray arr = new JSONArray(body);
                    if (arr.length() > 0) {
                        JSONObject p = arr.getJSONObject(0);
                        String dn = p.optString("display_name", "").trim();
                        if (!TextUtils.isEmpty(dn)) return dn;
                        String un = p.optString("username", "").trim();
                        if (!TextUtils.isEmpty(un)) return "@" + un;
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static void markThreadRead(
            OkHttpClient client,
            String token,
            String partnerId,
            List<String> partnerCandidates,
            List<String> myCandidates
    ) {
        // 1. Primary: SECURITY DEFINER RPC handles both auth.uid() & profiles.id seamlessly
        try {
            JSONObject rpcBody = new JSONObject();
            rpcBody.put("p_partner_id", partnerId);
            Request rpcReq = new Request.Builder()
                    .url(SupabaseClient.SUPABASE_URL + "/rest/v1/rpc/mark_dm_thread_read")
                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                    .addHeader("Authorization", "Bearer " + token)
                    .addHeader("Content-Type", "application/json")
                    .post(RequestBody.create(rpcBody.toString(), JSON_MEDIA_TYPE))
                    .build();
            try (Response rpcResp = client.newCall(rpcReq).execute()) {
                if (rpcResp.isSuccessful()) return;
            }
        } catch (Exception ignored) {}

        // 2. Fallback: direct PATCH across candidate IDs
        try {
            JSONObject readPatch = new JSONObject();
            readPatch.put("is_read", true);
            for (String pId : partnerCandidates) {
                for (String mId : myCandidates) {
                    String patchUrl = SupabaseClient.SUPABASE_URL + "/rest/v1/direct_messages"
                            + "?sender_id=eq." + Uri.encode(pId)
                            + "&receiver_id=eq." + Uri.encode(mId)
                            + "&is_read=eq.false";
                    Request patchReq = new Request.Builder()
                            .url(patchUrl)
                            .addHeader("apikey", SupabaseClient.ANON_KEY)
                            .addHeader("Authorization", "Bearer " + token)
                            .addHeader("Content-Type", "application/json")
                            .patch(RequestBody.create(readPatch.toString(), JSON_MEDIA_TYPE))
                            .build();
                    try (Response r = client.newCall(patchReq).execute()) {
                        // ignore
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    /**
     * Checks JWT exp claim locally and refreshes if expired or within 60 seconds of expiry.
     */
    private static String refreshTokenIfExpired(Context context, OkHttpClient client, String token) {
        if (TextUtils.isEmpty(token)) {
            return refreshTokenSync(context, client);
        }
        try {
            String[] parts = token.split("\\.");
            if (parts.length == 3) {
                byte[] decoded = android.util.Base64.decode(
                        parts[1],
                        android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING
                );
                JSONObject claims = new JSONObject(new String(decoded, "UTF-8"));
                long expSec = claims.optLong("exp", 0L);
                long nowSec = System.currentTimeMillis() / 1000L;
                if (expSec > 0 && expSec <= nowSec + 60L) {
                    String refreshed = refreshTokenSync(context, client);
                    if (!TextUtils.isEmpty(refreshed)) return refreshed;
                }
            }
        } catch (Exception ignored) {}
        return token;
    }

    private static String refreshTokenSync(Context context, OkHttpClient client) {
        try {
            return SupabaseClient.refreshAccessTokenBlocking(context);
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
        updateReplyNotification(
                context,
                notificationId,
                title,
                contentText,
                subText,
                route,
                targetUserId,
                repliedText,
                autoDismiss,
                NotificationHelper.CHANNEL_MESSAGES
        );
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
            boolean autoDismiss,
            String channelId
    ) {
        if (notificationId == 0) return;
        if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            return;
        }

        String effectiveChannel = !TextUtils.isEmpty(channelId) ? channelId : NotificationHelper.CHANNEL_MESSAGES;
        boolean isDmChannel = NotificationHelper.CHANNEL_MESSAGES.equals(effectiveChannel);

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

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, effectiveChannel)
                .setSmallIcon(isDmChannel ? R.drawable.ic_stat_banter_message : R.drawable.ic_stat_banterlore)
                .setColor(NotificationHelper.BRAND_COLOR_PRIMARY)
                .setContentTitle(title)
                .setContentText(contentText)
                .setSubText(subText)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT);

        if (!TextUtils.isEmpty(repliedText)) {
            if (isDmChannel) {
                try {
                    Person me = new Person.Builder().setName("You").setKey("me").build();
                    NotificationCompat.MessagingStyle style = new NotificationCompat.MessagingStyle(me)
                            .setConversationTitle(title)
                            .addMessage(repliedText, System.currentTimeMillis(), me);
                    builder.setStyle(style);
                } catch (Throwable ignored) {}
            } else {
                builder.setStyle(new NotificationCompat.BigTextStyle()
                        .setBigContentTitle(title)
                        .bigText(contentText)
                        .setSummaryText(subText));
            }
            builder.setRemoteInputHistory(new CharSequence[]{repliedText});
        }

        NotificationManagerCompat.from(context).notify(notificationId, builder.build());

        if (autoDismiss) {
            if (!TextUtils.isEmpty(route) && route.startsWith("/messages/")) {
                String pId = route.substring("/messages/".length()).split("[?#/]")[0].trim();
                if (!TextUtils.isEmpty(pId) && !"groups".equalsIgnoreCase(pId)) {
                    NotificationHelper.clearDmNotificationHistory(context, pId);
                }
            }
            MAIN_HANDLER.postDelayed(() -> {
                try {
                    NotificationManagerCompat.from(context).cancel(notificationId);
                } catch (Exception ignored) {}
            }, 2500L);
        }
    }

    private void handleGroupReply(
            Context appContext,
            int notificationId,
            String groupId,
            String groupTitle,
            String targetUserId,
            String route,
            String replyText
    ) {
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
        if (TextUtils.isEmpty(token)) token = refreshTokenSync(appContext, httpClient);
        String effectiveRoute = !TextUtils.isEmpty(route) ? route : ("/messages/groups/" + groupId);
        if (TextUtils.isEmpty(currentUid) || TextUtils.isEmpty(token)
                || (!TextUtils.isEmpty(targetUserId) && !targetUserId.equals(currentUid))) {
            updateReplyNotification(appContext, notificationId,
                    groupTitle != null ? groupTitle : "Group Chat",
                    "Tap to sign in and send your reply.",
                    "BanterLore • Login Required",
                    effectiveRoute, targetUserId, null, false, NotificationHelper.CHANNEL_MESSAGES);
            return;
        }

        boolean inserted = false;
        boolean tableMissing = false;
        String[] cols = new String[]{"content", "message"};
        for (String col : cols) {
            try {
                JSONObject payload = new JSONObject();
                payload.put("group_id", groupId);
                payload.put("sender_id", currentUid);
                payload.put(col, replyText);
                Request req = new Request.Builder()
                        .url(SupabaseClient.SUPABASE_URL + "/rest/v1/group_messages")
                        .addHeader("apikey", SupabaseClient.ANON_KEY)
                        .addHeader("Authorization", "Bearer " + token)
                        .addHeader("Content-Type", "application/json")
                        .addHeader("Prefer", "return=minimal")
                        .post(RequestBody.create(payload.toString(), JSON_MEDIA_TYPE))
                        .build();
                try (Response resp = httpClient.newCall(req).execute()) {
                    if (resp.isSuccessful()) {
                        inserted = true;
                        break;
                    } else if (resp.code() == 404) {
                        tableMissing = true;
                        break;
                    } else if (resp.code() == 401 || resp.code() == 403) {
                        String refreshed = refreshTokenSync(appContext, httpClient);
                        if (!TextUtils.isEmpty(refreshed)) {
                            token = refreshed;
                            Request retry = req.newBuilder().header("Authorization", "Bearer " + token).build();
                            try (Response rr = httpClient.newCall(retry).execute()) {
                                if (rr.isSuccessful()) {
                                    inserted = true;
                                    break;
                                } else if (rr.code() == 404) {
                                    tableMissing = true;
                                    break;
                                }
                            }
                        }
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Group reply insert notice: " + e.getMessage());
            }
        }

        if (!inserted && tableMissing) {
            try {
                String nowIso = java.time.Instant.now().toString();
                com.banterlore.app.chat.ChatLocalStore store = new com.banterlore.app.chat.ChatLocalStore(appContext, currentUid);
                com.banterlore.app.chat.ChatMessage localMsg = new com.banterlore.app.chat.ChatMessage(
                        "local-grp-" + System.currentTimeMillis(),
                        currentUid,
                        SupabaseClient.getCurrentUserName() != null ? SupabaseClient.getCurrentUserName() : "You",
                        null,
                        false,
                        groupId,
                        replyText,
                        nowIso,
                        true,
                        false,
                        false,
                        null,
                        null,
                        null,
                        null,
                        null,
                        kotlin.collections.CollectionsKt.emptyList(),
                        false,
                        false,
                        com.banterlore.app.chat.MessageDeliveryState.SENT
                );
                store.appendLocalGroupMessage(groupId, localMsg);
                store.recordOptimisticGroupBump(groupId, replyText, nowIso);
                inserted = true;
            } catch (Exception e) {
                Log.w(TAG, "Local group reply fallback notice: " + e.getMessage());
            }
        }

        if (!inserted) {
            updateReplyNotification(appContext, notificationId,
                    groupTitle != null ? groupTitle : "Group Chat",
                    "Could not send reply. Tap to open chat.",
                    "BanterLore • Reply Failed",
                    effectiveRoute, targetUserId, null, false, NotificationHelper.CHANNEL_MESSAGES);
            return;
        }

        updateReplyNotification(appContext, notificationId,
                groupTitle != null ? groupTitle : "Group Chat",
                "Sent: " + replyText,
                "BanterLore • Messages",
                effectiveRoute, targetUserId, replyText, true, NotificationHelper.CHANNEL_MESSAGES);

        // Notify other group members via send-notification
        try {
            Request membersReq = new Request.Builder()
                    .url(SupabaseClient.SUPABASE_URL + "/rest/v1/group_members?select=user_id&group_id=eq." + Uri.encode(groupId))
                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                    .addHeader("Authorization", "Bearer " + token)
                    .build();
            JSONArray recipients = new JSONArray();
            try (Response mr = httpClient.newCall(membersReq).execute()) {
                if (mr.isSuccessful() && mr.body() != null) {
                    JSONArray arr = new JSONArray(mr.body().string());
                    for (int i = 0; i < arr.length() && recipients.length() < 49; i++) {
                        JSONObject row = arr.optJSONObject(i);
                        String uid = row != null ? row.optString("user_id", "") : "";
                        if (!TextUtils.isEmpty(uid) && !uid.equals(currentUid)) {
                            recipients.put(uid);
                        }
                    }
                }
            }
            if (recipients.length() > 0) {
                JSONObject push = new JSONObject();
                push.put("title", groupTitle != null ? groupTitle : "New group message");
                push.put("message", replyText.length() > 180 ? replyText.substring(0, 180) : replyText);
                push.put("targetType", "specific");
                push.put("targetUserIds", recipients);
                push.put("actionUrl", "/messages/groups/" + groupId);
                push.put("eventType", "group_message");
                push.put("eventId", groupId);
                push.put("dispatchFcm", true);
                Request pushReq = new Request.Builder()
                        .url(SupabaseClient.SUPABASE_URL + "/functions/v1/send-notification")
                        .addHeader("apikey", SupabaseClient.ANON_KEY)
                        .addHeader("Authorization", "Bearer " + token)
                        .addHeader("Content-Type", "application/json")
                        .post(RequestBody.create(push.toString(), JSON_MEDIA_TYPE))
                        .build();
                try (Response pr = httpClient.newCall(pushReq).execute()) {
                    Log.d(TAG, "Group reply push HTTP " + pr.code());
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Group reply push notice: " + e.getMessage());
        }
    }

    private void handleFollowBack(
            Context appContext,
            int notificationId,
            String actorId,
            String actorTitle,
            String targetUserId,
            String route
    ) {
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
        if (TextUtils.isEmpty(token)) token = refreshTokenSync(appContext, httpClient);
        String effectiveRoute = !TextUtils.isEmpty(route) ? route : ("/user/" + actorId);
        if (TextUtils.isEmpty(currentUid) || TextUtils.isEmpty(token) || actorId.equals(currentUid)
                || (!TextUtils.isEmpty(targetUserId) && !targetUserId.equals(currentUid))) {
            updateReplyNotification(appContext, notificationId,
                    actorTitle != null ? actorTitle : "Follower",
                    "Tap to sign in and follow back.",
                    "BanterLore • Login Required",
                    effectiveRoute, targetUserId, null, false, NotificationHelper.CHANNEL_SOCIAL);
            return;
        }

        boolean ok = false;
        try {
            JSONObject payload = new JSONObject();
            payload.put("follower_id", currentUid);
            payload.put("following_id", actorId);
            Request req = new Request.Builder()
                    .url(SupabaseClient.SUPABASE_URL + "/rest/v1/follows?on_conflict=follower_id,following_id")
                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                    .addHeader("Authorization", "Bearer " + token)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Prefer", "resolution=ignore-duplicates,return=minimal")
                    .post(RequestBody.create(payload.toString(), JSON_MEDIA_TYPE))
                    .build();
            try (Response resp = httpClient.newCall(req).execute()) {
                ok = resp.isSuccessful() || resp.code() == 409;
                if (!ok && (resp.code() == 401 || resp.code() == 403)) {
                    String refreshed = refreshTokenSync(appContext, httpClient);
                    if (!TextUtils.isEmpty(refreshed)) {
                        token = refreshed;
                        Request retry = req.newBuilder().header("Authorization", "Bearer " + token).build();
                        try (Response rr = httpClient.newCall(retry).execute()) {
                            ok = rr.isSuccessful() || rr.code() == 409;
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Follow back insert notice: " + e.getMessage());
        }

        if (ok) {
            updateReplyNotification(appContext, notificationId,
                    actorTitle != null ? actorTitle : "Follower",
                    "Following — you're now connected!",
                    "BanterLore • Followers",
                    effectiveRoute, targetUserId, null, true, NotificationHelper.CHANNEL_SOCIAL);
            try {
                JSONObject push = new JSONObject();
                push.put("title", "New Follower");
                push.put("message", "followed you back");
                push.put("targetType", "specific");
                push.put("targetUserIds", new JSONArray().put(actorId));
                push.put("actionUrl", "/user/" + currentUid);
                push.put("eventType", "follow");
                push.put("dispatchFcm", true);
                Request pushReq = new Request.Builder()
                        .url(SupabaseClient.SUPABASE_URL + "/functions/v1/send-notification")
                        .addHeader("apikey", SupabaseClient.ANON_KEY)
                        .addHeader("Authorization", "Bearer " + token)
                        .addHeader("Content-Type", "application/json")
                        .post(RequestBody.create(push.toString(), JSON_MEDIA_TYPE))
                        .build();
                try (Response pr = httpClient.newCall(pushReq).execute()) {
                    Log.d(TAG, "Follow back push HTTP " + pr.code());
                }
            } catch (Exception ignored) {}
        } else {
            updateReplyNotification(appContext, notificationId,
                    actorTitle != null ? actorTitle : "Follower",
                    "Could not follow back. Tap to open profile.",
                    "BanterLore • Followers",
                    effectiveRoute, targetUserId, null, false, NotificationHelper.CHANNEL_SOCIAL);
        }
    }
}
