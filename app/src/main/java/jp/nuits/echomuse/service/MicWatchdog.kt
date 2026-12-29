package jp.nuits.echomuse.service

/**
 * Listening watchdog policy (1.0): a foreground service being alive does not
 * prove the microphone hears anything. The capture loop reports exact-zero
 * digital silence and stalled frames; this policy bounds re-arm attempts
 * with backoff so a dead microphone is retried a few times, then reported
 * honestly as unavailable instead of looping forever.
 */
internal class RearmPolicy(
    private val maxAttempts: Int = 3,
    private val windowMs: Long = 10 * 60_000L,
    private val backoffsMs: LongArray = longArrayOf(2_000L, 8_000L, 30_000L),
    private val healthyResetMs: Long = 60_000L,
) {
    private val attempts = ArrayDeque<Long>()
    private var healthySinceMs: Long? = null

    val attemptCount: Int get() = attempts.size

    /**
     * Ask permission to re-arm now. Returns the backoff delay to wait before
     * restarting capture, or null when the attempt budget is exhausted.
     */
    fun tryAcquire(nowMs: Long): Long? {
        prune(nowMs)
        if (attempts.size >= maxAttempts) return null
        attempts.addLast(nowMs)
        healthySinceMs = null
        return backoffsMs[minOf(attempts.size - 1, backoffsMs.size - 1)]
    }

    /** Call on every healthy (non-zero, on-time) frame while listening. */
    fun onHealthyFrame(nowMs: Long) {
        val since = healthySinceMs ?: nowMs.also { healthySinceMs = it }
        if (nowMs - since >= healthyResetMs) {
            attempts.clear()
        }
        prune(nowMs)
    }

    fun onUnhealthy() {
        healthySinceMs = null
    }

    private fun prune(nowMs: Long) {
        while (attempts.isNotEmpty() && nowMs - attempts.first() > windowMs) {
            attempts.removeFirst()
        }
    }
}

/** Exact digital silence: every sample zero (muted/dead HAL, not a quiet room). */
internal fun isDigitalSilence(pcm: ByteArray): Boolean = pcm.all { it == 0.toByte() }

/** Peak absolute sample of little-endian PCM16, for user-speech evidence. */
internal fun pcmPeak(pcm: ByteArray): Int {
    var peak = 0
    var i = 0
    while (i + 1 < pcm.size) {
        val v = (pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)
        val a = if (v < 0) -v else v
        if (a > peak) peak = a
        i += 2
    }
    return peak
}
