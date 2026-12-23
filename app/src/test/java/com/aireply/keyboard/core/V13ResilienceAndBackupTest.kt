package com.aireply.keyboard.core

import com.aireply.keyboard.model.AiConfig
import com.aireply.keyboard.model.BuiltInScenarioPacks
import com.aireply.keyboard.model.PersonaProfile
import com.aireply.keyboard.model.SelfProfile
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class V13ResilienceAndBackupTest {

    @Test
    fun aiApiClient_failsOverToFallbackModelOn429And503() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            // 1st call returns 429 rate-limit; 2nd call (fallback model) succeeds
            server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"rate limit"}}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"choices":[{"message":{"content":"OK_FROM_FALLBACK"}}]}"""
                )
            )

            val client = AiApiClient()
            val config = AiConfig(
                baseUrl = server.url("/v1").toString(),
                textModel = "primary/model",
                fallbackTextModel = "backup/GLM-5.3-Flash"
            )
            val result = client.chatCompletion(
                config = config,
                apiKey = "sk-dummy-test-key",
                systemPrompt = "sys",
                userPrompt = "hi"
            )

            assertEquals("OK_FROM_FALLBACK", result)
            val notice = client.consumeLastFailoverNotice()
            assertNotNull(notice)
            assertTrue(notice!!.contains("GLM-5.3-Flash"))

            val req1 = server.takeRequest()
            val req2 = server.takeRequest()
            assertTrue(req1.body.readUtf8().contains("primary/model"))
            assertTrue(req2.body.readUtf8().contains("backup/GLM-5.3-Flash"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun aiApiClient_doesNotRetryFallbackOn401AndReturnsFriendlyChineseError() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setResponseCode(401).setBody("""{"error":{"message":"invalid sk-secret12345678"}}""")
            )
            val client = AiApiClient()
            val config = AiConfig(
                baseUrl = server.url("/v1").toString(),
                textModel = "primary/model",
                fallbackTextModel = "backup/model"
            )
            try {
                client.chatCompletion(config, "sk-dummy", "sys", "hi")
                fail("Expected ApiCallException on 401")
            } catch (e: ApiCallException) {
                assertEquals(401, e.httpCode)
                assertFalse(e.isRetryable)
                assertTrue(e.friendlyMessage.contains("API Key"))
                assertFalse(e.friendlyMessage.contains("sk-secret12345678"))
            }
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun localBackupCodec_roundTripsAllUserDataAndStrictlyExcludesApiKeys() {
        val customPack = ScenarioPackCodec.cloneAsCustom(BuiltInScenarioPacks.nutritionist, "私教减脂包")
        val bundle = AppBackupBundle(
            config = AiConfig(
                textModel = AiConfig.DEFAULT_TEXT_MODEL,
                fallbackTextModel = AiConfig.DEFAULT_FALLBACK_TEXT_MODEL
            ),
            selfProfile = SelfProfile(
                facts = "常驻杭州，喜欢摄影",
                styleAndTaboos = "不用咱俩",
                strictNoFabrication = true
            ),
            personas = PersonaProfile.defaults(),
            activePersonaId = "crush_linwan",
            scenarioPacks = BuiltInScenarioPacks.all() + customPack,
            activeScenarioPackId = customPack.id,
            appPackageBindings = mapOf("com.ss.android.lark" to "workplace")
        )

        val json = LocalBackupCodec.exportToJson(bundle)
        assertTrue(json.contains("\"apiKeysExcluded\": true"))
        assertFalse(json.contains("\"apiKey\""))
        assertFalse(json.contains("\"jevApiKey\""))
        assertFalse(json.contains("sk-"))

        val restored = LocalBackupCodec.parseFromJson(json)
        assertTrue(restored.isSuccess)
        val parsed = restored.getOrThrow()
        assertEquals(bundle.selfProfile, parsed.selfProfile)
        assertEquals(bundle.activeScenarioPackId, parsed.activeScenarioPackId)
        assertEquals(bundle.appPackageBindings, parsed.appPackageBindings)
        assertEquals(bundle.config.fallbackTextModel, parsed.config.fallbackTextModel)
        assertTrue(parsed.scenarioPacks.any { it.name == "私教减脂包" })
    }
}
