package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenControlsTest {
    @Test fun rangesAreSafe() {
        assertTrue(HiddenControls.validMic(100)); assertFalse(HiddenControls.validMic(10))
        assertFalse(HiddenControls.validMic(500))
        assertTrue(HiddenControls.validDuck(10)); assertFalse(HiddenControls.validDuck(95))
        assertTrue(HiddenControls.validDuckVoice(250)); assertFalse(HiddenControls.validDuckVoice(50))
        assertTrue(HiddenControls.validVoice(150)); assertFalse(HiddenControls.validVoice(400))
        assertTrue(HiddenControls.validMedia(50)); assertFalse(HiddenControls.validMedia(101))
    }
    @Test fun duckPercentApplies() {
        assertEquals(1, Ducking.duckedVolume(10, true, 10))
        assertEquals(3, Ducking.duckedVolume(10, true, 30))
        assertEquals(0, Ducking.duckedVolume(10, true, 0))
    }
}
