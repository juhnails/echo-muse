package jp.nuits.echomuse.service

/**
 * Manual ducking calculation. AudioFocus ducking is not enforced on
 * Android 11 and Spotify did not lower perceptibly in the physical test,
 * so the media stream volume is lowered directly while either side speaks.
 */
object Ducking {
    /** Duck to ~10% of current, at least 1 step if anything is playing. */
    fun duckedVolume(current: Int, musicActive: Boolean, percent: Int = 10): Int? {
        if (!musicActive || current <= 0) return null
        val p = percent.coerceIn(0, 90)
        return maxOf(if (p == 0) 0 else 1, (current * p + 50) / 100).coerceAtMost(current)
    }
}

/**
 * Speech-driven ducking policy (1.0): media lowers while Germano speaks AND
 * while Muse speaks, and restores between utterances instead of holding the
 * whole conversation ducked.
 *
 * Evidence is timestamp-based: the caller only reports speaking while there
 * is fresh evidence (recent microphone speech level / recent voice PCM), so
 * a stuck call phase cannot hold the volume down. The hold bridges short
 * pauses inside one utterance; after it expires the volume always restores
 * (watchdog), even if a speaking flag got stuck on.
 */
internal class SpeechDuckPolicy(
    private val holdMs: Long = 900L,
    private val maxDuckWithoutEvidenceMs: Long = 3_000L,
) {
    private var lastSpeechMs: Long? = null
    var ducked: Boolean = false
        private set

    fun update(nowMs: Long, userSpeaking: Boolean, museSpeaking: Boolean): Boolean {
        if (userSpeaking || museSpeaking) lastSpeechMs = nowMs
        val last = lastSpeechMs
        ducked = last != null &&
            nowMs - last < holdMs &&
            nowMs - last < maxDuckWithoutEvidenceMs
        return ducked
    }

    fun forceRestore() {
        lastSpeechMs = null
        ducked = false
    }
}

/** Packages whose playback is video: pause instead of ducking volume. */
internal fun isVideoPackage(packageName: String): Boolean {
    val pkg = packageName.lowercase()
    return listOf(
        "smarttube", "youtube", "twitch", "netflix", "primevideo",
        "disneyplus", "hbomax", "max.", "kodi", "vlc", "mxplayer",
        "plex", "globoplay", "paramountplus",
    ).any { it in pkg }
}

/**
 * Return-to-clock policy after a conversation: bring the clock back unless
 * the user asked for an app during the call or a paused video resumes
 * (their intent is that app/video, not the clock).
 */
internal object ReturnToClock {
    fun delayMs(appOpenedDuringCall: Boolean, videoResumed: Boolean, fromWake: Boolean): Long? = when {
        appOpenedDuringCall -> null
        videoResumed -> null
        fromWake -> 45_000L
        else -> 3_000L
    }
}
