package jp.nuits.echomuse.service

/**
 * Hidden ADB-only controls (AdminCommandReceiver, DUMP permission = shell/root).
 * Not shown in UI; Muse adjusts capture/voice/ducking/volume remotely.
 * All values persisted and applied live via EchoMuseUiState.
 */
internal object HiddenControls {
    const val PREFS = "hidden_controls"
    const val KEY_MIC_PERCENT = "mic_gain_percent"
    const val KEY_DUCK_ENABLED = "duck_enabled"
    const val KEY_DUCK_PERCENT = "duck_percent"
    const val KEY_DUCK_VOICE_PERCENT = "duck_voice_percent"

    const val DEFAULT_MIC_PERCENT = 100
    const val MIN_MIC_PERCENT = 25
    const val MAX_MIC_PERCENT = 400
    const val DEFAULT_DUCK_PERCENT = 10
    const val MIN_DUCK_PERCENT = 0
    const val MAX_DUCK_PERCENT = 90
    const val DEFAULT_DUCK_VOICE_PERCENT = 100
    const val MAX_DUCK_VOICE_PERCENT = 400

    fun validMic(p: Int) = p in MIN_MIC_PERCENT..MAX_MIC_PERCENT
    fun validDuck(p: Int) = p in MIN_DUCK_PERCENT..MAX_DUCK_PERCENT
    fun validDuckVoice(p: Int) = p in 100..MAX_DUCK_VOICE_PERCENT
    fun validVoice(p: Int) = p in 0..VoiceGain.MAX_PERCENT
    fun validMedia(p: Int) = p in 0..100
}
