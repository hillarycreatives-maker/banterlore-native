package com.banterlore.app;

import android.webkit.WebView;

import androidx.annotation.Nullable;

/**
 * Shared WebView media pause/resume for MainActivity and WebRouteActivity.
 *
 * Why this exists (feed audio loss): navigating from the feed to a native
 * screen (notifications / search / chat / profile) or a Paystack Custom Tab
 * backgrounds the WebView. The old pause path only remembered
 * "was playing + resume time" and the foreground path only called play()
 * again. Anything that muted the element while backgrounded (the web
 * __banterLoreAppBackgrounded handler, media-memory optimisation, a route
 * remount, or a muted-autoplay fallback after a rejected unmuted play())
 * therefore survived the return: the video played again, but muted, even
 * though the user had never muted it.
 *
 * Fix: snapshot the element's own muted/volume state at the FIRST pause of
 * a playing element, and restore exactly that state (before play()) on
 * foreground. A user-muted video comes back muted, a user-paused video is
 * never restarted, and an audible video comes back audible. Repeat pause
 * calls (onUserLeaveHint + onPause + onStop, or Paystack's pre-launch
 * pause followed by onPause) must not overwrite the snapshot with the
 * already-paused/background-muted state.
 *
 * Paystack contract is unchanged: callers still pause before launching the
 * Custom Tab, nothing resumes while it is open, and Back returns to the
 * same untouched post, now with its prior audio state restored.
 */
public final class WebViewMediaPause {

    private WebViewMediaPause() {}

    /**
     * Snapshot + background-pause JS. Captures blWasPlaying / blResumeTime /
     * blWasMuted / blWasVolume only for elements that are actually playing,
     * and only on the first pause (an existing snapshot keeps its original
     * mute state; only the resume time is refreshed).
     */
    public static final String PAUSE_JS =
            "(function(){try{" +
            "document.querySelectorAll('video, audio').forEach(function(el){try{" +
            "if(el.ended){delete el.dataset.blWasPlaying;delete el.dataset.blWasMuted;delete el.dataset.blWasVolume;delete el.dataset.blResumeBlocked;return;}" +
            "if(!el.paused){" +
            "if(el.dataset.blWasPlaying!=='1'){" +
            "el.dataset.blWasMuted=el.muted?'1':'0';" +
            "el.dataset.blWasVolume=String(el.volume);" +
            "}" +
            "el.dataset.blWasPlaying='1';" +
            "el.dataset.blResumeTime=String(el.currentTime||0);" +
            "delete el.dataset.blResumeBlocked;" +
            "}else if(el.dataset.blWasPlaying==='1'&&el.dataset.blResumeBlocked==='1'){" +
            // A foreground pass already happened but a modal/checkout blocked
            // the restore, and the element is still paused: the user has had
            // control since, so a stale snapshot must not restart it later.
            "delete el.dataset.blWasPlaying;delete el.dataset.blWasMuted;delete el.dataset.blWasVolume;delete el.dataset.blResumeBlocked;" +
            "}else if(el.currentTime>0&&el.dataset.blWasPlaying==='1'){" +
            "el.dataset.blResumeTime=String(el.currentTime);" +
            "}" +
            "}catch(e){}});" +
            "if(typeof window.__banterLoreAppBackgrounded==='function'){window.__banterLoreAppBackgrounded();}" +
            "else{" +
            "window.__banterLoreAppInBackground=true;" +
            "document.querySelectorAll('video, audio').forEach(function(el){try{el.pause();}catch(e){}});" +
            "window.dispatchEvent(new CustomEvent('banterlore-pause-all'));" +
            "window.dispatchEvent(new CustomEvent('banterlore-pause-all-media'));" +
            "window.dispatchEvent(new CustomEvent('banterlore-stop-all-media'));" +
            "}" +
            "if(typeof window.__banterLoreOptimizeMediaMemory==='function'){window.__banterLoreOptimizeMediaMemory(true);}" +
            "}catch(e){}})()";

    /**
     * Foreground JS: notify the web layer, then restore the snapshot.
     * Restore passes run at 120/500/1100 ms because the web foreground /
     * resume-all handlers and route remounts can resume (or re-mute) the
     * element after the first pass. The snapshot is cleared as soon as a
     * visible element has been restored, so a mute the user applies after
     * returning is never overridden. A rejected play() is retried unmuted
     * on the next pass, never by muting the element.
     */
    public static final String RESUME_JS =
            "(function(){try{" +
            "window.__banterLoreAppInBackground=false;" +
            "if(typeof window.__banterLoreAppForegrounded==='function'){window.__banterLoreAppForegrounded();}" +
            "function blBlocked(){return !!document.querySelector('[role=\"dialog\"][data-state=\"open\"], .bl-modal-open, [data-bl-modal=\"open\"], iframe[src*=\"paystack\"]');}" +
            "if(!blBlocked()){window.dispatchEvent(new CustomEvent('banterlore-resume-all'));}" +
            "function blRestore(){" +
            "try{" +
            "if(blBlocked()){" +
            "document.querySelectorAll('[data-bl-was-playing=\"1\"]').forEach(function(el){try{el.dataset.blResumeBlocked='1';}catch(e){}});" +
            "return;" +
            "}" +
            "document.querySelectorAll('video[data-bl-was-playing=\"1\"], audio[data-bl-was-playing=\"1\"]').forEach(function(el){try{" +
            "if(el.tagName==='VIDEO'){" +
            "var r=el.getBoundingClientRect();" +
            "var vis=r.width>40&&r.height>40&&r.bottom>0&&r.right>0&&r.top<window.innerHeight&&r.left<window.innerWidth;" +
            "if(!vis)return;" +
            "}" +
            "var wasMuted=el.dataset.blWasMuted==='1';" +
            "var wasVolume=parseFloat(el.dataset.blWasVolume);" +
            "if(isFinite(wasVolume)){try{el.volume=Math.min(1,Math.max(0,wasVolume));}catch(e){}}" +
            "try{el.muted=wasMuted;}catch(e){}" +
            "var saved=parseFloat(el.dataset.blResumeTime||'0');" +
            "if(isFinite(saved)&&saved>0.2&&el.currentTime<0.15){try{el.currentTime=saved;}catch(e){}}" +
            "function blDone(){delete el.dataset.blWasPlaying;delete el.dataset.blWasMuted;delete el.dataset.blWasVolume;delete el.dataset.blResumeBlocked;}" +
            "if(el.paused&&!el.ended){" +
            "var p=el.play();" +
            "if(p&&typeof p.then==='function'){p.then(blDone).catch(function(){});}" +
            "else{blDone();}" +
            "}else{" +
            // Web layer already resumed it (possibly muted): the mute/volume
            // restore above is the fix; do not restart playback.
            "blDone();" +
            "}" +
            "}catch(e){}});" +
            "}catch(e){}" +
            "}" +
            "setTimeout(blRestore,120);" +
            "setTimeout(blRestore,500);" +
            "setTimeout(blRestore,1100);" +
            "}catch(e){}})()";

    /** Snapshot + pause all WebView media for backgrounding. */
    public static void pauseForBackground(@Nullable WebView webView) {
        if (webView == null) return;
        try {
            webView.evaluateJavascript(PAUSE_JS, null);
        } catch (Exception ignored) {}
    }

    /**
     * Foreground counterpart of {@link #pauseForBackground}.
     *
     * @param optimizeMediaMemoryFalse WebRouteActivity historically called
     *        __banterLoreOptimizeMediaMemory(false) on resume; MainActivity
     *        did not. Preserve each caller's existing behaviour.
     */
    public static void resumeFromBackground(@Nullable WebView webView,
                                            boolean optimizeMediaMemoryFalse) {
        if (webView == null) return;
        try {
            webView.evaluateJavascript(RESUME_JS, null);
            if (optimizeMediaMemoryFalse) {
                webView.evaluateJavascript(
                        "(function(){try{if(typeof window.__banterLoreOptimizeMediaMemory==='function'){window.__banterLoreOptimizeMediaMemory(false);}}catch(e){}})()",
                        null
                );
            }
        } catch (Exception ignored) {}
    }
}
