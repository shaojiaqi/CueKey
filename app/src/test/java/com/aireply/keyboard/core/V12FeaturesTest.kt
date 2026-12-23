package com.aireply.keyboard.core

import com.aireply.keyboard.model.BuiltInScenarioPacks
import com.aireply.keyboard.model.KnowledgeMatcher
import com.aireply.keyboard.model.PersonaProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V12FeaturesTest {

    @Test
    fun verticalBuiltInPacks_nutritionistAndLawyerHaveRedlinesAndFaqSnippets() {
        val nut = BuiltInScenarioPacks.nutritionist
        assertEquals("🥗", nut.icon)
        assertTrue(nut.guardrails.any { it.contains("医生") })
        assertTrue(nut.entityFields.any { it.label.contains("过敏") })
        assertTrue(nut.quickRefines.any { it.label == "给替代食物" })
        assertTrue(nut.knowledgeSnippets.isNotEmpty())

        val matchedNut = KnowledgeMatcher.selectRelevant("客户对海鲜过敏问怎么补蛋白", nut.knowledgeSnippets)
        assertTrue(matchedNut.first().contains("海鲜"))

        val law = BuiltInScenarioPacks.lawyer
        assertEquals("⚖️", law.icon)
        assertTrue(law.guardrails.any { it.contains("胜诉率") })
        assertTrue(law.guardrails.any { it.contains("法律意见书") })
        assertTrue(law.quickRefines.any { it.label == "加免责提示" })
        assertTrue(law.knowledgeSnippets.any { it.contains("免责") })
    }

    @Test
    fun scenarioPackCodec_exportsImportsClonesAndValidatesErrors() {
        val exported = ScenarioPackCodec.exportToJson(BuiltInScenarioPacks.nutritionist)
        val imported = ScenarioPackCodec.importFromJson(
            rawJson = exported,
            existingIds = BuiltInScenarioPacks.all().map { it.id }.toSet()
        )
        assertTrue(imported.isSuccess)
        val pack = imported.getOrThrow()
        assertFalse(pack.builtIn)
        assertTrue(pack.id.startsWith("custom_"))
        assertEquals(BuiltInScenarioPacks.nutritionist.name, pack.name)

        val invalid = ScenarioPackCodec.importFromJson("{not valid}")
        assertTrue(invalid.isFailure)

        val cloned = ScenarioPackCodec.cloneAsCustom(BuiltInScenarioPacks.lawyer, "劳动法专精包")
        assertEquals("劳动法专精包", cloned.name)
        assertFalse(cloned.builtIn)
    }

    @Test
    fun factMemoryMerger_appendsOnlyConfirmedFactsDeduplicatesAndSkipsGeneric() {
        val persona = PersonaProfile.defaults()[1]
        val merged1 = FactMemoryMerger.mergeConfirmedFacts(
            persona = persona,
            confirmedFacts = listOf("对海鲜过敏", "下周去日本", "对海鲜过敏")
        )
        assertTrue(merged1.preferencesAndTaboos.contains("对海鲜过敏"))
        assertTrue(merged1.preferencesAndTaboos.contains("下周去日本"))

        // Second merge with existing fact must not duplicate
        val merged2 = FactMemoryMerger.mergeConfirmedFacts(
            persona = merged1,
            confirmedFacts = listOf("对海鲜过敏")
        )
        assertEquals(merged1.preferencesAndTaboos, merged2.preferencesAndTaboos)

        // Generic persona is never mutated
        val genericAttempt = FactMemoryMerger.mergeConfirmedFacts(
            persona = PersonaProfile.GENERIC,
            confirmedFacts = listOf("不吃香菜")
        )
        assertEquals(PersonaProfile.GENERIC, genericAttempt)
    }

    @Test
    fun workplacePack_bindsEnterpriseChatPackagesForAntiCrossTalk() {
        val wp = BuiltInScenarioPacks.workplace
        assertTrue("com.ss.android.lark" in wp.boundPackages)
        assertTrue("com.alibaba.android.rimet" in wp.boundPackages)
        assertTrue("com.tencent.wework" in wp.boundPackages)
    }
}
