package com.banterlore.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the feed-audio snapshot/restore contract: backgrounding must
 * remember the user's own mute/volume state, and foregrounding must
 * restore it before play() instead of resuming muted.
 */
class WebViewMediaPauseTest {

    @Test
    fun pauseSnapshotsMuteAndVolumeOfPlayingMediaOnly() {
        val js = WebViewMediaPause.PAUSE_JS
        assertTrue(js.contains("blWasMuted"))
        assertTrue(js.contains("blWasVolume"))
        assertTrue(js.contains("blWasPlaying"))
        // Only playing elements are snapshotted, so a user-paused video
        // is never restarted on return.
        assertTrue(js.contains("if(!el.paused)"))
        // First-pause snapshot wins: repeat pauses (onPause+onStop, or
        // Paystack pre-launch pause + onPause) must not overwrite the
        // user's mute state with the background-muted state.
        assertTrue(js.contains("el.dataset.blWasPlaying!=='1'"))
    }

    @Test
    fun resumeRestoresMuteAndVolumeBeforePlay() {
        val js = WebViewMediaPause.RESUME_JS
        val restoreMuted = js.indexOf("el.muted=wasMuted")
        val restoreVolume = js.indexOf("el.volume=")
        val play = js.indexOf("el.play()")
        assertTrue(restoreMuted >= 0)
        assertTrue(restoreVolume >= 0)
        assertTrue(play > restoreMuted)
        assertTrue(play > restoreVolume)
        // Already-playing (web resumed it muted) elements still get their
        // audio state restored without restarting playback.
        assertTrue(js.contains("if(el.paused&&!el.ended)"))
    }

    @Test
    fun resumeNeverFallsBackToMutedPlayback() {
        val js = WebViewMediaPause.RESUME_JS
        assertFalse(js.contains("el.muted=true"))
        assertFalse(js.contains("el.volume=0"))
    }

    @Test
    fun resumeRespectsModalAndPaystackBlock() {
        val js = WebViewMediaPause.RESUME_JS
        assertTrue(js.contains("iframe[src*=\"paystack\"]"))
        assertTrue(js.contains("blResumeBlocked"))
    }
}
