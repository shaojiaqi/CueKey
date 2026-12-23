package com.aireply.keyboard.core

import com.aireply.keyboard.model.AiConfig
import com.aireply.keyboard.model.AssistMode
import com.aireply.keyboard.model.PersonaProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

interface LlmGateway {
    suspend fun chatCompletion(
        config: AiConfig,
        apiKey: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double = 0.3,
        maxTokens: Int = 512,
        jsonMode: Boolean = false
    ): String

    suspend fun visionCompletion(
        config: AiConfig,
        apiKey: String,
        prompt: String,
        base64Jpeg: String,
        maxTokens: Int = 600
    ): String

    suspend fun jevSystemOneJudge(
        config: AiConfig,
        jevApiKey: String,
        mode: AssistMode,
        contextText: String,
        persona: PersonaProfile
    ): String

    suspend fun testConnection(config: AiConfig, apiKey: String): ConnectionTestResult
}

data class ConnectionTestResult(
    val success: Boolean,
    val latencyMs: Long,
    val message: String
)

/**
 * HTTP client for OpenAI-compatible endpoints (SiliconFlow default) and optional Jev Track B.
 * Security: API keys are sent strictly in the Authorization header and are NEVER logged or echoed.
 */
class AiApiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(50, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
) : LlmGateway {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val mediaTypeJson = "application/json; charset=utf-8".toMediaType()

    override suspend fun chatCompletion(
        config: AiConfig,
        apiKey: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double,
        maxTokens: Int,
        jsonMode: Boolean
    ): String = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        require(key.isNotEmpty()) { "尚未配置 API Key，请先在主 App「模型」页填写。" }
        val endpoint = normalizeChatEndpoint(config.baseUrl)
        val model = config.textModel.trim().ifEmpty { AiConfig.DEFAULT_TEXT_MODEL }

        val messages = buildJsonArray {
            add(buildJsonObject {
                put("role", "system")
                put("content", systemPrompt)
            })
            add(buildJsonObject {
                put("role", "user")
                put("content", userPrompt)
            })
        }

        val includeDisableThinking = config.disableThinking
        val bodyObj = buildChatRequestBody(
            model = model,
            messages = messages,
            temperature = temperature,
            maxTokens = maxTokens,
            jsonMode = jsonMode,
            includeDisableThinking = includeDisableThinking
        )

        val firstAttempt = executePost(endpoint, key, bodyObj.toString())
        if (firstAttempt.isSuccess) {
            return@withContext extractAssistantContent(firstAttempt.body)
        }

        // Graceful retry for OpenAI-compatible servers that reject `enable_thinking` or `response_format`
        if (firstAttempt.code == 400 && (includeDisableThinking || jsonMode)) {
            val fallbackObj = buildChatRequestBody(
                model = model,
                messages = messages,
                temperature = temperature,
                maxTokens = maxTokens,
                jsonMode = false,
                includeDisableThinking = false
            )
            val retry = executePost(endpoint, key, fallbackObj.toString())
            if (retry.isSuccess) {
                return@withContext extractAssistantContent(retry.body)
            }
            throw IOException("请求失败 (HTTP ${retry.code}): ${summarizeError(retry.body)}")
        }

        throw IOException("请求失败 (HTTP ${firstAttempt.code}): ${summarizeError(firstAttempt.body)}")
    }

    override suspend fun visionCompletion(
        config: AiConfig,
        apiKey: String,
        prompt: String,
        base64Jpeg: String,
        maxTokens: Int
    ): String = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        require(key.isNotEmpty()) { "尚未配置 API Key，请先在主 App「模型」页填写。" }
        val endpoint = normalizeChatEndpoint(config.baseUrl)
        val visionModel = config.visionModel.trim().ifEmpty { AiConfig.DEFAULT_VISION_MODEL }

        val messages = buildJsonArray {
            add(buildJsonObject {
                put("role", "user")
                put("content", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "image_url")
                        put("image_url", buildJsonObject {
                            put("url", "data:image/jpeg;base64,$base64Jpeg")
                        })
                    })
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", prompt)
                    })
                })
            })
        }

        val bodyObj = buildChatRequestBody(
            model = visionModel,
            messages = messages,
            temperature = 0.2,
            maxTokens = maxTokens,
            jsonMode = false,
            includeDisableThinking = config.disableThinking
        )

        val firstAttempt = executePost(endpoint, key, bodyObj.toString())
        if (firstAttempt.isSuccess) {
            return@withContext extractAssistantContent(firstAttempt.body)
        }

        if (firstAttempt.code == 400 && config.disableThinking) {
            val retryBody = buildChatRequestBody(
                model = visionModel,
                messages = messages,
                temperature = 0.2,
                maxTokens = maxTokens,
                jsonMode = false,
                includeDisableThinking = false
            )
            val retry = executePost(endpoint, key, retryBody.toString())
            if (retry.isSuccess) {
                return@withContext extractAssistantContent(retry.body)
            }
            throw IOException("截图识别失败 (HTTP ${retry.code}): ${summarizeError(retry.body)}")
        }

        throw IOException("截图识别失败 (HTTP ${firstAttempt.code}): ${summarizeError(firstAttempt.body)}")
    }

    override suspend fun jevSystemOneJudge(
        config: AiConfig,
        jevApiKey: String,
        mode: AssistMode,
        contextText: String,
        persona: PersonaProfile
    ): String = withContext(Dispatchers.IO) {
        val base = config.jevBaseUrl.trim().trimEnd('/')
        val key = jevApiKey.trim()
        val model = config.jevModel.trim()
        require(base.isNotEmpty() && key.isNotEmpty() && model.isNotEmpty()) {
            "Jev systemone 配置不完整"
        }

        val endpoint = if (base.endsWith("/v1/systemone")) base else "$base/v1/systemone"
        val payload = buildJsonObject {
            put("model", model)
            put("mode", mode.name.lowercase())
            put("text", contextText)
            put("persona", buildJsonObject {
                put("name", persona.name)
                put("relationship", persona.relationshipStage)
                put("taboos", persona.preferencesAndTaboos)
                put("positioning", persona.myPositioning)
            })
        }

        val response = executePost(endpoint, key, payload.toString())
        if (!response.isSuccess) {
            throw IOException("Jev systemone HTTP ${response.code}: ${summarizeError(response.body)}")
        }
        response.body
    }

    override suspend fun testConnection(config: AiConfig, apiKey: String): ConnectionTestResult {
        val start = System.currentTimeMillis()
        return try {
            val reply = chatCompletion(
                config = config,
                apiKey = apiKey,
                systemPrompt = "你是一个连通性测试助手。",
                userPrompt = "请只回复：OK",
                temperature = 0.0,
                maxTokens = 16,
                jsonMode = false
            )
            val latency = System.currentTimeMillis() - start
            ConnectionTestResult(
                success = true,
                latencyMs = latency,
                message = "连接成功（${latency}ms）：${reply.trim().take(24)}"
            )
        } catch (e: Exception) {
            val latency = System.currentTimeMillis() - start
            ConnectionTestResult(
                success = false,
                latencyMs = latency,
                message = e.message ?: "连接失败"
            )
        }
    }

    private fun buildChatRequestBody(
        model: String,
        messages: JsonArray,
        temperature: Double,
        maxTokens: Int,
        jsonMode: Boolean,
        includeDisableThinking: Boolean
    ): JsonObject = buildJsonObject {
        put("model", model)
        put("messages", messages)
        put("temperature", temperature)
        put("max_tokens", maxTokens)
        if (jsonMode) {
            put("response_format", buildJsonObject { put("type", "json_object") })
        }
        if (includeDisableThinking) {
            put("enable_thinking", false)
        }
    }

    private data class HttpResult(
        val code: Int,
        val isSuccess: Boolean,
        val body: String
    )

    private fun executePost(url: String, apiKey: String, jsonBody: String): HttpResult {
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .post(jsonBody.toRequestBody(mediaTypeJson))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            return HttpResult(
                code = response.code,
                isSuccess = response.isSuccessful,
                body = raw
            )
        }
    }

    private fun extractAssistantContent(rawJson: String): String {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val choices = root["choices"]?.jsonArray
            ?: throw IOException("响应缺少 choices 字段")
        val first = choices.firstOrNull()?.jsonObject
            ?: throw IOException("响应 choices 为空")
        val message = first["message"]?.jsonObject
            ?: throw IOException("响应缺少 message 字段")
        val contentElem = message["content"]
        return when (contentElem) {
            is JsonPrimitive -> contentElem.contentOrNull.orEmpty()
            is JsonArray -> contentElem.mapNotNull { part ->
                (part as? JsonObject)?.get("text")?.let { (it as? JsonPrimitive)?.contentOrNull }
            }.joinToString("\n")
            else -> ""
        }.trim()
    }

    private fun normalizeChatEndpoint(baseUrl: String): String {
        val clean = baseUrl.trim().trimEnd('/')
            .ifEmpty { AiConfig.DEFAULT_SILICONFLOW_BASE_URL }
        return when {
            clean.endsWith("/chat/completions") -> clean
            clean.endsWith("/v1") -> "$clean/chat/completions"
            else -> "$clean/v1/chat/completions"
        }
    }

    private fun summarizeError(rawBody: String): String {
        return try {
            val root = json.parseToJsonElement(rawBody).jsonObject
            val errObj = root["error"] as? JsonObject
            val msg = (errObj?.get("message") as? JsonPrimitive)?.contentOrNull
                ?: (root["message"] as? JsonPrimitive)?.contentOrNull
            msg?.take(120) ?: rawBody.take(120)
        } catch (_: Exception) {
            rawBody.take(120).ifBlank { "未知网络错误" }
        }
    }
}
