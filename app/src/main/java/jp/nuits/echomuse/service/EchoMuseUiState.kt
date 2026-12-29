package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.AvatarAssets

enum class ScreenStage {
    SETUP,
    STANDBY,
    CALL,
}

enum class CallPhase {
    IDLE,
    CONNECTING,
    WAKING_VM,
    LISTENING,
    THINKING,
    SPEAKING,
}

enum class ErrorSeverity {
    NONE,
    NETWORK_WARNING,
    AUTH_REQUIRED,
}

data class EchoMuseUiState(
    val initialized: Boolean = false,
    val hasMicPermission: Boolean = false,
    val bleName: String = "MuseGadget------",
    val nodeId: String = "gadget-------",
    val hasSdkToken: Boolean = false,
    val sdkTokenFingerprint: String = "Not set",
    val sdkTokenMasked: String = "",
    val isPaired: Boolean = false,
    val needsPairingRepair: Boolean = false,
    val pairedOwnerKey: String = "",
    val chats: ChatTargets? = ChatTargets(),
    val activeChatName: String = "",
    val pairedUsername: String = "",
    val museName: String = "Muse",
    val linkConnected: Boolean = false,
    val suspendedVmId: String? = null,
    val linkStatusText: String = "Unpaired",
    val pairingWindowOpen: Boolean = false,
    val pairingRemainingSec: Int = 0,
    val pairingStatusText: String = "",
    val wakeWordEnabled: Boolean = true,
    val wakeThreshold: Int = WakeTest.DEFAULT,
    val localWord: String = "",
    val localReady: Boolean = false,
    val localFailed: Boolean = false,
    val wakeGain: Int = 1,
    val tuneFrames: Int = 0,
    val tunePeak: Int = 0,
    val wakeTuning: Boolean = false,
    val wakeTest: WakeTest? = null,
    val wakeListeningActive: Boolean = false,
    val hardwareMicMuted: Boolean = false,
    val micRms: Int = 0,
    val lastWakeScore: Float = 0f,
    val callPhase: CallPhase = CallPhase.IDLE,
    val transcriptText: String = "",
    val hangupSeconds: Int = 0,
    val pinnedNotice: String = "",
    val nightDimEnabled: Boolean = false,
    /** Automatic night mode from the light sensor (1.0). */
    val nightAutoActive: Boolean = false,
    /** ok | muted | restarting | unavailable — honest listening health. */
    val micHealth: String = "ok",
    val micRestarts: Int = 0,
    /** Active wake engine: openwakeword | vosk | hey_muse. */
    val wakeEngine: String = "hey_muse",
    /** openWakeWord alexa threshold x1000 (default 500 = 0.5). */
    val owwThresholdMilli: Int = OwwPipeline.DEFAULT_THRESHOLD_MILLI,
    /** Hidden ADB controls (not in UI). */
    val micGainPercent: Int = HiddenControls.DEFAULT_MIC_PERCENT,
    val duckEnabled: Boolean = true,
    val duckPercent: Int = HiddenControls.DEFAULT_DUCK_PERCENT,
    val duckVoicePercent: Int = HiddenControls.DEFAULT_DUCK_VOICE_PERCENT,
    val videoCallEnabled: Boolean = false,
    val avatarAssets: AvatarAssets = AvatarAssets(),
    val liveVideoActive: Boolean = false,
    val liveVideoWidth: Int = 0,
    val liveVideoHeight: Int = 0,
    val videoTransport: String = "",
    val errorSeverity: ErrorSeverity = ErrorSeverity.NONE,
    val errorMessage: String = "",
    val setupOverrideStep: Int? = null,
    val postHangupGuardUntilElapsedMs: Long = 0L,
) {
    internal fun observeVm(owner: String, vmId: String, suspended: Boolean): EchoMuseUiState {
        if (!isPaired || pairedOwnerKey != owner || linkConnected) return this
        // Keep the notice until the control link registers, even if the VM is already starting.
        if (suspendedVmId == vmId) return this
        if (!suspended) return copy(suspendedVmId = null)
        return copy(suspendedVmId = vmId, errorSeverity = ErrorSeverity.NONE, errorMessage = "")
    }

    val effectiveStage: ScreenStage
        get() = when {
            callPhase != CallPhase.IDLE -> ScreenStage.CALL
            setupOverrideStep != null -> ScreenStage.SETUP
            !hasSdkToken || !isPaired -> ScreenStage.SETUP
            else -> ScreenStage.STANDBY
        }

    val effectiveNight: Boolean
        get() = nightDimEnabled || nightAutoActive

    val effectiveSetupStep: Int
        get() = setupOverrideStep ?: if (!hasSdkToken) 1 else if (!isPaired) 2 else 3
}
