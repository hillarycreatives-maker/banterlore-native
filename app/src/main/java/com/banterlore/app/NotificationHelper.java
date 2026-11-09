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

    // 4 Organized Notification Channels
    public static final String CHANNEL_MESSAGES = "banterlore_messages_channel";
    public static final String CHANNEL_SOCIAL = "banterlore_social_channel";
    public static final String CHANNEL_CENTER = "banterlore_center_channel";
    public static final String CHANNEL_INSPIRATION = "banterlore_inspiration_channel";

    // Legacy fallback channel ID
    private static final String CHANNEL_LEGACY = "banterlore_main_channel";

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

            // 2. Social & Post Activity (Likes, comments, shares, reposts)
            NotificationChannel socialChannel = new NotificationChannel(
                    CHANNEL_SOCIAL,
                    "Likes, Comments & Post Activity",
                    NotificationManager.IMPORTANCE_HIGH
            );
            socialChannel.setDescription("Alerts when creators or friends like, comment, share, or repost your content");
            socialChannel.enableVibration(true);
            socialChannel.setVibrationPattern(new long[]{0, 150, 80, 180});
            socialChannel.enableLights(true);
            socialChannel.setLightColor(BRAND_COLOR_PRIMARY);
            socialChannel.setShowBadge(true);
            manager.createNotificationChannel(socialChannel);

            // 3. BanterLore Notification Center & Announcements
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

            // 4. Daily Banter & Inspiration (Encouragement & jokes)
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

        if (!TextUtils.isEmpty(imageUrl)) {
            // Asynchronously fetch image for rich visual largeIcon
            IMAGE_LOADER_EXECUTOR.execute(() -> {
                Bitmap loadedBitmap = fetchBitmap(imageUrl);
                MAIN_HANDLER.post(() -> dispatchNotification(
                        context, finalTitle, finalMessage, notificationId, finalRoute,
                        channelId, subText, category, loadedBitmap
                ));
            });
        } else {
            dispatchNotification(
                    context, finalTitle, finalMessage, notificationId, finalRoute,
                    channelId, subText, category, null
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
            String subText,
            String category,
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
                        .setSummaryText("BanterLore"))
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setCategory(category)
                .setGroup("com.banterlore.app." + channelId)
                .setPriority(CHANNEL_MESSAGES.equals(channelId) || CHANNEL_SOCIAL.equals(channelId)
                        ? NotificationCompat.PRIORITY_HIGH
                        : NotificationCompat.PRIORITY_DEFAULT)
                .setDefaults(NotificationCompat.DEFAULT_ALL);

        NotificationManagerCompat.from(context).notify(notificationId, builder.build());
    }

    private static String determineChannel(String type, String title, String route) {
        String t = (type != null ? type : "").toLowerCase();
        String titleLower = (title != null ? title : "").toLowerCase();
        String routeLower = (route != null ? route : "").toLowerCase();

        if (t.contains("message") || t.contains("chat") || t.contains("dm") || t.contains("group")
                || routeLower.startsWith("/messages")) {
            return CHANNEL_MESSAGES;
        }

        if (t.contains("like") || t.contains("comment") || t.contains("repost")
                || t.contains("react") || t.contains("share") || t.contains("mention")
                || t.contains("follow") || t.contains("social")
                || titleLower.contains("liked") || titleLower.contains("commented")
                || titleLower.contains("reposted") || titleLower.contains("shared")
                || titleLower.contains("started following") || routeLower.startsWith("/post/")
                || routeLower.startsWith("/song/")) {
            return CHANNEL_SOCIAL;
        }

        if (t.contains("inspiration") || t.contains("daily") || t.contains("encourage")
                || t.contains("joke") || titleLower.contains("laugh") || titleLower.contains("daily banter")) {
            return CHANNEL_INSPIRATION;
        }

        return CHANNEL_CENTER;
    }

    private static String determineSubText(String channelId, String type) {
        if (CHANNEL_MESSAGES.equals(channelId)) return "BanterLore • Messages";
        if (CHANNEL_SOCIAL.equals(channelId)) return "BanterLore • Activity";
        if (CHANNEL_INSPIRATION.equals(channelId)) return "BanterLore • Inspiration";
        return "BanterLore • Notification Center";
    }

    private static String determineCategory(String channelId) {
        if (CHANNEL_MESSAGES.equals(channelId)) return NotificationCompat.CATEGORY_MESSAGE;
        if (CHANNEL_SOCIAL.equals(channelId)) return NotificationCompat.CATEGORY_SOCIAL;
        if (CHANNEL_INSPIRATION.equals(channelId)) return NotificationCompat.CATEGORY_RECOMMENDATION;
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
