package jp.nuits.echomuse.service

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Two fractional phases, 49-tap Blackman low-pass at 7.2 kHz.
 * The filter delays the stream by 24 samples and retains its state across frames.
 */
internal class Downsample24To16 {
    private val history = ShortArray(49)
    private var next = 0
    private var phase = 0

    fun reset() {
        history.fill(0)
        phase = 0
        next = 0
    }

    fun process(input: ShortArray, count: Int = input.size): ShortArray {
        require(count in 0..input.size)
        val output = ShortArray((count * 2 + 2 - phase) / 3)
        var written = 0
        for (i in 0 until count) {
            history[next] = input[i]
            next = (next + 1) % history.size
            if (phase < 2) {
                val taps = kernels[phase]
                var sum = 0f
                var index = next
                for (tap in taps) {
                    sum += history[index] * tap
                    if (++index == history.size) index = 0
                }
                output[written++] = sum.roundToInt().coerceIn(-32768, 32767).toShort()
                phase += 3
            }
            phase -= 2
        }
        return output
    }

    private companion object {
        val kernels = Array(2) { phase ->
            val taps = DoubleArray(49) { i ->
                val x = i - 24 - phase / 2.0
                val sinc = if (x == 0.0) 0.6 else sin(0.6 * PI * x) / (PI * x)
                val angle = 2 * PI * i / 48
                sinc * (0.42 - 0.5 * cos(angle) + 0.08 * cos(2 * angle))
            }
            val total = taps.sum()
            FloatArray(taps.size) { (taps[it] / total).toFloat() }
        }
    }
}
