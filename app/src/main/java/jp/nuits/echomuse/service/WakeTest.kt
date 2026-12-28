package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.RealtimeVoiceCall
import kotlin.math.abs

/** Thresholds use thousandths so that repeated +/- taps never drift. */
data class WakeTest(
    val threshold: Int,
    val gain: Int = 1,
    val word: String? = null,
    val running: Boolean = true,
    val detected: Boolean = false,
    val peakScore: Float = 0f,
    val peakMean: Float = 0f,
    val means: List<Float> = emptyList(),
    val failed: Boolean = false,
) {
    companion object {
        const val LOW = 260
        const val DEFAULT = 220
        const val HIGH = 130
        const val MIN_THRESHOLD = 5
        const val MAX_THRESHOLD = 300
    }
}

/** Audio-thread only. Keep one maximum per 40 ms frame, never the microphone PCM. */
internal class WakeMeasurement(val request: WakeTest) {
    private val means = mutableListOf<Float>()
    private var detected = false

    val frames: Int get() = means.size

    fun append(mean: Float, woke: Boolean): Boolean {
        means.add(mean)
        detected = detected || woke
        return means.size * RealtimeVoiceCall.FRAME_SAMPLES >= 10 * RealtimeVoiceCall.SAMPLE_RATE
    }

    fun result(peakScore: Float) = request.copy(
        running = false, detected = detected, peakScore = peakScore,
        peakMean = means.max(), means = means.toList(),
    )
}

internal fun EchoMuseUiState.finishWakeTest(request: WakeTest, result: WakeTest): EchoMuseUiState =
    if (wakeTuning && wakeTest === request) copy(wakeTest = result) else this

/** Peak of the frame; when gain != 1 also amplifies in place, clamped. */
internal fun detectorLevel(data: ShortArray, count: Int, gain: Int): Int {
    var peak = 0
    for (i in 0 until count) {
        val s = data[i].toInt()
        peak = maxOf(peak, abs(s))
        if (gain != 1) data[i] = (s * gain).coerceIn(-32768, 32767).toShort()
    }
    return peak
}

/** Suggested threshold from a guided 10 s test, or null when voice/noise overlap. */
internal fun WakeTest.suggestion(): Int? {
    if (running || failed || means.size != 250) return null
    val noise = means.take(50).max()
    val peaks = listOf(50, 117, 184, 250).zipWithNext { from, to ->
        means.subList(from, to).max()
    }
    val typical = peaks.sorted()[1]
    val cutoff = (750f * typical).toInt().coerceIn(5, WakeTest.MAX_THRESHOLD)
    return cutoff.takeIf { it > 2000f * noise && it < 1000f * typical }
}
