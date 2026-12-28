package jp.nuits.echomuse.service

import org.junit.Assert.*
import org.junit.Test

class LocalWakeTest {
    private fun sample(text: String, confidence: Double = 0.98, end: Double = 0.6) =
        """{"text":"$text","result":[{"word":"$text","conf":$confidence,"start":0.1,"end":$end}]}"""

    @Test fun onlySelectedStandaloneWord() {
        assertTrue(acceptsLocal(sample("eco"),"eco"))
        assertTrue(acceptsLocal(sample("muse"),"muse"))
        for (other in listOf("muse","um eco","eco agora","[unk]","erro",""))
            assertFalse(acceptsLocal(sample(other),"eco"))
    }
    @Test fun rejectUncertainOrImplausible() {
        assertTrue(acceptsLocal(sample("eco",0.7),"eco"))
        assertFalse(acceptsLocal(sample("eco",0.69),"eco"))
        assertFalse(acceptsLocal(sample("eco",end=0.2),"eco"))
        assertFalse(acceptsLocal(sample("eco",end=2.2),"eco"))
        assertFalse(acceptsLocal("{}","eco"))
    }
}

class LocalInputGainTest {
    @Test fun lowSignalAndNoOverflow() {
        val g = LocalInputGain()
        val a = shortArrayOf(-463, 463, 0)
        assertEquals(463,g.apply(a,3))
        assertArrayEquals(shortArrayOf(-14816,14816,0),a)
        val b = shortArrayOf(-32768,32767)
        g.apply(b,2)
        assertArrayEquals(shortArrayOf(-32768,32767),b)
        assertEquals(1,g.factor)
    }
}


class LocalWakeRegressionTest {
    @Test fun stablePartialsMustBeConsecutiveAndExact() {
        val partial = StablePartial()
        assertFalse(partial.accept("eco", "eco"))
        assertFalse(partial.accept("eco agora", "eco"))
        assertFalse(partial.accept("eco", "eco"))
        assertTrue(partial.accept("eco", "eco"))
        partial.reset()
        assertFalse(partial.accept("ei eco", "eco"))
        assertTrue(partial.accept("ei eco", "eco"))
        assertFalse(partial.accept("muse", "eco"))
    }

    @Test fun phrasesRequireBothWords() {
        for (prefix in listOf("ei", "olá")) {
            val json = """{"text":"$prefix eco","result":[{"word":"$prefix","conf":0.8,"start":0,"end":0.2},{"word":"eco","conf":0.7,"start":0.2,"end":0.7}]}"""
            assertTrue(acceptsLocal(json, "eco"))
            assertFalse(acceptsLocal(json.replace("0.8","0.6"), "eco"))
        }
    }

    @Test fun resamplingPreservesPhaseAndRejectsAliasing() {
        fun tone(hz: Int) = ShortArray(2400) { (10000 * kotlin.math.sin(2 * Math.PI * hz * it / 24000)).toInt().toShort() }
        val input = tone(1000)
        val expected = Downsample24To16().process(input)
        assertEquals(1600, expected.size)
        val filter = Downsample24To16()
        val pieces = input.toList().chunked(127).flatMap { filter.process(it.toShortArray()).toList() }
        assertArrayEquals(expected, pieces.toShortArray())
        assertTrue(expected.drop(64).max() > 9500)
        assertTrue(Downsample24To16().process(tone(10000)).drop(64).max() < 100)
    }
}

class AlexaWakeTest {
    @Test fun alexaSpellingsAccepted() {
        fun json(text: String, vararg words: String): String {
            val result = words.mapIndexed { i, w ->
                """{"word":"$w","conf":0.9,"start":${i * 0.3},"end":${i * 0.3 + 0.3}}"""
            }.joinToString(",")
            return """{"text":"$text","result":[$result]}"""
        }
        assertTrue(acceptsLocal(json("alex", "alex"), "alexa"))
        assertTrue(acceptsLocal(json("alan alex", "alan", "alex"), "alexa"))
        assertTrue(acceptsLocal(json("alexa", "alexa"), "alexa"))
        assertFalse(acceptsLocal(json("alan", "alan"), "alexa"))
        assertFalse(acceptsLocal(json("alex", "alex"), "eco"))
        val partial = StablePartial()
        assertFalse(partial.accept("alex", "alexa"))
        assertTrue(partial.accept("alex", "alexa"))
    }
    @Test fun gainSoftCompressesInsteadOfClipping() {
        val g = LocalInputGain()
        val quiet = shortArrayOf(463, -463)
        g.apply(quiet, 2)
        assertEquals(32, g.factor)
        val loud = shortArrayOf(2000, -2000)
        g.apply(loud, 2)
        assertTrue(loud[0] in 24577..32767)
        assertEquals(-loud[0].toInt(), loud[1].toInt())
    }
}
