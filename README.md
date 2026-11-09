# BanterLore Android

The Android app is a hybrid client: `MainActivity` hosts the production BanterLore React SPA from `app/src/main/assets/web`, while CameraX, Firebase Messaging, media playback, uploads, and selected feed/onboarding screens use native Android components. The bundled SPA is the primary product surface and is what gives the Android app the website’s routes and feature set.

## Keep website features in sync

When the website changes, rebuild and refresh the embedded Android bundle before releasing an APK:

```bash
./scripts/sync-website-bundle.sh /path/to/hcu-chronicle-hub
```

The script runs the website production build, replaces the packaged web assets, pins the SPA base path so cold-start deep links resolve, and verifies the generated JavaScript/CSS entrypoints exist. Do not edit generated files under `app/src/main/assets/web` by hand; update the website source and sync again.

## Native integrations

- Website content links (`https://banterlore.app/...`, `https://www.banterlore.app/...`, and supported `banterlore://` content links) are routed into the bundled SPA.
- Camera/microphone access is requested only when the web feature asks for it; CameraX asks when its native capture screen opens.
- The notification opt-in invokes Android’s runtime permission after the user chooses to enable alerts. The Android FCM token is registered through the website’s existing `fcm_tokens` flow.

## Build and test

```bash
bash ./gradlew testDebugUnitTest
bash ./gradlew assembleDebug
```

A local Android SDK (`ANDROID_HOME` or `local.properties` with `sdk.dir`) is required. The Google Services Gradle plugin also requires a locally supplied `app/google-services.json`; keep Firebase configuration and signing keys out of source control.
