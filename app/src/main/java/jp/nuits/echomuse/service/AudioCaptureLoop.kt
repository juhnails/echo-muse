package jp.nuits.echomuse.service

import java.nio.ByteBuffer
import java.nio.ByteOrder
import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import jp.nuits.muse.audio.AndroidMic24kCapture
import jp.nuits.muse.protocol.RealtimeVoiceCall
import jp.nuits.muse.wakeword.PreRollFrameBuffer
import jp.nuits.muse.wakeword.WakeWordBacklogException
import jp.nuits.muse.wakeword.WakeWordDetector
import java.util.concurrent.atomic.AtomicLong

/** Each detector reset also invalidates any detection still waiting to start a call. */
internal class WakeCallGuard {
    private val revision = AtomicLong()
    val generation get() = revision.get()
    fun reset() { revision.incrementAndGet() }

    // Both registration and the decision to hang up run under the service's call lock.
    private var wakeCall: Long? = null

    fun register(call: Long, detection: Long?, enabled: Boolean): Boolean {
        if (detection != null && (!enabled || detection != generation)) return false
        wakeCall = if (detection != null) call else null
        return true
    }

    fun disable(activeCall: Long): Long? {
        reset()
        return wakeCall?.takeIf { it == activeCall }
    }
}

internal class AudioCaptureLoop(
    private val scope: CoroutineScope,
    private val _state: MutableStateFlow<EchoMuseUiState>,
    private val preRollBuffer: PreRollFrameBuffer,
    private val wakeCalls: WakeCallGuard,
    private val context: () -> Context?,
    private val isCallActive: () -> Boolean,
    private val canListen: () -> Boolean,
    private val onWake: (Long) -> Unit,
    private val onOverflow: () -> Unit,
) {
    private var audioLoopJob: Job? = null

    fun ensureAudioLoop() {
        if (audioLoopJob?.isActive == true) return
        audioLoopJob = scope.launch {
            while (isActive) {
                if (!_state.value.hasMicPermission) {
                    _state.update { it.copy(wakeListeningActive = false) }
                    delay(2000L)
                    continue
                }
                if (!_state.value.wakeWordEnabled && !isCallActive()) {
                    delay(100L)
                    continue
                }
                var record: AndroidMic24kCapture? = null
                var detector: WakeWordDetector? = null
                var local: LocalWake? = null
                try {
                    detector = WakeWordDetector()
                    record = AndroidMic24kCapture()

                    val frameShorts = ShortArray(RealtimeVoiceCall.FRAME_SAMPLES)
                    val localGain = LocalInputGain()
                    var silentSamples = 0
                    val muteSamples = RealtimeVoiceCall.SAMPLE_RATE * 600 / 1000
                    var detectorGeneration = -1L
                    var measurement: WakeMeasurement? = null

                    while (isActive && _state.value.hasMicPermission &&
                        (_state.value.wakeWordEnabled || isCallActive())
                    ) {
                        val generation = wakeCalls.generation
                        val pcmBytes = record.nextFrame()
                        if (!isCallActive()) WakeStats.meter(pcmBytes)
                        val nowElapsed = SystemClock.elapsedRealtime()
                        silentSamples = if (pcmBytes.all { it == 0.toByte() }) {
                            (silentSamples + pcmBytes.size / 2).coerceAtMost(muteSamples)
                        } else 0
                        val hwMuted = silentSamples >= muteSamples

                        val callActive = isCallActive()
                        if (callActive) {
                            try {
                                preRollBuffer.pushFrame(pcmBytes, nowElapsed)
                            } catch (_: WakeWordBacklogException) {
                                onOverflow()
                                continue
                            }
                        }

                        val curState = _state.value
                        if (generation != wakeCalls.generation) continue
                        val request = curState.wakeTest?.takeIf { it.running }
                        val word = request?.word ?: curState.localWord

                        if (word.isNotEmpty() && local == null) {
                            local = context()?.let { LocalWake(it, scope) }
                        }
                        if (word.isEmpty() && !curState.wakeTuning && local != null) {
                            local.close()
                            local = null
                        }
                        val localReady = local?.ready == true
                        val localFailed = local?.failed == true
                        if (localReady != curState.localReady ||
                            localFailed != curState.localFailed
                        ) {
                            _state.update {
                                it.copy(localReady = localReady, localFailed = localFailed)
                            }
                        }

                        if (detectorGeneration != generation || measurement?.request !== request) {
                            detector.resetWithThreshold(
                                (request?.threshold ?: curState.wakeThreshold) / 1000f,
                            )
                            local?.reset()
                            detectorGeneration = generation
                            measurement = request?.let { WakeMeasurement(it) }
                        }

                        val inCooldown = nowElapsed < curState.postHangupGuardUntilElapsedMs
                        val shouldDetect = !curState.wakeTuning && !callActive && canListen() &&
                            !inCooldown &&
                            curState.wakeWordEnabled &&
                            curState.suspendedVmId == null &&
                            curState.isPaired &&
                            curState.effectiveStage == ScreenStage.STANDBY &&
                            !hwMuted

                        if ((word.isEmpty() || (!shouldDetect && measurement == null)) &&
                            local != null
                        ) {
                            local.pause()
                        }

                        var woke = false
                        if (shouldDetect || measurement != null) {
                            val readTotal = pcmBytes.size / 2
                            ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
                                .asShortBuffer().get(frameShorts, 0, readTotal)
                            val peak = if (word.isEmpty()) {
                                detectorLevel(
                                    frameShorts, readTotal,
                                    request?.gain ?: curState.wakeGain,
                                )
                            } else {
                                localGain.apply(frameShorts, readTotal)
                            }
                            if (word.isNotEmpty() && peak > WakeStats.peak.get()) {
                                WakeStats.peak.set(peak.toLong())
                            }
                            val hit = if (word.isEmpty()) {
                                detector.feed24k(frameShorts, readTotal)
                            } else {
                                local?.feed(frameShorts, readTotal, word) == true
                            }
                            val test = measurement
                            if (test != null) {
                                val result = when {
                                    hwMuted || callActive ->
                                        test.request.copy(running = false, failed = true)
                                    word.isNotEmpty() && localFailed ->
                                        test.request.copy(running = false, failed = true)
                                    word.isNotEmpty() && !localReady -> null
                                    test.append(
                                        if (word.isEmpty()) {
                                            detector.takePeakWindowMean()
                                        } else if (hit) 1f else 0f,
                                        hit,
                                    ) -> test.result(
                                        if (word.isEmpty()) detector.takePeakScore() else 0f,
                                    )
                                    else -> null
                                }
                                if (result == null && test.frames % 5 == 0) {
                                    _state.update { s ->
                                        if (s.wakeTest === test.request) {
                                            s.copy(tuneFrames = test.frames, tunePeak = peak)
                                        } else s
                                    }
                                }
                                if (result != null) {
                                    _state.update { it.finishWakeTest(test.request, result) }
                                }
                            } else {
                                woke = hit
                            }
                        }

                        val cur = _state.value
                        if (woke || cur.wakeListeningActive != shouldDetect || cur.hardwareMicMuted != hwMuted) {
                            val score = when {
                                !woke -> 0f
                                word.isEmpty() -> detector.takePeakScore()
                                else -> 1f
                            }
                            _state.update { s ->
                                s.copy(
                                    wakeListeningActive = shouldDetect,
                                    hardwareMicMuted = hwMuted,
                                    lastWakeScore = if (score > 0f) score else s.lastWakeScore,
                                )
                            }
                        }

                        if (woke && !isCallActive()) {
                            detector.reset()
                            onWake(generation)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("EchoMuse", "Audio capture loop restarting after error: ${e.message}")
                    _state.update { state ->
                        val test = state.wakeTest
                        state.copy(
                            wakeListeningActive = false,
                            wakeTest = if (test?.running == true) test.copy(running = false, failed = true) else test,
                        )
                    }
                    delay(1500L)
                } finally {
                    _state.update { it.copy(localReady = false, localFailed = false) }
                    try {
                        local?.close()
                    } catch (_: Exception) {
                    }
                    try {
                        record?.close()
                    } catch (_: Exception) {
                    }
                    try {
                        detector?.close()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }
}
