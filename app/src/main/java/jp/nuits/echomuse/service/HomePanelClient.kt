package jp.nuits.echomuse.service

import android.content.Context
import java.io.BufferedInputStream
import java.net.InetSocketAddress
import java.net.Socket
import org.json.JSONObject

/**
 * Local Echo -> Smart Home panel path (phase 1).
 *
 * Security design:
 * - Dynamic catalog: devices/actions are read from the panel itself at
 *   runtime (toggle buttons + path mapping in its page, state from /status),
 *   so a new device added to the panel appears here with no app update.
 *   The cloud can only pick an action present in that live catalog, in the
 *   panel pattern /device/on|off; it can never supply a URL or free path.
 * - The panel address lives only in local app preferences (set via ADB admin
 *   broadcast), never hardcoded in this public fork, and must be a private
 *   LAN IPv4 address.
 * - Plain HTTP is spoken over a raw socket to that configured private address
 *   only, so no general cleartext exception is granted to the app.
 */
internal object HomePanel {
    const val PREFS = "home_panel"
    const val KEY_HOST = "host"
    const val KEY_PORT = "port"
    const val KEY_CATALOG_CACHE = "catalog_cache"
    const val KEY_CATALOG_AT = "catalog_at_ms"
    const val KEY_PANEL_PATH = "panel_path"
    /** Cache is fresh for this long; older triggers a background refresh. */
    const val CACHE_FRESH_MS = 3 * 60 * 1000L

    /** One device from the panel's live catalog. */
    data class Device(val key: String, val path: String, val label: String, val state: String?)

    private val toggleRegex = Regex("""onclick="toggle\('([A-Za-z0-9_-]+)'\)"""")
    private val pathMapRegex = Regex("""k==='([A-Za-z0-9_-]+)'\?'([A-Za-z0-9_-]+)'""")
    private val labelRegex = Regex("""<strong>([^<]{1,60})</strong>""")
    val actionPattern = Regex("""^/([a-z0-9][a-z0-9_-]*)/(on|off)$""")

    /**
     * Derive the catalog from the panel page + /status, like the cloud bridge:
     * toggle('key') buttons, the k==='key'?'path' mapping in toggle(), the
     * <strong> label inside each button, and current state from /status
     * (top-level key, path key, or plugs.<path>.state).
     */
    internal fun parseCatalog(html: String, status: JSONObject?): List<Device> {
        val pathByKey = pathMapRegex.findAll(html).associate { it.groupValues[1] to it.groupValues[2] }
        val devices = mutableListOf<Device>()
        val seen = mutableSetOf<String>()
        for (m in toggleRegex.findAll(html)) {
            val key = m.groupValues[1]
            if (!seen.add(key)) continue
            val path = pathByKey[key] ?: key
            val tail = html.substring(m.range.last, minOf(html.length, m.range.last + 1200))
            val label = labelRegex.find(tail)?.groupValues?.get(1)?.trim() ?: key
            devices += Device(key, path, label, stateOf(status, key, path))
        }
        return devices
    }

    internal fun stateOf(status: JSONObject?, key: String, path: String): String? {
        if (status == null) return null
        for (k in listOf(path, key)) {
            when (val v = status.opt(k)) {
                is String -> return v
                is Boolean -> return if (v) "Ligado" else "Desligado"
                is JSONObject -> v.optString("state").takeIf { it.isNotEmpty() }?.let { return it }
            }
        }
        val plugs = status.optJSONObject("plugs")
        for (k in listOf(path, key)) {
            plugs?.optJSONObject(k)?.optString("state")?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return null
    }

    /** Normalize "fan_on", "fan/on" or "/fan/on" to "/fan/on"; null if off-pattern. */
    internal fun normalizeAction(raw: String): String? {
        var a = raw.trim().lowercase()
        if (!a.startsWith("/")) a = "/$a"
        a = a.replace(Regex("_(on|off)$"), "/$1")
        return a.takeIf { actionPattern.matches(it) }
    }

    internal fun catalogJson(devices: List<Device>, status: JSONObject?): JSONObject {
        val arr = org.json.JSONArray()
        for (d in devices) {
            arr.put(JSONObject()
                .put("device", d.path).put("label", d.label)
                .put("actions", org.json.JSONArray(listOf("/${d.path}/on", "/${d.path}/off")))
                .put("state", d.state ?: JSONObject.NULL))
        }
        return JSONObject().put("devices", arr)
    }

    fun isPrivateIpv4(host: String): Boolean {
        val parts = host.split(".")
        if (parts.size != 4) return false
        val nums = parts.map { it.toIntOrNull() ?: return false }
        if (nums.any { it !in 0..255 }) return false
        return nums[0] == 10 ||
            (nums[0] == 172 && nums[1] in 16..31) ||
            (nums[0] == 192 && nums[1] == 168)
    }

    fun configure(ctx: Context, host: String, port: Int): Boolean {
        if (!isPrivateIpv4(host) || port !in 1..65535) return false
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_HOST, host).putInt(KEY_PORT, port).apply()
        return true
    }

    /** Configured panel path: "/" = original LAN panel, "/echo-panel" = embedded new panel. */
    fun panelPath(ctx: Context): String {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PANEL_PATH, "/") ?: "/"
        return normalizePanelPath(raw) ?: "/"
    }

    fun setPanelPath(ctx: Context, raw: String): Boolean {
        val path = normalizePanelPath(raw) ?: return false
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_PANEL_PATH, path).apply()
        return true
    }

    /** URL of the Echo panel page on the configured private LAN host, or null. */
    fun panelUrl(ctx: Context): String? {
        val (host, port) = endpoint(ctx) ?: return null
        return "http://$host:$port${panelPath(ctx)}"
    }

    internal fun normalizePanelPath(raw: String): String? {
        val p = raw.trim()
        if (p.isEmpty()) return "/"
        if (!p.startsWith("/") || p.contains("..") || p.contains("://") ||
            p.any { it.isWhitespace() }) return null
        return p
    }

    private fun endpoint(ctx: Context): Pair<String, Int>? {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val host = prefs.getString(KEY_HOST, null) ?: return null
        val port = prefs.getInt(KEY_PORT, 0)
        if (!isPrivateIpv4(host) || port !in 1..65535) return null
        return host to port
    }

    /** Minimal HTTP/1.1 over a socket; returns (statusCode, body). */
    internal fun http(host: String, port: Int, method: String, path: String, body: String?): Pair<Int, String> {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), 3000)
            socket.soTimeout = 4000
            val payload = body?.toByteArray(Charsets.UTF_8)
            val head = buildString {
                append("$method $path HTTP/1.1\r\n")
                append("Host: $host:$port\r\n")
                append("X-Smart-Home: 1\r\n")
                append("Connection: close\r\n")
                if (payload != null) {
                    append("Content-Type: application/json\r\n")
                    append("Content-Length: ${payload.size}\r\n")
                }
                append("\r\n")
            }
            val out = socket.getOutputStream()
            out.write(head.toByteArray(Charsets.US_ASCII))
            if (payload != null) out.write(payload)
            out.flush()
            val raw = BufferedInputStream(socket.getInputStream()).readBytes()
            val text = raw.toString(Charsets.UTF_8)
            val split = text.indexOf("\r\n\r\n")
            if (split < 0) return 0 to text
            val headers = text.substring(0, split)
            var responseBody = text.substring(split + 4)
            val code = headers.lineSequence().firstOrNull()
                ?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
            if (headers.contains("chunked", ignoreCase = true)) {
                responseBody = decodeChunked(responseBody)
            }
            return code to responseBody
        }
    }

    internal fun decodeChunked(body: String): String {
        val out = StringBuilder()
        var rest = body
        while (true) {
            val eol = rest.indexOf("\r\n")
            if (eol < 0) break
            val size = rest.substring(0, eol).trim().toIntOrNull(16) ?: break
            if (size == 0) break
            val start = eol + 2
            if (start + size > rest.length) { out.append(rest.substring(start)); break }
            out.append(rest.substring(start, start + size))
            rest = rest.substring(start + size).removePrefix("\r\n")
        }
        return out.toString()
    }

    // ---- catalog cache: memory + persisted, refreshed in background ----
    @Volatile private var cachedDevices: List<Device>? = null
    @Volatile private var cachedAtMs: Long = 0L
    @Volatile private var refreshing = false

    internal fun cacheAgeMs(nowMs: Long, atMs: Long): Long = if (atMs <= 0L) Long.MAX_VALUE else nowMs - atMs
    internal fun cacheFresh(nowMs: Long, atMs: Long): Boolean = cacheAgeMs(nowMs, atMs) < CACHE_FRESH_MS

    private fun loadPersistedCache(ctx: Context): List<Device>? {
        if (cachedDevices != null) return cachedDevices
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CATALOG_CACHE, null) ?: return null
        val devices = runCatching {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Device(o.optString("key"), o.optString("path"), o.optString("label"),
                    o.optString("state").takeIf { it.isNotEmpty() })
            }.filter { it.path.isNotEmpty() }
        }.getOrNull()
        if (!devices.isNullOrEmpty()) {
            cachedDevices = devices
            cachedAtMs = prefs.getLong(KEY_CATALOG_AT, 0L)
        }
        return cachedDevices
    }

    private fun storeCache(ctx: Context, devices: List<Device>) {
        cachedDevices = devices
        cachedAtMs = System.currentTimeMillis()
        val arr = org.json.JSONArray()
        for (d in devices) arr.put(JSONObject().put("key", d.key).put("path", d.path)
            .put("label", d.label).put("state", d.state ?: ""))
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_CATALOG_CACHE, arr.toString())
            .putLong(KEY_CATALOG_AT, cachedAtMs).apply()
    }

    /** Read catalog+status from panel now and update cache. Null if unreachable. */
    private fun fetchCatalog(ctx: Context): Pair<List<Device>, JSONObject?>? {
        val (host, port) = endpoint(ctx) ?: return null
        return runCatching {
            val (sCode, sBody) = http(host, port, "GET", "/status", null)
            val statusJson = if (sCode in 200..299) runCatching { JSONObject(sBody) }.getOrNull() else null
            val (hCode, html) = http(host, port, "GET", "/", null)
            check(hCode in 200..299) { "panel page HTTP $hCode" }
            val devices = parseCatalog(html, statusJson)
            check(devices.isNotEmpty()) { "empty catalog" }
            storeCache(ctx, devices)
            devices to statusJson
        }.getOrNull()
    }

    /** Fire-and-forget refresh when stale; never blocks the caller. */
    fun refreshCatalogAsync(ctx: Context) {
        if (endpoint(ctx) == null) return
        loadPersistedCache(ctx)
        if (cacheFresh(System.currentTimeMillis(), cachedAtMs) || refreshing) return
        refreshing = true
        Thread {
            try { fetchCatalog(ctx) } finally { refreshing = false }
        }.apply { isDaemon = true; name = "home-catalog-refresh" }.start()
    }

    /**
     * Catalog for validation/response: fresh cache if available; if stale,
     * try one live read, else fall back to cache marked stale. Returns
     * (devices, stale, statusJsonOrNull).
     */
    internal fun catalogForUse(ctx: Context): Triple<List<Device>, Boolean, JSONObject?> {
        val cached = loadPersistedCache(ctx)
        val fresh = cached != null && cacheFresh(System.currentTimeMillis(), cachedAtMs)
        if (fresh) {
            // Still refresh known state opportunistically in background.
            return Triple(cached!!, false, null)
        }
        val live = fetchCatalog(ctx)
        if (live != null) return Triple(live.first, false, live.second)
        return Triple(cached ?: emptyList(), true, null)
    }

    fun status(ctx: Context): JSONObject {
        val (host, port) = endpoint(ctx)
            ?: return JSONObject().put("configured", false)
                .put("error", "home panel not configured on this device")
        val (code, body) = runCatching { http(host, port, "GET", "/status", null) }
            .getOrElse { return JSONObject().put("configured", true).put("ok", false)
                .put("error", "panel unreachable: ${it.message}") }
        val result = JSONObject().put("configured", true).put("http_status", code)
        val statusJson = runCatching { JSONObject(body) }.getOrNull()
        if (statusJson != null) result.put("status", statusJson)
        else result.put("raw", body.take(500))
        val (devices, stale, _) = catalogForUse(ctx)
        // Re-derive states from the live /status just read.
        val withState = devices.map { it.copy(state = stateOf(statusJson, it.key, it.path) ?: it.state) }
        result.put("catalog", catalogJson(withState, statusJson))
        result.put("catalog_stale", stale)
        result.put("catalog_age_ms", cacheAgeMs(System.currentTimeMillis(), cachedAtMs)
            .let { if (it == Long.MAX_VALUE) -1 else it })
        refreshCatalogAsync(ctx)
        return result
    }

    /** True when a status value for [device] matches the desired on/off. */
    internal fun confirmedIn(status: JSONObject, device: String, wantOn: Boolean): Boolean {
        // Exact key only: substring matching could confirm from an unrelated
        // field (e.g. "fan" inside another device name) and fake success.
        val value = status.opt(device) ?: return false
        val on = when (value) {
            is Boolean -> value
            is Number -> value.toInt() != 0
            is String -> value.lowercase() in setOf("on", "ligado", "true", "1")
            else -> null
        }
        return on == wantOn
    }

    fun command(ctx: Context, rawAction: String): JSONObject {
        val action = normalizeAction(rawAction)
            ?: return JSONObject().put("ok", false)
                .put("error", "action must match /device/on or /device/off")
        val (host, port) = endpoint(ctx)
            ?: return JSONObject().put("ok", false).put("configured", false)
                .put("error", "home panel not configured on this device")
        // Validate against the catalog cache (refreshed live if stale).
        val devicePath = actionPattern.matchEntire(action)!!.groupValues[1]
        val wantOn = action.endsWith("/on")
        val (catalog, catalogStale, _) = catalogForUse(ctx)
        if (catalog.isEmpty()) {
            return JSONObject().put("ok", false)
                .put("error", "panel catalog unavailable (panel unreachable and no cache)")
        }
        val device = catalog.firstOrNull { it.path == devicePath }
            ?: return JSONObject().put("ok", false)
                .put("error", "device not in panel catalog: $devicePath")
                .put("catalog", catalogJson(catalog, null))
        val body = JSONObject().put("action", action).toString()
        val (code, response) = runCatching { http(host, port, "POST", "/command", body) }
            .getOrElse { return JSONObject().put("ok", false).put("action", action)
                .put("confirmed", false).put("error", "panel unreachable: ${it.message}") }
        val result = JSONObject()
            .put("ok", code in 200..299)
            .put("action", action)
            .put("device", device.path)
            .put("label", device.label)
            .put("http_status", code)
            .put("catalog_stale", catalogStale)
        runCatching { result.put("panel", JSONObject(response)) }
            .onFailure { if (response.isNotBlank()) result.put("raw", response.take(500)) }
        // Confirm via /status, up to 3 tries. IR (mini-*) has no real feedback.
        val infrared = device.path.startsWith("mini-")
        var confirmed = false
        var lastStatus: JSONObject? = null
        if (code in 200..299 && !infrared) {
            repeat(3) { attempt ->
                if (attempt > 0) Thread.sleep(700)
                runCatching {
                    val (sCode, sBody) = http(host, port, "GET", "/status", null)
                    if (sCode in 200..299) {
                        lastStatus = JSONObject(sBody)
                        val state = stateOf(lastStatus, device.key, device.path)
                        val on = state?.lowercase() in setOf("ligado", "ligada", "on", "true")
                        val off = state?.lowercase() in setOf("desligado", "desligada", "off", "false", "em repouso")
                        if ((wantOn && on) || (!wantOn && off)) confirmed = true
                        else if (confirmedIn(lastStatus!!, device.path, wantOn)) confirmed = true
                    }
                }
                if (confirmed) return@repeat
            }
        }
        result.put("confirmed", confirmed)
        if (!confirmed) {
            result.put(
                "confirmation",
                if (infrared) "infrared: no physical confirmation" else "sem confirmação",
            )
        }
        lastStatus?.let { result.put("status", it) }
        return result
    }
}
