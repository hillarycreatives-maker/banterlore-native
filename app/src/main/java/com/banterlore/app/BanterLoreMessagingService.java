package com.banterlore.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import java.util.Map;

public class BanterLoreMessagingService extends FirebaseMessagingService {
    private static final String TAG = "BanterLoreFCM";
    private static final String PREFS = "banterlore_native_runtime";
    private static final String TOKEN_KEY = "fcm_token";

    @Override
    public void onNewToken(@NonNull String token) {
        Log.d(TAG, "New FCM Token received: " + token);
        getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(TOKEN_KEY, token)
                .apply();
        try {
            android.content.Intent i = new android.content.Intent("com.banterlore.app.FCM_TOKEN_UPDATED");
            i.putExtra("token", token);
            i.setPackage(getPackageName());
            sendBroadcast(i);
        } catch (Exception ignored) {}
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

        // If route is still empty, construct from IDs
        if (TextUtils.isEmpty(route)) {
            String postId = data.get("post_id");
            String songId = data.get("song_id");
            String chatId = data.get("chat_id");
            String senderId = data.get("sender_id");
            String userId = data.get("user_id");

            if (!TextUtils.isEmpty(postId)) {
                route = "/post/" + postId;
            } else if (!TextUtils.isEmpty(songId)) {
                route = "/song/" + songId;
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

        // 4. Resolve Type & Media Avatar
        String type = data.get("type");
        String imageUrl = data.get("image_url");
        if (TextUtils.isEmpty(imageUrl)) {
            imageUrl = data.get("avatar_url");
        }
        if (TextUtils.isEmpty(imageUrl) && message.getNotification() != null && message.getNotification().getImageUrl() != null) {
            imageUrl = message.getNotification().getImageUrl().toString();
        }

        // 5. Resolve Target Account Info (for logged-out & multi-account switching)
        String targetUserId = data.get("target_user_id");
        String targetEmail = data.get("target_email");
        String targetHandle = data.get("target_handle");
        String targetDisplayName = data.get("target_display_name");

        // 6. Deduplicate against Realtime/Poll worker using message_id / dm_id / notification_id
        String dedupKey = data.get("dedup_key");
        if (TextUtils.isEmpty(dedupKey)) {
            String dmId = data.get("dm_id");
            String notifRowId = data.get("notification_id");
            if (!TextUtils.isEmpty(dmId)) dedupKey = "dm_" + dmId;
            else if (!TextUtils.isEmpty(notifRowId)) dedupKey = "notif_" + notifRowId;
        }
        if (!TextUtils.isEmpty(dedupKey)) {
            if (NotificationHelper.wasAlreadyNotified(this, dedupKey)) {
                Log.d(TAG, "Skipping duplicate FCM notification: " + dedupKey);
                return;
            }
            NotificationHelper.markAsNotified(this, dedupKey);
        }

        int notificationId = !TextUtils.isEmpty(dedupKey)
                ? Math.abs(dedupKey.hashCode())
                : Math.abs((title + body + System.currentTimeMillis()).hashCode());
        NotificationHelper.showNotification(
                this,
                title,
                body,
                notificationId,
                route,
                type,
                imageUrl,
                targetUserId,
                targetEmail,
                targetHandle,
                targetDisplayName
        );
    }

    public static String getStoredToken(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(TOKEN_KEY, null);
    }
}
