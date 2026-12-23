package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.AppLanguage
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.ColorPalette
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.ReplyLanguage
import com.cuekey.keyboard.model.SelfProfile
import com.cuekey.keyboard.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class V200ThemeAndLocaleTest {

    @Test
    fun appearanceConfigAndLocalBackup_roundTripAndSupportLegacyBackups() {
        val bundle = AppBackupBundle(
            config = AiConfig(
                themeMode = ThemeMode.DARK,
                colorPalette = ColorPalette.WARM_PAPER,
                appLanguage = AppLanguage.ZH_HK,
                replyLanguage = ReplyLanguage.ZH_HK
            ),
            selfProfile = SelfProfile(facts = "常驻香港"),
            personas = PersonaProfile.defaults(),
            activePersonaId = "crush_linwan",
            scenarioPacks = BuiltInScenarioPacks.all(),
            activeScenarioPackId = BuiltInScenarioPacks.ID_DATING
        )

        val json = LocalBackupCodec.exportToJson(bundle)
        assertTrue(json.contains("\"themeMode\": \"DARK\""))
        assertTrue(json.contains("\"colorPalette\": \"WARM_PAPER\""))
        assertTrue(json.contains("\"appLanguage\": \"ZH_HK\""))
        assertTrue(json.contains("\"replyLanguage\": \"ZH_HK\""))

        val restored = LocalBackupCodec.parseFromJson(json).getOrThrow()
        assertEquals(ThemeMode.DARK, restored.config.themeMode)
        assertEquals(ColorPalette.WARM_PAPER, restored.config.colorPalette)
        assertEquals(AppLanguage.ZH_HK, restored.config.appLanguage)
        assertEquals(ReplyLanguage.ZH_HK, restored.config.replyLanguage)

        // Legacy backup JSON omitting themeMode / colorPalette / appLanguage restores cleanly to defaults
        val legacyJson = json
            .replace(Regex(",?\\s*\"themeMode\"\\s*:\\s*\"[^\"]+\""), "")
            .replace(Regex(",?\\s*\"colorPalette\"\\s*:\\s*\"[^\"]+\""), "")
            .replace(Regex(",?\\s*\"appLanguage\"\\s*:\\s*\"[^\"]+\""), "")
        val parsedLegacy = LocalBackupCodec.parseFromJson(legacyJson).getOrThrow()
        assertEquals(ThemeMode.SYSTEM, parsedLegacy.config.themeMode)
        assertEquals(ColorPalette.DYNAMIC, parsedLegacy.config.colorPalette)
        assertEquals(AppLanguage.ZH_CN, parsedLegacy.config.appLanguage)
    }

    @Test
    fun trilingualStringResources_haveIdenticalCompleteKeySets() {
        val resRoot = findResDir()
        val locales = listOf("values", "values-zh-rCN", "values-zh-rHK", "values-en")
        val keySets = locales.associateWith { folder ->
            val file = File(resRoot, "$folder/strings.xml")
            assertTrue("Missing strings.xml at ${file.absolutePath}", file.exists())
            parseStringKeys(file)
        }

        val baseline = keySets["values"]!!
        assertTrue("Expected rich string table", baseline.size >= 60)
        for (locale in locales) {
            val actual = keySets[locale]!!
            val missing = baseline - actual
            val extra = actual - baseline
            assertTrue("$locale missing keys: $missing", missing.isEmpty())
            assertTrue("$locale unexpected extra keys: $extra", extra.isEmpty())
        }

        // Spot-check authentic Hong Kong Cantonese copy exists in values-zh-rHK
        val hkText = File(resRoot, "values-zh-rHK/strings.xml").readText()
        assertTrue(hkText.contains("一鍵截圖"))
        assertTrue(hkText.contains("按住講嘢"))
        assertTrue(hkText.contains("分寸風險"))
    }

    private fun findResDir(): File {
        val candidates = listOf(
            File("src/main/res"),
            File("app/src/main/res")
        )
        return candidates.first { it.isDirectory }
    }

    private fun parseStringKeys(xmlFile: File): Set<String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlFile)
        val nodes = doc.getElementsByTagName("string")
        val keys = mutableSetOf<String>()
        for (i in 0 until nodes.length) {
            val name = nodes.item(i).attributes.getNamedItem("name")?.nodeValue
            if (!name.isNullOrBlank()) keys.add(name)
        }
        return keys
    }
}
