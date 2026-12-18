package com.fabrice.appupdater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogParserTest {

    private val valide = """
        {
          "generatedAt": "2026-12-18T17:00:00Z",
          "apps": [
            {
              "repo": "ClawFabriceH92/vigie",
              "name": "vigie",
              "label": "Vigie",
              "packageName": "com.fabrice.vigie",
              "version": "v0.8.4",
              "tag": "v0.8.4",
              "apkUrl": "https://github.com/ClawFabriceH92/vigie/releases/download/v0.8.4/vigie-v0.8.4.apk",
              "sizeBytes": 22069000,
              "sha256": "abc123"
            },
            {
              "repo": "ClawFabriceH92/lumen-horloge",
              "label": "Lumen",
              "packageName": "com.trucdecomptable.lumen",
              "version": "1.7.1",
              "apkUrl": "https://github.com/ClawFabriceH92/lumen-horloge/releases/download/latest/lumen.apk",
              "sizeBytes": 1076000,
              "sha256": "def456"
            }
          ]
        }
    """.trimIndent()

    @Test
    fun `parse lit toutes les apps du catalogue`() {
        val apps = CatalogParser.parse(valide)
        assertEquals(2, apps.size)
        val vigie = apps.first()
        assertEquals("com.fabrice.vigie", vigie.packageName)
        assertEquals("ClawFabriceH92/vigie", vigie.repo)
        assertEquals("Vigie", vigie.label)
        assertEquals("0.8.4", vigie.version)          // le "v" est retiré pour la comparaison
        assertEquals(22069000L, vigie.sizeBytes)
        assertEquals("abc123", vigie.sha256)
        assertTrue(vigie.apkUrl.endsWith("vigie-v0.8.4.apk"))
        assertEquals("1.7.1", apps[1].version)
    }

    @Test
    fun `les entrees incompletes sont ignorees`() {
        val json = """
            {"apps":[
              {"label":"Sans package","version":"1.0","apkUrl":"https://x/a.apk"},
              {"packageName":"a.b","label":"Sans URL","version":"1.0"},
              {"packageName":"a.b","label":"Sans version","apkUrl":"https://x/a.apk"},
              {"packageName":"ok.app","label":"OK","version":"2.0","apkUrl":"https://x/ok.apk"}
            ]}
        """.trimIndent()
        val apps = CatalogParser.parse(json)
        assertEquals(1, apps.size)
        assertEquals("ok.app", apps.first().packageName)
    }

    @Test
    fun `json invalide ou vide ne plante pas`() {
        assertTrue(CatalogParser.parse("pas du json").isEmpty())
        assertTrue(CatalogParser.parse("{}").isEmpty())
        assertTrue(CatalogParser.parse("{\"apps\":[]}").isEmpty())
        assertTrue(CatalogParser.parse("").isEmpty())
    }
}
