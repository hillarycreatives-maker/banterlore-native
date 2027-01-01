package com.banterlore.app;

/**
 * Native contract for music playback. The Android app renders the bundled
 * web app, so playback itself uses web/src/lib/musicPlayback.ts inside the
 * WebView; this class is the guard for any native player / bridge code.
 * Rules: never construct or cache a full-track URL client-side; only play
 * the signed URL returned by get-music-playback-url, refresh on expiry,
 * and treat kind=preview as max 60 seconds (the file itself is <=60s).
 */
public final class MusicPlaybackContract {
    public static final int PREVIEW_MAX_SECONDS = 60;
    public static final String PLAYBACK_FUNCTION = "get-music-playback-url";
    public static final String PUBLIC_VIEW = "music_tracks_public";

    private MusicPlaybackContract() {}

    public static boolean isPlayable(String kind, Integer previewSeconds, String url) {
        if (url == null || url.isEmpty()) return false;
        if ("full".equals(kind)) return true;
        return "preview".equals(kind) && previewSeconds != null
                && previewSeconds > 0 && previewSeconds <= PREVIEW_MAX_SECONDS;
    }

    /** Client timer is UX only; the server rendition is the protection. */
    public static int capPreviewPositionSeconds(int positionSeconds) {
        return Math.max(0, Math.min(PREVIEW_MAX_SECONDS, positionSeconds));
    }
}
