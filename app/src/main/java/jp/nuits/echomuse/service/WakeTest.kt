package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.RealtimeVoiceCall

/** Thresholds use thousandths so that repeated +/- taps never drift. */
data class WakeTest(
    val threshold: Int,
    val gain: Int = 1,
    val word: String = "",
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
    val frames get() = means.size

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


// The first two seconds establish a baseline. Require agreement in two of three trials.
internal fun WakeTest.suggestion(): Int? {
    if (running || failed || means.size != 250) return null
    val noise = means.take(50).max()
    val typical = listOf(50, 117, 184, 250).zipWithNext { a,b ->
        means.subList(a,b).max()
    }.sorted()[1]
    val cutoff = (typical * 750).toInt().coerceIn(5, 300)
    return cutoff.takeIf { it > noise * 2000 && it < typical * 1000 }
}

// PCM belongs to the detector only. Report the input peak before gain.
internal fun detectorLevel(data: ShortArray, count: Int, gain: Int): Int {
    var peak = 0
    for (i in 0 until count) {
        val v = data[i].toInt()
        peak = maxOf(peak, kotlin.math.abs(v))
        if (gain != 1) data[i] = (v * gain).coerceIn(-32768,32767).toShort()
    }
    return peak
}
