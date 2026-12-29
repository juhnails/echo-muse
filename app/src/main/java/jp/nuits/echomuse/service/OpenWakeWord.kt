package jp.nuits.echomuse.service

import android.content.Context
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.tensorflow.lite.Interpreter

/**
 * openWakeWord "alexa" as the primary wake engine (1.0).
 *
 * Pipeline (official openWakeWord v0.5.1 TFLite models, streaming contract):
 * 16 kHz mono audio in 1280-sample (80 ms) chunks; melspectrogram takes the
 * last 1760 samples (480 left context + 1280 new) and emits 8x32 mel frames;
 * frames are transformed x/10+2 exactly once into a 76x32 ring; the embedding
 * model maps that ring to 96 floats; the alexa classifier scores the last
 * 16 embeddings. Input floats are raw int16-range sample values, NOT
 * normalized to +-1.
 *
 * The caller applies the existing LocalInputGain AGC before feeding, exactly
 * as it did for Vosk, so the cronos microphone gain Germano asked to keep is
 * unchanged. Vosk is only a technical fallback if these models or the TFLite
 * runtime fail to load/run.
 */

internal fun interface TfGraph {
    fun run(input: FloatArray, output: FloatArray)
}

internal class OwwPipeline(
    private val melspec: TfGraph,
    private val embedding: TfGraph,
    private val head: TfGraph,
    private val threshold: () -> Float,
    private val nowMs: () -> Long,
) {
    private val audioWindow = FloatArray(MEL_INPUT)          // 480 context + 1280 chunk
    private val pending = FloatArray(CHUNK)
    private var pendingCount = 0
    private val melRing = FloatArray(MEL_FRAMES * MEL_BINS) { 1f }
    private val embRing = FloatArray(EMB_FRAMES * EMB_DIM)
    private val melOut = FloatArray(MEL_STEP * MEL_BINS)
    private val embOut = FloatArray(EMB_DIM)
    private val headOut = FloatArray(1)
    private var chunksSinceReset = 0
    private var lastHitMs = Long.MIN_VALUE / 2

    @Volatile var lastScore: Float = 0f
        private set

    fun reset() {
        audioWindow.fill(0f)
        pendingCount = 0
        melRing.fill(1f)
        embRing.fill(0f)
        chunksSinceReset = 0
        lastScore = 0f
    }

    /** Feed 16 kHz gained samples; returns true on a wake detection. */
    fun feed16k(samples: ShortArray): Boolean {
        var hit = false
        var offset = 0
        while (offset < samples.size) {
            val take = minOf(CHUNK - pendingCount, samples.size - offset)
            for (i in 0 until take) pending[pendingCount + i] = samples[offset + i].toFloat()
            pendingCount += take
            offset += take
            if (pendingCount == CHUNK) {
                pendingCount = 0
                if (processChunk(pending)) hit = true
            }
        }
        return hit
    }

    internal fun processChunk(chunk: FloatArray): Boolean {
        require(chunk.size == CHUNK)
        // Window = retained 480-sample context + this chunk.
        System.arraycopy(chunk, 0, audioWindow, MEL_CONTEXT, CHUNK)
        melspec.run(audioWindow, melOut)
        // Retain the last 480 samples of this chunk as next context.
        System.arraycopy(chunk, CHUNK - MEL_CONTEXT, audioWindow, 0, MEL_CONTEXT)

        System.arraycopy(melRing, MEL_STEP * MEL_BINS, melRing, 0, melRing.size - MEL_STEP * MEL_BINS)
        val melBase = melRing.size - MEL_STEP * MEL_BINS
        for (i in melOut.indices) melRing[melBase + i] = melOut[i] / 10f + 2f

        embedding.run(melRing, embOut)
        System.arraycopy(embRing, EMB_DIM, embRing, 0, embRing.size - EMB_DIM)
        System.arraycopy(embOut, 0, embRing, embRing.size - EMB_DIM, EMB_DIM)

        head.run(embRing, headOut)
        lastScore = headOut[0]
        chunksSinceReset++
        // Warm-up: seeded rings are not neutral (a zero embedding window
        // scores ~0.49 on alexa), so suppress until the window is real audio.
        if (chunksSinceReset <= WARMUP_CHUNKS) return false
        if (lastScore < threshold()) return false
        val now = nowMs()
        if (now - lastHitMs < REFRACTORY_MS) return false
        lastHitMs = now
        return true
    }

    companion object {
        const val CHUNK = 1280
        const val MEL_CONTEXT = 480
        const val MEL_INPUT = 1760
        const val MEL_STEP = 8
        const val MEL_BINS = 32
        const val MEL_FRAMES = 76
        const val EMB_DIM = 96
        const val EMB_FRAMES = 16
        const val WARMUP_CHUNKS = 16
        const val REFRACTORY_MS = 2_000L
        const val DEFAULT_THRESHOLD_MILLI = 500
    }
}

/** TFLite-backed detector with the same feed/reset shape as LocalWake. */
internal class OpenWakeWordDetector(
    private val context: Context,
    scope: CoroutineScope,
    private val thresholdMilli: () -> Int,
) {
    private data class Frame(val epoch: Long, val data: ShortArray)
    private val frames = Channel<Frame>(32)
    private val hit = AtomicLong(-1)
    private var epoch = 0L
    private var listening = false

    @Volatile var failed = false
        private set
    @Volatile var ready = false
        private set
    @Volatile var lastScore = 0f
        private set

    private val worker = scope.launch(Dispatchers.IO) {
        val interpreters = mutableListOf<Interpreter>()
        try {
            val mel = load("oww/melspectrogram.tflite", interpreters)
            // The melspectrogram input is dynamic; resize before allocating.
            mel.resizeInput(0, intArrayOf(1, OwwPipeline.MEL_INPUT))
            mel.allocateTensors()
            val emb = load("oww/embedding_model.tflite", interpreters)
            emb.allocateTensors()
            val head = load("oww/alexa.tflite", interpreters)
            head.allocateTensors()
            checkShape(mel, output = OwwPipeline.MEL_STEP * OwwPipeline.MEL_BINS)
            checkShape(emb, input = OwwPipeline.MEL_FRAMES * OwwPipeline.MEL_BINS, output = OwwPipeline.EMB_DIM)
            checkShape(head, input = OwwPipeline.EMB_FRAMES * OwwPipeline.EMB_DIM, output = 1)

            val pipeline = OwwPipeline(
                graph(mel, OwwPipeline.MEL_INPUT, OwwPipeline.MEL_STEP * OwwPipeline.MEL_BINS),
                graph(emb, OwwPipeline.MEL_FRAMES * OwwPipeline.MEL_BINS, OwwPipeline.EMB_DIM),
                graph(head, OwwPipeline.EMB_FRAMES * OwwPipeline.EMB_DIM, 1),
                threshold = { thresholdMilli().coerceIn(50, 950) / 1000f },
                nowMs = { android.os.SystemClock.elapsedRealtime() },
            )
            ready = true
            Log.i("EcoOww", "openWakeWord alexa pronto (primario)")
            var last = -1L
            val filter = Downsample24To16()
            for (frame in frames) {
                if (frame.epoch != last) {
                    pipeline.reset()
                    filter.reset()
                    last = frame.epoch
                }
                WakeStats.decoded.incrementAndGet()
                val pcm16 = filter.process(frame.data)
                val detected = pipeline.feed16k(pcm16)
                lastScore = pipeline.lastScore
                if (detected) {
                    WakeStats.hits.incrementAndGet()
                    Log.i("EcoOww", "alexa score=" + pipeline.lastScore)
                    hit.set(last)
                    pipeline.reset()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            failed = true
            Log.e("EcoOww", "Falha openWakeWord, fallback Vosk: " + e.javaClass.simpleName + " " + e.message)
        } finally {
            ready = false
            interpreters.forEach { runCatching { it.close() } }
        }
    }

    private fun load(asset: String, keep: MutableList<Interpreter>): Interpreter {
        val bytes = context.assets.open(asset).use { it.readBytes() }
        val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        buffer.put(bytes)
        buffer.rewind()
        // XNNPACK delegate overflowed tensor allocations on cronos (1.0.0);
        // plain CPU kernels are small enough for these models.
        val options = Interpreter.Options().setNumThreads(1).setUseXNNPACK(false)
        return Interpreter(buffer, options).also { keep += it }
    }

    private fun checkShape(interpreter: Interpreter, input: Int? = null, output: Int) {
        if (input != null) {
            val inSize = interpreter.getInputTensor(0).shape().fold(1) { a, b -> a * b }
            require(inSize == input) { "unexpected input size $inSize != $input" }
        }
        val outSize = interpreter.getOutputTensor(0).shape().fold(1) { a, b -> a * b }
        require(outSize == output) { "unexpected output size $outSize != $output" }
    }

    private fun graph(interpreter: Interpreter, inputSize: Int, outputSize: Int): TfGraph {
        val inBuf = ByteBuffer.allocateDirect(inputSize * 4).order(ByteOrder.nativeOrder())
        val outBuf = ByteBuffer.allocateDirect(outputSize * 4).order(ByteOrder.nativeOrder())
        val inFloats = inBuf.asFloatBuffer()
        val outFloats = outBuf.asFloatBuffer()
        return TfGraph { input, output ->
            inFloats.clear()
            inFloats.put(input)
            inBuf.rewind()
            outBuf.rewind()
            interpreter.run(inBuf, outBuf)
            outFloats.clear()
            outFloats.get(output)
        }
    }

    fun reset() { epoch++; listening = false }
    fun pause() { if (listening) reset() }
    fun feed(input: ShortArray, length: Int): Boolean {
        if (!ready) return false
        listening = true
        WakeStats.offered.incrementAndGet()
        if (frames.trySend(Frame(epoch, input.copyOf(length))).isFailure) {
            WakeStats.dropped.incrementAndGet()
            reset()
            return false
        }
        return hit.getAndSet(-1) == epoch
    }
    fun close() { frames.cancel(); worker.cancel() }
}
