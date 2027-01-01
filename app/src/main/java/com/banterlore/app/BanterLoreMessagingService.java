package com.banterlore.app;

import android.content.Intent;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;

import com.banterlore.app.upload.SupabaseClient;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class BanterLoreMessagingService extends FirebaseMessagingService {
    private static final String TAG = "BanterLoreFCM";
    private static final String PREFS = "banterlore_native_runtime";
    private static final String TOKEN_KEY = "fcm_token";
    private static final ExecutorService TOKEN_SYNC_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final MediaType JSON_MEDIA_TYPE = MediaType.parse("application/json; charset=utf-8");

    @Override
    public void onNewToken(@NonNull String token) {
        Log.d(TAG, "New FCM Token received: " + token);
        String cleanToken = token.trim();
        getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(TOKEN_KEY, cleanToken)
                .apply();
        try {
            android.content.Intent i = new android.content.Intent("com.banterlore.app.FCM_TOKEN_UPDATED");
            i.putExtra("token", cleanToken);
            i.setPackage(getPackageName());
            sendBroadcast(i);
        } catch (Exception ignored) {}

        final Context appCtx = getApplicationContext();
        TOKEN_SYNC_EXECUTOR.execute(() -> syncTokenToSupabase(appCtx, cleanToken));
    }

    private static final String TOKEN_SYNC_TS_KEY = "fcm_token_sync_ts";
    private static final long TOKEN_REFRESH_INTERVAL_MS = 6L * 60L * 60L * 1000L;

    public static void syncStoredTokenAsync(Context context) {
        if (context == null) return;
        final Context appCtx = context.getApplicationContext();
        SharedPreferences prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String stored = prefs.getString(TOKEN_KEY, null);
        long lastSyncTs = prefs.getLong(TOKEN_SYNC_TS_KEY, 0L);
        long now = System.currentTimeMillis();
        boolean needsRefresh = TextUtils.isEmpty(stored) || (now - lastSyncTs) > TOKEN_REFRESH_INTERVAL_MS;
        if (!TextUtils.isEmpty(stored)) {
            final String clean = stored.trim();
            TOKEN_SYNC_EXECUTOR.execute(() -> syncTokenToSupabase(appCtx, clean));
        }
        if (!needsRefresh) {
            return;
        }
        try {
            com.google.firebase.messaging.FirebaseMessaging.getInstance().getToken()
                    .addOnSuccessListener(token -> {
                        if (token != null && !token.trim().isEmpty()) {
                            final String clean = token.trim();
                            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                                    .edit()
                                    .putString(TOKEN_KEY, clean)
                                    .apply();
                            TOKEN_SYNC_EXECUTOR.execute(() -> syncTokenToSupabase(appCtx, clean));
                        }
                    })
                    .addOnFailureListener(err -> Log.w(TAG, "syncStoredTokenAsync getToken notice: " + err.getMessage()));
        } catch (Throwable err) {
            Log.w(TAG, "syncStoredTokenAsync skipped: " + err.getMessage());
        }
    }

    private static boolean isJwtExpiringSoon(String jwt) {
        if (TextUtils.isEmpty(jwt)) return true;
        try {
            String[] parts = jwt.split("\\.");
            if (parts.length == 3) {
                byte[] decoded = android.util.Base64.decode(
                        parts[1],
                        android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING
                );
                JSONObject claims = new JSONObject(new String(decoded, "UTF-8"));
                long expSec = claims.optLong("exp", 0L);
                long nowSec = System.currentTimeMillis() / 1000L;
                return expSec > 0 && expSec <= nowSec + 90L;
            }
        } catch (Exception ignored) {}
        return false;
    }

    private static void syncTokenToSupabase(Context context, String fcmToken) {
        if (TextUtils.isEmpty(fcmToken)) return;
        try {
            SupabaseClient.init(context);
            String uid = SupabaseClient.getCurrentUserId();
            if (TextUtils.isEmpty(uid)) {
                uid = NotificationHelper.getCurrentAccountId(context);
            }
            if (TextUtils.isEmpty(uid)) return;

            String jwt = SupabaseClient.getCurrentUserToken();
            if (TextUtils.isEmpty(jwt) || isJwtExpiringSoon(jwt)) {
                String refreshed = SupabaseClient.refreshAccessTokenBlocking(context);
                if (!TextUtils.isEmpty(refreshed)) {
                    jwt = refreshed;
                }
            }
            if (TextUtils.isEmpty(jwt)) return;

            OkHttpClient http = new OkHttpClient.Builder()
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(15, TimeUnit.SECONDS)
                    .build();

            SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
            sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
            String nowIso = sdf.format(new Date());

            String handle = SupabaseClient.getCurrentUserHandle();
            String displayName = SupabaseClient.getCurrentUserName();

            // 1. Upsert into user_fcm_tokens (with plain POST fallback if unique constraint differs)
            boolean primaryOk = false;
            try {
                JSONObject body = new JSONObject();
                body.put("user_id", uid);
                body.put("fcm_token", fcmToken);
                if (!TextUtils.isEmpty(handle)) body.put("account_handle", handle);
                if (!TextUtils.isEmpty(displayName)) body.put("account_name", displayName);
                body.put("platform", "android");
                body.put("updated_at", nowIso);

                Request req = new Request.Builder()
                        .url(SupabaseClient.SUPABASE_URL + "/rest/v1/user_fcm_tokens?on_conflict=user_id,fcm_token")
                        .post(RequestBody.create(body.toString(), JSON_MEDIA_TYPE))
                        .header("apikey", SupabaseClient.ANON_KEY)
                        .header("Authorization", "Bearer " + jwt)
                        .header("Prefer", "resolution=merge-duplicates,return=minimal")
                        .build();
                try (Response resp = http.newCall(req).execute()) {
                    if (resp.isSuccessful()) {
                        primaryOk = true;
                        Log.d(TAG, "Background user_fcm_tokens sync HTTP " + resp.code());
                    } else if (resp.code() == 401 || resp.code() == 403) {
                        String refreshed = SupabaseClient.refreshAccessTokenBlocking(context, true);
                        if (!TextUtils.isEmpty(refreshed)) {
                            jwt = refreshed;
                            Request retry = req.newBuilder().header("Authorization", "Bearer " + jwt).build();
                            try (Response retryResp = http.newCall(retry).execute()) {
                                primaryOk = retryResp.isSuccessful();
                                Log.d(TAG, "Background user_fcm_tokens retry HTTP " + retryResp.code());
                            }
                        }
                    } else {
                        String errBody = resp.body() != null ? resp.body().string() : "";
                        Log.w(TAG, "Background user_fcm_tokens sync HTTP " + resp.code() + ": " + errBody);
                        if (resp.code() == 400 || resp.code() == 404 || resp.code() == 409) {
                            Request plainReq = new Request.Builder()
                                    .url(SupabaseClient.SUPABASE_URL + "/rest/v1/user_fcm_tokens")
                                    .post(RequestBody.create(body.toString(), JSON_MEDIA_TYPE))
                                    .header("apikey", SupabaseClient.ANON_KEY)
                                    .header("Authorization", "Bearer " + jwt)
                                    .header("Prefer", "return=minimal")
                                    .build();
                            try (Response plainResp = http.newCall(plainReq).execute()) {
                                primaryOk = plainResp.isSuccessful() || plainResp.code() == 409;
                                Log.d(TAG, "Background user_fcm_tokens plain insert HTTP " + plainResp.code());
                            }
                        }
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Background user_fcm_tokens sync notice: " + e.getMessage());
            }

            // 2. Upsert into fcm_tokens (with plain POST fallback if unique constraint differs)
            boolean secondaryOk = false;
            try {
                JSONObject body2 = new JSONObject();
                body2.put("user_id", uid);
                body2.put("token", fcmToken);
                body2.put("device_info", "android-native-fcm");
                body2.put("updated_at", nowIso);

                Request req2 = new Request.Builder()
                        .url(SupabaseClient.SUPABASE_URL + "/rest/v1/fcm_tokens?on_conflict=token")
                        .post(RequestBody.create(body2.toString(), JSON_MEDIA_TYPE))
                        .header("apikey", SupabaseClient.ANON_KEY)
                        .header("Authorization", "Bearer " + jwt)
                        .header("Prefer", "resolution=merge-duplicates,return=minimal")
                        .build();
                try (Response resp2 = http.newCall(req2).execute()) {
                    if (resp2.isSuccessful()) {
                        secondaryOk = true;
                        Log.d(TAG, "Background fcm_tokens sync HTTP " + resp2.code());
                    } else if (resp2.code() == 401 || resp2.code() == 403) {
                        String refreshed = SupabaseClient.refreshAccessTokenBlocking(context, true);
                        if (!TextUtils.isEmpty(refreshed)) {
                            jwt = refreshed;
                            Request retry2 = req2.newBuilder().header("Authorization", "Bearer " + jwt).build();
                            try (Response retryResp2 = http.newCall(retry2).execute()) {
                                secondaryOk = retryResp2.isSuccessful();
                                Log.d(TAG, "Background fcm_tokens retry HTTP " + retryResp2.code());
                            }
                        }
                    } else {
                        String errBody2 = resp2.body() != null ? resp2.body().string() : "";
                        Log.w(TAG, "Background fcm_tokens sync HTTP " + resp2.code() + ": " + errBody2);
                        if (resp2.code() == 400 || resp2.code() == 404 || resp2.code() == 409) {
                            Request plainReq2 = new Request.Builder()
                                    .url(SupabaseClient.SUPABASE_URL + "/rest/v1/fcm_tokens")
                                    .post(RequestBody.create(body2.toString(), JSON_MEDIA_TYPE))
                                    .header("apikey", SupabaseClient.ANON_KEY)
                                    .header("Authorization", "Bearer " + jwt)
                                    .header("Prefer", "return=minimal")
                                    .build();
                            try (Response plainResp2 = http.newCall(plainReq2).execute()) {
                                secondaryOk = plainResp2.isSuccessful() || plainResp2.code() == 409;
                                Log.d(TAG, "Background fcm_tokens plain insert HTTP " + plainResp2.code());
                            }
                        }
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Background fcm_tokens sync notice: " + e.getMessage());
            }

            if (primaryOk || secondaryOk) {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit()
                        .putLong(TOKEN_SYNC_TS_KEY, System.currentTimeMillis())
                        .apply();
            }
        } catch (Exception e) {
            Log.w(TAG, "syncTokenToSupabase notice: " + e.getMessage());
        }
    }

    private boolean wasServerNotificationRead(String recipientId, String notificationId) {
        if (TextUtils.isEmpty(recipientId) || TextUtils.isEmpty(notificationId)) return false;
        try {
            SupabaseClient.init(this);
            String jwt = SupabaseClient.getCurrentUserToken();
            if (TextUtils.isEmpty(jwt) || jwt.split("\\.").length != 3) return false;
            String query = SupabaseClient.SUPABASE_URL + "/rest/v1/user_notifications"
                    + "?select=is_read&user_id=eq." + android.net.Uri.encode(recipientId.trim())
                    + "&notification_id=eq." + android.net.Uri.encode(notificationId.trim())
                    + "&limit=1";
            OkHttpClient client = new OkHttpClient.Builder()
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .readTimeout(5, TimeUnit.SECONDS)
                    .callTimeout(7, TimeUnit.SECONDS)
                    .build();
            Request req = new Request.Builder().url(query)
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer " + jwt)
                    .get().build();
            try (Response response = client.newCall(req).execute()) {
                if (!response.isSuccessful() || response.body() == null) return false;
                org.json.JSONArray rows = new org.json.JSONArray(response.body().string());
                for (int i = 0; i < rows.length(); i++) {
                    org.json.JSONObject row = rows.optJSONObject(i);
                    if (row != null && row.optBoolean("is_read", false)) return true;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not verify server notification read state: " + e.getMessage());
        }
        return false;
    }

    @Override
    public void onMessageReceived(@NonNull RemoteMessage message) {
        Log.d(TAG, "FCM message received from: " + message.getFrom());

        Map<String, String> data = message.getData();

        // 1. Resolve Title
        String title = null;
        if (message.getNotification() != null && !TextUtils.isEmpty(message.getNotification().getTitle())) {
            title = message.getNotification().getTitle();
        } else if (data.containsKey("title") && !TextUtils.isEmpty(data.get("title"))) {
            title = data.get("title");
        }
        if (TextUtils.isEmpty(title)) {
            title = "BanterLore";
        }

        // 2. Resolve Body
        String body = null;
        if (message.getNotification() != null && !TextUtils.isEmpty(message.getNotification().getBody())) {
            body = message.getNotification().getBody();
        } else if (data.containsKey("body") && !TextUtils.isEmpty(data.get("body"))) {
            body = data.get("body");
        } else if (data.containsKey("message") && !TextUtils.isEmpty(data.get("message"))) {
            body = data.get("message");
        }
        if (TextUtils.isEmpty(body)) {
            body = "You have a new update.";
        }

        // 3. Resolve Deep-Link Route
        String route = null;
        if (data.containsKey("route") && !TextUtils.isEmpty(data.get("route"))) {
            route = data.get("route");
        } else if (data.containsKey("url") && !TextUtils.isEmpty(data.get("url"))) {
            route = data.get("url");
        } else if (data.containsKey("action_url") && !TextUtils.isEmpty(data.get("action_url"))) {
            route = data.get("action_url");
        } else if (data.containsKey("link") && !TextUtils.isEmpty(data.get("link"))) {
            route = data.get("link");
        }

        String commentId = data.get("comment_id");
        String actorId = data.get("actor_id");

        // If route is still empty, construct from IDs
        String groupId = data.get("group_id");
        if (TextUtils.isEmpty(route)) {
            String postId = data.get("post_id");
            String songId = data.get("song_id");
            String streamId = data.get("stream_id");
            if (TextUtils.isEmpty(streamId)) {
                streamId = data.get("streamId");
            }
            String chatId = data.get("chat_id");
            String senderId = data.get("sender_id");
            String userId = data.get("user_id");

            if (!TextUtils.isEmpty(postId)) {
                route = "/post/" + postId;
            } else if (!TextUtils.isEmpty(songId)) {
                route = "/song/" + songId;
            } else if (!TextUtils.isEmpty(streamId)) {
                route = "/live?stream=" + android.net.Uri.encode(streamId.trim()) + "&from=push";
            } else if (!TextUtils.isEmpty(groupId)) {
                route = "/messages/groups/" + android.net.Uri.encode(groupId.trim());
            } else if (!TextUtils.isEmpty(senderId)) {
                route = "/messages/" + senderId;
            } else if (!TextUtils.isEmpty(chatId)) {
                route = "/messages/" + chatId;
            } else if (!TextUtils.isEmpty(userId)) {
                route = "/user/" + userId;
            } else {
                route = "/notifications";
            }
        }
        // Group pushes must open the exact group (and message), even when
        // the payload also carries a generic route such as /messages or
        // /notifications. The ids in the data payload win.
        String groupMessageId = firstNonEmpty(data, "message_id", "group_message_id", "messageId");
        String groupIdFromData = firstNonEmpty(data, "group_id", "groupId");
        String eventTypeRaw = firstNonEmpty(data, "type", "event_type", "eventType");
        boolean isGroupPush = (eventTypeRaw != null
                && eventTypeRaw.toLowerCase(Locale.ROOT).contains("group"))
                || !TextUtils.isEmpty(groupIdFromData);
        if (isGroupPush && !TextUtils.isEmpty(groupIdFromData)) {
            route = "/messages/groups/" + android.net.Uri.encode(groupIdFromData.trim())
                    + (!TextUtils.isEmpty(groupMessageId)
                            ? "?message=" + android.net.Uri.encode(groupMessageId.trim())
                            : "");
        } else if (isGroupPush && !TextUtils.isEmpty(route)
                && route.startsWith("/messages/groups/")
                && !TextUtils.isEmpty(groupMessageId)
                && !route.contains("message=")) {
            route = route + (route.contains("?") ? "&" : "?")
                    + "message=" + android.net.Uri.encode(groupMessageId.trim());
        }
        if (!TextUtils.isEmpty(route) && route.startsWith("/live") && !route.contains("from=")) {
            route = route + (route.contains("?") ? "&" : "?") + "from=push";
        }

        // 4. Resolve Type & Media Avatar
        String type = data.get("type");
        if (TextUtils.isEmpty(type)) {
            type = data.get("event_type");
        }
        // Actor avatar (RIGHT): first mentioned actor for grouped alerts, the
        // message sender, or the follower. Subject thumbnail (LEFT, near the
        // small logo): the post/song/stream being liked, commented on or shared.
        String actorAvatarUrl = firstNonEmpty(data,
                "actor_avatar_url", "first_actor_avatar_url", "sender_avatar_url", "avatar_url");
        String subjectThumbnailUrl = firstNonEmpty(data,
                "post_thumbnail_url", "subject_thumbnail_url", "thumbnail_url", "media_thumbnail_url");
        String imageUrl = data.get("image_url");
        if (TextUtils.isEmpty(actorAvatarUrl) && !TextUtils.isEmpty(imageUrl)
                && !imageUrl.equals(subjectThumbnailUrl)) {
            // Legacy payloads put the actor avatar in image_url.
            actorAvatarUrl = imageUrl;
        }
        if (TextUtils.isEmpty(subjectThumbnailUrl) && message.getNotification() != null
                && message.getNotification().getImageUrl() != null) {
            subjectThumbnailUrl = message.getNotification().getImageUrl().toString();
        }
        String groupKey = firstNonEmpty(data, "group_key", "collapse_key");

        // Ensure follow/friend_connection routes carry actor=<id> so Follow Back notification action works cleanly
        if (!TextUtils.isEmpty(actorId) && !TextUtils.isEmpty(route)) {
            String tLowerFollow = (type != null ? type : "").toLowerCase(Locale.ROOT);
            if ((tLowerFollow.contains("follow") || tLowerFollow.contains("friend_connection"))
                    && !route.contains("actor=")) {
                route += (route.contains("?") ? "&" : "?") + "actor=" + android.net.Uri.encode(actorId.trim());
            }
        }

        // Ensure comment/reply routes carry comment=<id>&actor=<id>&openComments=1 so tapping opens & highlights the exact comment
        if (!TextUtils.isEmpty(route) && (route.startsWith("/post/") || route.startsWith("/song/"))) {
            String tLower = (type != null ? type : "").toLowerCase(Locale.ROOT);
            String tbLower = (title + " " + body).toLowerCase(Locale.ROOT);
            boolean isCommentNotif = tLower.contains("comment")
                    || tbLower.contains("comment")
                    || tbLower.contains("replied to")
                    || !TextUtils.isEmpty(commentId)
                    || route.contains("comment=");
            if (isCommentNotif) {
                if (!TextUtils.isEmpty(commentId) && !route.contains("comment=")) {
                    route += (route.contains("?") ? "&" : "?") + "comment=" + android.net.Uri.encode(commentId.trim());
                }
                if (!TextUtils.isEmpty(actorId) && !route.contains("actor=")) {
                    route += (route.contains("?") ? "&" : "?") + "actor=" + android.net.Uri.encode(actorId.trim());
                }
                if (!route.contains("openComments=")) {
                    route += (route.contains("?") ? "&" : "?") + "openComments=1";
                }
            }
        }

        // 5. Resolve Target Account Info (for logged-out & multi-account switching)
        String targetUserId = data.get("target_user_id");
        String targetEmail = data.get("target_email");
        String targetHandle = data.get("target_handle");
        String targetDisplayName = data.get("target_display_name");

        // 6. Deduplicate against the poll worker. Exact delivery = server
        // notification id (or user_notifications row id); group_key only decides
        // which tray card a grouped update replaces, it must not drop updates.
        String serverNotificationId = firstNonEmpty(data, "notification_id", "server_notification_id");
        String userNotificationId = firstNonEmpty(data, "user_notification_id", "user_notifications_id");
        String exactDedupKey = null;
        String dmId = data.get("dm_id");
        if (!TextUtils.isEmpty(serverNotificationId)) exactDedupKey = "notif_" + serverNotificationId;
        else if (!TextUtils.isEmpty(userNotificationId)) exactDedupKey = "unotif_" + userNotificationId;
        else if (!TextUtils.isEmpty(dmId)) exactDedupKey = "dm_" + dmId;
        else if (!TextUtils.isEmpty(data.get("dedup_key"))
                && !data.get("dedup_key").equals(groupKey)) exactDedupKey = data.get("dedup_key");
        String dedupKey = exactDedupKey;
        String recipientId = !TextUtils.isEmpty(targetUserId)
                ? targetUserId : NotificationHelper.getCurrentAccountId(this);
        if (wasServerNotificationRead(recipientId, serverNotificationId)) {
            if (!TextUtils.isEmpty(dedupKey)) NotificationHelper.markAsNotified(this, dedupKey);
            Log.d(TAG, "Skipping already-read server notification: " + serverNotificationId);
            return;
        }
        // Also record the row-id form so the poll worker (which sees the
        // user_notifications row) recognises this delivery, and vice versa.
        if (!TextUtils.isEmpty(userNotificationId)) {
            NotificationHelper.markAsNotified(this, "notif_" + userNotificationId);
            if (!TextUtils.isEmpty(targetUserId)) {
                NotificationHelper.markAsNotified(this, "notif_" + targetUserId + "_" + userNotificationId);
            }
        }
        // NotificationHelper atomically claims the exact delivery and derives the
        // canonical tray id from group/server id; this fallback id is only used
        // for payloads with neither.
        int notificationId = !TextUtils.isEmpty(dedupKey)
                ? NotificationHelper.notificationIdForKey(dedupKey)
                : NotificationHelper.notificationIdForKey(title + body + System.currentTimeMillis());
        NotificationHelper.showNotification(
                this,
                title,
                body,
                notificationId,
                route,
                type,
                actorAvatarUrl,
                subjectThumbnailUrl,
                targetUserId,
                targetEmail,
                targetHandle,
                targetDisplayName,
                serverNotificationId,
                actorId,
                groupKey,
                exactDedupKey
        );

        // Refresh the in-app unread badges when a push arrives while MainActivity is foregrounded.
        try {
            Intent badgeRefresh = new Intent("com.banterlore.app.ALERTS_BADGE_REFRESH_REQUESTED");
            badgeRefresh.setPackage(getPackageName());
            sendBroadcast(badgeRefresh);
        } catch (Exception ignored) {}
    }

    private static String firstNonEmpty(Map<String, String> data, String... keys) {
        for (String key : keys) {
            String value = data.get(key);
            if (!TextUtils.isEmpty(value)) return value.trim();
        }
        return null;
    }

    public static String getStoredToken(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(TOKEN_KEY, null);
    }
}
