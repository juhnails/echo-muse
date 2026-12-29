package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DuckingTest {
    @Test fun ducksToAboutTenPercent() {
        assertEquals(1, Ducking.duckedVolume(10, musicActive = true))
        assertEquals(2, Ducking.duckedVolume(15, musicActive = true))
        assertEquals(1, Ducking.duckedVolume(2, musicActive = true))
        assertEquals(1, Ducking.duckedVolume(1, musicActive = true))
    }

    @Test fun noDuckWhenNothingPlaying() {
        assertNull(Ducking.duckedVolume(10, musicActive = false))
        assertNull(Ducking.duckedVolume(0, musicActive = true))
    }

    @Test fun ducksForBothSpeakersAndRestoresBetween() {
        val policy = SpeechDuckPolicy(holdMs = 900)
        assertFalse(policy.update(0, userSpeaking = false, museSpeaking = false))
        // Germano speaks.
        assertTrue(policy.update(1_000, userSpeaking = true, museSpeaking = false))
        assertTrue(policy.update(1_500, userSpeaking = false, museSpeaking = false))
        // Silence between utterances restores.
        assertFalse(policy.update(2_000, userSpeaking = false, museSpeaking = false))
        // Muse speaks.
        assertTrue(policy.update(3_000, userSpeaking = false, museSpeaking = true))
        assertTrue(policy.update(3_800, userSpeaking = false, museSpeaking = false))
        assertFalse(policy.update(4_000, userSpeaking = false, museSpeaking = false))
    }

    @Test fun watchdogRestoresAndForceRestoreClears() {
        val policy = SpeechDuckPolicy(holdMs = 900, maxDuckWithoutEvidenceMs = 3_000)
        assertTrue(policy.update(0, userSpeaking = true, museSpeaking = false))
        // No fresh evidence: never stays ducked past the hold/watchdog.
        assertFalse(policy.update(10_000, userSpeaking = false, museSpeaking = false))
        assertTrue(policy.update(11_000, userSpeaking = false, museSpeaking = true))
        policy.forceRestore()
        assertFalse(policy.update(11_100, userSpeaking = false, museSpeaking = false))
    }

    @Test fun videoPackagesPauseInsteadOfDuck() {
        assertTrue(isVideoPackage("org.smarttube.stable"))
        assertTrue(isVideoPackage("com.google.android.youtube"))
        assertFalse(isVideoPackage("com.spotify.music"))
    }

    @Test fun returnToClockPolicy() {
        assertEquals(45_000L, ReturnToClock.delayMs(false, false, fromWake = true))
        assertEquals(3_000L, ReturnToClock.delayMs(false, false, fromWake = false))
        assertNull(ReturnToClock.delayMs(true, false, fromWake = true))
        assertNull(ReturnToClock.delayMs(false, true, fromWake = true))
    }
}
