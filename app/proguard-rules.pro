# BanterLore Release R8 / ProGuard Configuration

# Preserve debugging line numbers for crash stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Keep all @JavascriptInterface methods & WebView bridge classes
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.banterlore.app.MainActivity$* {
    @android.webkit.JavascriptInterface <methods>;
    public *;
}

# Keep Kotlinx Serialization generated serializers & companions
-keep,includedescriptorclasses class com.banterlore.app.**$$serializer { *; }
-keepclassmembers class com.banterlore.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.banterlore.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep Firebase Messaging & Google Services
-dontwarn com.google.firebase.**
-keepclassmembers class * extends com.google.firebase.messaging.FirebaseMessagingService {
    public *;
}

# Keep OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**

# Keep WorkManager workers & reflection instantiation
-keepclassmembers class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keepclassmembers class * extends androidx.work.CoroutineWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Keep Media3 / ExoPlayer & CameraX classes
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
-keep class androidx.camera.** { *; }
-dontwarn androidx.camera.**

# Keep WebRTC native JNI bindings intact
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**
-keep class io.getstream.webrtc.** { *; }
-dontwarn io.getstream.webrtc.**

# Keep Play Core In-App Update & Install Referrer
-keep class com.google.android.play.core.** { *; }
-dontwarn com.google.android.play.core.**
-keep class com.android.installreferrer.** { *; }
-dontwarn com.android.installreferrer.**

# Keep Agora RTC SDK native JNI bindings intact for Release builds
-keep class io.agora.** { *; }
-dontwarn io.agora.**
-keep class com.agora.** { *; }
-dontwarn com.agora.**

# Keep Native Livestream ViewModel constructor for AndroidViewModelFactory reflection
-keep class com.banterlore.app.live.LiveStreamViewModel {
    public <init>(android.app.Application);
}

# Keep native media cache & WebView media proxy classes intact in release builds
-keep class com.banterlore.app.cache.** { *; }