package jp.nuits.echomuse.service

/**
 * Automatic night mode from the ambient light sensor, with hysteresis:
 * enter after sustained darkness (<= 3 lux for 10 s), leave immediately when
 * light returns (>= 12 lux), on touch, or on wake. After a touch/wake exit,
 * re-entry is suppressed for a minute so the clock does not fight the user;
 * after that, sustained darkness can enter again.
 */
internal class NightModeController(
    private val enterLux: Float = 3f,
    private val exitLux: Float = 12f,
    private val enterAfterMs: Long = 10_000L,
    private val suppressAfterExitMs: Long = 60_000L,
) {
    var active: Boolean = false
        private set
    private var darkSinceMs: Long? = null
    private var suppressedUntilMs: Long = 0L

    /** Returns the (possibly changed) active state. */
    fun onLux(lux: Float, nowMs: Long): Boolean {
        if (active) {
            if (lux >= exitLux) {
                active = false
                darkSinceMs = null
            }
            return active
        }
        if (lux <= enterLux) {
            if (nowMs < suppressedUntilMs) {
                darkSinceMs = null
                return active
            }
            val since = darkSinceMs ?: nowMs.also { darkSinceMs = it }
            if (nowMs - since >= enterAfterMs) active = true
        } else {
            darkSinceMs = null
        }
        return active
    }

    /** Touch or wake word: leave night mode and do not re-enter right away. */
    fun exitForInteraction(nowMs: Long): Boolean {
        val was = active
        active = false
        darkSinceMs = null
        suppressedUntilMs = nowMs + suppressAfterExitMs
        return was
    }
}
