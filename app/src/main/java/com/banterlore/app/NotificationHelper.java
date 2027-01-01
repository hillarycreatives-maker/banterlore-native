package com.banterlore.app;

import android.annotation.SuppressLint;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.media.AudioAttributes;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.content.res.Configuration;
import android.text.TextUtils;
import android.view.View;
import android.widget.RemoteViews;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class NotificationHelper {

    private static final String TAG = "NotificationHelper";

    // Organized Notification Channels
    public static final String CHANNEL_MESSAGES = "banterlore_messages_channel_v2";
    public static final String CHANNEL_SOCIAL = "banterlore_social_channel_v2";
    public static final String CHANNEL_FRIENDS = "banterlore_friends_v2";
    public static final String CHANNEL_COLLABORATIONS = "banterlore_collaborations_v2";
    public static final String CHANNEL_RECOMMENDATIONS = "banterlore_recommendations_silent_v3";
    private static final String CHANNEL_RECOMMENDATIONS_LEGACY = "banterlore_recommendations";
    private static final String CHANNEL_RECOMMENDATIONS_PREVIOUS = "banterlore_recommendations_high_v2";
    public static final String CHANNEL_CENTER = "banterlore_center_channel";
    public static final String CHANNEL_INSPIRATION = "banterlore_inspiration_silent_v2";
    private static final String CHANNEL_INSPIRATION_LEGACY = "banterlore_inspiration_channel";
    public static final String CHANNEL_LIVE = "banterlore_live_channel_v2";
    public static final String CHANNEL_UPLOADS = "banterlore_uploads_progress_v1";

    // Legacy fallback channel ID
    private static final String CHANNEL_LEGACY = "banterlore_main_channel";

    // Storage for Notification Center history
    public static final String PREFS_NOTIFICATIONS = "banterlore_notifications_store";
    public static final String KEY_STORED_NOTIFS = "stored_push_notifications";

    // BanterLore Signature Colors
    public static final int BRAND_COLOR_PRIMARY = 0xFFE11D48; // Crimson Rose
    public static final int BRAND_COLOR_ACCENT = 0xFFF43F5E;

    private static final ExecutorService IMAGE_LOADER_EXECUTOR = Executors.newFixedThreadPool(2);
    private static final ExecutorService NOTIFICATION_READ_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    public interface OnNotificationSavedListener {
        void onNotificationSaved();
    }

    private static volatile OnNotificationSavedListener sOnNotificationSavedListener;

    public static void setOnNotificationSavedListener(OnNotificationSavedListener listener) {
        sOnNotificationSavedListener = listener;
    }

    private static Uri getBanterLoreSoundUri(Context context) {
        return Uri.parse("android.resource://" + context.getPackageName() + "/" + R.raw.banterlore_notification);
    }

    private static AudioAttributes getNotificationAudioAttributes() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
    }

    public static void createNotificationChannels(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager == null) return;

            // 1. Direct & Group Messages (High priority heads-up banner)
            NotificationChannel messagesChannel = new NotificationChannel(
                    CHANNEL_MESSAGES,
                    "Direct & Group Messages",
                    NotificationManager.IMPORTANCE_HIGH
            );
            messagesChannel.setDescription("Instant alerts for direct messages, mentions, and group conversations");
            messagesChannel.setSound(getBanterLoreSoundUri(context), getNotificationAudioAttributes());
            messagesChannel.enableVibration(true);
            messagesChannel.setVibrationPattern(new long[]{0, 200, 100, 250});
            messagesChannel.enableLights(true);
            messagesChannel.setLightColor(BRAND_COLOR_PRIMARY);
            messagesChannel.setShowBadge(true);
            manager.createNotificationChannel(messagesChannel);

            // 2. BanterLore Friends (High priority: friends/interacted creators posting or liking)
            NotificationChannel friendsChannel = new NotificationChannel(
                    CHANNEL_FRIENDS,
                    "BanterLore Friends",
                    NotificationManager.IMPORTANCE_HIGH
            );
            friendsChannel.setDescription("Alerts when friends and creators you interact with share new posts or like content");
            friendsChannel.setSound(getBanterLoreSoundUri(context), getNotificationAudioAttributes());
            friendsChannel.enableVibration(true);
            friendsChannel.setVibrationPattern(new long[]{0, 180, 100, 220});
            friendsChannel.enableLights(true);
            friendsChannel.setLightColor(BRAND_COLOR_PRIMARY);
            friendsChannel.setShowBadge(true);
            manager.createNotificationChannel(friendsChannel);

            // 3. Tags & Collaborations (High priority: tags, mentions, and collaborator invites)
            NotificationChannel collabChannel = new NotificationChannel(
                    CHANNEL_COLLABORATIONS,
                    "Tags & Collaborations",
                    NotificationManager.IMPORTANCE_HIGH
            );
            collabChannel.setDescription("Alerts when you are tagged or invited as a collaborator on posts and tracks");
            collabChannel.setSound(getBanterLoreSoundUri(context), getNotificationAudioAttributes());
            collabChannel.enableVibration(true);
            collabChannel.setVibrationPattern(new long[]{0, 200, 100, 250});
            collabChannel.enableLights(true);
            collabChannel.setLightColor(BRAND_COLOR_PRIMARY);
            collabChannel.setShowBadge(true);
            manager.createNotificationChannel(collabChannel);

            // 4. Social & Post Activity (General likes, comments, shares, reposts)
            NotificationChannel socialChannel = new NotificationChannel(
                    CHANNEL_SOCIAL,
                    "Likes, Comments & Post Activity",
                    NotificationManager.IMPORTANCE_HIGH
            );
            socialChannel.setDescription("Alerts when creators like, comment, share, or repost your content");
            socialChannel.setSound(getBanterLoreSoundUri(context), getNotificationAudioAttributes());
            socialChannel.enableVibration(true);
            socialChannel.setVibrationPattern(new long[]{0, 150, 80, 180});
            socialChannel.enableLights(true);
            socialChannel.setLightColor(BRAND_COLOR_PRIMARY);
            socialChannel.setShowBadge(true);
            manager.createNotificationChannel(socialChannel);

            // 5. Recommendations & Contacts (High priority heads-up banner for contact discovery)
            try {
                manager.deleteNotificationChannel(CHANNEL_RECOMMENDATIONS_LEGACY);
                manager.deleteNotificationChannel(CHANNEL_RECOMMENDATIONS_PREVIOUS);
            } catch (Exception ignored) {}
            NotificationChannel recommendationsChannel = new NotificationChannel(
                    CHANNEL_RECOMMENDATIONS,
                    "Recommendations & Contacts",
                    NotificationManager.IMPORTANCE_LOW
            );
            recommendationsChannel.setDescription("Recommended posts, trending creators, and profiles you may know from contacts");
            recommendationsChannel.enableVibration(false);
            recommendationsChannel.setVibrationPattern(new long[]{0});
            recommendationsChannel.setSound(null, null);
            recommendationsChannel.enableLights(false);
            recommendationsChannel.setShowBadge(true);
            manager.createNotificationChannel(recommendationsChannel);

            // 6. BanterLore Notification Center & Announcements
            NotificationChannel centerChannel = new NotificationChannel(
                    CHANNEL_CENTER,
                    "Notification Center & Updates",
                    NotificationManager.IMPORTANCE_DEFAULT
            );
            centerChannel.setDescription("Platform updates, creator news, payouts, and in-app notification center alerts");
            centerChannel.enableVibration(true);
            centerChannel.enableLights(true);
            centerChannel.setLightColor(BRAND_COLOR_PRIMARY);
            centerChannel.setShowBadge(true);
            manager.createNotificationChannel(centerChannel);

            // 7. Daily Banter & Inspiration (quiet, non-urgent updates)
            try {
                manager.deleteNotificationChannel(CHANNEL_INSPIRATION_LEGACY);
            } catch (Exception ignored) {}
            NotificationChannel inspirationChannel = new NotificationChannel(
                    CHANNEL_INSPIRATION,
                    "Daily Banter & Inspiration",
                    NotificationManager.IMPORTANCE_LOW
            );
            inspirationChannel.setDescription("Silent daily inspiration, trending memes, creator tips, and encouragement");
            inspirationChannel.enableVibration(false);
            inspirationChannel.setVibrationPattern(new long[]{0});
            inspirationChannel.setSound(null, null);
            inspirationChannel.enableLights(false);
            manager.createNotificationChannel(inspirationChannel);

            // 8. Live Streams & Scheduled Live Reminders (High priority heads-up banner)
            NotificationChannel liveChannel = new NotificationChannel(
                    CHANNEL_LIVE,
                    "Live Streams & Reminders",
                    NotificationManager.IMPORTANCE_HIGH
            );
            liveChannel.setDescription("Instant heads-up alerts for upcoming livestream reminders and live broadcasts");
            liveChannel.setSound(getBanterLoreSoundUri(context), getNotificationAudioAttributes());
            liveChannel.enableVibration(true);
            liveChannel.setVibrationPattern(new long[]{0, 220, 120, 220});
            liveChannel.enableLights(true);
            liveChannel.setLightColor(BRAND_COLOR_PRIMARY);
            liveChannel.setShowBadge(true);
            manager.createNotificationChannel(liveChannel);

            // 9. Silent Background Upload Progress (Live progress bar in phone notification shade)
            NotificationChannel uploadsChannel = new NotificationChannel(
                    CHANNEL_UPLOADS,
                    "Upload Progress",
                    NotificationManager.IMPORTANCE_LOW
            );
            uploadsChannel.setDescription("Silent live progress indicator while your posts, songs, or products upload");
            uploadsChannel.enableVibration(false);
            uploadsChannel.setSound(null, null);
            uploadsChannel.enableLights(false);
            uploadsChannel.setShowBadge(false);
            manager.createNotificationChannel(uploadsChannel);

            // Also maintain legacy channel for backward compatibility
            NotificationChannel legacyChannel = new NotificationChannel(
                    CHANNEL_LEGACY,
                    "BanterLore Notifications",
                    NotificationManager.IMPORTANCE_DEFAULT
            );
            manager.createNotificationChannel(legacyChannel);
        }
    }

    private static boolean hasStoredServerNotification(Context context, String serverNotificationId, String targetUserId) {
        if (context == null || TextUtils.isEmpty(serverNotificationId)) return false;
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            org.json.JSONArray array = new org.json.JSONArray(prefs.getString(KEY_STORED_NOTIFS, "[]"));
            String target = targetUserId != null ? targetUserId.trim() : getCurrentAccountId(context);
            for (int i = 0; i < array.length(); i++) {
                org.json.JSONObject item = array.optJSONObject(i);
                if (item == null) continue;
                if (serverNotificationId.trim().equals(item.optString("server_notification_id"))
                        && (TextUtils.isEmpty(target) || target.equals(item.optString("user_id")))) {
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }


    private static final String KEY_CLAIMED_DELIVERIES = "claimed_notification_deliveries";

    /**
     * Atomically claim one exact delivery (server notification / dedup key) for a
     * recipient. FCM and the poll worker race each other; the first caller wins and
     * every replay of the SAME delivery is dropped. A later grouped update carries a
     * different server id, so it still posts and replaces the same tray card.
     * Returns true when this caller may post.
     */
    public static synchronized boolean claimDelivery(Context context, String exactKey) {
        if (context == null || TextUtils.isEmpty(exactKey)) return true;
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            org.json.JSONArray arr = new org.json.JSONArray(prefs.getString(KEY_CLAIMED_DELIVERIES, "[]"));
            long now = System.currentTimeMillis();
            org.json.JSONArray kept = new org.json.JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject e = arr.optJSONObject(i);
                if (e == null) continue;
                if (exactKey.equals(e.optString("k"))) return false;
                if (now - e.optLong("ts", 0L) < 7L * 24L * 3600L * 1000L && kept.length() < 400) kept.put(e);
            }
            org.json.JSONObject entry = new org.json.JSONObject();
            entry.put("k", exactKey);
            entry.put("ts", now);
            org.json.JSONArray updated = new org.json.JSONArray();
            updated.put(entry);
            for (int i = 0; i < kept.length(); i++) updated.put(kept.get(i));
            // commit(): a process death right after posting must not lose the claim.
            prefs.edit().putString(KEY_CLAIMED_DELIVERIES, updated.toString()).commit();
            return true;
        } catch (Exception ignored) {
            return true;
        }
    }

    /** Stable tray id for a canonical key; never 0, never negative. */
    public static int notificationIdForKey(String key) {
        int h = key == null ? 0 : key.hashCode();
        if (h == 0 || h == Integer.MIN_VALUE) h = 0x424c4e54;
        return Math.abs(h);
    }

    public static synchronized void saveNotificationRecord(
            Context context, String id, String title, String message, String route,
            String type, String channelId, String imageUrl
    ) {
        saveNotificationRecord(context, id, title, message, route, type, channelId, imageUrl, null);
    }

    public static synchronized void saveNotificationRecord(
            Context context, String id, String title, String message, String route,
            String type, String channelId, String imageUrl, String serverNotificationId
    ) {
        saveNotificationRecord(context, id, title, message, route, type, channelId, imageUrl, serverNotificationId, null);
    }

    public static synchronized void saveNotificationRecord(
            Context context,
            String id,
            String title,
            String message,
            String route,
            String type,
            String channelId,
            String imageUrl,
            String serverNotificationId,
            String targetUserId
    ) {
        saveNotificationRecord(context, id, title, message, route, type, channelId,
                imageUrl, serverNotificationId, targetUserId, 0);
    }

    public static synchronized void saveNotificationRecord(
            Context context,
            String id,
            String title,
            String message,
            String route,
            String type,
            String channelId,
            String imageUrl,
            String serverNotificationId,
            String targetUserId,
            int systemNotificationId
    ) {
        saveNotificationRecord(context, id, title, message, route, type, channelId, imageUrl,
                serverNotificationId, targetUserId, systemNotificationId, null, null, null);
    }

    public static synchronized void saveNotificationRecord(
            Context context,
            String id,
            String title,
            String message,
            String route,
            String type,
            String channelId,
            String imageUrl,
            String serverNotificationId,
            String targetUserId,
            int systemNotificationId,
            String actorAvatarUrl,
            String subjectThumbnailUrl,
            String groupKey
    ) {
        String normalizedType = type != null ? type.trim().toLowerCase(java.util.Locale.ROOT) : "";
        String normalizedRoute = route != null ? route.trim().toLowerCase(java.util.Locale.ROOT) : "";
        // Message alerts use the messaging push channel and must not enter social Notification Center history.
        if (CHANNEL_MESSAGES.equals(channelId) || normalizedType.contains("message") || normalizedRoute.startsWith("/messages")) {
            return;
        }
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            String existingJson = prefs.getString(KEY_STORED_NOTIFS, "[]");
            org.json.JSONArray array = new org.json.JSONArray(existingJson);

            org.json.JSONObject item = new org.json.JSONObject();
            String finalId = !TextUtils.isEmpty(id) ? id : "notif_" + System.currentTimeMillis() + "_" + (int)(Math.random() * 1000);
            String cleanTitle = title != null ? title.replace("🎭", "").trim() : "BanterLore";
            if ("Time for a laugh!".equalsIgnoreCase(cleanTitle)) {
                cleanTitle = "Time for a Laugh on BanterLore";
            }
            String activeUid = getCurrentAccountId(context);
            String recordUid = !TextUtils.isEmpty(targetUserId) ? targetUserId.trim() : activeUid;
            item.put("id", finalId);
            item.put("user_id", recordUid != null ? recordUid : "");
            if (!TextUtils.isEmpty(serverNotificationId)) item.put("server_notification_id", serverNotificationId.trim());
            if (!TextUtils.isEmpty(actorAvatarUrl)) item.put("actor_avatar_url", actorAvatarUrl.trim());
            if (!TextUtils.isEmpty(subjectThumbnailUrl)) item.put("post_thumbnail_url", subjectThumbnailUrl.trim());
            if (!TextUtils.isEmpty(groupKey)) item.put("group_key", groupKey.trim());
            if (systemNotificationId != 0) item.put("system_notification_id", systemNotificationId);
            item.put("title", cleanTitle);
            item.put("message", message != null ? message : "");
            item.put("action_url", route != null ? route : "/notifications");
            item.put("route", route != null ? route : "/notifications");
            item.put("type", type != null ? type : "push");
            item.put("channel", channelId != null ? channelId : CHANNEL_CENTER);
            item.put("image_url", imageUrl != null ? imageUrl : "");
            java.text.SimpleDateFormat utcFmt = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US);
            utcFmt.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            item.put("created_at", utcFmt.format(new java.util.Date()));
            item.put("is_read", false);

            org.json.JSONArray updated = new org.json.JSONArray();
            updated.put(item);
            int maxItems = 60;
            for (int i = 0; i < array.length() && updated.length() < maxItems; i++) {
                org.json.JSONObject existing = array.getJSONObject(i);
                boolean sameRecord = existing.optString("id").equals(finalId);
                boolean sameServerDelivery = !TextUtils.isEmpty(serverNotificationId)
                        && serverNotificationId.trim().equals(existing.optString("server_notification_id"))
                        && (recordUid == null || recordUid.equals(existing.optString("user_id")));
                if (!sameRecord && !sameServerDelivery) {
                    updated.put(existing);
                }
            }
            prefs.edit().putString(KEY_STORED_NOTIFS, updated.toString()).apply();
            final OnNotificationSavedListener listener = sOnNotificationSavedListener;
            if (listener != null) {
                MAIN_HANDLER.post(listener::onNotificationSaved);
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to save notification record", e);
        }
    }

    public static String getStoredNotificationsJson(Context context) {
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            String raw = prefs.getString(KEY_STORED_NOTIFS, "[]");
            String activeUid = getCurrentAccountId(context);
            org.json.JSONArray arr = new org.json.JSONArray(raw);
            org.json.JSONArray filtered = new org.json.JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject obj = arr.optJSONObject(i);
                if (obj == null) continue;
                String itemUid = obj.optString("user_id", "");
                if (!TextUtils.isEmpty(activeUid) && !activeUid.equals(itemUid)) {
                    continue;
                }
                String t = obj.optString("title", "");
                String tp = obj.optString("type", "");
                if (isRemovedLaughNotification(tp, t)) {
                    continue;
                }
                filtered.put(obj);
            }
            return filtered.toString();
        } catch (Exception e) {
            return "[]";
        }
    }

    public static boolean isRemovedLaughNotification(String type, String title) {
        String t = (type != null ? type : "").toLowerCase();
        String tl = (title != null ? title : "").toLowerCase();
        return tl.contains("time for a laugh")
                || t.contains("daily_highlight")
                || t.equals("inspiration")
                || t.contains("joke");
    }

    public static boolean isOfficialBanterLoreNotification(String type, String title, String route) {
        String t = (type != null ? type : "").toLowerCase();
        String tl = (title != null ? title : "").toLowerCase();
        String r = (route != null ? route : "").toLowerCase();
        return t.contains("verification")
                || t.contains("system")
                || t.contains("admin")
                || t.contains("team")
                || t.contains("staff")
                || t.contains("official")
                || t.contains("announcement")
                || r.contains("#verification-badge-details")
                || tl.contains("verification")
                || tl.contains("verified")
                || tl.contains("banterlore team")
                || tl.contains("release approved")
                || tl.contains("recommendations restored")
                || tl.contains("notice from banterlore")
                || tl.contains("ended by our team")
                || tl.contains("congratulations");
    }

    private static final String KEY_DM_HISTORY_PREFIX = "dm_push_history_";
    private static final String KEY_DM_REPLIED_AT_PREFIX = "dm_replied_at_";

    public static synchronized void markDmPartnerRepliedNow(Context context, String partnerId) {
        if (context == null || TextUtils.isEmpty(partnerId)) return;
        try {
            String p = partnerId.trim();
            String acct = getCurrentAccountId(context);
            long now = System.currentTimeMillis();
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            android.content.SharedPreferences.Editor ed = prefs.edit();
            if (!TextUtils.isEmpty(acct)) {
                ed.putLong(KEY_DM_REPLIED_AT_PREFIX + acct + "_" + p, now);
            }
            ed.putLong(KEY_DM_REPLIED_AT_PREFIX + "_" + p, now);
            ed.apply();
        } catch (Exception ignored) {}
    }

    public static synchronized long getDmPartnerRepliedAt(Context context, String partnerId) {
        if (context == null || TextUtils.isEmpty(partnerId)) return 0L;
        try {
            String p = partnerId.trim();
            String acct = getCurrentAccountId(context);
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            long a = !TextUtils.isEmpty(acct) ? prefs.getLong(KEY_DM_REPLIED_AT_PREFIX + acct + "_" + p, 0L) : 0L;
            long g = prefs.getLong(KEY_DM_REPLIED_AT_PREFIX + "_" + p, 0L);
            return Math.max(a, g);
        } catch (Exception ignored) {
            return 0L;
        }
    }

    private static String extractDmPartnerId(String route) {
        if (TextUtils.isEmpty(route) || !route.startsWith("/messages/")) return "";
        if (route.contains("group_invite=") || route.contains("story_id=")) return "";
        String partnerId = route.substring("/messages/".length());
        int qIdx = partnerId.indexOf('?');
        if (qIdx >= 0) partnerId = partnerId.substring(0, qIdx);
        int hIdx = partnerId.indexOf('#');
        if (hIdx >= 0) partnerId = partnerId.substring(0, hIdx);
        int sIdx = partnerId.indexOf('/');
        if (sIdx >= 0) partnerId = partnerId.substring(0, sIdx);
        partnerId = partnerId.trim();
        if ("groups".equalsIgnoreCase(partnerId) || "group".equalsIgnoreCase(partnerId) || "settings".equalsIgnoreCase(partnerId)) {
            return "";
        }
        return partnerId;
    }

    private static boolean isGroupPushOptedIn(
            Context context, String targetUserId, String targetHandle,
            String groupId, String title, String message
    ) {
        try {
            String uid = !TextUtils.isEmpty(targetUserId)
                    ? targetUserId.trim() : getCurrentAccountId(context);
            String prefsName = com.banterlore.app.chat.ChatLocalStore
                    .resolveAccountPrefsName(uid != null ? uid : "");
            android.content.SharedPreferences prefs =
                    context.getSharedPreferences(prefsName, Context.MODE_PRIVATE);
            // Keys mirror ChatLocalStore; both default to OFF (opt-in).
            boolean accountOn = prefs.getBoolean("grp_push_enabled", false);
            boolean groupOn = prefs.getBoolean("igrp_push_enabled_" + groupId, false);
            if (!accountOn || !groupOn) return false;
            long mutedUntil = prefs.getLong("igrp_mute_until_" + groupId, 0L);
            if (mutedUntil > System.currentTimeMillis()) return false;
            if (prefs.getBoolean("igrp_mentions_only_" + groupId, false)) {
                String handle = targetHandle != null
                        ? targetHandle.trim().replace("@", "") : "";
                String text = ((title != null ? title : "") + " "
                        + (message != null ? message : "")).toLowerCase(Locale.ROOT);
                return !handle.isEmpty()
                        && text.contains("@" + handle.toLowerCase(Locale.ROOT));
            }
            return true;
        } catch (Exception e) {
            // Fail closed: group push is opt-in.
            return false;
        }
    }

    private static String extractGroupIdFromRoute(String route) {
        if (TextUtils.isEmpty(route)) return "";
        if (route.contains("group_id=")) {
            try {
                String gid = Uri.parse("https://banterlore.app" + route)
                        .getQueryParameter("group_id");
                if (!TextUtils.isEmpty(gid)) return gid.trim();
            } catch (Exception ignored) {}
        }
        if (!route.startsWith("/messages/groups/") && !route.startsWith("/messages/group/")) {
            return "";
        }
        String rest = route.startsWith("/messages/groups/")
                ? route.substring("/messages/groups/".length())
                : route.substring("/messages/group/".length());
        int qIdx = rest.indexOf('?');
        if (qIdx >= 0) rest = rest.substring(0, qIdx);
        int hIdx = rest.indexOf('#');
        if (hIdx >= 0) rest = rest.substring(0, hIdx);
        int sIdx = rest.indexOf('/');
        if (sIdx >= 0) rest = rest.substring(0, sIdx);
        return rest.trim();
    }

    private static synchronized org.json.JSONArray appendDmNotificationMessage(
            Context context, String targetUid, String partnerId, String messageText
    ) {
        org.json.JSONArray arr = new org.json.JSONArray();
        if (TextUtils.isEmpty(partnerId)) return arr;
        try {
            String acct = !TextUtils.isEmpty(targetUid) ? targetUid : (getCurrentAccountId(context) != null ? getCurrentAccountId(context) : "");
            String key = KEY_DM_HISTORY_PREFIX + acct + "_" + partnerId;
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            String raw = prefs.getString(key, "[]");
            org.json.JSONArray existing = new org.json.JSONArray(raw);
            long now = System.currentTimeMillis();
            long repliedAt = getDmPartnerRepliedAt(context, partnerId);
            boolean isDup = false;
            for (int i = 0; i < existing.length(); i++) {
                org.json.JSONObject item = existing.optJSONObject(i);
                if (item == null) continue;
                long ts = item.optLong("ts", 0L);
                // Keep only messages from the last 12 hours and strictly after the user last replied/read
                if (now - ts > 12L * 3600L * 1000L) continue;
                if (repliedAt > 0L && ts <= repliedAt) continue;
                if (messageText.equals(item.optString("text", "")) && Math.abs(now - ts) < 6000L) {
                    isDup = true;
                }
                arr.put(item);
            }
            if (!isDup) {
                org.json.JSONObject entry = new org.json.JSONObject();
                entry.put("text", messageText);
                entry.put("ts", now);
                arr.put(entry);
            }
            // Keep most recent 6 messages stacked in the same conversation card
            org.json.JSONArray trimmed = new org.json.JSONArray();
            int start = Math.max(0, arr.length() - 6);
            for (int i = start; i < arr.length(); i++) {
                trimmed.put(arr.get(i));
            }
            prefs.edit().putString(key, trimmed.toString()).apply();
            return trimmed;
        } catch (Exception e) {
            return arr;
        }
    }

    public static synchronized void clearDmNotificationHistory(Context context, String partnerId) {
        if (context == null || TextUtils.isEmpty(partnerId)) return;
        try {
            String p = partnerId.trim();
            markDmPartnerRepliedNow(context, p);
            String acct = getCurrentAccountId(context);
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            android.content.SharedPreferences.Editor ed = prefs.edit();
            ed.remove(KEY_DM_HISTORY_PREFIX + (acct != null ? acct : "") + "_" + p);
            ed.remove(KEY_DM_HISTORY_PREFIX + "_" + p);
            ed.apply();

            int groupedId = resolveGroupedNotificationId(0, "message", "", "/messages/" + p, acct != null ? acct : "");
            int legacyId = Math.abs(("dm_partner_" + p).hashCode());
            NotificationManagerCompat nm = NotificationManagerCompat.from(context);
            nm.cancel(groupedId);
            if (legacyId != groupedId) nm.cancel(legacyId);
        } catch (Exception ignored) {}
    }

    public static void markNotificationAsRead(Context context, String notifId) {
        if (context == null || TextUtils.isEmpty(notifId)) return;
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            String existingJson = prefs.getString(KEY_STORED_NOTIFS, "[]");
            org.json.JSONArray array = new org.json.JSONArray(existingJson);
            int systemId = 0;
            for (int i = 0; i < array.length(); i++) {
                org.json.JSONObject item = array.optJSONObject(i);
                if (item != null && item.optString("id").equals(notifId)) {
                    item.put("is_read", true);
                    systemId = item.optInt("system_notification_id", 0);
                }
            }
            prefs.edit().putString(KEY_STORED_NOTIFS, array.toString()).apply();
            if (systemId != 0) NotificationManagerCompat.from(context).cancel(systemId);
        } catch (Exception ignored) {}
    }

    public static void markServerNotificationAsRead(Context context, String notificationId, String recipientId) {
        if (context == null || TextUtils.isEmpty(notificationId) || TextUtils.isEmpty(recipientId)) return;
        NOTIFICATION_READ_EXECUTOR.execute(() -> {
            java.net.HttpURLConnection connection = null;
            try {
                com.banterlore.app.upload.SupabaseClient.init(context.getApplicationContext());
                String currentUid = com.banterlore.app.upload.SupabaseClient.getCurrentUserId();
                String jwt = com.banterlore.app.upload.SupabaseClient.getCurrentUserToken();
                if (TextUtils.isEmpty(currentUid) || !currentUid.equals(recipientId) ||
                        TextUtils.isEmpty(jwt) || jwt.split("\\.").length != 3) return;
                String url = com.banterlore.app.upload.SupabaseClient.SUPABASE_URL
                        + "/rest/v1/user_notifications?user_id=eq." + Uri.encode(recipientId)
                        + "&notification_id=eq." + Uri.encode(notificationId);
                connection = (java.net.HttpURLConnection) new URL(url).openConnection();
                connection.setRequestMethod("PATCH");
                connection.setConnectTimeout(7000);
                connection.setReadTimeout(7000);
                connection.setDoOutput(true);
                connection.setRequestProperty("apikey", com.banterlore.app.upload.SupabaseClient.ANON_KEY);
                connection.setRequestProperty("Authorization", "Bearer " + jwt);
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setRequestProperty("Prefer", "return=minimal");
                byte[] body = "{\"is_read\":true}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                connection.getOutputStream().write(body);
                int code = connection.getResponseCode();
                if (code < 200 || code >= 300) Log.w(TAG, "Could not persist notification read receipt: HTTP " + code);
            } catch (Exception e) {
                Log.w(TAG, "Could not persist notification read receipt: " + e.getMessage());
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }

    public static void deleteStoredNotification(Context context, String notifId) {
        if (TextUtils.isEmpty(notifId)) return;
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            String existingJson = prefs.getString(KEY_STORED_NOTIFS, "[]");
            org.json.JSONArray array = new org.json.JSONArray(existingJson);
            org.json.JSONArray updated = new org.json.JSONArray();
            for (int i = 0; i < array.length(); i++) {
                org.json.JSONObject item = array.optJSONObject(i);
                if (item != null && !notifId.equals(item.optString("id"))) {
                    updated.put(item);
                }
            }
            prefs.edit().putString(KEY_STORED_NOTIFS, updated.toString()).apply();
        } catch (Exception ignored) {}
    }

    private static final String KEY_NOTIFICATION_MUTES = "user_notification_mutes_json";

    public static void setNotificationMutesJson(Context context, String mutesJson) {
        try {
            String uid = getCurrentAccountId(context);
            String key = !TextUtils.isEmpty(uid) ? KEY_NOTIFICATION_MUTES + "_" + uid : KEY_NOTIFICATION_MUTES;
            context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(key, !TextUtils.isEmpty(mutesJson) ? mutesJson : "[]")
                    .apply();
        } catch (Exception ignored) {}
    }

    public static String getNotificationMutesJson(Context context) {
        try {
            String uid = getCurrentAccountId(context);
            String key = !TextUtils.isEmpty(uid) ? KEY_NOTIFICATION_MUTES + "_" + uid : KEY_NOTIFICATION_MUTES;
            return context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE)
                    .getString(key, "[]");
        } catch (Exception e) {
            return "[]";
        }
    }

    public static boolean isNotificationMuted(Context context, String type, String route, String title, String message) {
        try {
            String raw = getNotificationMutesJson(context);
            if (TextUtils.isEmpty(raw) || "[]".equals(raw.trim())) return false;
            org.json.JSONArray arr = new org.json.JSONArray(raw);
            if (arr.length() == 0) return false;

            String r = route != null ? route : "";
            String t = ((type != null ? type : "") + " " + (title != null ? title : "") + " " + (message != null ? message : "")).toLowerCase();

            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject m = arr.optJSONObject(i);
                if (m == null) continue;
                String muteType = m.optString("mute_type", "");
                String targetId = m.optString("target_id", "");
                if (TextUtils.isEmpty(muteType) || TextUtils.isEmpty(targetId)) continue;

                if ("post".equalsIgnoreCase(muteType) || "comment".equalsIgnoreCase(muteType)) {
                    if (r.contains(targetId)) return true;
                } else if ("user".equalsIgnoreCase(muteType)) {
                    if (r.contains(targetId)) return true;
                } else if ("category".equalsIgnoreCase(muteType)) {
                    String cat = targetId.toLowerCase();
                    if ("comment_like".equals(cat) && t.contains("liked your comment")) return true;
                    if ("comment_reply".equals(cat) && t.contains("replied to your comment")) return true;
                    if ("like".equals(cat) && (t.contains("liked your post") || t.contains("liked your song"))) return true;
                    if ("comment".equals(cat) && t.contains("commented on your")) return true;
                    if ("share".equals(cat) && (t.contains("reposted") || t.contains("shared your"))) return true;
                    if ("follow".equals(cat) && t.contains("following you")) return true;
                    if ("friend".equals(cat) && (t.contains("friend") || t.contains("shared a new post") || t.contains("released a new song"))) return true;
                    if ("trend".equals(cat) && t.contains("trending")) return true;
                    if ("suggest".equals(cat) && (t.contains("group") || t.contains("suggested"))) return true;
                    if ("daily_highlight".equals(cat) && t.contains("time for a laugh")) return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    public static void markAllNotificationsAsRead(Context context) {
        if (context == null) return;
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            String existingJson = prefs.getString(KEY_STORED_NOTIFS, "[]");
            org.json.JSONArray array = new org.json.JSONArray(existingJson);
            NotificationManagerCompat manager = NotificationManagerCompat.from(context);
            String activeUid = getCurrentAccountId(context);
            for (int i = 0; i < array.length(); i++) {
                org.json.JSONObject item = array.optJSONObject(i);
                if (item == null) continue;
                String itemUid = item.optString("user_id", "");
                if (!TextUtils.isEmpty(activeUid) && !activeUid.equals(itemUid)) continue;
                manager.cancel(item.optInt("system_notification_id", 0));
                item.put("is_read", true);
            }
            prefs.edit().putString(KEY_STORED_NOTIFS, array.toString()).apply();
        } catch (Exception ignored) {}
    }

    private static final String KEY_NOTIFIED_IDS = "notified_dedup_ids";
    private static final String KEY_ACTIVE_CHAT_PARTNER = "active_chat_partner";
    private static final String KEY_CURRENT_ACCOUNT_ID = "current_account_id";
    private static final String KEY_CURRENT_ACCOUNT_EMAIL = "current_account_email";
    private static final String KEY_CURRENT_ACCOUNT_HANDLE = "current_account_handle";

    public static void setCurrentAccountInfo(Context context, String userId, String email, String handle) {
        try {
            android.content.SharedPreferences.Editor editor = context
                    .getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE)
                    .edit();
            if (TextUtils.isEmpty(userId)) {
                editor.remove(KEY_CURRENT_ACCOUNT_ID)
                      .remove(KEY_CURRENT_ACCOUNT_EMAIL)
                      .remove(KEY_CURRENT_ACCOUNT_HANDLE);
            } else {
                editor.putString(KEY_CURRENT_ACCOUNT_ID, userId.trim())
                      .putString(KEY_CURRENT_ACCOUNT_EMAIL, email != null ? email.trim() : "")
                      .putString(KEY_CURRENT_ACCOUNT_HANDLE, handle != null ? handle.trim() : "");
            }
            editor.apply();
        } catch (Exception ignored) {}
    }

    public static String getCurrentAccountId(Context context) {
        try {
            return context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE)
                    .getString(KEY_CURRENT_ACCOUNT_ID, null);
        } catch (Exception e) {
            return null;
        }
    }

    public static synchronized boolean wasAlreadyNotified(Context context, String dedupKey) {
        if (TextUtils.isEmpty(dedupKey)) return false;
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            String raw = prefs.getString(KEY_NOTIFIED_IDS, "[]");
            org.json.JSONArray arr = new org.json.JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                if (dedupKey.equals(arr.optString(i))) {
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    public static synchronized void markAsNotified(Context context, String dedupKey) {
        if (TextUtils.isEmpty(dedupKey)) return;
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            String raw = prefs.getString(KEY_NOTIFIED_IDS, "[]");
            org.json.JSONArray arr = new org.json.JSONArray(raw);
            org.json.JSONArray updated = new org.json.JSONArray();
            updated.put(dedupKey);
            for (int i = 0; i < arr.length() && updated.length() < 500; i++) {
                String val = arr.optString(i);
                if (!dedupKey.equals(val)) {
                    updated.put(val);
                }
            }
            prefs.edit().putString(KEY_NOTIFIED_IDS, updated.toString()).apply();
        } catch (Exception ignored) {}
    }

    public static void setActiveChatPartner(Context context, String partnerId) {
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            if (TextUtils.isEmpty(partnerId)) {
                prefs.edit().remove(KEY_ACTIVE_CHAT_PARTNER).apply();
            } else {
                String clean = partnerId.trim();
                prefs.edit().putString(KEY_ACTIVE_CHAT_PARTNER, clean).apply();
                clearDmNotificationHistory(context, clean);
            }
        } catch (Exception ignored) {}
    }

    public static String getActiveChatPartner(Context context) {
        try {
            return context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE)
                    .getString(KEY_ACTIVE_CHAT_PARTNER, null);
        } catch (Exception e) {
            return null;
        }
    }

    public static void clearTransientAccountState(Context context) {
        if (context == null) return;
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            prefs.edit()
                    .remove(KEY_ACTIVE_CHAT_PARTNER)
                    .remove(KEY_STORED_NOTIFS)
                    .commit();
        } catch (Exception ignored) {}
        try {
            NotificationManagerCompat.from(context).cancelAll();
        } catch (Exception ignored) {}
    }

    // Overload for backward compatibility
    public static void createNotificationChannel(Context context) {
        createNotificationChannels(context);
    }

    public static int getUploadNotificationId(String uploadId) {
        String key = !TextUtils.isEmpty(uploadId) ? uploadId.trim() : "default_upload";
        return 700000 + Math.abs(key.hashCode() % 100000);
    }

    private static boolean hasPostNotificationsPermission(Context context) {
        return Build.VERSION.SDK_INT < 33 ||
                androidx.core.content.ContextCompat.checkSelfPermission(
                        context,
                        android.Manifest.permission.POST_NOTIFICATIONS
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private static PendingIntent createUploadPendingIntent(Context context, int notificationId, String route) {
        String effectiveRoute = !TextUtils.isEmpty(route) ? route.trim() : "/profile";
        if (!effectiveRoute.startsWith("/")) {
            effectiveRoute = "/" + effectiveRoute;
        }
        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.putExtra("notification_route", effectiveRoute);
        intent.setAction(Intent.ACTION_VIEW);
        intent.setData(Uri.parse("banterlore://open?route=" + Uri.encode(effectiveRoute) + "&uid=" + notificationId));
        return PendingIntent.getActivity(
                context,
                notificationId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
    }

    private static final String KEY_ACTIVE_UPLOAD_IDS = "active_upload_notif_ids_json";

    private static synchronized void trackActiveUploadNotif(Context context, int notifId) {
        if (context == null) return;
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            org.json.JSONObject map = new org.json.JSONObject(prefs.getString(KEY_ACTIVE_UPLOAD_IDS, "{}"));
            map.put(String.valueOf(notifId), System.currentTimeMillis());
            prefs.edit().putString(KEY_ACTIVE_UPLOAD_IDS, map.toString()).apply();
        } catch (Throwable ignored) {}
    }

    private static synchronized void untrackActiveUploadNotif(Context context, int notifId) {
        if (context == null) return;
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            org.json.JSONObject map = new org.json.JSONObject(prefs.getString(KEY_ACTIVE_UPLOAD_IDS, "{}"));
            map.remove(String.valueOf(notifId));
            prefs.edit().putString(KEY_ACTIVE_UPLOAD_IDS, map.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public static synchronized void cancelAllUploadNotifications(Context context) {
        if (context == null) return;
        try {
            NotificationManagerCompat nm = NotificationManagerCompat.from(context);
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            org.json.JSONObject map = new org.json.JSONObject(prefs.getString(KEY_ACTIVE_UPLOAD_IDS, "{}"));
            java.util.Iterator<String> keys = map.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                try {
                    nm.cancel(Integer.parseInt(k));
                } catch (Throwable ignored) {}
            }
            prefs.edit().putString(KEY_ACTIVE_UPLOAD_IDS, "{}").apply();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                NotificationManager sysNm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
                if (sysNm != null) {
                    android.service.notification.StatusBarNotification[] active = sysNm.getActiveNotifications();
                    if (active != null) {
                        for (android.service.notification.StatusBarNotification sbn : active) {
                            if (sbn == null || sbn.getNotification() == null) continue;
                            String ch = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                                    ? sbn.getNotification().getChannelId()
                                    : null;
                            if (CHANNEL_UPLOADS.equals(ch)
                                    || (sbn.getId() >= 710000 && sbn.getId() < 760000)) {
                                sysNm.cancel(sbn.getTag(), sbn.getId());
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    public static synchronized void cancelStaleUploadNotifications(Context context, long maxAgeMs) {
        if (context == null) return;
        try {
            long now = System.currentTimeMillis();
            NotificationManagerCompat nm = NotificationManagerCompat.from(context);
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            org.json.JSONObject map = new org.json.JSONObject(prefs.getString(KEY_ACTIVE_UPLOAD_IDS, "{}"));
            org.json.JSONObject next = new org.json.JSONObject();
            java.util.Iterator<String> keys = map.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                long ts = map.optLong(k, 0L);
                if (ts <= 0L || (now - ts) >= maxAgeMs) {
                    try { nm.cancel(Integer.parseInt(k)); } catch (Throwable ignored) {}
                } else {
                    next.put(k, ts);
                }
            }
            prefs.edit().putString(KEY_ACTIVE_UPLOAD_IDS, next.toString()).apply();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                NotificationManager sysNm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
                if (sysNm != null) {
                    android.service.notification.StatusBarNotification[] active = sysNm.getActiveNotifications();
                    if (active != null) {
                        for (android.service.notification.StatusBarNotification sbn : active) {
                            if (sbn == null || sbn.getNotification() == null) continue;
                            String ch = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                                    ? sbn.getNotification().getChannelId()
                                    : null;
                            boolean isUploadNotif = CHANNEL_UPLOADS.equals(ch)
                                    || (sbn.getId() >= 710000 && sbn.getId() < 760000);
                            if (isUploadNotif && (now - sbn.getPostTime()) >= maxAgeMs) {
                                sysNm.cancel(sbn.getTag(), sbn.getId());
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    @SuppressLint("MissingPermission")
    public static void showUploadProgressNotification(
            Context context,
            String uploadId,
            String title,
            String subtitle,
            int progress,
            String route
    ) {
        if (context == null || !hasPostNotificationsPermission(context)) return;
        try {
            createNotificationChannels(context);
            int notifId = getUploadNotificationId(uploadId);
            int clamped = Math.max(0, Math.min(100, progress));
            if (clamped >= 100) {
                cancelUploadNotification(context, uploadId);
                return;
            }
            boolean indeterminate = clamped <= 0;
            String safeTitle = !TextUtils.isEmpty(title) ? title.trim() : "Uploading to BanterLore";
            String safeSub = !TextUtils.isEmpty(subtitle)
                    ? subtitle.trim()
                    : (indeterminate ? "Preparing upload..." : (clamped + "% uploaded"));

            NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_UPLOADS)
                    .setSmallIcon(R.drawable.ic_stat_banterlore)
                    .setColor(BRAND_COLOR_PRIMARY)
                    .setContentTitle(safeTitle)
                    .setContentText(safeSub)
                    .setSubText(indeterminate ? "Uploading" : (clamped + "%"))
                    .setProgress(100, clamped, indeterminate)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setSilent(true)
                    .setAutoCancel(false)
                    .setTimeoutAfter(8L * 60L * 1000L)
                    .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setContentIntent(createUploadPendingIntent(context, notifId, route));

            trackActiveUploadNotif(context, notifId);
            NotificationManagerCompat.from(context).notify(notifId, builder.build());
        } catch (Throwable t) {
            Log.w(TAG, "showUploadProgressNotification failed", t);
        }
    }

    @SuppressLint("MissingPermission")
    public static void showUploadCompleteNotification(
            Context context,
            String uploadId,
            String title,
            String message,
            String route
    ) {
        if (context == null) return;
        cancelUploadNotification(context, uploadId);
        // Also sweep any orphaned progress-bar notifications left over from web/native handoff
        cancelAllUploadNotifications(context);
        if (!hasPostNotificationsPermission(context)) return;
        try {
            createNotificationChannels(context);
            int notifId = getUploadNotificationId(uploadId) + 50000;
            String safeTitle = !TextUtils.isEmpty(title) ? title.trim() : "Upload complete!";
            String safeMsg = !TextUtils.isEmpty(message) ? message.trim() : "Your content is now live on BanterLore.";
            NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_CENTER)
                    .setSmallIcon(R.drawable.ic_stat_banterlore)
                    .setColor(BRAND_COLOR_PRIMARY)
                    .setContentTitle(safeTitle)
                    .setContentText(safeMsg)
                    .setProgress(0, 0, false)
                    .setOngoing(false)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true)
                    .setCategory(NotificationCompat.CATEGORY_STATUS)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setContentIntent(createUploadPendingIntent(context, notifId, route));

            NotificationManagerCompat.from(context).notify(notifId, builder.build());
        } catch (Throwable t) {
            Log.w(TAG, "showUploadCompleteNotification failed", t);
        }
    }

    @SuppressLint("MissingPermission")
    public static void showUploadFailedNotification(
            Context context,
            String uploadId,
            String title,
            String message,
            String route
    ) {
        if (context == null) return;
        cancelUploadNotification(context, uploadId);
        cancelAllUploadNotifications(context);
        if (!hasPostNotificationsPermission(context)) return;
        try {
            createNotificationChannels(context);
            int notifId = getUploadNotificationId(uploadId) + 50000;
            String safeTitle = !TextUtils.isEmpty(title) ? title.trim() : "Upload paused";
            String safeMsg = !TextUtils.isEmpty(message) ? message.trim() : "Tap to check your upload in BanterLore.";
            NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_CENTER)
                    .setSmallIcon(R.drawable.ic_stat_banterlore)
                    .setColor(BRAND_COLOR_PRIMARY)
                    .setContentTitle(safeTitle)
                    .setContentText(safeMsg)
                    .setProgress(0, 0, false)
                    .setOngoing(false)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true)
                    .setCategory(NotificationCompat.CATEGORY_ERROR)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setContentIntent(createUploadPendingIntent(context, notifId, route));

            NotificationManagerCompat.from(context).notify(notifId, builder.build());
        } catch (Throwable t) {
            Log.w(TAG, "showUploadFailedNotification failed", t);
        }
    }

    public static void cancelUploadNotification(Context context, String uploadId) {
        if (context == null) return;
        try {
            int nid = getUploadNotificationId(uploadId);
            untrackActiveUploadNotif(context, nid);
            NotificationManagerCompat.from(context).cancel(nid);
        } catch (Throwable ignored) {}
    }

    @SuppressLint("MissingPermission")
    public static void showNotification(
            Context context,
            String title,
            String message,
            int notificationId
    ) {
        showNotification(context, title, message, notificationId, "/notifications", "activity", null);
    }

    @SuppressLint("MissingPermission")
    public static void showNotification(
            Context context,
            String title,
            String message,
            int notificationId,
            String route
    ) {
        showNotification(context, title, message, notificationId, route, null, null);
    }

    /**
     * Complete BanterLore push notification builder with channels, branding, and deep linking.
     */
    @SuppressLint("MissingPermission")
    public static void showNotification(
            Context context,
            String title,
            String message,
            int notificationId,
            String route,
            String type,
            String imageUrl
    ) {
        showNotification(context, title, message, notificationId, route, type, imageUrl, null, null, null, null);
    }

    /**
     * Canonical group key for tray replacement. Priority: explicit server group_key,
     * then DM partner, then like/comment/share on one post, then one follower.
     * Null means "single notification" (keyed by server id instead).
     */
    static String resolveGroupKey(String explicitGroupKey, String type, String title, String route, String actorId) {
        if (!TextUtils.isEmpty(explicitGroupKey)) return explicitGroupKey.trim();
        try {
            String r = route != null ? route : "";
            String dmPartner = extractDmPartnerId(r);
            if (!TextUtils.isEmpty(dmPartner)) return "dm:" + dmPartner;
            String groupId = extractGroupIdFromRoute(r);
            if (!TextUtils.isEmpty(groupId)) return "groupmsg:" + groupId;

            String t = ((type != null ? type : "") + " " + (title != null ? title : "")).toLowerCase(java.util.Locale.ROOT);
            int qIdx = r.indexOf('?');
            String basePath = qIdx >= 0 ? r.substring(0, qIdx) : r;
            String commentId = null;
            String routeActor = null;
            if (qIdx >= 0) {
                try {
                    Uri u = Uri.parse("https://banterlore.app" + r);
                    commentId = u.getQueryParameter("comment");
                    routeActor = u.getQueryParameter("actor");
                } catch (Exception ignored) {}
            }
            String groupAction = null;
            if (t.contains("comment_like") || t.contains("liked your comment")) groupAction = "comment_like";
            else if (t.contains("comment_reply") || t.contains("replied")) groupAction = "comment_reply";
            else if (t.contains("like")) groupAction = "like";
            else if (t.contains("comment")) groupAction = "comment";
            else if (t.contains("repost") || t.contains("share")) groupAction = "share";

            if (groupAction != null && (basePath.startsWith("/post/") || basePath.startsWith("/song/") || basePath.startsWith("/story/"))) {
                return groupAction + ":" + basePath + (commentId != null ? ":" + commentId : "");
            }
            // One follower = one card, however many times the follow is delivered.
            if (t.contains("follow") || t.contains("friend_connection")) {
                String actor = !TextUtils.isEmpty(actorId) ? actorId.trim() : routeActor;
                if (TextUtils.isEmpty(actor) && basePath.startsWith("/user/")) {
                    actor = basePath.substring("/user/".length()).split("/")[0].trim();
                }
                if (!TextUtils.isEmpty(actor)) return "follow:" + actor;
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static int resolveGroupedNotificationId(int fallbackId, String type, String title, String route, String targetUserId) {
        String groupKey = resolveGroupKey(null, type, title, route, null);
        if (groupKey != null) {
            return notificationIdForKey("grp_" + (targetUserId != null ? targetUserId : "") + "_" + groupKey);
        }
        return fallbackId;
    }

    @SuppressLint("MissingPermission")
    public static void showNotification(
            Context context, String title, String message, int notificationId, String route,
            String type, String imageUrl, String targetUserId, String targetEmail,
            String targetHandle, String targetDisplayName
    ) {
        showNotification(context, title, message, notificationId, route, type, imageUrl,
                targetUserId, targetEmail, targetHandle, targetDisplayName, null);
    }

    @SuppressLint("MissingPermission")
    public static void showNotification(
            Context context,
            String title,
            String message,
            int notificationId,
            String route,
            String type,
            String imageUrl,
            String targetUserId,
            String targetEmail,
            String targetHandle,
            String targetDisplayName,
            String serverNotificationId
    ) {
        // Legacy single-image callers: imageUrl is the actor avatar.
        showNotification(context, title, message, notificationId, route, type,
                imageUrl, null, targetUserId, targetEmail, targetHandle,
                targetDisplayName, serverNotificationId, null, null, null);
    }

    /**
     * Full builder. actorAvatarUrl renders on the RIGHT (first mentioned actor for a
     * grouped alert, message sender, or follower); subjectThumbnailUrl renders on the
     * LEFT near the small BanterLore logo for like/comment/post alerts. The logo is
     * only ever the small top-left icon, never also the large icon.
     * exactDedupKey identifies one delivery; groupKey identifies the tray card that
     * grouped updates replace.
     */
    @SuppressLint("MissingPermission")
    public static void showNotification(
            Context context,
            String title,
            String message,
            int notificationId,
            String route,
            String type,
            String actorAvatarUrl,
            String subjectThumbnailUrl,
            String targetUserId,
            String targetEmail,
            String targetHandle,
            String targetDisplayName,
            String serverNotificationId,
            String actorId,
            String groupKey,
            String exactDedupKey
    ) {
        createNotificationChannels(context);

        final String finalTitle = TextUtils.isEmpty(title) ? "BanterLore" : title.replace("🎭", "").trim();
        if (isRemovedLaughNotification(type, finalTitle)) {
            Log.d(TAG, "Skipping removed Time for a Laugh notification: " + finalTitle);
            return;
        }
        final String baseMessage = TextUtils.isEmpty(message) ? "Tap to view details" : message.trim();
        final String finalRoute = sanitizeRoute(route, type, finalTitle);

        if (isNotificationMuted(context, type, finalRoute, finalTitle, baseMessage)) {
            Log.d(TAG, "Skipping muted notification: " + finalTitle + " (" + finalRoute + ")");
            return;
        }

        // Group push is opt-in and OFF by default: show a group-message push
        // only when the account-level toggle AND the per-group toggle are
        // both on for the recipient account, and the group is not muted.
        // (The backend must filter recipients the same way; this is the
        // on-device enforcement for payloads that still arrive.)
        String groupPushId = extractGroupIdFromRoute(finalRoute);
        boolean isGroupMessagePush = !TextUtils.isEmpty(groupPushId)
                || (type != null && type.toLowerCase(Locale.ROOT).contains("group_message"));
        if (isGroupMessagePush && !TextUtils.isEmpty(groupPushId)
                && !isGroupPushOptedIn(context, targetUserId, targetHandle, groupPushId, finalTitle, baseMessage)) {
            Log.d(TAG, "Skipping group push (opt-in off): " + groupPushId);
            return;
        }

        final String channelId = determineChannel(type, finalTitle, finalRoute);
        final String baseSubText = determineSubText(channelId, type);
        final String category = determineCategory(channelId);
        final String finalType = TextUtils.isEmpty(type) ? "activity" : type.trim();

        final String cleanTargetId = !TextUtils.isEmpty(targetUserId) ? targetUserId.trim() : "";
        final String cleanTargetEmail = !TextUtils.isEmpty(targetEmail) ? targetEmail.trim() : "";
        final String cleanTargetHandle = !TextUtils.isEmpty(targetHandle) ? targetHandle.trim() : "";
        final String cleanTargetDisplay = !TextUtils.isEmpty(targetDisplayName) ? targetDisplayName.trim() : "";
        final String resolvedGroupKey = resolveGroupKey(groupKey, finalType, finalTitle, finalRoute, actorId);
        final String recipientKey = !TextUtils.isEmpty(cleanTargetId) ? cleanTargetId
                : (getCurrentAccountId(context) != null ? getCurrentAccountId(context) : "");
        // Canonical tray id: grouped updates replace one card; a single alert is
        // keyed by its server id so FCM and poll deliveries land on the same card
        // even though each caller invented a different fallback id.
        final int effectiveNotifId = resolvedGroupKey != null
                ? notificationIdForKey("grp_" + recipientKey + "_" + resolvedGroupKey)
                : (!TextUtils.isEmpty(serverNotificationId)
                        ? notificationIdForKey("srv_" + recipientKey + "_" + serverNotificationId.trim())
                        : notificationId);
        // Exact-delivery claim BEFORE any async image work: concurrent FCM + poll
        // deliveries of the same follow/like can no longer both post.
        final String claimKey = !TextUtils.isEmpty(exactDedupKey)
                ? "exact_" + recipientKey + "_" + exactDedupKey.trim()
                : (!TextUtils.isEmpty(serverNotificationId)
                        ? "srv_" + recipientKey + "_" + serverNotificationId.trim() : null);
        if (claimKey != null && !claimDelivery(context, claimKey)) {
            Log.d(TAG, "Skipping duplicate delivery: " + claimKey);
            return;
        }
        if (!TextUtils.isEmpty(serverNotificationId)) {
            markAsNotified(context, "notif_" + serverNotificationId.trim());
        }

        final boolean isOfficial = !CHANNEL_MESSAGES.equals(channelId)
                && isOfficialBanterLoreNotification(finalType, finalTitle, finalRoute);

        String currentUid = getCurrentAccountId(context);
        boolean hasTargetAccount = !TextUtils.isEmpty(cleanTargetId);
        boolean isLoggedOutOrDifferent = hasTargetAccount && (TextUtils.isEmpty(currentUid) || !cleanTargetId.equals(currentUid));

        String accountLabel = "";
        if (!TextUtils.isEmpty(cleanTargetHandle)) {
            accountLabel = cleanTargetHandle.startsWith("@") ? cleanTargetHandle : "@" + cleanTargetHandle;
        } else if (!TextUtils.isEmpty(cleanTargetEmail)) {
            accountLabel = cleanTargetEmail;
        } else if (!TextUtils.isEmpty(cleanTargetDisplay)) {
            accountLabel = cleanTargetDisplay;
        }

        final String finalSubText = (isLoggedOutOrDifferent && !TextUtils.isEmpty(accountLabel))
                ? ("BanterLore • For " + accountLabel)
                : (!TextUtils.isEmpty(accountLabel) && TextUtils.isEmpty(currentUid)
                    ? ("BanterLore • For " + accountLabel)
                    : (isOfficial ? "BanterLore" : baseSubText));

        final String finalMessage = (isLoggedOutOrDifferent && !TextUtils.isEmpty(accountLabel) && !baseMessage.contains(accountLabel))
                ? ("[" + accountLabel + "] " + baseMessage)
                : baseMessage;

        final String cleanActorAvatarUrl = isOfficial ? null : actorAvatarUrl;
        final String cleanSubjectThumbnailUrl = isOfficial ? null : subjectThumbnailUrl;
        if (!TextUtils.isEmpty(cleanActorAvatarUrl) || !TextUtils.isEmpty(cleanSubjectThumbnailUrl)) {
            IMAGE_LOADER_EXECUTOR.execute(() -> {
                Bitmap actorBitmap = TextUtils.isEmpty(cleanActorAvatarUrl) ? null : fetchBitmap(cleanActorAvatarUrl);
                Bitmap subjectBitmap = TextUtils.isEmpty(cleanSubjectThumbnailUrl) ? null : fetchSubjectBitmap(cleanSubjectThumbnailUrl);
                MAIN_HANDLER.post(() -> dispatchNotification(
                        context, finalTitle, finalMessage, effectiveNotifId, finalRoute,
                        channelId, finalType, finalSubText, category, cleanActorAvatarUrl, actorBitmap,
                        cleanTargetId, cleanTargetEmail, cleanTargetHandle, cleanTargetDisplay, false,
                        serverNotificationId, cleanSubjectThumbnailUrl, subjectBitmap, resolvedGroupKey
                ));
            });
        } else {
            dispatchNotification(
                    context, finalTitle, finalMessage, effectiveNotifId, finalRoute,
                    channelId, finalType, finalSubText, category, null, null,
                    cleanTargetId, cleanTargetEmail, cleanTargetHandle, cleanTargetDisplay, isOfficial,
                    serverNotificationId, null, null, resolvedGroupKey
            );
        }
    }

    @SuppressLint("MissingPermission")
    private static void dispatchNotification(
            Context context,
            String title,
            String message,
            int notificationId,
            String route,
            String channelId,
            String rawType,
            String subText,
            String category,
            String rawImageUrl,
            Bitmap optionalBitmap,
            String targetUserId,
            String targetEmail,
            String targetHandle,
            String targetDisplayName,
            boolean isOfficialBanterLore,
            String serverNotificationId,
            String subjectThumbnailUrl,
            Bitmap subjectBitmap,
            String groupKey
    ) {
        String storedRecordId = "push_" + notificationId;
        // Official BanterLore alerts open a dedicated detail page inside Notifications when tapped
        String effectiveRoute = route;
        if (isOfficialBanterLore) {
            if (route == null || route.isEmpty() || "/notifications".equals(route) || route.startsWith("/notifications#")) {
                effectiveRoute = "/notifications?detail=" + Uri.encode(storedRecordId);
            } else {
                effectiveRoute = "/notifications?detail=" + Uri.encode(storedRecordId) + "&cta=" + Uri.encode(route);
            }
        }

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.putExtra("notification_route", effectiveRoute);
        intent.putExtra("native_push_record_id", storedRecordId);
        if (!TextUtils.isEmpty(serverNotificationId)) intent.putExtra("server_notification_id", serverNotificationId);
        if (!TextUtils.isEmpty(targetUserId)) intent.putExtra("target_user_id", targetUserId);
        if (!TextUtils.isEmpty(targetEmail)) intent.putExtra("target_email", targetEmail);
        if (!TextUtils.isEmpty(targetHandle)) intent.putExtra("target_handle", targetHandle);
        if (!TextUtils.isEmpty(targetDisplayName)) intent.putExtra("target_display_name", targetDisplayName);
        intent.setAction(Intent.ACTION_VIEW);
        intent.setData(Uri.parse("banterlore://open?route=" + Uri.encode(effectiveRoute) + "&t=" + System.currentTimeMillis()));

        PendingIntent pendingIntent = PendingIntent.getActivity(
                context,
                notificationId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        // Actor avatar only. Falling back to the BanterLore logo here showed two
        // logos (small top-left + large right); with no actor, no large icon.
        Bitmap largeIcon = isOfficialBanterLore ? null : optionalBitmap;
        boolean isHighPriority = CHANNEL_MESSAGES.equals(channelId)
                || CHANNEL_SOCIAL.equals(channelId)
                || CHANNEL_FRIENDS.equals(channelId)
                || CHANNEL_COLLABORATIONS.equals(channelId)
                || CHANNEL_LIVE.equals(channelId);

        // One small BanterLore logo, top-left in the system header, for every type.
        int smallIconRes = R.drawable.ic_stat_banterlore;

        // Official BanterLore notifications show ONLY a clean title + short tap cue in push shade (full text lives on the detail page)
        String pushPreviewText = isOfficialBanterLore ? "Tap to view details" : message;

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, channelId)
                .setSmallIcon(smallIconRes)
                .setColor(BRAND_COLOR_PRIMARY)
                .setColorized(false)
                .setTicker("BanterLore • " + title)
                .setContentTitle(title)
                .setContentText(pushPreviewText)
                .setSubText(subText)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setOnlyAlertOnce(false)
                .setCategory(category)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setGroup("com.banterlore.app." + channelId)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                .setPriority(isHighPriority
                        ? NotificationCompat.PRIORITY_HIGH
                        : NotificationCompat.PRIORITY_DEFAULT)
                .setDefaults(0);
        if (largeIcon != null) builder.setLargeIcon(largeIcon);

        // Android 7.1 and earlier do not use notification channels; mirror the alert policy here.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            if (CHANNEL_RECOMMENDATIONS.equals(channelId) || CHANNEL_INSPIRATION.equals(channelId)) {
                builder.setSound(null).setVibrate(new long[]{0});
            } else if (CHANNEL_MESSAGES.equals(channelId) || CHANNEL_SOCIAL.equals(channelId)
                    || CHANNEL_FRIENDS.equals(channelId) || CHANNEL_COLLABORATIONS.equals(channelId)
                    || CHANNEL_LIVE.equals(channelId)) {
                builder.setSound(getBanterLoreSoundUri(context))
                        .setVibrate(new long[]{0, 180, 90, 220});
            }
        }

        boolean isDmStyle = CHANNEL_MESSAGES.equals(channelId) && !TextUtils.isEmpty(extractDmPartnerId(route));
        if (!isOfficialBanterLore && !isDmStyle && (subjectBitmap != null || optionalBitmap != null)) {
            // Custom layout: subject thumbnail LEFT (under the small logo header),
            // text centre, actor avatar RIGHT. DecoratedCustomViewStyle keeps the
            // system header (small logo + app name + time) on top.
            try {
                RemoteViews collapsed = buildBanterRemoteViews(context,
                        R.layout.notification_banterlore_collapsed, title, pushPreviewText,
                        subjectBitmap, optionalBitmap, false);
                RemoteViews expanded = buildBanterRemoteViews(context,
                        R.layout.notification_banterlore_expanded, title, message,
                        subjectBitmap, optionalBitmap, true);
                builder.setStyle(new NotificationCompat.DecoratedCustomViewStyle())
                        .setCustomContentView(collapsed)
                        .setCustomBigContentView(expanded)
                        .setCustomHeadsUpContentView(collapsed);
            } catch (Throwable layoutError) {
                Log.d(TAG, "Custom notification layout unavailable, using standard style: " + layoutError.getMessage());
                applyStandardStyle(builder, title, message, subText, subjectBitmap, largeIcon);
            }
        } else if (!isOfficialBanterLore && !isDmStyle) {
            applyStandardStyle(builder, title, message, subText, subjectBitmap, largeIcon);
        }

        // Attach inline Direct Reply (RemoteInput) + stacked MessagingStyle for direct messages so multiple DMs from one sender group into ONE notification
        String partnerId = CHANNEL_MESSAGES.equals(channelId) ? extractDmPartnerId(route) : "";
        boolean isDirectMessageRoute = !TextUtils.isEmpty(partnerId);
        if (isDirectMessageRoute) {
            try {
                org.json.JSONArray stackedHistory = appendDmNotificationMessage(context, targetUserId, partnerId, message);
                androidx.core.app.Person.Builder senderBuilder = new androidx.core.app.Person.Builder()
                        .setName(title)
                        .setKey(partnerId);
                if (optionalBitmap != null) {
                    senderBuilder.setIcon(androidx.core.graphics.drawable.IconCompat.createWithBitmap(optionalBitmap));
                }
                androidx.core.app.Person senderPerson = senderBuilder.build();
                androidx.core.app.Person mePerson = new androidx.core.app.Person.Builder()
                        .setName("You")
                        .setKey("me")
                        .build();
                NotificationCompat.MessagingStyle messagingStyle = new NotificationCompat.MessagingStyle(mePerson);
                if (stackedHistory.length() > 1) {
                    messagingStyle.setConversationTitle(title + " (" + stackedHistory.length() + " new)");
                    builder.setNumber(stackedHistory.length());
                }
                if (stackedHistory.length() > 0) {
                    for (int i = 0; i < stackedHistory.length(); i++) {
                        org.json.JSONObject entry = stackedHistory.optJSONObject(i);
                        if (entry == null) continue;
                        String txt = entry.optString("text", "");
                        long ts = entry.optLong("ts", System.currentTimeMillis());
                        if (!TextUtils.isEmpty(txt)) {
                            messagingStyle.addMessage(txt, ts, senderPerson);
                        }
                    }
                } else {
                    messagingStyle.addMessage(message, System.currentTimeMillis(), senderPerson);
                }
                builder.setStyle(messagingStyle);
            } catch (Throwable ignored) {}

            com.banterlore.app.upload.SupabaseClient.init(context);
            String currentUid = getCurrentAccountId(context);
            if (TextUtils.isEmpty(currentUid)) {
                currentUid = com.banterlore.app.upload.SupabaseClient.getCurrentUserId();
            }
            String currentToken = com.banterlore.app.upload.SupabaseClient.getCurrentUserToken();
            String currentRefreshToken = com.banterlore.app.upload.SupabaseClient.getCurrentRefreshToken();
            boolean hasAuth = !TextUtils.isEmpty(currentToken) || !TextUtils.isEmpty(currentRefreshToken);
            boolean isTargetAccountLoggedIn = !TextUtils.isEmpty(currentUid)
                    && hasAuth
                    && (TextUtils.isEmpty(targetUserId) || targetUserId.equals(currentUid));

            if (isTargetAccountLoggedIn && !partnerId.equals(currentUid)) {
                androidx.core.app.RemoteInput remoteInput = new androidx.core.app.RemoteInput.Builder(DirectReplyReceiver.KEY_TEXT_REPLY)
                        .setLabel("Reply to " + title)
                        .build();

                Intent replyIntent = new Intent(context, DirectReplyReceiver.class);
                replyIntent.setAction("com.banterlore.app.ACTION_DIRECT_REPLY");
                replyIntent.putExtra(DirectReplyReceiver.EXTRA_PARTNER_ID, partnerId);
                replyIntent.putExtra(DirectReplyReceiver.EXTRA_PARTNER_NAME, title);
                replyIntent.putExtra(DirectReplyReceiver.EXTRA_NOTIFICATION_ID, notificationId);
                replyIntent.putExtra(DirectReplyReceiver.EXTRA_TARGET_USER_ID, !TextUtils.isEmpty(targetUserId) ? targetUserId : currentUid);
                replyIntent.putExtra(DirectReplyReceiver.EXTRA_ROUTE, route);

                int replyFlags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    replyFlags |= PendingIntent.FLAG_MUTABLE;
                }
                PendingIntent replyPendingIntent = PendingIntent.getBroadcast(
                        context,
                        Math.abs(("reply_" + notificationId + "_" + partnerId).hashCode()),
                        replyIntent,
                        replyFlags
                );

                NotificationCompat.Action replyAction = new NotificationCompat.Action.Builder(
                        R.drawable.ic_stat_banter_message,
                        "Reply",
                        replyPendingIntent
                )
                        .addRemoteInput(remoteInput)
                        .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                        .setAllowGeneratedReplies(true)
                        .setShowsUserInterface(false)
                        .build();

                builder.addAction(replyAction);
            }
        } else if (!isOfficialBanterLore && !TextUtils.isEmpty(effectiveRoute)
                && (effectiveRoute.startsWith("/post/") || effectiveRoute.startsWith("/song/"))) {
            // Attach inline RemoteInput "Reply" action on comment & comment-reply push notifications
            try {
                String lowerMeta = ((rawType != null ? rawType : "") + " " + title + " " + message).toLowerCase(java.util.Locale.ROOT);
                boolean isCommentLike = lowerMeta.contains("comment_like") || lowerMeta.contains("liked your comment");
                boolean isCommentNotification = !isCommentLike && (
                        lowerMeta.contains("comment")
                                || lowerMeta.contains("replied")
                                || effectiveRoute.contains("comment=")
                                || effectiveRoute.contains("openComments=1")
                );
                if (isCommentNotification) {
                    Uri parsedRoute = Uri.parse("https://banterlore.app" + effectiveRoute);
                    String path = parsedRoute.getPath();
                    String postId = "";
                    if (!TextUtils.isEmpty(path)) {
                        if (path.startsWith("/post/")) {
                            postId = path.substring("/post/".length()).split("/")[0].trim();
                        } else if (path.startsWith("/song/")) {
                            postId = path.substring("/song/".length()).split("/")[0].trim();
                        }
                    }
                    String commentId = parsedRoute.getQueryParameter("comment");
                    String actorId = parsedRoute.getQueryParameter("actor");

                    com.banterlore.app.upload.SupabaseClient.init(context);
                    String currentUid = getCurrentAccountId(context);
                    if (TextUtils.isEmpty(currentUid)) {
                        currentUid = com.banterlore.app.upload.SupabaseClient.getCurrentUserId();
                    }
                    String currentToken = com.banterlore.app.upload.SupabaseClient.getCurrentUserToken();
                    String currentRefreshToken = com.banterlore.app.upload.SupabaseClient.getCurrentRefreshToken();
                    boolean hasAuth = !TextUtils.isEmpty(currentToken) || !TextUtils.isEmpty(currentRefreshToken);
                    boolean isTargetAccountLoggedIn = !TextUtils.isEmpty(currentUid)
                            && hasAuth
                            && (TextUtils.isEmpty(targetUserId) || targetUserId.equals(currentUid));

                    if (isTargetAccountLoggedIn && !TextUtils.isEmpty(postId)) {
                        androidx.core.app.RemoteInput cmtRemoteInput = new androidx.core.app.RemoteInput.Builder(DirectReplyReceiver.KEY_TEXT_REPLY)
                                .setLabel("Reply to comment...")
                                .build();

                        Intent cmtReplyIntent = new Intent(context, DirectReplyReceiver.class);
                        cmtReplyIntent.setAction(DirectReplyReceiver.ACTION_COMMENT_REPLY);
                        cmtReplyIntent.putExtra(DirectReplyReceiver.EXTRA_REPLY_MODE, "comment");
                        cmtReplyIntent.putExtra(DirectReplyReceiver.EXTRA_POST_ID, postId);
                        if (!TextUtils.isEmpty(commentId)) {
                            cmtReplyIntent.putExtra(DirectReplyReceiver.EXTRA_COMMENT_ID, commentId.trim());
                        }
                        if (!TextUtils.isEmpty(actorId)) {
                            cmtReplyIntent.putExtra(DirectReplyReceiver.EXTRA_ACTOR_ID, actorId.trim());
                        }
                        cmtReplyIntent.putExtra(DirectReplyReceiver.EXTRA_PARTNER_NAME, title);
                        cmtReplyIntent.putExtra(DirectReplyReceiver.EXTRA_NOTIFICATION_ID, notificationId);
                        cmtReplyIntent.putExtra(DirectReplyReceiver.EXTRA_TARGET_USER_ID, !TextUtils.isEmpty(targetUserId) ? targetUserId : currentUid);
                        cmtReplyIntent.putExtra(DirectReplyReceiver.EXTRA_ROUTE, effectiveRoute);

                        int cmtReplyFlags = PendingIntent.FLAG_UPDATE_CURRENT;
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            cmtReplyFlags |= PendingIntent.FLAG_MUTABLE;
                        }
                        PendingIntent cmtReplyPendingIntent = PendingIntent.getBroadcast(
                                context,
                                Math.abs(("cmt_reply_" + notificationId + "_" + postId + "_" + (commentId != null ? commentId : "")).hashCode()),
                                cmtReplyIntent,
                                cmtReplyFlags
                        );

                        NotificationCompat.Action cmtReplyAction = new NotificationCompat.Action.Builder(
                                R.drawable.ic_stat_banter_message,
                                "Reply",
                                cmtReplyPendingIntent
                        )
                                .addRemoteInput(cmtRemoteInput)
                                .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                                .setAllowGeneratedReplies(true)
                                .setShowsUserInterface(false)
                                .build();

                        builder.addAction(cmtReplyAction);
                    }
                }
            } catch (Throwable ignored) {}
        }

        // Attach inline RemoteInput "Reply" action on group messages
        String groupId = CHANNEL_MESSAGES.equals(channelId) ? extractGroupIdFromRoute(effectiveRoute) : "";
        if (!TextUtils.isEmpty(groupId)) {
            try {
                com.banterlore.app.upload.SupabaseClient.init(context);
                String currentUid = getCurrentAccountId(context);
                if (TextUtils.isEmpty(currentUid)) {
                    currentUid = com.banterlore.app.upload.SupabaseClient.getCurrentUserId();
                }
                String currentToken = com.banterlore.app.upload.SupabaseClient.getCurrentUserToken();
                String currentRefreshToken = com.banterlore.app.upload.SupabaseClient.getCurrentRefreshToken();
                boolean hasAuth = !TextUtils.isEmpty(currentToken) || !TextUtils.isEmpty(currentRefreshToken);
                boolean isTargetLoggedIn = !TextUtils.isEmpty(currentUid)
                        && hasAuth
                        && (TextUtils.isEmpty(targetUserId) || targetUserId.equals(currentUid));

                if (isTargetLoggedIn) {
                    androidx.core.app.RemoteInput grpRemoteInput = new androidx.core.app.RemoteInput.Builder(DirectReplyReceiver.KEY_TEXT_REPLY)
                            .setLabel("Reply to group...")
                            .build();

                    Intent grpReplyIntent = new Intent(context, DirectReplyReceiver.class);
                    grpReplyIntent.setAction(DirectReplyReceiver.ACTION_GROUP_REPLY);
                    grpReplyIntent.putExtra(DirectReplyReceiver.EXTRA_GROUP_ID, groupId);
                    grpReplyIntent.putExtra(DirectReplyReceiver.EXTRA_PARTNER_NAME, title);
                    grpReplyIntent.putExtra(DirectReplyReceiver.EXTRA_NOTIFICATION_ID, notificationId);
                    grpReplyIntent.putExtra(DirectReplyReceiver.EXTRA_TARGET_USER_ID, !TextUtils.isEmpty(targetUserId) ? targetUserId : currentUid);
                    grpReplyIntent.putExtra(DirectReplyReceiver.EXTRA_ROUTE, effectiveRoute);

                    int grpFlags = PendingIntent.FLAG_UPDATE_CURRENT;
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        grpFlags |= PendingIntent.FLAG_MUTABLE;
                    }
                    PendingIntent grpPending = PendingIntent.getBroadcast(
                            context,
                            Math.abs(("grp_reply_" + notificationId + "_" + groupId).hashCode()),
                            grpReplyIntent,
                            grpFlags
                    );
                    NotificationCompat.Action grpAction = new NotificationCompat.Action.Builder(
                            R.drawable.ic_stat_banter_message,
                            "Reply",
                            grpPending
                    )
                            .addRemoteInput(grpRemoteInput)
                            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                            .setAllowGeneratedReplies(true)
                            .setShowsUserInterface(false)
                            .build();
                    builder.addAction(grpAction);
                }
            } catch (Throwable ignored) {}
        }

        // Attach "Follow Back" action on follower / friend_connection push notifications
        try {
            String lowerFollowCheck = ((rawType != null ? rawType : "") + " " + title + " " + message).toLowerCase(java.util.Locale.ROOT);
            boolean isFollowPush = !isOfficialBanterLore
                    && (lowerFollowCheck.contains("follow") || lowerFollowCheck.contains("friend_connection"))
                    && (lowerFollowCheck.contains("started following") || lowerFollowCheck.contains("new follower") || "follow".equalsIgnoreCase(rawType) || "friend_connection".equalsIgnoreCase(rawType));
            if (isFollowPush && !TextUtils.isEmpty(effectiveRoute)) {
                Uri parsedFollow = Uri.parse("https://banterlore.app" + effectiveRoute);
                String actorId = parsedFollow.getQueryParameter("actor");
                if (TextUtils.isEmpty(actorId) && effectiveRoute.startsWith("/user/")) {
                    String pathOnly = parsedFollow.getPath();
                    if (!TextUtils.isEmpty(pathOnly) && pathOnly.startsWith("/user/")) {
                        actorId = pathOnly.substring("/user/".length()).split("/")[0].trim();
                    }
                }
                com.banterlore.app.upload.SupabaseClient.init(context);
                String currentUid = getCurrentAccountId(context);
                if (TextUtils.isEmpty(currentUid)) {
                    currentUid = com.banterlore.app.upload.SupabaseClient.getCurrentUserId();
                }
                boolean hasAuth = !TextUtils.isEmpty(com.banterlore.app.upload.SupabaseClient.getCurrentUserToken())
                        || !TextUtils.isEmpty(com.banterlore.app.upload.SupabaseClient.getCurrentRefreshToken());
                if (!TextUtils.isEmpty(actorId) && !TextUtils.isEmpty(currentUid) && hasAuth && !actorId.equals(currentUid)) {
                    Intent followIntent = new Intent(context, DirectReplyReceiver.class);
                    followIntent.setAction(DirectReplyReceiver.ACTION_FOLLOW_BACK);
                    followIntent.putExtra(DirectReplyReceiver.EXTRA_ACTOR_ID, actorId);
                    followIntent.putExtra(DirectReplyReceiver.EXTRA_PARTNER_NAME, title);
                    followIntent.putExtra(DirectReplyReceiver.EXTRA_NOTIFICATION_ID, notificationId);
                    followIntent.putExtra(DirectReplyReceiver.EXTRA_TARGET_USER_ID, !TextUtils.isEmpty(targetUserId) ? targetUserId : currentUid);
                    followIntent.putExtra(DirectReplyReceiver.EXTRA_ROUTE, effectiveRoute);

                    PendingIntent followPending = PendingIntent.getBroadcast(
                            context,
                            Math.abs(("follow_back_" + notificationId + "_" + actorId).hashCode()),
                            followIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    );
                    builder.addAction(new NotificationCompat.Action.Builder(
                            R.drawable.ic_stat_banterlore,
                            "Follow Back",
                            followPending
                    ).setShowsUserInterface(false).build());
                }
            }
        } catch (Throwable ignored) {}

        // The server outbox is the primary delivery deduplicator. This local
        // receipt guard also prevents a replayed delivery from posting a second
        // launcher alert after process restarts.
        boolean duplicateServerDelivery = hasStoredServerNotification(context, serverNotificationId, targetUserId);
        if (!duplicateServerDelivery) {
            if (Build.VERSION.SDK_INT < 33 ||
                    androidx.core.content.ContextCompat.checkSelfPermission(
                            context,
                            android.Manifest.permission.POST_NOTIFICATIONS
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                NotificationManagerCompat.from(context).notify(notificationId, builder.build());
            }

            // Store non-DM alerts in Notification Center history so users can revisit anytime
            saveNotificationRecord(context, storedRecordId, title, message, route, isOfficialBanterLore ? "official" : rawType, channelId, isOfficialBanterLore ? "" : rawImageUrl, serverNotificationId, targetUserId, notificationId,
                    isOfficialBanterLore ? null : rawImageUrl, subjectThumbnailUrl, groupKey);
        }
    }

    /** Standard fallback: BigPicture subject + actor large icon, else BigText. */
    private static void applyStandardStyle(NotificationCompat.Builder builder, String title,
                                           String message, String subText,
                                           Bitmap subjectBitmap, Bitmap actorBitmap) {
        if (subjectBitmap != null) {
            NotificationCompat.BigPictureStyle style = new NotificationCompat.BigPictureStyle()
                    .setBigContentTitle(title)
                    .setSummaryText(message)
                    .bigPicture(subjectBitmap)
                    .showBigPictureWhenCollapsed(false);
            if (actorBitmap != null) style.bigLargeIcon(actorBitmap);
            builder.setStyle(style);
        } else {
            builder.setStyle(new NotificationCompat.BigTextStyle()
                    .setBigContentTitle(title)
                    .bigText(message)
                    .setSummaryText(subText));
        }
    }

    private static RemoteViews buildBanterRemoteViews(Context context, int layoutRes,
                                                      String title, String body,
                                                      Bitmap subjectBitmap, Bitmap actorBitmap,
                                                      boolean expanded) {
        RemoteViews views = new RemoteViews(context.getPackageName(), layoutRes);
        boolean night = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        views.setTextViewText(R.id.notif_title, title);
        views.setTextViewText(R.id.notif_body, body);
        views.setTextColor(R.id.notif_title, night ? 0xFFF5F5F5 : 0xFF171717);
        views.setTextColor(R.id.notif_body, night ? 0xFFC9C9C9 : 0xFF525252);
        if (subjectBitmap != null) {
            views.setViewVisibility(R.id.notif_subject_thumb, View.VISIBLE);
            views.setImageViewBitmap(R.id.notif_subject_thumb, subjectBitmap);
        } else {
            views.setViewVisibility(R.id.notif_subject_thumb, View.GONE);
        }
        if (actorBitmap != null) {
            views.setViewVisibility(R.id.notif_actor_avatar, View.VISIBLE);
            views.setImageViewBitmap(R.id.notif_actor_avatar, actorBitmap);
        } else {
            views.setViewVisibility(R.id.notif_actor_avatar, View.GONE);
        }
        if (expanded) {
            if (subjectBitmap != null) {
                views.setViewVisibility(R.id.notif_subject_big, View.VISIBLE);
                views.setImageViewBitmap(R.id.notif_subject_big, subjectBitmap);
            } else {
                views.setViewVisibility(R.id.notif_subject_big, View.GONE);
            }
        }
        return views;
    }

    private static String determineChannel(String type, String title, String route) {
        return NotificationChannelRouter.determineChannel(type, title, route);
    }

    private static String determineSubText(String channelId, String type) {
        if (CHANNEL_MESSAGES.equals(channelId)) return "BanterLore • Messages";
        if (CHANNEL_LIVE.equals(channelId)) return "BanterLore • Live";
        if (CHANNEL_FRIENDS.equals(channelId)) return "BanterLore • Friends";
        if (CHANNEL_COLLABORATIONS.equals(channelId)) return "BanterLore • Collaborations";
        if (CHANNEL_RECOMMENDATIONS.equals(channelId)) return "BanterLore • Trending";
        if (CHANNEL_SOCIAL.equals(channelId)) return "BanterLore • Activity";
        if (CHANNEL_INSPIRATION.equals(channelId)) return "BanterLore • Highlights";
        return "BanterLore • Updates";
    }

    private static String determineCategory(String channelId) {
        if (CHANNEL_MESSAGES.equals(channelId)) return NotificationCompat.CATEGORY_MESSAGE;
        if (CHANNEL_FRIENDS.equals(channelId) || CHANNEL_COLLABORATIONS.equals(channelId) || CHANNEL_SOCIAL.equals(channelId)) {
            return NotificationCompat.CATEGORY_SOCIAL;
        }
        if (CHANNEL_RECOMMENDATIONS.equals(channelId) || CHANNEL_INSPIRATION.equals(channelId)) {
            return NotificationCompat.CATEGORY_RECOMMENDATION;
        }
        return NotificationCompat.CATEGORY_EVENT;
    }

    private static String sanitizeRoute(String route, String type, String title) {
        String t = (type != null ? type : "").toLowerCase();
        String titleLower = (title != null ? title : "").toLowerCase();
        boolean isExploreHighlight = t.contains("inspiration")
                || t.contains("daily")
                || t.contains("suggest")
                || titleLower.contains("laugh")
                || titleLower.contains("daily banter");

        if (!TextUtils.isEmpty(route)) {
            String r = route.trim();
            if (r.startsWith("http://") || r.startsWith("https://")) {
                try {
                    Uri parsed = Uri.parse(r);
                    String path = parsed.getPath();
                    String query = parsed.getQuery();
                    if (!TextUtils.isEmpty(path)) {
                        r = !TextUtils.isEmpty(query) ? path + "?" + query : path;
                    }
                } catch (Exception ignored) {}
            }
            if (!r.startsWith("/")) {
                r = "/" + r;
            }
            if (isExploreHighlight && ("/notifications".equals(r) || "/notifications/link".equals(r))) {
                return "/";
            }
            return r;
        }

        if (t.contains("message") || t.contains("chat") || t.contains("dm")) {
            return "/messages";
        }
        if (isExploreHighlight) {
            return "/";
        }
        return "/notifications";
    }

    /** Actor avatar: circular, capped so RemoteViews binder limits cannot drop the post. */
    private static Bitmap fetchBitmap(String urlString) {
        try {
            URL url = new URL(urlString);
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(2500);
            connection.setReadTimeout(3000);
            connection.setDoInput(true);
            connection.connect();
            InputStream input = connection.getInputStream();
            Bitmap bitmap = BitmapFactory.decodeStream(input);
            if (bitmap != null) {
                int maxEdge = 256;
                if (Math.max(bitmap.getWidth(), bitmap.getHeight()) > maxEdge) {
                    float scale = (float) maxEdge / Math.max(bitmap.getWidth(), bitmap.getHeight());
                    bitmap = Bitmap.createScaledBitmap(bitmap,
                            Math.max(1, Math.round(bitmap.getWidth() * scale)),
                            Math.max(1, Math.round(bitmap.getHeight() * scale)), true);
                }
                return getCircularBitmap(bitmap);
            }
        } catch (Throwable error) {
            Log.d(TAG, "Optional remote notification avatar fetch skipped: " + error.getMessage());
        }
        return null;
    }

    /** Subject/post thumbnail: keep its shape, cap the longest edge for RemoteViews. */
    private static Bitmap fetchSubjectBitmap(String urlString) {
        try {
            URL url = new URL(urlString);
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(2500);
            connection.setReadTimeout(3000);
            connection.setDoInput(true);
            connection.connect();
            Bitmap bitmap = BitmapFactory.decodeStream(connection.getInputStream());
            if (bitmap == null) return null;
            int maxEdge = 720;
            int w = bitmap.getWidth();
            int h = bitmap.getHeight();
            if (Math.max(w, h) > maxEdge) {
                float scale = (float) maxEdge / Math.max(w, h);
                bitmap = Bitmap.createScaledBitmap(bitmap,
                        Math.max(1, Math.round(w * scale)),
                        Math.max(1, Math.round(h * scale)), true);
            }
            return bitmap;
        } catch (Throwable error) {
            Log.d(TAG, "Optional subject thumbnail fetch skipped: " + error.getMessage());
        }
        return null;
    }

    private static Bitmap getCircularBitmap(Bitmap bitmap) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int size = Math.min(width, height);

        Bitmap output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(output);

        final Paint paint = new Paint();
        paint.setAntiAlias(true);
        paint.setFilterBitmap(true);

        float radius = size / 2f;
        canvas.drawCircle(radius, radius, radius, paint);

        paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_IN));
        int xOffset = (width - size) / 2;
        int yOffset = (height - size) / 2;
        Rect src = new Rect(xOffset, yOffset, xOffset + size, yOffset + size);
        Rect dst = new Rect(0, 0, size, size);
        canvas.drawBitmap(bitmap, src, dst, paint);

        return output;
    }
}
