package jp.nuits.echomuse.service

import java.nio.ByteBuffer
import java.nio.ByteOrder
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
    private val context: () -> android.content.Context?,
    private val isCallActive: () -> Boolean,
    private val canListen: () -> Boolean,
    private val onWake: (Long) -> Unit,
    private val onUserSpeech: () -> Unit = {},
    private val onOverflow: () -> Unit,
) {
    private var audioLoopJob: Job? = null
    private val rearmPolicy = RearmPolicy()
    private var micRestarts = 0
    private val lastFrameAtMs = AtomicLong(0L)

    private fun setMicHealth(health: String) {
        if (_state.value.micHealth != health || _state.value.micRestarts != micRestarts) {
            _state.update { it.copy(micHealth = health, micRestarts = micRestarts) }
        }
    }

    fun ensureAudioLoop() {
        if (audioLoopJob?.isActive == true) return
        audioLoopJob = scope.launch {
            while (isActive) {
                if (!_state.value.hasMicPermission) {
                    _state.update { it.copy(wakeListeningActive = false) }
                    delay(2000L)
                    continue
                }
                var record: AndroidMic24kCapture? = null
                if (!_state.value.wakeWordEnabled && !isCallActive()) {
                    delay(100L)
                    continue
                }
                var local: LocalWake? = null
                var oww: OpenWakeWordDetector? = null
                var owwFailedOnce = false
                var detector: WakeWordDetector? = null
                var stallWatchdog: Job? = null
                try {
                    detector = WakeWordDetector()
                    val capture = AndroidMic24kCapture()
                    record = capture
                    lastFrameAtMs.set(SystemClock.elapsedRealtime())
                    // Vigia: frames parados = microfone morto mesmo com o
                    // servico vivo. Fechar a captura tenta desbloquear a
                    // leitura; o loop externo rearma com backoff limitado.
                    stallWatchdog = scope.launch {
                        while (isActive) {
                            delay(1_000L)
                            val last = lastFrameAtMs.get()
                            val now = SystemClock.elapsedRealtime()
                            if (last > 0 && now - last > 4_000L &&
                                (_state.value.wakeWordEnabled || isCallActive())
                            ) {
                                Log.w("EchoMuse", "Mic watchdog: frames stalled ${now - last}ms, rearming")
                                setMicHealth("restarting")
                                try {
                                    capture.close()
                                } catch (_: Exception) {
                                }
                                break
                            }
                        }
                    }

                    val localGain = LocalInputGain()
                    val uplinkGain = UplinkGain()
                    val frameShorts = ShortArray(RealtimeVoiceCall.FRAME_SAMPLES)
                    var silentSamples = 0
                    val muteSamples = RealtimeVoiceCall.SAMPLE_RATE * 600 / 1000
                    var zeroSinceMs: Long? = null
                    var zeroRearmTried = false
                    var detectorGeneration = -1L
                    var measurement: WakeMeasurement? = null

                    while (isActive && _state.value.hasMicPermission && (_state.value.wakeWordEnabled || isCallActive())) {
                        val generation = wakeCalls.generation
                        val pcmBytes = record.nextFrame()
                        val nowElapsed = SystemClock.elapsedRealtime()
                        lastFrameAtMs.set(nowElapsed)
                        if (!isCallActive()) WakeStats.meter(pcmBytes)
                        val digitalSilence = isDigitalSilence(pcmBytes)
                        silentSamples = if (digitalSilence) {
                            (silentSamples + pcmBytes.size / 2).coerceAtMost(muteSamples)
                        } else 0
                        val hwMuted = silentSamples >= muteSamples
                        if (digitalSilence) {
                            if (zeroSinceMs == null) zeroSinceMs = nowElapsed
                            rearmPolicy.onUnhealthy()
                        } else {
                            zeroSinceMs = null
                            zeroRearmTried = false
                            rearmPolicy.onHealthyFrame(nowElapsed)
                            if (_state.value.micHealth != "ok") setMicHealth("ok")
                        }

                        val callActive = isCallActive()
                        if (callActive) {
                            // User-speech evidence for ducking (raw peak;
                            // speech near the Echo peaks well above this).
                            if (pcmPeak(pcmBytes) >= 260) onUserSpeech()
                            try {
                                // Gained copy for the call: raw cronos audio is
                                // ~-34 dBFS and the cloud misses commands.
                                preRollBuffer.pushFrame(VoiceGain.apply(uplinkGain.apply(pcmBytes), _state.value.micGainPercent), nowElapsed)
                            } catch (_: WakeWordBacklogException) {
                                onOverflow()
                                continue
                            }
                        }

                        val curState = _state.value
                        if (generation != wakeCalls.generation) continue
                        val request = curState.wakeTest?.takeIf { it.running }
                        val word = request?.word ?: curState.localWord

                        // 1.0: "alexa" runs on openWakeWord as the primary
                        // engine; Vosk is only a technical fallback if the
                        // TFLite models/runtime fail. Eco/Muse stay on Vosk.
                        val useOww = word == "alexa"
                        if (useOww && oww == null && !owwFailedOnce) {
                            oww = context()?.let {
                                OpenWakeWordDetector(it, scope) { _state.value.owwThresholdMilli }
                            }
                        }
                        if (oww?.failed == true) {
                            Log.w("EchoMuse", "openWakeWord failed; Vosk fallback for alexa")
                            owwFailedOnce = true
                            oww?.close()
                            oww = null
                        }
                        val voskNeeded = word.isNotEmpty() && (!useOww || owwFailedOnce)
                        if (voskNeeded && local == null) {
                            local = context()?.let { LocalWake(it, scope) }
                        }
                        if (!voskNeeded && !curState.wakeTuning && local != null) {
                            local.close()
                            local = null
                        }
                        if (!useOww && !curState.wakeTuning && oww != null) {
                            oww.close()
                            oww = null
                        }
                        val engine = when {
                            word.isEmpty() -> "hey_muse"
                            useOww && !owwFailedOnce -> "openwakeword"
                            else -> "vosk"
                        }
                        val ready = if (engine == "openwakeword") oww?.ready == true
                            else local?.ready == true
                        val failed = if (engine == "openwakeword") false
                            else local?.failed == true
                        if (ready != curState.localReady || failed != curState.localFailed ||
                            engine != curState.wakeEngine
                        ) {
                            _state.update {
                                it.copy(localReady = ready, localFailed = failed, wakeEngine = engine)
                            }
                        }
                        if (detectorGeneration != generation || measurement?.request !== request) {
                            detector.resetWithThreshold((request?.threshold ?: curState.wakeThreshold) / 1000f)
                            local?.reset()
                            oww?.reset()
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

                        // Vigia: silencio digital prolongado em espera pode
                        // ser HAL morto (nao sala quieta, que tem ruido).
                        // Rearma poucas vezes com backoff; se persistir,
                        // assume mute de privacidade e mostra honesto.
                        val zeroForMs = zeroSinceMs?.let { nowElapsed - it } ?: 0L
                        if (!callActive && curState.wakeWordEnabled && !curState.wakeTuning &&
                            zeroForMs >= 6_000L && !zeroRearmTried
                        ) {
                            zeroRearmTried = true
                            val backoff = rearmPolicy.tryAcquire(nowElapsed)
                            if (backoff != null) {
                                micRestarts++
                                Log.w("EchoMuse", "Mic watchdog: digital silence ${zeroForMs}ms, rearming in ${backoff}ms")
                                setMicHealth("restarting")
                                delay(backoff)
                                break
                            } else {
                                Log.w("EchoMuse", "Mic watchdog: digital silence persists, rearm budget exhausted")
                                setMicHealth("muted")
                            }
                        }

                        var woke = false
                        if (!shouldDetect && measurement == null) {
                            local?.pause()
                            oww?.pause()
                        }
                        if (shouldDetect || measurement != null) {
                            val readTotal = pcmBytes.size / 2
                            ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
                                .asShortBuffer().get(frameShorts, 0, readTotal)
                            val micPct = curState.micGainPercent
                            if (micPct != 100) {
                                for (i in 0 until readTotal) {
                                    frameShorts[i] = UplinkGain.softLimit(frameShorts[i].toInt() * micPct / 100)
                                }
                            }
                            // Mesmo ganho/AGC de sempre, tambem no
                            // openWakeWord (pedido explicito do Germano).
                            val level = if (word.isEmpty()) detectorLevel(frameShorts, readTotal, request?.gain ?: curState.wakeGain)
                                else localGain.apply(frameShorts, readTotal)
                            if (word.isNotEmpty() && level > WakeStats.peak.get()) WakeStats.peak.set(level.toLong())
                            val hit = when {
                                word.isEmpty() -> detector.feed24k(frameShorts, readTotal)
                                engine == "openwakeword" -> oww?.feed(frameShorts, readTotal) == true
                                else -> local?.feed(frameShorts, readTotal, word) == true
                            }
                            val test = measurement
                            if (test != null) {
                                val result = when {
                                    hwMuted || callActive || (word.isNotEmpty() && failed) -> test.request.copy(running = false, failed = true)
                                    word.isNotEmpty() && !ready -> null
                                    test.append(if (word.isEmpty()) detector.takePeakWindowMean() else if (hit) 1f else 0f, hit) ->
                                        test.result(
                                            when {
                                                word.isEmpty() -> detector.takePeakScore()
                                                engine == "openwakeword" -> oww?.lastScore ?: 0f
                                                else -> 0f
                                            }
                                        )
                                    else -> null
                                }
                                if (result == null && test.frames % 5 == 0) {
                                    _state.update { if (it.wakeTest === test.request)
                                        it.copy(tuneFrames = test.frames, tunePeak = level) else it }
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
                            val score = if (!woke) 0f else when {
                                word.isEmpty() -> detector.takePeakScore()
                                engine == "openwakeword" -> oww?.lastScore ?: 1f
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
                    val backoff = rearmPolicy.tryAcquire(SystemClock.elapsedRealtime())
                    micRestarts++
                    if (backoff == null) {
                        // Orcamento de rearme esgotado: indicador honesto e
                        // retry raro, sem loop apertado.
                        setMicHealth("unavailable")
                        delay(60_000L)
                    } else {
                        setMicHealth("restarting")
                        delay(backoff)
                    }
                } finally {
                    stallWatchdog?.cancel()
                    local?.close()
                    oww?.close()
                    _state.update { it.copy(localReady = false, wakeListeningActive = false) }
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
