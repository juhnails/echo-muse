package jp.nuits.echomuse.service

import android.content.Context
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.zip.ZipInputStream
import java.util.concurrent.atomic.AtomicLong

internal object WakeStats {
    val offered = AtomicLong()
    private var remaining = 0
    private var count = 0
    private var power = 0.0
    private var max = 0
    private val levels = mutableListOf<String>()
    @Synchronized fun startMeter() {
        remaining = 30
        count = 0
        max = 0
        power = 0.0
        levels.clear()
    }
    @Synchronized fun report() = "MicLevels " + levels.joinToString(" ")
    @Synchronized fun meter(pcm: ByteArray) {
        if (remaining == 0) return
        val samples = java.nio.ByteBuffer.wrap(pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        while (samples.hasRemaining()) {
            val value = samples.get().toInt()
            max = maxOf(max, kotlin.math.abs(value))
            power += value.toDouble() * value
            count++
        }
        if (count >= 24000) {
            val db = (10 * kotlin.math.log10((power/count).coerceAtLeast(1.0)/1073741824.0)).toInt()
            levels.add("$db/$max")
            remaining--
            count = 0
            power = 0.0
            max = 0
        }
    }
    val decoded = AtomicLong()
    val dropped = AtomicLong()
    val segments = AtomicLong()
    val matches = AtomicLong()
    val hits = AtomicLong()
    val peak = AtomicLong()
    @Volatile var self = "pending"
    @Volatile var call = "none"
    fun snapshot() = "WakeStats offered=$offered decoded=$decoded dropped=$dropped segments=$segments matches=$matches hits=$hits peak=$peak self=$self call=$call"
}

private fun matchesTarget(text: String, target: String): Boolean = when (target) {
    "eco" -> text == "eco" || text == "echo" || text == "ei eco" || text == "olá eco"
    "muse" -> text == "muse"
    // "Alexa" is not in the PT vocabulary; the model hears it as "alex"
    // (sometimes "alan alex"). Accept those spellings for the alexa target.
    "alexa" -> text == "alexa" || text == "alex" || text == "alan alex"
    else -> false
}

internal fun acceptsLocal(json: String, target: String): Boolean {
    val data = JSONObject(json)
    val text = data.optString("text")
    if (!matchesTarget(text, target)) return false
    val words = data.optJSONArray("result") ?: return false
    val expected = text.split(' ')
    if (words.length() != expected.size) return false
    return expected.indices.all { i ->
        val word = words.getJSONObject(i)
        val duration = word.optDouble("end") - word.optDouble("start")
        word.optString("word") == expected[i] && word.optDouble("conf") >= 0.70 &&
            duration in 0.15..1.8
    }
}

internal class StablePartial {
    private var previous = ""
    fun reset() { previous = "" }
    fun accept(text: String, target: String): Boolean {
        val matched = matchesTarget(text, target)
        val stable = matched && previous == text
        previous = if (matched) text else ""
        return stable
    }
}

// Never block the microphone thread on decoding. Discard stale decisions across
// tests, calls, microphone mute and changes to the selected keyword.
internal class LocalWake(private val context: Context, scope: CoroutineScope) {
    private data class Frame(val epoch: Long, val target: String, val data: ShortArray)
    private val frames = Channel<Frame>(32)
    private val hit = AtomicLong(-1)
    private var epoch = 0L
    private var listening = false
    @Volatile var failed = false
        private set
    @Volatile var ready = false
        private set

    private val worker = scope.launch(Dispatchers.IO) {
        try {
            Model(unpack(context).absolutePath).use { model ->
                val words = "eco muse echo ei olá alexa alex alan erro é eu o ele aqui oi quero que esse e um você como me muito tudo bem café isso hoje tempo está vai sim não pensar agora casa então para por bom dia gente parece sabe chegar será consegue música televisão luz dá uma dois se faz falar sou mais pode até com tá era tem ela quando qual já [unk]"
                Recognizer(model, 16000f, org.json.JSONArray(words.split(" ")).toString()).use { rec ->
                    rec.setWords(true)
                    // Optional local fixture, never connected to the call handler.
                    val fixture = File(context.cacheDir, "eco-reference.pcm")
                    if (fixture.isFile && fixture.length() in 1..240000) {
                        var passed = false
                        fixture.inputStream().use { stream ->
                            val chunk = ByteArray(1920)
                            val samples = ShortArray(960)
                            val filter = Downsample24To16()
                            while (true) {
                                val n = stream.read(chunk)
                                if (n <= 0) break
                                java.nio.ByteBuffer.wrap(chunk).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                                    .asShortBuffer().get(samples, 0, n / 2)
                                val pcm = filter.process(samples, n / 2)
                                if (rec.acceptWaveForm(pcm, pcm.size) && acceptsLocal(rec.result, "eco")) passed = true
                            }
                        }
                        rec.reset()
                        WakeStats.self = if (passed) "ok" else "failed"
                        fixture.delete()
                    }
                    ready = true
                    Log.i("EcoLocal", "Modelo pt pronto")
                    var last = -1L
                    val filter = Downsample24To16()
                    val partial = StablePartial()
                    for (frame in frames) {
                        if (frame.epoch != last) {
                            rec.reset()
                            filter.reset()
                            partial.reset()
                            last = frame.epoch
                        }
                        WakeStats.decoded.incrementAndGet()
                        val pcm = filter.process(frame.data)
                        val accepted = if (rec.acceptWaveForm(pcm, pcm.size)) {
                            partial.reset()
                            val json = rec.result
                            val text = JSONObject(json).optString("text")
                            if (text.isNotBlank()) WakeStats.segments.incrementAndGet()
                            if (matchesTarget(text, frame.target)) WakeStats.matches.incrementAndGet()
                            acceptsLocal(json, frame.target)
                        } else {
                            val text = JSONObject(rec.partialResult).optString("partial")
                            partial.accept(text, frame.target)
                        }
                        if (accepted) {
                            WakeStats.hits.incrementAndGet()
                            hit.set(last)
                            partial.reset()
                            rec.reset()
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            failed = true
            Log.e("EcoLocal", "Falha no detector: " + e.javaClass.simpleName)
        } finally { ready = false }
    }

    fun reset() { epoch++; listening = false }
    fun pause() { if (listening) reset() }
    fun feed(input: ShortArray, length: Int, target: String): Boolean {
        if (!ready) return false
        listening = true
        WakeStats.offered.incrementAndGet()
        if (frames.trySend(Frame(epoch, target, input.copyOf(length))).isFailure) {
            WakeStats.dropped.incrementAndGet()
            reset()
            return false
        }
        return hit.getAndSet(-1) == epoch
    }
    fun close() { frames.cancel(); worker.cancel() }

    companion object {
        @Synchronized private fun unpack(ctx: Context): File {
            val dir = File(ctx.noBackupFilesDir, "vosk-model-small-pt-0.3")
            if (File(dir,".ok").exists()) return dir
            dir.mkdirs()
            ZipInputStream(ctx.assets.open("vosk-pt-0.3.zip").buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val path = File(dir,entry.name.substringAfter('/'))
                    require(path.canonicalPath.startsWith(dir.canonicalPath + File.separator))
                    path.parentFile!!.mkdirs()
                    path.outputStream().use { zip.copyTo(it) }
                }
            }
            File(dir,".ok").writeText("0.3")
            return dir
        }
    }
}

// Hold recent loud peaks to avoid amplifying pauses within an utterance.
internal class LocalInputGain {
    private var envelope = 0
    var factor = 1
        private set
    fun apply(samples: ShortArray, n: Int): Int {
        val peak = detectorLevel(samples, n, 1)
        envelope = maxOf(peak, envelope * 98 / 100)
        // The cronos microphone delivers peaks around 750/32768 even under
        // 1 m, so 16x still left speech near -9 dBFS. Allow up to 32x and
        // soft-compress above 24576 instead of hard-clipping loud peaks.
        // Noise floor: do not pump silence/room noise to full scale.
        factor = if (envelope < 150) minOf(4, (24576 / maxOf(1, envelope)).coerceIn(1,32))
            else (24576 / maxOf(1, envelope)).coerceIn(1,32)
        if (factor > 1) {
            for (i in 0 until n) {
                val v = samples[i].toInt() * factor
                val a = kotlin.math.abs(v)
                samples[i] = if (a <= 24576) v.toShort()
                    else (kotlin.math.sign(v.toDouble()) * (24576 + (a - 24576) / 4).coerceAtMost(32767)).toInt().toShort()
            }
        }
        return peak
    }
}
