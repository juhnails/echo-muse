package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLauncherTest {
    private val apps = listOf(
        AppLauncher.AppEntry("Spotify", "com.spotify.music"),
        AppLauncher.AppEntry("YouTube", "com.google.android.youtube.tv"),
        AppLauncher.AppEntry("Configurações", "com.android.settings"),
        AppLauncher.AppEntry("Spotify Kids", "com.spotify.kids"),
        AppLauncher.AppEntry("SmartTube", "org.smarttube.stable"),
    )

    @Test fun resolveByNameAndPackage() {
        val byName = AppLauncher.resolve(apps, "spotify")
        assertTrue(byName is AppLauncher.Resolution.Found)
        assertEquals("com.spotify.music", (byName as AppLauncher.Resolution.Found).entry.packageName)

        val byPackage = AppLauncher.resolve(apps, "com.spotify.music")
        assertTrue(byPackage is AppLauncher.Resolution.Found)

        // Accents/case from speech do not matter.
        val accented = AppLauncher.resolve(apps, "configuracoes")
        assertTrue(accented is AppLauncher.Resolution.Found)
        assertEquals("com.android.settings", (accented as AppLauncher.Resolution.Found).entry.packageName)
    }

    @Test fun resolveAmbiguousAndMissing() {
        // "spot" matches Spotify and Spotify Kids by prefix.
        assertTrue(AppLauncher.resolve(apps, "spot") is AppLauncher.Resolution.Ambiguous)
        assertTrue(AppLauncher.resolve(apps, "netflix") is AppLauncher.Resolution.NotFound)
        assertTrue(AppLauncher.resolve(apps, "") is AppLauncher.Resolution.NotFound)
    }

    @Test fun newAppAppearsWithoutUpdate() {
        // Catalog is rebuilt from installed apps; a later install just joins it.
        val later = apps + AppLauncher.AppEntry("Netflix", "com.netflix.ninja")
        val found = AppLauncher.resolve(later, "Netflix")
        assertTrue(found is AppLauncher.Resolution.Found)
        assertEquals("com.netflix.ninja", (found as AppLauncher.Resolution.Found).entry.packageName)
    }

    @Test fun youtubeAliasPrefersSmartTube() {
        // Official YouTube is broken without Google services; "YouTube"
        // must open SmartTube even though the official app is installed.
        for (query in listOf("YouTube", "youtube", "ligar YouTube", "abre o YouTube", "liga youtube")) {
            val found = AppLauncher.resolve(apps, query)
            assertTrue(query, found is AppLauncher.Resolution.Found)
            assertEquals(
                query,
                "org.smarttube.stable",
                (found as AppLauncher.Resolution.Found).entry.packageName,
            )
        }
        // Without SmartTube installed, fall back to the official app.
        val noSmartTube = apps.filter { it.packageName != "org.smarttube.stable" }
        val fallback = AppLauncher.resolve(noSmartTube, "YouTube")
        assertTrue(fallback is AppLauncher.Resolution.Found)
        assertEquals(
            "com.google.android.youtube.tv",
            (fallback as AppLauncher.Resolution.Found).entry.packageName,
        )
    }

    @Test fun cacheRoundTripAndFreshness() {
        val json = AppLauncher.entriesToJson(apps)
        assertEquals(apps, AppLauncher.entriesFromJson(json))
        assertTrue(AppLauncher.cacheFresh(1_000_000L, 1_000_000L - 60_000L))
        assertFalse(AppLauncher.cacheFresh(1_000_000L, 1_000_000L - AppLauncher.CACHE_FRESH_MS - 1))
        assertFalse(AppLauncher.cacheFresh(1_000_000L, 0L))
    }
}
