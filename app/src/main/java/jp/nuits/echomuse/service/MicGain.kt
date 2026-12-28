package jp.nuits.echomuse.service

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sign

// The cronos microphone delivers speech peaks around 637/32768 (~-34 dBFS)
// even under 1 m. The wake detector already had AGC, but the call uplink
// went out raw, so the cloud often could not hear the command after waking.
// UplinkGain applies a base gain plus slow AGC with a noise floor and a
// soft limiter, so quiet speech arrives at a usable level without pumping
// silence or hard-clipping loud peaks.
internal class UplinkGain(
    private val baseFactor: Int = 4,          // ~+12 dB, Kiosk Satellite reference
    private val maxFactor: Int = 16,
    private val targetPeak: Int = 16384,      // -6 dBFS
    private val noiseFloorPeak: Int = 120,    // below this, base gain only
) {
    private var envelope = 0
    var factor = baseFactor
        private set

    fun reset() {
        envelope = 0
        factor = baseFactor
    }

    /** Returns a gained copy; the input frame is left untouched. */
    fun apply(pcm: ByteArray): ByteArray {
        val n = pcm.size / 2
        if (n == 0) return pcm
        val samples = ShortArray(n)
        ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
        var peak = 0
        for (s in samples) peak = maxOf(peak, abs(s.toInt()))
        envelope = maxOf(peak, envelope * 97 / 100)
        factor = if (envelope < noiseFloorPeak) baseFactor
            else (targetPeak / maxOf(1, envelope)).coerceIn(baseFactor, maxFactor)
        val out = ByteArray(pcm.size)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        for (i in 0 until n) buf.put(i, softLimit(samples[i].toInt() * factor))
        if (pcm.size % 2 == 1) out[out.size - 1] = pcm[pcm.size - 1]
        return out
    }

    companion object {
        fun softLimit(v: Int): Short {
            val a = abs(v)
            if (a <= 24576) return v.toShort()
            val limited = 24576 + (a - 24576) / 4
            return (sign(v.toDouble()) * minOf(limited, 32767)).toInt().toShort()
        }
    }
}

// Digital gain for Muse's own voice, separate from media volume: music can
// stay low while Muse speaks louder. Percent 100 = unchanged.
internal object VoiceGain {
    const val PREFS = "voice"
    const val KEY_PERCENT = "gain_percent"
    const val DEFAULT_PERCENT = 150
    const val MAX_PERCENT = 300

    fun apply(pcm: ByteArray, percent: Int): ByteArray {
        if (percent == 100) return pcm
        val n = pcm.size / 2
        if (n == 0) return pcm
        val samples = ShortArray(n)
        ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
        val out = ByteArray(pcm.size)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        for (i in 0 until n) {
            buf.put(i, UplinkGain.softLimit(samples[i].toInt() * percent / 100))
        }
        if (pcm.size % 2 == 1) out[out.size - 1] = pcm[pcm.size - 1]
        return out
    }
}
