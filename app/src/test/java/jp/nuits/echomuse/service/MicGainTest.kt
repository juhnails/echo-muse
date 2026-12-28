package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MicGainTest {
    private fun pcm(vararg samples: Int): ByteArray {
        val out = ByteArray(samples.size * 2)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        samples.forEachIndexed { i, v -> buf.put(i, v.toShort()) }
        return out
    }

    private fun peak(bytes: ByteArray): Int {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        var peak = 0
        while (buf.hasRemaining()) peak = maxOf(peak, kotlin.math.abs(buf.get().toInt()))
        return peak
    }

    @Test fun quietSpeechIsBoosted() {
        val gain = UplinkGain()
        // ~-34 dBFS peak like the measured cronos microphone.
        val out = gain.apply(pcm(637, -500, 300, 0))
        assertTrue(peak(out) > 637 * 4)
    }

    @Test fun silenceIsNotPumped() {
        val gain = UplinkGain()
        val out = gain.apply(pcm(40, -30, 20, 0))
        assertEquals(4, gain.factor)
        assertEquals(160, peak(out))
    }

    @Test fun loudSpeechIsLimitedNotClipped() {
        val gain = UplinkGain()
        val out = gain.apply(pcm(30000, -30000))
        assertTrue(peak(out) <= 32767)
        assertTrue(peak(out) > 24576)
    }

    @Test fun inputFrameIsUntouched() {
        val input = pcm(637, -500)
        val copy = input.copyOf()
        UplinkGain().apply(input)
        assertTrue(input.contentEquals(copy))
    }

    @Test fun voiceGainScalesAndLimits() {
        assertEquals(1500, peak(VoiceGain.apply(pcm(1000), 150)))
        assertEquals(1000, peak(VoiceGain.apply(pcm(1000), 100)))
        assertTrue(peak(VoiceGain.apply(pcm(30000), 300)) <= 32767)
    }
}
