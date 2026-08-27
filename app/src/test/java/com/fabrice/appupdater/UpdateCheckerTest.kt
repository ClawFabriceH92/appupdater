package com.fabrice.appupdater

import com.fabrice.appupdater.update.UpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

    @Test
    fun `compareVersions handles simple bumps`() {
        assertTrue(UpdateChecker.compareVersions("1.1", "1.0") > 0)
        assertTrue(UpdateChecker.compareVersions("1.0", "1.1") < 0)
        assertEquals(0, UpdateChecker.compareVersions("1.0", "1.0"))
    }

    @Test
    fun `compareVersions handles multi-segment`() {
        assertTrue(UpdateChecker.compareVersions("1.10.0", "1.9.0") > 0)
        assertTrue(UpdateChecker.compareVersions("2.0.0", "1.99.99") > 0)
        assertTrue(UpdateChecker.compareVersions("0.10.0", "0.9.9") > 0)
    }

    @Test
    fun `compareVersions handles missing segments`() {
        assertTrue(UpdateChecker.compareVersions("1.1", "1.0.9") > 0)
        assertTrue(UpdateChecker.compareVersions("1.0", "1") == 0)
    }

    @Test
    fun `compareVersions ignores prefixes and suffixes`() {
        assertEquals(0, UpdateChecker.compareVersions("v1.2.3", "1.2.3"))
        assertEquals(0, UpdateChecker.compareVersions("1.2.3-debug", "1.2.3"))
        assertTrue(UpdateChecker.compareVersions("1.2.4-rc1", "1.2.3") > 0)
    }

    // ---- Résolution de version -------------------------------------------
    // Les dépôts publient une release « roulante » retaguée `latest` à chaque
    // push : tag_name ne contient alors aucun numéro. C'est le bug qui faisait
    // afficher « tout est à jour » en permanence.

    @Test
    fun `rolling latest release takes its version from the asset name`() {
        val json = """
            [{
              "tag_name": "latest",
              "name": "Latest build",
              "body": "APK le plus récent — build automatique du push sur main.",
              "draft": false,
              "prerelease": false,
              "assets": [
                {"name": "vigie-v0.8.4.apk",
                 "browser_download_url": "https://example.invalid/vigie-v0.8.4.apk"}
              ]
            }]
        """.trimIndent()

        val release = UpdateChecker.pickRelease(json)

        assertEquals("0.8.4", release?.version)
        assertEquals("https://example.invalid/vigie-v0.8.4.apk", release?.apkUrl)
    }

    @Test
    fun `rolling latest release falls back to the release title`() {
        // OllamaChat : l'asset s'appelle app-release.apk, seul le titre porte la version.
        val json = """
            [{
              "tag_name": "latest",
              "name": "OllamaChat v1.5.2",
              "body": "Build automatique — v1.5.2",
              "draft": false,
              "prerelease": false,
              "assets": [
                {"name": "app-release.apk",
                 "browser_download_url": "https://example.invalid/app-release.apk"}
              ]
            }]
        """.trimIndent()

        assertEquals("1.5.2", UpdateChecker.pickRelease(json)?.version)
    }

    @Test
    fun `versioned asset wins over the rolling copy`() {
        // Network Scanner publie les deux : ...-v1.9.28.apk et ...-latest.apk.
        val json = """
            [{
              "tag_name": "latest",
              "name": "Latest build",
              "draft": false,
              "prerelease": false,
              "assets": [
                {"name": "network-scanner-latest.apk",
                 "browser_download_url": "https://example.invalid/network-scanner-latest.apk"},
                {"name": "network-scanner-v1.9.28.apk",
                 "browser_download_url": "https://example.invalid/network-scanner-v1.9.28.apk"}
              ]
            }]
        """.trimIndent()

        val release = UpdateChecker.pickRelease(json)

        assertEquals("1.9.28", release?.version)
        assertEquals("https://example.invalid/network-scanner-v1.9.28.apk", release?.apkUrl)
    }

    @Test
    fun `tagged release keeps its tag and skips the debug apk`() {
        val json = """
            [{
              "tag_name": "v1.2.7",
              "name": "SpaceSkySea Radar v1.2.7",
              "draft": false,
              "prerelease": false,
              "assets": [
                {"name": "spaceskysea-radar-v1.2.7-debug.apk",
                 "browser_download_url": "https://example.invalid/debug.apk"},
                {"name": "spaceskysea-radar-v1.2.7.apk",
                 "browser_download_url": "https://example.invalid/release.apk"}
              ]
            }]
        """.trimIndent()

        val release = UpdateChecker.pickRelease(json)

        assertEquals("1.2.7", release?.version)
        assertEquals("https://example.invalid/release.apk", release?.apkUrl)
    }

    @Test
    fun `debug-only release is ignored in favour of the signed one`() {
        // Cuisson vapeur publie aussi une release "debug-latest".
        val json = """
            [
              {
                "tag_name": "debug-latest",
                "name": "Debug build",
                "draft": false,
                "prerelease": false,
                "assets": [
                  {"name": "app-debug.apk",
                   "browser_download_url": "https://example.invalid/app-debug.apk"}
                ]
              },
              {
                "tag_name": "latest",
                "name": "Cuisson vapeur — dernière version (v1.12)",
                "draft": false,
                "prerelease": false,
                "assets": [
                  {"name": "app-v1.12.apk",
                   "browser_download_url": "https://example.invalid/app-v1.12.apk"}
                ]
              }
            ]
        """.trimIndent()

        val release = UpdateChecker.pickRelease(json)

        assertEquals("1.12", release?.version)
        assertEquals("https://example.invalid/app-v1.12.apk", release?.apkUrl)
    }

    @Test
    fun `highest version wins across releases`() {
        val json = """
            [
              {"tag_name": "v0.10.0", "draft": false, "prerelease": false,
               "assets": [{"name": "monuments-nearby-v0.10.0.apk",
                           "browser_download_url": "https://example.invalid/0.10.0.apk"}]},
              {"tag_name": "v0.9.9", "draft": false, "prerelease": false,
               "assets": [{"name": "monuments-nearby-v0.9.9.apk",
                           "browser_download_url": "https://example.invalid/0.9.9.apk"}]}
            ]
        """.trimIndent()

        assertEquals("0.10.0", UpdateChecker.pickRelease(json)?.version)
    }

    @Test
    fun `drafts are ignored and prereleases are only a fallback`() {
        val withStable = """
            [
              {"tag_name": "v2.0.0", "draft": true, "prerelease": false,
               "assets": [{"name": "app-v2.0.0.apk", "browser_download_url": "https://example.invalid/draft.apk"}]},
              {"tag_name": "v1.9.0", "draft": false, "prerelease": true,
               "assets": [{"name": "app-v1.9.0.apk", "browser_download_url": "https://example.invalid/pre.apk"}]},
              {"tag_name": "v1.8.0", "draft": false, "prerelease": false,
               "assets": [{"name": "app-v1.8.0.apk", "browser_download_url": "https://example.invalid/stable.apk"}]}
            ]
        """.trimIndent()

        assertEquals("1.8.0", UpdateChecker.pickRelease(withStable)?.version)

        val onlyPrerelease = """
            [{"tag_name": "v1.9.0", "draft": false, "prerelease": true,
              "assets": [{"name": "app-v1.9.0.apk", "browser_download_url": "https://example.invalid/pre.apk"}]}]
        """.trimIndent()

        assertEquals("1.9.0", UpdateChecker.pickRelease(onlyPrerelease)?.version)
    }

    @Test
    fun `release without a usable apk or version yields nothing`() {
        val noApk = """
            [{"tag_name": "v1.0.0", "draft": false, "prerelease": false,
              "assets": [{"name": "sources.zip", "browser_download_url": "https://example.invalid/sources.zip"}]}]
        """.trimIndent()
        assertNull(UpdateChecker.pickRelease(noApk))

        val noVersionAnywhere = """
            [{"tag_name": "latest", "name": "Latest build", "body": "build auto",
              "draft": false, "prerelease": false,
              "assets": [{"name": "app-release.apk", "browser_download_url": "https://example.invalid/app.apk"}]}]
        """.trimIndent()
        assertNull(UpdateChecker.pickRelease(noVersionAnywhere))

        assertNull(UpdateChecker.pickRelease("[]"))
        assertNull(UpdateChecker.pickRelease("pas du json"))
    }

    @Test
    fun `free text version needs the v prefix to avoid false positives`() {
        // « Android 14.0 » dans les notes ne doit pas passer pour une version.
        val json = """
            [{"tag_name": "latest", "name": "Latest build",
              "body": "Compatible Android 14.0 et supérieur.",
              "draft": false, "prerelease": false,
              "assets": [{"name": "app-release.apk", "browser_download_url": "https://example.invalid/app.apk"}]}]
        """.trimIndent()

        assertNull(UpdateChecker.pickRelease(json))
    }
}
