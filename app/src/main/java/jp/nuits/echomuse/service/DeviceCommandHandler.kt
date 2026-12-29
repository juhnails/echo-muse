package jp.nuits.echomuse.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import jp.nuits.echomuse.BuildConfig
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.GadgetStateStore
import org.json.JSONObject

internal class DeviceCommandHandler(
    private val _state: MutableStateFlow<EchoMuseUiState>,
    private val store: () -> GadgetStateStore?,
    private val appContext: () -> Context?,
    private val closeSoundPlayer: () -> Unit,
) {
    private fun GadgetStateStore.matchesPairing(owner: String) = loadPairing()?.pairingId == owner

    internal fun executeDeviceCommand(
        name: String,
        params: JSONObject,
        ownerKey: String? = null,
        onBeforeStateUpdateForTest: (() -> Unit)? = null,
    ): JSONObject {
        return when (name) {
            in MediaControls.descriptions -> {
                if (ownerKey == null || store()?.matchesPairing(ownerKey) != true) {
                    throw CommandFailure("unpaired", "unpaired")
                }
                val ctx = appContext() ?: throw CommandFailure("unavailable", "device unavailable")
                if (!MediaControls.hasAccess(ctx)) throw CommandPermissions.missingAccess()
                MediaControls.execute(ctx, name)
            }
            "voice.set_volume" -> {
                val value = (params.opt("percent") as? Number)?.toDouble()
                if (value == null || value !in 0.0..VoiceGain.MAX_PERCENT.toDouble() || value % 1.0 != 0.0) {
                    throw CommandFailure("invalid_params", "percent must be an integer from 0 to ${VoiceGain.MAX_PERCENT}")
                }
                if (ownerKey == null || store()?.matchesPairing(ownerKey) != true) {
                    throw CommandFailure("unpaired", "unpaired")
                }
                val ctx = appContext() ?: throw CommandFailure("unavailable", "device unavailable")
                ctx.getSharedPreferences(VoiceGain.PREFS, Context.MODE_PRIVATE)
                    .edit().putInt(VoiceGain.KEY_PERCENT, value.toInt()).apply()
                JSONObject().put("voice_percent", value.toInt())
            }
            "audio.set_volume", "display.set_brightness" -> {
                val value = (params.opt("percent") as? Number)?.toDouble()
                if (value == null || value !in 0.0..100.0 || value % 1.0 != 0.0) {
                    throw CommandFailure("invalid_params", "percent must be an integer from 0 to 100")
                }
                if (ownerKey == null || store()?.matchesPairing(ownerKey) != true) {
                    throw CommandFailure("unpaired", "unpaired")
                }
                val ctx = appContext() ?: throw CommandFailure("unavailable", "device unavailable")
                val payload = JSONObject()
                if (name == "audio.set_volume") {
                    val audio = ctx.getSystemService(AudioManager::class.java)
                        ?: throw CommandFailure("unavailable", "audio unavailable")
                    if (audio.isVolumeFixed) throw CommandFailure("unsupported", "volume is fixed")
                    val stream = AudioManager.STREAM_MUSIC
                    val max = audio.getStreamMaxVolume(stream)
                    audio.setStreamVolume(stream, EchoMuseRuntime.levelForPercent(value.toInt(), max), 0)
                    val actual = audio.getStreamVolume(stream)
                    if (actual == 0) closeSoundPlayer()
                    payload.put("percent", (actual * 100.0 / max).roundToInt())
                        .put("level", actual).put("max_level", max)
                } else {
                    if (!Settings.System.canWrite(ctx)) {
                        throw CommandPermissions.missingAccess()
                    }
                    val resolver = ctx.contentResolver
                    val level = EchoMuseRuntime.levelForPercent(value.toInt(), 255).coerceAtLeast(1)
                    if (!Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, level) ||
                        !Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                    ) throw CommandFailure("failed", "could not set manual brightness")
                    payload.put("percent", value.toInt()).put("level", level)
                        .put("night_dim_enabled", _state.value.nightDimEnabled)
                }
                payload
            }
            "echomuse.health" -> {
                val rt = Runtime.getRuntime()
                val s = _state.value
                JSONObject()
                    .put("sdk_version", BuildConfig.MUSE_GADGET_SDK_VERSION)
                    .put("uptime_seconds", SystemClock.elapsedRealtime() / 1000L)
                    .put("jvm_used_mb", (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024))
                    .put("wake_word_enabled", s.wakeWordEnabled)
                    .put("wake_listening_active", s.wakeListeningActive)
                    .put("hardware_mic_muted", s.hardwareMicMuted)
                    .put("version", BuildConfig.VERSION_NAME)
                    .put("wake_engine", s.wakeEngine)
                    .put("wake_ready", s.localReady)
                    .put("oww_threshold_milli", s.owwThresholdMilli)
                    .put("last_wake_score", s.lastWakeScore.toDouble())
                    .put("mic_health", s.micHealth)
                    .put("mic_restarts", s.micRestarts)
                    .put("night_auto", s.nightAutoActive)
                    .put("night_dim", s.nightDimEnabled)
            }
            "display.card" -> {
                val st = store()
                if (ownerKey != null && st != null && !st.matchesPairing(ownerKey)) {
                    throw CommandFailure("unpaired", "unpaired")
                }
                val text = sanitizeDisplayText(params.optString("text", "")).trim().take(200)
                onBeforeStateUpdateForTest?.invoke()
                var accepted = true
                _state.update { prev ->
                    val ownerValid = ownerKey == null ||
                        ((st == null || st.matchesPairing(ownerKey)) &&
                            (prev.pairedOwnerKey == ownerKey || (st == null && prev.pairedOwnerKey.isEmpty())))
                    if (!ownerValid) {
                        accepted = false
                        prev
                    } else {
                        prev.copy(pinnedNotice = text)
                    }
                }
                if (!accepted) {
                    throw CommandFailure("unpaired", "unpaired")
                } else {
                    JSONObject().put("pinned", text)
                }
            }
            "home.status", "home.command" -> {
                if (ownerKey == null || store()?.matchesPairing(ownerKey) != true) {
                    throw CommandFailure("unpaired", "unpaired")
                }
                val ctx = appContext() ?: throw CommandFailure("unavailable", "device unavailable")
                if (name == "home.status") {
                    HomePanel.status(ctx)
                } else {
                    val action = params.optString("action", "")
                    if (HomePanel.normalizeAction(action) == null) {
                        throw CommandFailure("invalid_params", "action must match /device/on or /device/off; call home.status for the live catalog")
                    }
                    HomePanel.command(ctx, action)
                }
            }
            "panel.open", "panel.close" -> {
                if (ownerKey == null || store()?.matchesPairing(ownerKey) != true) {
                    throw CommandFailure("unpaired", "unpaired")
                }
                val ctx = appContext() ?: throw CommandFailure("unavailable", "device unavailable")
                if (name == "panel.open") {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("echomuse://panel"))
                        .setPackage(ctx.packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(intent)
                    JSONObject().put("opened", true).put("route", "echomuse://panel")
                        .put("configured", HomePanel.panelUrl(ctx) != null)
                } else {
                    val intent = Intent(ctx, jp.nuits.echomuse.ui.MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    ctx.startActivity(intent)
                    JSONObject().put("closed", true).put("route", "home")
                }
            }
            "apps.list", "apps.open", "apps.home" -> {
                if (ownerKey == null || store()?.matchesPairing(ownerKey) != true) {
                    throw CommandFailure("unpaired", "unpaired")
                }
                val ctx = appContext() ?: throw CommandFailure("unavailable", "device unavailable")
                when (name) {
                    "apps.list" -> AppLauncher.list(ctx)
                    "apps.home" -> AppLauncher.home(ctx)
                    else -> {
                        val app = params.optString("app", "").trim()
                        if (app.isEmpty()) {
                            throw CommandFailure("invalid_params", "app must be an installed app name or package; call apps.list")
                        }
                        AppLauncher.open(ctx, app)
                    }
                }
            }
            else -> throw CommandFailure("unsupported", "unknown command: $name")
        }
    }
}
