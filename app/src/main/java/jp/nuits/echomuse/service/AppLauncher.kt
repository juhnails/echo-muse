package jp.nuits.echomuse.service

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import java.text.Normalizer
import org.json.JSONArray
import org.json.JSONObject

/**
 * Dynamic list/launch of apps installed on the Echo.
 *
 * Apps are discovered at runtime (MAIN/LAUNCHER + LEANBACK_LAUNCHER), so an
 * app installed later appears without a new Echo Muse version. The catalog
 * is cached in memory and persisted, refreshed periodically in background
 * and on use when stale, mirroring the home panel catalog cache.
 */
internal object AppLauncher {
    private const val PREFS = "app_catalog"
    private const val KEY_CACHE = "apps_cache"
    private const val KEY_CACHE_AT = "apps_cache_at"

    /** Cache is fresh for this long; older triggers a refresh. */
    const val CACHE_FRESH_MS = 3 * 60 * 1000L

    internal data class AppEntry(val label: String, val packageName: String)

    /**
     * Spoken aliases: "YouTube" on this Echo means SmartTube
     * (org.smarttube.stable), because the official YouTube app does not work
     * without Google services on LineageOS. SmartTube is preferred whenever
     * it is installed, even if the official app is also present.
     */
    internal val PACKAGE_ALIASES = mapOf(
        "youtube" to "org.smarttube.stable",
        "you tube" to "org.smarttube.stable",
    )

    private val LEADING_VERBS = setOf(
        "liga", "ligue", "ligar", "abre", "abra", "abrir",
        "inicia", "inicie", "iniciar", "coloca", "coloque", "colocar",
    )

    // ---- pure helpers (unit tested) ----

    internal fun normalize(text: String): String {
        val decomposed = Normalizer.normalize(text.trim().lowercase(), Normalizer.Form.NFD)
        return decomposed.replace(Regex("\\p{Mn}+"), "").replace(Regex("[^a-z0-9]+"), " ").trim()
    }

    internal fun cacheAgeMs(nowMs: Long, atMs: Long): Long =
        if (atMs <= 0L) Long.MAX_VALUE else nowMs - atMs

    internal fun cacheFresh(nowMs: Long, atMs: Long): Boolean =
        cacheAgeMs(nowMs, atMs) < CACHE_FRESH_MS

    internal sealed interface Resolution {
        data class Found(val entry: AppEntry) : Resolution
        data class Ambiguous(val candidates: List<AppEntry>) : Resolution
        data object NotFound : Resolution
    }

    /** Resolve a spoken/typed name or package to one installed app. */
    internal fun resolve(entries: List<AppEntry>, query: String): Resolution {
        val q = query.trim()
        if (q.isEmpty()) return Resolution.NotFound
        entries.firstOrNull { it.packageName.equals(q, ignoreCase = true) }
            ?.let { return Resolution.Found(it) }
        var nq = normalize(q)
        // Speech often arrives as a full phrase: "ligar youtube", "abre o spotify".
        val words = nq.split(" ").filter { it.isNotEmpty() }.toMutableList()
        while (words.size > 1 && words.first() in LEADING_VERBS) words.removeAt(0)
        if (words.size > 1 && words.first() in setOf("o", "a", "no", "na")) words.removeAt(0)
        nq = words.joinToString(" ")
        if (nq.isEmpty()) return Resolution.NotFound
        // Alias first: "YouTube" resolves to SmartTube when installed,
        // preferring it over the broken official app.
        PACKAGE_ALIASES[nq]?.let { aliasPackage ->
            entries.firstOrNull { it.packageName == aliasPackage }
                ?.let { return Resolution.Found(it) }
        }
        val exact = entries.filter { normalize(it.label) == nq }
        if (exact.size == 1) return Resolution.Found(exact[0])
        if (exact.size > 1) return Resolution.Ambiguous(exact)
        val starts = entries.filter { normalize(it.label).startsWith(nq) }
        if (starts.size == 1) return Resolution.Found(starts[0])
        if (starts.size > 1) return Resolution.Ambiguous(starts)
        val contains = entries.filter {
            normalize(it.label).contains(nq) || normalize(it.packageName).contains(nq)
        }
        if (contains.size == 1) return Resolution.Found(contains[0])
        if (contains.size > 1) return Resolution.Ambiguous(contains)
        return Resolution.NotFound
    }

    internal fun entriesToJson(entries: List<AppEntry>): JSONArray {
        val arr = JSONArray()
        entries.forEach {
            val obj = JSONObject().put("label", it.label).put("package", it.packageName)
            PACKAGE_ALIASES.entries.firstOrNull { (_, pkg) -> pkg == it.packageName }
                ?.let { (alias, _) -> obj.put("alias", alias.replaceFirstChar { c -> c.uppercase() }) }
            arr.put(obj)
        }
        return arr
    }

    internal fun entriesFromJson(arr: JSONArray): List<AppEntry> {
        val out = mutableListOf<AppEntry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val label = o.optString("label")
            val pkg = o.optString("package")
            if (label.isNotEmpty() && pkg.isNotEmpty()) out += AppEntry(label, pkg)
        }
        return out
    }

    // ---- catalog cache: memory + persisted, refreshed in background ----

    @Volatile private var cached: List<AppEntry>? = null
    @Volatile private var cachedAtMs: Long = 0L
    @Volatile private var refreshing = false

    private fun loadPersisted(ctx: Context): List<AppEntry>? {
        cached?.let { return it }
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CACHE, null) ?: return null
        return runCatching {
            val entries = entriesFromJson(JSONArray(raw))
            cached = entries
            cachedAtMs = prefs.getLong(KEY_CACHE_AT, 0L)
            entries
        }.getOrNull()
    }

    private fun store(ctx: Context, entries: List<AppEntry>) {
        cached = entries
        cachedAtMs = System.currentTimeMillis()
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_CACHE, entriesToJson(entries).toString())
            .putLong(KEY_CACHE_AT, cachedAtMs).apply()
    }

    /** Discover launchable apps now and update the cache. */
    internal fun fetch(ctx: Context): List<AppEntry> {
        val pm = ctx.packageManager
        val byPackage = linkedMapOf<String, AppEntry>()
        for (category in listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER)) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
            val resolved = runCatching {
                pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            }.getOrDefault(emptyList())
            for (info in resolved) {
                val pkg = info.activityInfo?.packageName ?: continue
                if (pkg == ctx.packageName) continue
                val label = runCatching { info.loadLabel(pm).toString() }
                    .getOrDefault(pkg).ifBlank { pkg }
                byPackage.putIfAbsent(pkg, AppEntry(label, pkg))
            }
        }
        val entries = byPackage.values.sortedBy { normalize(it.label) }
        store(ctx, entries)
        return entries
    }

    /** Fire-and-forget refresh when stale; never blocks the caller. */
    fun refreshAsync(ctx: Context) {
        loadPersisted(ctx)
        if (cacheFresh(System.currentTimeMillis(), cachedAtMs) || refreshing) return
        refreshing = true
        Thread {
            try { runCatching { fetch(ctx) } } finally { refreshing = false }
        }.apply { isDaemon = true; name = "app-catalog-refresh" }.start()
    }

    /**
     * Catalog for listing/resolution: fresh cache if available; if stale,
     * one live discovery, else the cache marked stale.
     */
    private fun catalog(ctx: Context): Pair<List<AppEntry>, Boolean> {
        val persisted = loadPersisted(ctx)
        if (persisted != null && cacheFresh(System.currentTimeMillis(), cachedAtMs)) {
            return persisted to false
        }
        val live = runCatching { fetch(ctx) }.getOrNull()
        if (live != null) return live to false
        return (persisted ?: emptyList()) to true
    }

    // ---- commands ----

    fun list(ctx: Context): JSONObject {
        val (entries, stale) = catalog(ctx)
        refreshAsync(ctx)
        return JSONObject()
            .put("apps", entriesToJson(entries))
            .put("count", entries.size)
            .put("catalog_stale", stale)
            .put(
                "catalog_age_ms",
                cacheAgeMs(System.currentTimeMillis(), cachedAtMs)
                    .coerceAtMost(86_400_000L),
            )
    }

    fun open(ctx: Context, query: String): JSONObject {
        val (entries, _) = catalog(ctx)
        return when (val resolution = resolve(entries, query)) {
            is Resolution.NotFound -> JSONObject()
                .put("launched", false).put("confirmed", false)
                .put("error", "app not found: $query; call apps.list for installed apps")
            is Resolution.Ambiguous -> JSONObject()
                .put("launched", false).put("confirmed", false)
                .put("error", "ambiguous app name: $query")
                .put("candidates", entriesToJson(resolution.candidates))
            is Resolution.Found -> launch(ctx, resolution.entry)
        }
    }

    private fun launch(ctx: Context, entry: AppEntry): JSONObject {
        val pm = ctx.packageManager
        val intent = pm.getLaunchIntentForPackage(entry.packageName)
            ?: pm.getLeanbackLaunchIntentForPackage(entry.packageName)
            ?: return JSONObject()
                .put("launched", false).put("confirmed", false)
                .put("label", entry.label).put("package", entry.packageName)
                .put("error", "app has no launch intent")
        intent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or
                Intent.FLAG_ACTIVITY_CLEAR_TOP,
        )
        val started = runCatching { ctx.startActivity(intent) }
        if (started.isFailure) {
            return JSONObject()
                .put("launched", false).put("confirmed", false)
                .put("label", entry.label).put("package", entry.packageName)
                .put("error", "could not start app: ${started.exceptionOrNull()?.message}")
        }
        // Intent accepted; confirm the app actually reached the foreground.
        val foreground = waitForeground(ctx, entry.packageName)
        return JSONObject()
            .put("launched", true)
            .put("confirmed", foreground)
            .put("label", entry.label)
            .put("package", entry.packageName)
    }

    /** Bring Echo Muse itself back to the front (home). */
    fun home(ctx: Context): JSONObject {
        val intent = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
            ?: return JSONObject().put("launched", false).put("error", "no launch intent")
        intent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or
                Intent.FLAG_ACTIVITY_CLEAR_TOP,
        )
        val started = runCatching { ctx.startActivity(intent) }
        return JSONObject()
            .put("launched", started.isSuccess)
            .put("confirmed", started.isSuccess && waitForeground(ctx, ctx.packageName))
            .put("package", ctx.packageName)
    }

    private fun waitForeground(ctx: Context, packageName: String): Boolean {
        val am = ctx.getSystemService(ActivityManager::class.java) ?: return false
        repeat(10) {
            val foreground = runCatching {
                am.runningAppProcesses?.any {
                    it.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND &&
                        it.pkgList?.contains(packageName) == true
                } == true
            }.getOrDefault(false)
            if (foreground) return true
            Thread.sleep(200)
        }
        return false
    }
}
