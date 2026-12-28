package jp.nuits.echomuse.service

import android.content.Context
import android.util.Log
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer

/**
 * Local wake-word detector ("eco"/"muse") reconstructed from the installed
 * 0.3.2 build, with the 2026-12-28 detection fix:
 * - audio is downsampled 24 kHz -> 16 kHz (the rate the Vosk PT model was
 *   trained at) instead of feeding 24 kHz frames to a 24 kHz recognizer;
 * - acceptance no longer requires a single word at >= 0.90 confidence:
 *   0.70 per word, "ei eco"/"olá eco" phrases, wider duration window;
 * - a stable partial result matching the target also wakes, so the word
 *   does not need to wait for end-of-speech segmentation.
 */
internal class LocalWake(
    private val context: Context,
    scope: CoroutineScope,
) {
    private data class Frame(val epoch: Long, val target: String, val data: ShortArray)

    private val frames = Channel<Frame>(32)
    private val hit = AtomicLong(-1L)
    private var epoch = 0L
    private var listening = false

    @Volatile
    var failed = false
        private set

    @Volatile
    var ready = false
        private set

    private val worker: Job = scope.launch(Dispatchers.IO) { runWorker() }

    fun reset() {
        epoch++
        listening = false
    }

    fun pause() {
        if (listening) reset()
    }

    /** Returns true when a hit for the current epoch was registered. */
    fun feed(input: ShortArray, length: Int, target: String): Boolean {
        if (!ready) return false
        listening = true
        WakeStats.offered.incrementAndGet()
        val frame = Frame(epoch, target, input.copyOf(length))
        if (frames.trySend(frame).isFailure) {
            WakeStats.dropped.incrementAndGet()
            reset()
            return false
        }
        return hit.getAndSet(-1L) == epoch
    }

    fun close() {
        frames.cancel()
        worker.cancel()
    }

    private suspend fun runWorker() {
        try {
            Model(unpack(context).absolutePath).use { model ->
                Recognizer(model, SAMPLE_RATE.toFloat(), GRAMMAR).use { rec ->
                    rec.setWords(true)
                    selfTest(rec)
                    ready = true
                    Log.i(TAG, "Modelo pt pronto")
                    val downsampler = Downsampler24To16()
                    var currentEpoch = -1L
                    var lastPartial = ""
                    var partialStreak = 0
                    for (frame in frames) {
                        if (frame.epoch != currentEpoch) {
                            rec.reset()
                            downsampler.reset()
                            currentEpoch = frame.epoch
                            lastPartial = ""
                            partialStreak = 0
                        }
                        WakeStats.decoded.incrementAndGet()
                        val pcm16 = downsampler.process(frame.data)
                        if (rec.acceptWaveForm(pcm16, pcm16.size)) {
                            lastPartial = ""
                            partialStreak = 0
                            val result = rec.result
                            val text = JSONObject(result).optString("text")
                            if (text.isNotBlank()) WakeStats.segments.incrementAndGet()
                            if (text == frame.target ||
                                (text == "echo" && frame.target == "eco")
                            ) {
                                WakeStats.matches.incrementAndGet()
                            }
                            if (acceptsLocal(result, frame.target)) {
                                WakeStats.hits.incrementAndGet()
                                hit.set(currentEpoch)
                            }
                        } else {
                            val partial = JSONObject(rec.partialResult).optString("partial")
                            if (partial.isNotEmpty() && partial == lastPartial) {
                                partialStreak++
                            } else {
                                lastPartial = partial
                                partialStreak = if (partial.isEmpty()) 0 else 1
                            }
                            if (partialStreak >= PARTIAL_STREAK &&
                                acceptsPartial(partial, frame.target)
                            ) {
                                WakeStats.hits.incrementAndGet()
                                hit.set(currentEpoch)
                                rec.reset()
                                downsampler.reset()
                                lastPartial = ""
                                partialStreak = 0
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            failed = true
            Log.e(TAG, "Falha no detector: ${e.javaClass.simpleName}")
        } finally {
            ready = false
        }
    }

    /** Optional reference recording dropped in cacheDir by diagnostics. */
    private fun selfTest(rec: Recognizer) {
        val file = File(context.cacheDir, "eco-reference.pcm")
        if (!file.isFile) return
        val length = file.length()
        if (length !in 1 until 240_001) return
        var ok = false
        val downsampler = Downsampler24To16()
        FileInputStream(file).use { input ->
            val bytes = ByteArray(1920)
            val shorts = ShortArray(960)
            while (true) {
                val read = input.read(bytes)
                if (read <= 0) break
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                    .asShortBuffer().get(shorts, 0, read / 2)
                val pcm16 = downsampler.process(shorts.copyOf(read / 2))
                if (rec.acceptWaveForm(pcm16, pcm16.size) &&
                    acceptsLocal(rec.result, "eco")
                ) {
                    ok = true
                }
            }
        }
        rec.reset()
        WakeStats.self = if (ok) "ok" else "failed"
        file.delete()
    }

    companion object {
        private const val TAG = "EcoLocal"
        private const val SAMPLE_RATE = 16_000
        private const val PARTIAL_STREAK = 2

        private val GRAMMAR: String = JSONArray(
            (
                "eco muse echo ei olá erro é eu o ele aqui oi quero que esse e um você " +
                    "como me muito tudo bem café isso hoje tempo está vai sim não pensar " +
                    "agora casa então para por bom dia gente parece sabe chegar será " +
                    "consegue música televisão luz dá uma dois se faz falar sou mais " +
                    "pode até com tá era tem ela quando qual já [unk]"
                ).split(" "),
        ).toString()

        @Synchronized
        private fun unpack(ctx: Context): File {
            val dir = File(ctx.noBackupFilesDir, "vosk-model-small-pt-0.3")
            if (File(dir, ".ok").exists()) return dir
            dir.mkdirs()
            ZipInputStream(BufferedInputStream(ctx.assets.open("vosk-pt-0.3.zip"))).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val file = File(dir, entry.name.substringAfter('/'))
                    require(
                        file.canonicalPath.startsWith(dir.canonicalPath + File.separator),
                    )
                    file.parentFile?.mkdirs()
                    FileOutputStream(file).use { zip.copyTo(it) }
                }
            }
            File(dir, ".ok").writeText("0.3")
            return dir
        }
    }
}

/** Envelope AGC from the 0.3.2 build: target peak 24576, factor up to 16x. */
internal class LocalInputGain {
    private var envelope = 0
    var factor = 1
        private set

    fun apply(samples: ShortArray, n: Int): Int {
        val peak = detectorLevel(samples, n, 1)
        envelope = maxOf(peak, envelope * 98 / 100)
        factor = (24576 / maxOf(1, envelope)).coerceIn(1, 16)
        if (factor > 1) detectorLevel(samples, n, factor)
        return peak
    }
}

internal object WakeStats {
    val offered = AtomicLong()
    val decoded = AtomicLong()
    val dropped = AtomicLong()
    val segments = AtomicLong()
    val matches = AtomicLong()
    val hits = AtomicLong()
    val peak = AtomicLong()

    @Volatile
    var self = "pending"

    @Volatile
    var call = "none"

    private var remaining = 0
    private var count = 0
    private var max = 0
    private var power = 0.0
    private val levels = mutableListOf<String>()

    @Synchronized
    fun startMeter() {
        remaining = 30
        count = 0
        max = 0
        power = 0.0
        levels.clear()
    }

    @Synchronized
    fun report(): String = "MicLevels " + levels.joinToString(" ")

    @Synchronized
    fun meter(pcm: ByteArray) {
        if (remaining == 0) return
        val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        while (samples.hasRemaining()) {
            val value = samples.get().toInt()
            max = maxOf(max, kotlin.math.abs(value))
            power += value.toDouble() * value
            count++
        }
        if (count >= 24000) {
            val db = (10.0 * kotlin.math.log10(maxOf(power / count, 1.0) / 1073741824.0)).toInt()
            levels.add("$db/$max")
            remaining--
            count = 0
            power = 0.0
            max = 0
        }
    }

    fun snapshot(): String =
        "WakeStats offered=$offered decoded=$decoded dropped=$dropped " +
            "segments=$segments matches=$matches hits=$hits peak=$peak " +
            "self=$self call=$call"
}

/**
 * 24 kHz -> 16 kHz resampler (ratio 2/3) with a windowed-sinc low-pass
 * (cutoff ~7.2 kHz) evaluated polyphase-style, keeping state across frames.
 */
internal class Downsampler24To16 {
    private val history = FloatArray(HISTORY)
    private var filled = 0
    private var phase = 0 // next output sample position numerator, in thirds

    fun reset() {
        history.fill(0f)
        filled = 0
        phase = 0
    }

    fun process(input: ShortArray): ShortArray {
        // Append input to history, keeping the tail needed by the filter.
        val total = filled + input.size
        val buf = FloatArray(total)
        history.copyInto(buf, 0, 0, filled)
        for (i in input.indices) buf[filled + i] = input[i].toFloat()

        // Output sample k sits at input position phase/2 + k*3/2 within the
        // stream of not-yet-consumed samples starting at index 0 of buf,
        // offset by the filter half-length so the kernel is centered.
        val out = ArrayList<Short>(input.size * 2 / 3 + 2)
        var pos2 = phase // position * 2
        while (true) {
            val center = pos2 / 2
            if (center + HALF >= total) break
            val frac = if (pos2 % 2 == 0) 0 else 1 // 0 or 0.5 sample offset
            val kernel = if (frac == 0) KERNEL_EVEN else KERNEL_ODD
            var acc = 0f
            val base = center - HALF
            for (j in kernel.indices) {
                val idx = base + j
                if (idx in 0 until total) acc += buf[idx] * kernel[j]
            }
            out.add(acc.toInt().coerceIn(-32768, 32767).toShort())
            pos2 += 3
        }
        // Consume input up to the last fully-filtered center; keep the rest.
        val consumed = (pos2 / 2 - HALF).coerceAtLeast(0)
        phase = pos2 - consumed * 2
        val keep = total - consumed
        filled = minOf(keep, HISTORY)
        buf.copyInto(history, 0, total - filled, total)
        return ShortArray(out.size) { out[it] }
    }

    companion object {
        private const val HALF = 24
        private const val HISTORY = 96

        // Windowed sinc, cutoff 0.30 cycles/input-sample (~7.2 kHz at 24 kHz),
        // Blackman window, 49 taps, normalized to unit DC gain.
        private val KERNEL_EVEN = buildKernel(0.0)
        private val KERNEL_ODD = buildKernel(0.5)

        private fun buildKernel(offset: Double): FloatArray {
            val taps = DoubleArray(2 * HALF + 1)
            var sum = 0.0
            for (j in taps.indices) {
                val x = j - HALF - offset
                val sinc = if (kotlin.math.abs(x) < 1e-9) {
                    2 * 0.30
                } else {
                    kotlin.math.sin(2 * Math.PI * 0.30 * x) / (Math.PI * x)
                }
                val w = 0.42 - 0.5 * kotlin.math.cos(2 * Math.PI * j / (taps.size - 1)) +
                    0.08 * kotlin.math.cos(4 * Math.PI * j / (taps.size - 1))
                taps[j] = sinc * w
                sum += taps[j]
            }
            return FloatArray(taps.size) { (taps[it] / sum).toFloat() }
        }
    }
}

private fun acceptedPhrases(target: String): Set<String> = when (target) {
    "eco" -> setOf("eco", "echo", "ei eco", "ei echo", "olá eco", "olá echo")
    "muse" -> setOf("muse", "ei muse", "olá muse")
    else -> emptySet()
}

internal fun acceptsPartial(partial: String, target: String): Boolean =
    partial in acceptedPhrases(target)

/**
 * Final-result acceptance. Relaxed from the 0.3.2 build (single word,
 * conf >= 0.90, 0.21-1.35 s) which rarely fired at a distance.
 */
internal fun acceptsLocal(json: String, target: String): Boolean {
    val phrases = acceptedPhrases(target)
    if (phrases.isEmpty()) return false
    val data = JSONObject(json)
    val token = data.optString("text")
    if (token !in phrases) return false
    val words = data.optJSONArray("result") ?: return false
    val expected = token.split(" ")
    if (words.length() != expected.size) return false
    var start = Double.MAX_VALUE
    var end = Double.MIN_VALUE
    for (i in 0 until words.length()) {
        val w = words.getJSONObject(i)
        if (w.optString("word") != expected[i]) return false
        if (w.optDouble("conf") < 0.70) return false
        start = minOf(start, w.optDouble("start"))
        end = maxOf(end, w.optDouble("end"))
    }
    val duration = end - start
    return duration in 0.15..1.8
}
