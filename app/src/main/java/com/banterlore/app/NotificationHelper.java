package com.banterlore.app;

import android.annotation.SuppressLint;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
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
import android.text.TextUtils;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class NotificationHelper {

    private static final String TAG = "NotificationHelper";

    // Organized Notification Channels
    public static final String CHANNEL_MESSAGES = "banterlore_messages_channel";
    public static final String CHANNEL_SOCIAL = "banterlore_social_channel";
    public static final String CHANNEL_FRIENDS = "banterlore_friends";
    public static final String CHANNEL_COLLABORATIONS = "banterlore_collaborations";
    public static final String CHANNEL_RECOMMENDATIONS = "banterlore_recommendations_high_v2";
    private static final String CHANNEL_RECOMMENDATIONS_LEGACY = "banterlore_recommendations";
    public static final String CHANNEL_CENTER = "banterlore_center_channel";
    public static final String CHANNEL_INSPIRATION = "banterlore_inspiration_channel";

    // Legacy fallback channel ID
    private static final String CHANNEL_LEGACY = "banterlore_main_channel";

    // Storage for Notification Center history
    public static final String PREFS_NOTIFICATIONS = "banterlore_notifications_store";
    public static final String KEY_STORED_NOTIFS = "stored_push_notifications";

    // BanterLore Signature Colors
    public static final int BRAND_COLOR_PRIMARY = 0xFFE11D48; // Crimson Rose
    public static final int BRAND_COLOR_ACCENT = 0xFFF43F5E;

    private static final ExecutorService IMAGE_LOADER_EXECUTOR = Executors.newFixedThreadPool(2);
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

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
            socialChannel.enableVibration(true);
            socialChannel.setVibrationPattern(new long[]{0, 150, 80, 180});
            socialChannel.enableLights(true);
            socialChannel.setLightColor(BRAND_COLOR_PRIMARY);
            socialChannel.setShowBadge(true);
            manager.createNotificationChannel(socialChannel);

            // 5. Recommendations & Contacts (High priority heads-up banner for contact discovery)
            try {
                manager.deleteNotificationChannel(CHANNEL_RECOMMENDATIONS_LEGACY);
            } catch (Exception ignored) {}
            NotificationChannel recommendationsChannel = new NotificationChannel(
                    CHANNEL_RECOMMENDATIONS,
                    "Recommendations & Contacts",
                    NotificationManager.IMPORTANCE_HIGH
            );
            recommendationsChannel.setDescription("Recommended posts, trending creators, and profiles you may know from contacts");
            recommendationsChannel.enableVibration(true);
            recommendationsChannel.setVibrationPattern(new long[]{0, 220, 120, 220});
            recommendationsChannel.enableLights(true);
            recommendationsChannel.setLightColor(BRAND_COLOR_PRIMARY);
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

            // 7. Daily Banter & Inspiration (Encouragement & jokes)
            NotificationChannel inspirationChannel = new NotificationChannel(
                    CHANNEL_INSPIRATION,
                    "Daily Banter & Inspiration",
                    NotificationManager.IMPORTANCE_DEFAULT
            );
            inspirationChannel.setDescription("Daily inspiration, trending memes, creator tips, and encouragement");
            inspirationChannel.enableVibration(true);
            inspirationChannel.enableLights(true);
            inspirationChannel.setLightColor(BRAND_COLOR_PRIMARY);
            manager.createNotificationChannel(inspirationChannel);

            // Also maintain legacy channel for backward compatibility
            NotificationChannel legacyChannel = new NotificationChannel(
                    CHANNEL_LEGACY,
                    "BanterLore Notifications",
                    NotificationManager.IMPORTANCE_DEFAULT
            );
            manager.createNotificationChannel(legacyChannel);
        }
    }

    public static synchronized void saveNotificationRecord(
            Context context,
            String id,
            String title,
            String message,
            String route,
            String type,
            String channelId,
            String imageUrl
    ) {
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            String existingJson = prefs.getString(KEY_STORED_NOTIFS, "[]");
            org.json.JSONArray array = new org.json.JSONArray(existingJson);

            org.json.JSONObject item = new org.json.JSONObject();
            String finalId = !TextUtils.isEmpty(id) ? id : "notif_" + System.currentTimeMillis() + "_" + (int)(Math.random() * 1000);
            item.put("id", finalId);
            item.put("title", title != null ? title : "BanterLore");
            item.put("message", message != null ? message : "");
            item.put("action_url", route != null ? route : "/notifications");
            item.put("route", route != null ? route : "/notifications");
            item.put("type", type != null ? type : "push");
            item.put("channel", channelId != null ? channelId : CHANNEL_CENTER);
            item.put("image_url", imageUrl != null ? imageUrl : "");
            item.put("created_at", new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).format(new java.util.Date()));
            item.put("is_read", false);

            org.json.JSONArray updated = new org.json.JSONArray();
            updated.put(item);
            int maxItems = 60;
            for (int i = 0; i < array.length() && updated.length() < maxItems; i++) {
                org.json.JSONObject existing = array.getJSONObject(i);
                if (!existing.optString("id").equals(finalId)) {
                    updated.put(existing);
                }
            }
            prefs.edit().putString(KEY_STORED_NOTIFS, updated.toString()).apply();
        } catch (Exception e) {
            Log.e(TAG, "Failed to save notification record", e);
        }
    }

    public static String getStoredNotificationsJson(Context context) {
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            return prefs.getString(KEY_STORED_NOTIFS, "[]");
        } catch (Exception e) {
            return "[]";
        }
    }

    public static void markNotificationAsRead(Context context, String notifId) {
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            String existingJson = prefs.getString(KEY_STORED_NOTIFS, "[]");
            org.json.JSONArray array = new org.json.JSONArray(existingJson);
            for (int i = 0; i < array.length(); i++) {
                org.json.JSONObject item = array.getJSONObject(i);
                if (item.optString("id").equals(notifId)) {
                    item.put("is_read", true);
                }
            }
            prefs.edit().putString(KEY_STORED_NOTIFS, array.toString()).apply();
        } catch (Exception ignored) {}
    }

    public static void markAllNotificationsAsRead(Context context) {
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NOTIFICATIONS, Context.MODE_PRIVATE);
            String existingJson = prefs.getString(KEY_STORED_NOTIFS, "[]");
            org.json.JSONArray array = new org.json.JSONArray(existingJson);
            for (int i = 0; i < array.length(); i++) {
                array.getJSONObject(i).put("is_read", true);
            }
            prefs.edit().putString(KEY_STORED_NOTIFS, array.toString()).apply();
        } catch (Exception ignored) {}
    }

    private static final String KEY_NOTIFIED_IDS = "notified_dedup_ids";
    private static final String KEY_ACTIVE_CHAT_PARTNER = "active_chat_partner";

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
            for (int i = 0; i < arr.length() && updated.length() < 150; i++) {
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
                prefs.edit().putString(KEY_ACTIVE_CHAT_PARTNER, partnerId.trim()).apply();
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

    // Overload for backward compatibility
    public static void createNotificationChannel(Context context) {
        createNotificationChannels(context);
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
        createNotificationChannels(context);

        final String finalTitle = TextUtils.isEmpty(title) ? "BanterLore" : title.trim();
        final String finalMessage = TextUtils.isEmpty(message) ? "You have a new update." : message.trim();
        final String finalRoute = sanitizeRoute(route, type, finalTitle);
        final String channelId = determineChannel(type, finalTitle, finalRoute);
        final String subText = determineSubText(channelId, type);
        final String category = determineCategory(channelId);

        final String finalType = TextUtils.isEmpty(type) ? "activity" : type.trim();

        if (!TextUtils.isEmpty(imageUrl)) {
            // Asynchronously fetch image for rich visual largeIcon
            IMAGE_LOADER_EXECUTOR.execute(() -> {
                Bitmap loadedBitmap = fetchBitmap(imageUrl);
                MAIN_HANDLER.post(() -> dispatchNotification(
                        context, finalTitle, finalMessage, notificationId, finalRoute,
                        channelId, finalType, subText, category, imageUrl, loadedBitmap
                ));
            });
        } else {
            dispatchNotification(
                    context, finalTitle, finalMessage, notificationId, finalRoute,
                    channelId, finalType, subText, category, null, null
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
            Bitmap optionalBitmap
    ) {
        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.putExtra("notification_route", route);
        intent.setAction(Intent.ACTION_VIEW);
        intent.setData(Uri.parse("banterlore://open?route=" + Uri.encode(route) + "&t=" + System.currentTimeMillis()));

        PendingIntent pendingIntent = PendingIntent.getActivity(
                context,
                notificationId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Bitmap largeIcon = optionalBitmap != null ? optionalBitmap : getBrandedLargeIcon(context);
        boolean isHighPriority = CHANNEL_MESSAGES.equals(channelId)
                || CHANNEL_SOCIAL.equals(channelId)
                || CHANNEL_RECOMMENDATIONS.equals(channelId)
                || CHANNEL_FRIENDS.equals(channelId)
                || CHANNEL_COLLABORATIONS.equals(channelId);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, channelId)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setLargeIcon(largeIcon)
                .setColor(BRAND_COLOR_PRIMARY)
                .setColorized(false)
                .setContentTitle(title)
                .setContentText(message)
                .setSubText(subText)
                .setStyle(new NotificationCompat.BigTextStyle()
                        .setBigContentTitle(title)
                        .bigText(message)
                        .setSummaryText(subText))
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setCategory(category)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setGroup("com.banterlore.app." + channelId)
                .setPriority(isHighPriority
                        ? NotificationCompat.PRIORITY_HIGH
                        : NotificationCompat.PRIORITY_DEFAULT)
                .setDefaults(NotificationCompat.DEFAULT_ALL);

        if (Build.VERSION.SDK_INT < 33 ||
                androidx.core.content.ContextCompat.checkSelfPermission(
                        context,
                        android.Manifest.permission.POST_NOTIFICATIONS
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            NotificationManagerCompat.from(context).notify(notificationId, builder.build());
        }

        // Automatically store in Notification Center history so users can revisit anytime
        saveNotificationRecord(context, "push_" + notificationId, title, message, route, rawType, channelId, rawImageUrl);
    }

    private static String determineChannel(String type, String title, String route) {
        String t = (type != null ? type : "").toLowerCase();
        String titleLower = (title != null ? title : "").toLowerCase();
        String routeLower = (route != null ? route : "").toLowerCase();

        // 1. Direct & Group Messages
        if (t.contains("message") || t.contains("chat") || t.contains("dm") || t.contains("group")
                || routeLower.startsWith("/messages")) {
            return CHANNEL_MESSAGES;
        }

        // 2. BanterLore Friends (Friends or interacted creators posting or liking)
        if (t.contains("friend") || t.contains("interact")
                || titleLower.contains("just shared") || titleLower.contains("just posted")
                || titleLower.contains("new post") || titleLower.contains("friend")
                || (titleLower.contains("liked") && (t.contains("friend") || routeLower.contains("post")))) {
            return CHANNEL_FRIENDS;
        }

        // 3. Tags & Collaborations (Tags, mentions, collaborator invites on posts/songs)
        if (t.contains("tag") || t.contains("collab") || t.contains("mention")
                || titleLower.contains("tagged") || titleLower.contains("collaborat")
                || titleLower.contains("invited you as") || titleLower.contains("added you as")) {
            return CHANNEL_COLLABORATIONS;
        }

        // 4. Recommendations & Contacts (Profiles you may know from contacts, recommended posts)
        if (t.contains("recommend") || t.contains("contact") || t.contains("suggest")
                || titleLower.contains("contacts") || titleLower.contains("may know")
                || titleLower.contains("profile you may know") || titleLower.contains("recommended for you")
                || titleLower.contains("trending for you")) {
            return CHANNEL_RECOMMENDATIONS;
        }

        // 5. Social & Post Activity (General likes, comments, reposts, follows)
        if (t.contains("like") || t.contains("comment") || t.contains("repost")
                || t.contains("react") || t.contains("share")
                || t.contains("follow") || t.contains("social")
                || titleLower.contains("liked") || titleLower.contains("commented")
                || titleLower.contains("reposted") || titleLower.contains("shared")
                || titleLower.contains("started following") || routeLower.startsWith("/post/")
                || routeLower.startsWith("/song/")) {
            return CHANNEL_SOCIAL;
        }

        // 6. Daily Banter & Inspiration
        if (t.contains("inspiration") || t.contains("daily") || t.contains("encourage")
                || t.contains("joke") || titleLower.contains("laugh") || titleLower.contains("daily banter")) {
            return CHANNEL_INSPIRATION;
        }

        return CHANNEL_CENTER;
    }

    private static String determineSubText(String channelId, String type) {
        if (CHANNEL_MESSAGES.equals(channelId)) return "Messages";
        if (CHANNEL_FRIENDS.equals(channelId)) return "Friends";
        if (CHANNEL_COLLABORATIONS.equals(channelId)) return "Collaborations";
        if (CHANNEL_RECOMMENDATIONS.equals(channelId)) return "You May Know";
        if (CHANNEL_SOCIAL.equals(channelId)) return "Activity";
        if (CHANNEL_INSPIRATION.equals(channelId)) return "Inspiration";
        return "Updates";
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
        if (!TextUtils.isEmpty(route)) {
            String r = route.trim();
            if (r.startsWith("http://") || r.startsWith("https://")) {
                try {
                    Uri parsed = Uri.parse(r);
                    String path = parsed.getPath();
                    String query = parsed.getQuery();
                    if (!TextUtils.isEmpty(path)) {
                        return !TextUtils.isEmpty(query) ? path + "?" + query : path;
                    }
                } catch (Exception ignored) {}
            }
            if (r.startsWith("/")) return r;
            return "/" + r;
        }

        String t = (type != null ? type : "").toLowerCase();
        String titleLower = (title != null ? title : "").toLowerCase();

        if (t.contains("message") || t.contains("chat") || t.contains("dm")) {
            return "/messages";
        }
        if (t.contains("inspiration") || t.contains("daily") || titleLower.contains("laugh")) {
            return "/";
        }
        return "/notifications";
    }

    private static Bitmap getBrandedLargeIcon(Context context) {
        try {
            Bitmap logo = BitmapFactory.decodeResource(context.getResources(), R.drawable.banterlore_logo);
            if (logo != null) return getCircularBitmap(logo);
        } catch (Throwable ignored) {}

        try {
            Bitmap logo = BitmapFactory.decodeResource(context.getResources(), R.drawable.splash_logo);
            if (logo != null) return getCircularBitmap(logo);
        } catch (Throwable ignored) {}

        return BitmapFactory.decodeResource(context.getResources(), R.mipmap.ic_launcher);
    }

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
                return getCircularBitmap(bitmap);
            }
        } catch (Throwable error) {
            Log.d(TAG, "Optional remote notification avatar fetch skipped: " + error.getMessage());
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
