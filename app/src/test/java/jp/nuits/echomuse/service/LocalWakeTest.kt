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
        assertFalse(acceptsLocal(sample("eco",0.7),"eco"))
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
        assertArrayEquals(shortArrayOf(-7408,7408,0),a)
        val b = shortArrayOf(-32768,32767)
        g.apply(b,2)
        assertArrayEquals(shortArrayOf(-32768,32767),b)
        assertEquals(1,g.factor)
    }
}
