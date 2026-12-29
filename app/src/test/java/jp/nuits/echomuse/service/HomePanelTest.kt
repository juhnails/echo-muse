package jp.nuits.echomuse.service

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomePanelTest {
    @Test fun privateIpv4Only() {
        assertTrue(HomePanel.isPrivateIpv4("192.168.1.50"))
        assertTrue(HomePanel.isPrivateIpv4("10.0.0.5"))
        assertTrue(HomePanel.isPrivateIpv4("172.16.0.9"))
        assertFalse(HomePanel.isPrivateIpv4("8.8.8.8"))
        assertFalse(HomePanel.isPrivateIpv4("172.32.0.9"))
        assertFalse(HomePanel.isPrivateIpv4("panel.local"))
        assertFalse(HomePanel.isPrivateIpv4("192.168.1.999"))
        assertFalse(HomePanel.isPrivateIpv4(""))
    }

    @Test fun actionNormalization() {
        assertEquals("/fan/on", HomePanel.normalizeAction("/fan/on"))
        assertEquals("/fan/off", HomePanel.normalizeAction("fan_off"))
        assertEquals("/mini-vent/on", HomePanel.normalizeAction("mini-vent/on"))
        assertEquals(null, HomePanel.normalizeAction("http://evil.example/fan/on"))
        assertEquals(null, HomePanel.normalizeAction("/fan/toggle"))
        assertEquals(null, HomePanel.normalizeAction("/../on"))
        assertEquals(null, HomePanel.normalizeAction(""))
    }

    @Test fun dynamicCatalogFromPanel() {
        val html = """
            <button id="fanbtn" class="power" onclick="toggle('fan')"><strong>Ventilador</strong></button>
            <button id="lavabtn" class="power" onclick="toggle('lava')"><strong>Lava roupas</strong></button>
            <script>async function toggle(k){
             const path=k==='fan'?'fan':k==='lava'?'lava-roupas':'tv';
            }</script>"""
        val status = JSONObject(
            "{\"plugs\":{\"fan\":{\"state\":\"Ligado\"}},\"lava-roupas\":\"Desligado\"}")
        val devices = HomePanel.parseCatalog(html, status)
        assertEquals(2, devices.size)
        assertEquals("fan", devices[0].path)
        assertEquals("Ventilador", devices[0].label)
        assertEquals("Ligado", devices[0].state)
        // New device appears with no app update, path from panel mapping.
        assertEquals("lava-roupas", devices[1].path)
        assertEquals("Lava roupas", devices[1].label)
        assertEquals("Desligado", devices[1].state)
        val json = HomePanel.catalogJson(devices, null)
        assertTrue(json.toString().contains("/lava-roupas/on"))
    }

    @Test fun catalogCacheFreshness() {
        assertTrue(HomePanel.cacheFresh(1_000_000L, 1_000_000L - 60_000L))
        assertFalse(HomePanel.cacheFresh(1_000_000L, 1_000_000L - HomePanel.CACHE_FRESH_MS - 1))
        assertFalse(HomePanel.cacheFresh(1_000_000L, 0L))
    }

    @Test fun confirmationMatching() {
        val status = JSONObject("""{"fan":true,"tv":"off","ar":"ligado","mini-fan":true}""")
        assertTrue(HomePanel.confirmedIn(status, "fan", true))
        assertFalse(HomePanel.confirmedIn(status, "fan", false))
        assertTrue(HomePanel.confirmedIn(status, "tv", false))
        assertTrue(HomePanel.confirmedIn(status, "ar", true))
        assertFalse(HomePanel.confirmedIn(status, "xbox", true))
        // No substring confirmation from another device key.
        assertFalse(HomePanel.confirmedIn(JSONObject("{\"mini-fan\":true}"), "fan", true))
    }

    @Test fun chunkedDecoding() {
        assertEquals("hello world", HomePanel.decodeChunked("5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n"))
    }
}

class PanelPathTest {
    @org.junit.Test fun panelPathNormalization() {
        org.junit.Assert.assertEquals("/", HomePanel.normalizePanelPath(""))
        org.junit.Assert.assertEquals("/echo", HomePanel.normalizePanelPath("/echo"))
        org.junit.Assert.assertNull(HomePanel.normalizePanelPath("https://example.com"))
        org.junit.Assert.assertNull(HomePanel.normalizePanelPath("/../etc"))
        org.junit.Assert.assertNull(HomePanel.normalizePanelPath("echo"))
    }
}
