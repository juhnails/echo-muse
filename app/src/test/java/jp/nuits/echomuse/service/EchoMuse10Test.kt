package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenWakeWordPipelineTest {
    private class FakeGraphs(var score: Float = 0f) {
        var melInput: FloatArray? = null
        var embInput: FloatArray? = null
        var headInput: FloatArray? = null
        val mel = TfGraph { input, output ->
            melInput = input.copyOf()
            output.fill(10f) // transformed to 10/10+2 = 3 in the ring
        }
        val emb = TfGraph { input, output ->
            embInput = input.copyOf()
            output.fill(0.5f)
        }
        val head = TfGraph { input, output ->
            headInput = input.copyOf()
            output[0] = score
        }
    }

    private fun chunk(value: Short = 1000) = ShortArray(OwwPipeline.CHUNK) { value }

    @Test fun warmupSuppressesSeededWindowThenDetects() {
        val fake = FakeGraphs(score = 0.9f)
        var now = 0L
        val pipe = OwwPipeline(fake.mel, fake.emb, fake.head, { 0.5f }, { now })
        repeat(OwwPipeline.WARMUP_CHUNKS) {
            assertFalse("warm-up chunk $it must not fire", pipe.feed16k(chunk()))
        }
        assertTrue(pipe.feed16k(chunk()))
        assertEquals(0.9f, pipe.lastScore, 0.0001f)
    }

    @Test fun thresholdAndRefractoryDebounce() {
        val fake = FakeGraphs(score = 0.49f)
        var now = 100_000L
        val pipe = OwwPipeline(fake.mel, fake.emb, fake.head, { 0.5f }, { now })
        repeat(OwwPipeline.WARMUP_CHUNKS + 2) { assertFalse(pipe.feed16k(chunk())) }
        fake.score = 0.5f
        assertTrue(pipe.feed16k(chunk()))
        // Same utterance tail inside the refractory window does not re-fire.
        now += 500
        assertFalse(pipe.feed16k(chunk()))
        now += OwwPipeline.REFRACTORY_MS
        assertTrue(pipe.feed16k(chunk()))
    }

    @Test fun pipelineShapesAndMelTransform() {
        val fake = FakeGraphs(score = 0f)
        val pipe = OwwPipeline(fake.mel, fake.emb, fake.head, { 0.5f }, { 0L })
        pipe.feed16k(chunk(2000))
        assertEquals(OwwPipeline.MEL_INPUT, fake.melInput!!.size)
        // 480 context zeros first, then raw int16-range chunk values.
        assertEquals(0f, fake.melInput!![0], 0.0f)
        assertEquals(2000f, fake.melInput!![OwwPipeline.MEL_CONTEXT], 0.0f)
        assertEquals(OwwPipeline.MEL_FRAMES * OwwPipeline.MEL_BINS, fake.embInput!!.size)
        // Newest mel frames carry x/10+2 = 3; older seed frames stay 1.
        assertEquals(1f, fake.embInput!![0], 0.0f)
        assertEquals(3f, fake.embInput!![fake.embInput!!.size - 1], 0.0f)
        assertEquals(OwwPipeline.EMB_FRAMES * OwwPipeline.EMB_DIM, fake.headInput!!.size)
        assertEquals(0.5f, fake.headInput!![fake.headInput!!.size - 1], 0.0f)
        // Next chunk context is the last 480 samples of the previous chunk.
        pipe.feed16k(chunk(3000))
        assertEquals(2000f, fake.melInput!![0], 0.0f)
        assertEquals(3000f, fake.melInput!![OwwPipeline.MEL_CONTEXT], 0.0f)
    }

    @Test fun partialChunksAccumulateAndResetRewarms() {
        val fake = FakeGraphs(score = 0.99f)
        val pipe = OwwPipeline(fake.mel, fake.emb, fake.head, { 0.5f }, { 0L })
        // Half chunks never process alone.
        repeat(3) { assertFalse(pipe.feed16k(ShortArray(OwwPipeline.CHUNK / 2) { 100 })) }
        repeat(OwwPipeline.WARMUP_CHUNKS) { pipe.feed16k(chunk()) }
        pipe.reset()
        assertFalse(pipe.feed16k(chunk()))
    }
}

class NightModeTest {
    @Test fun entersAfterSustainedDarknessExitsOnLight() {
        val night = NightModeController()
        assertFalse(night.onLux(2f, 0))
        assertFalse(night.onLux(2f, 9_999))
        assertTrue(night.onLux(2f, 10_000))
        // Hysteresis band keeps night mode.
        assertTrue(night.onLux(8f, 11_000))
        assertFalse(night.onLux(12f, 12_000))
    }

    @Test fun briefDarknessDoesNotEnter() {
        val night = NightModeController()
        assertFalse(night.onLux(1f, 0))
        assertFalse(night.onLux(50f, 5_000))
        assertFalse(night.onLux(1f, 6_000))
        assertFalse(night.onLux(1f, 15_999))
        assertTrue(night.onLux(1f, 16_000))
    }

    @Test fun touchOrWakeExitsAndSuppressesReentry() {
        val night = NightModeController()
        night.onLux(0f, 0)
        assertTrue(night.onLux(0f, 10_000))
        assertTrue(night.exitForInteraction(11_000))
        assertFalse(night.active)
        // Still dark, but suppressed for a minute after the interaction.
        assertFalse(night.onLux(0f, 20_000))
        assertFalse(night.onLux(0f, 71_000))
        assertFalse(night.onLux(0f, 80_999))
        assertTrue(night.onLux(0f, 81_000))
    }
}

class MicWatchdogTest {
    @Test fun rearmBudgetWithBackoff() {
        val policy = RearmPolicy()
        assertEquals(2_000L, policy.tryAcquire(0))
        assertEquals(8_000L, policy.tryAcquire(10_000))
        assertEquals(30_000L, policy.tryAcquire(20_000))
        assertNull(policy.tryAcquire(30_000))
        // Budget refills after the window passes.
        assertEquals(2_000L, policy.tryAcquire(10 * 60_000L + 20_001))
    }

    @Test fun sustainedHealthClearsAttempts() {
        val policy = RearmPolicy()
        policy.tryAcquire(0)
        policy.tryAcquire(1_000)
        policy.onHealthyFrame(2_000)
        policy.onHealthyFrame(30_000)
        assertEquals(2, policy.attemptCount)
        policy.onHealthyFrame(62_000)
        assertEquals(0, policy.attemptCount)
    }

    @Test fun digitalSilenceAndPeak() {
        assertTrue(isDigitalSilence(ByteArray(960)))
        assertFalse(isDigitalSilence(byteArrayOf(0, 0, 1, 0)))
        // Little-endian 1000 = 0x03E8, -2000 = 0xF830.
        assertEquals(2000, pcmPeak(byteArrayOf(0xE8.toByte(), 0x03, 0x30, 0xF8.toByte())))
        assertEquals(0, pcmPeak(ByteArray(0)))
    }
}

class DeviceGuideSizeTest {
    @org.junit.Test fun guideFitsDeviceDescriptionLimit() {
        // DeviceDescription limit is 4096 bytes total; keep guide well under
        // it so command descriptions also fit (1.0.0 broke registration).
        val bytes = deviceGuideText("Ola, sou a Echo Muse.").toByteArray(Charsets.UTF_8).size
        org.junit.Assert.assertTrue("guide $bytes bytes", bytes < 2600)
    }
}
