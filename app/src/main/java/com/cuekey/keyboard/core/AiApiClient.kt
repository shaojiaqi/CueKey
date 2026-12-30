package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.AssistMode
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.voice.VoiceFillerCleaner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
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
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ApiCallException(
    val httpCode: Int?,
    val isRetryable: Boolean,
    val friendlyMessage: String,
    cause: Throwable? = null
) : IOException(friendlyMessage, cause)

data class ApiCallMetrics(
    val modelUsed: String = "",
    val usedFallback: Boolean = false,
    val httpStatus: Int? = null,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val durationMs: Long = 0L
)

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

    suspend fun chatCompletionMessages(
        config: AiConfig,
        apiKey: String,
        messages: List<ChatMessage>,
        temperature: Double = 0.4,
        maxTokens: Int = 700
    ): String {
        val sys = messages.firstOrNull { it.role == AskAiSession.ROLE_SYSTEM }?.content.orEmpty()
        val user = messages.filter { it.role != AskAiSession.ROLE_SYSTEM }
            .joinToString("\n") { "${it.role}: ${it.content}" }
        return chatCompletion(config, apiKey, sys, user, temperature, maxTokens, jsonMode = false)
    }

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

    suspend fun transcribeAudio(
        wavBytes: ByteArray,
        config: AiConfig,
        apiKey: String
    ): Result<String> = Result.failure(UnsupportedOperationException("ASR not configured"))

    fun consumeLastFailoverNotice(): String? = null

    fun consumeLastCallMetrics(): ApiCallMetrics? = null
}

data class ConnectionTestResult(
    val success: Boolean,
    val latencyMs: Long,
    val message: String
)

/**
 * HTTP client for OpenAI-compatible endpoints (SiliconFlow default) and optional Jev Track B.
 * V1.3: Automatic primary -> fallback text model failover on 429/5xx/timeout + friendly Chinese errors.
 * Security: API keys are sent strictly in the Authorization header and are NEVER logged or echoed.
 */
class AiApiClient(
    private val httpClient: OkHttpClient = SharedHttpClients.apiClient
) : LlmGateway {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val mediaTypeJson = "application/json; charset=utf-8".toMediaType()

    @Volatile
    private var lastFailoverNotice: String? = null

    @Volatile
    private var lastCallMetrics: ApiCallMetrics? = null

    override fun consumeLastFailoverNotice(): String? {
        val current = lastFailoverNotice
        lastFailoverNotice = null
        return current
    }

    override fun consumeLastCallMetrics(): ApiCallMetrics? {
        val current = lastCallMetrics
        lastCallMetrics = null
        return current
    }

    override suspend fun chatCompletion(
        config: AiConfig,
        apiKey: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double,
        maxTokens: Int,
        jsonMode: Boolean
    ): String = chatCompletionInternal(
        config = config,
        apiKey = apiKey,
        messages = listOf(
            ChatMessage(AskAiSession.ROLE_SYSTEM, systemPrompt),
            ChatMessage(AskAiSession.ROLE_USER, userPrompt)
        ),
        temperature = temperature,
        maxTokens = maxTokens,
        jsonMode = jsonMode
    )

    override suspend fun chatCompletionMessages(
        config: AiConfig,
        apiKey: String,
        messages: List<ChatMessage>,
        temperature: Double,
        maxTokens: Int
    ): String = chatCompletionInternal(
        config = config,
        apiKey = apiKey,
        messages = messages,
        temperature = temperature,
        maxTokens = maxTokens,
        jsonMode = false
    )

    private suspend fun chatCompletionInternal(
        config: AiConfig,
        apiKey: String,
        messages: List<ChatMessage>,
        temperature: Double,
        maxTokens: Int,
        jsonMode: Boolean
    ): String = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        require(key.isNotEmpty()) { "尚未配置 API Key，请先在主 App「模型」页填写。" }
        val primaryModel = config.textModel.trim().ifEmpty { AiConfig.DEFAULT_TEXT_MODEL }
        val fallbackModel = config.fallbackTextModel.trim()

        try {
            executeChatWithModel(
                config = config,
                apiKey = key,
                model = primaryModel,
                chatMessages = messages,
                temperature = temperature,
                maxTokens = maxTokens,
                jsonMode = jsonMode,
                usedFallback = false
            )
        } catch (primaryErr: ApiCallException) {
            if (primaryErr.isRetryable && fallbackModel.isNotEmpty() && fallbackModel != primaryModel) {
                try {
                    val result = executeChatWithModel(
                        config = config,
                        apiKey = key,
                        model = fallbackModel,
                        chatMessages = messages,
                        temperature = temperature,
                        maxTokens = maxTokens,
                        jsonMode = jsonMode,
                        usedFallback = true
                    )
                    lastFailoverNotice = "主模型繁忙，已自动降级至备用模型（${fallbackModel.substringAfterLast('/')}）"
                    result
                } catch (fallbackErr: ApiCallException) {
                    throw ApiCallException(
                        httpCode = fallbackErr.httpCode,
                        isRetryable = fallbackErr.isRetryable,
                        friendlyMessage = "主备模型均暂时不可用：${fallbackErr.friendlyMessage}",
                        cause = fallbackErr
                    )
                }
            } else {
                throw primaryErr
            }
        }
    }

    private suspend fun executeChatWithModel(
        config: AiConfig,
        apiKey: String,
        model: String,
        chatMessages: List<ChatMessage>,
        temperature: Double,
        maxTokens: Int,
        jsonMode: Boolean,
        usedFallback: Boolean = false
    ): String {
        val startMs = System.currentTimeMillis()
        val endpoint = normalizeChatEndpoint(config.baseUrl)
        val messages = buildJsonArray {
            for (msg in chatMessages) {
                add(buildJsonObject {
                    put("role", msg.role)
                    put("content", msg.content)
                })
            }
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

        // When a fallback text model is configured, fail over immediately on 502/503/504;
        // otherwise perform 1 fast transient retry before surfacing error.
        val hasFallback = config.fallbackTextModel.trim().let { it.isNotEmpty() && it != model }
        val firstAttempt = if (!usedFallback && !hasFallback) {
            executePostWithTransientRetry(endpoint, apiKey, bodyObj.toString(), maxTransientRetries = 1)
        } else {
            executePostSafe(endpoint, apiKey, bodyObj.toString())
        }
        if (firstAttempt.isSuccess) {
            val (promptTok, compTok) = extractTokenUsage(firstAttempt.body)
            lastCallMetrics = ApiCallMetrics(
                modelUsed = model,
                usedFallback = usedFallback,
                httpStatus = firstAttempt.code,
                promptTokens = promptTok,
                completionTokens = compTok,
                durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            )
            return extractAssistantContent(firstAttempt.body)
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
            val retry = executePostSafe(endpoint, apiKey, fallbackObj.toString())
            if (retry.isSuccess) {
                val (promptTok, compTok) = extractTokenUsage(retry.body)
                lastCallMetrics = ApiCallMetrics(
                    modelUsed = model,
                    usedFallback = usedFallback,
                    httpStatus = retry.code,
                    promptTokens = promptTok,
                    completionTokens = compTok,
                    durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                )
                return extractAssistantContent(retry.body)
            }
            lastCallMetrics = ApiCallMetrics(
                modelUsed = model,
                usedFallback = usedFallback,
                httpStatus = retry.code,
                durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            )
            throw mapHttpFailure(retry.code, retry.body)
        }

        lastCallMetrics = ApiCallMetrics(
            modelUsed = model,
            usedFallback = usedFallback,
            httpStatus = firstAttempt.code,
            durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
        )
        throw mapHttpFailure(firstAttempt.code, firstAttempt.body)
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

        val startMs = System.currentTimeMillis()
        val firstAttempt = executePostWithTransientRetry(endpoint, key, bodyObj.toString(), maxTransientRetries = 1)
        if (firstAttempt.isSuccess) {
            val (promptTok, compTok) = extractTokenUsage(firstAttempt.body)
            lastCallMetrics = ApiCallMetrics(
                modelUsed = visionModel,
                usedFallback = false,
                httpStatus = firstAttempt.code,
                promptTokens = promptTok,
                completionTokens = compTok,
                durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            )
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
            val retry = executePostSafe(endpoint, key, retryBody.toString())
            if (retry.isSuccess) {
                val (promptTok, compTok) = extractTokenUsage(retry.body)
                lastCallMetrics = ApiCallMetrics(
                    modelUsed = visionModel,
                    usedFallback = false,
                    httpStatus = retry.code,
                    promptTokens = promptTok,
                    completionTokens = compTok,
                    durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                )
                return@withContext extractAssistantContent(retry.body)
            }
            throw mapHttpFailure(retry.code, retry.body, prefix = "截图识图失败")
        }

        throw mapHttpFailure(firstAttempt.code, firstAttempt.body, prefix = "截图识图失败")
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

        val response = executePostSafe(endpoint, key, payload.toString())
        if (!response.isSuccess) {
            throw mapHttpFailure(response.code, response.body, prefix = "Jev 研判接口失败")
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
            val failover = consumeLastFailoverNotice()
            val extra = if (!failover.isNullOrBlank()) "（$failover）" else ""
            ConnectionTestResult(
                success = true,
                latencyMs = latency,
                message = "连接成功（${latency}ms）：${reply.trim().take(24)}$extra"
            )
        } catch (e: Exception) {
            val latency = System.currentTimeMillis() - start
            ConnectionTestResult(
                success = false,
                latencyMs = latency,
                message = e.message ?: "连接失败，请检查网络或配置"
            )
        }
    }

    /**
     * Uploads a 16kHz mono WAV payload to OpenAI-compatible `/v1/audio/transcriptions`
     * (e.g. SiliconFlow FunAudioLLM/SenseVoiceSmall or Qwen/Qwen3-ASR-1.7B).
     */
    override suspend fun transcribeAudio(
        wavBytes: ByteArray,
        config: AiConfig,
        apiKey: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("尚未配置 API Key，无法调用云端语音识别。"))
        }
        if (wavBytes.size <= 44) {
            return@withContext Result.failure(IllegalArgumentException("录音数据为空，请重试。"))
        }

        val endpoint = normalizeAudioTranscriptionsEndpoint(config.baseUrl)
        val model = config.asrModel.trim().ifEmpty { AiConfig.DEFAULT_ASR_MODEL }
        val multipartBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", model)
            .addFormDataPart(
                "file",
                "voice.wav",
                wavBytes.toRequestBody("audio/wav".toMediaType())
            )
            .build()

        val request = Request.Builder()
            .url(endpoint)
            .addHeader("Authorization", "Bearer $key")
            .post(multipartBody)
            .build()

        try {
            val httpResult = executeRequestWithTransientRetry(request, maxTransientRetries = 1)
            if (!httpResult.isSuccess) {
                val failure = mapHttpFailure(httpResult.code, httpResult.body, prefix = "语音识别失败")
                return@withContext Result.failure(failure)
            }
            val parsedText = extractTranscriptionText(httpResult.body)
            val finalText = if (config.voiceAutoCleanFillers) {
                VoiceFillerCleaner.clean(parsedText)
            } else {
                VoiceFillerCleaner.stripAsrTagsOnly(parsedText)
            }
            if (finalText.isBlank()) {
                Result.failure(IllegalStateException("未识别到清晰人声，请靠近麦克风重试。"))
            } else {
                Result.success(finalText)
            }
        } catch (e: ApiCallException) {
            Result.failure(e)
        } catch (e: SocketTimeoutException) {
            Result.failure(ApiCallException(null, true, "语音识别响应超时，请稍后重试", e))
        } catch (e: UnknownHostException) {
            Result.failure(ApiCallException(null, true, "网络连接不可用，无法调用云端语音识别", e))
        } catch (e: IOException) {
            Result.failure(ApiCallException(null, true, "网络波动导致语音识别中断，请重试", e))
        } catch (e: Exception) {
            Result.failure(IllegalStateException(e.message ?: "语音识别失败，请重试"))
        }
    }

    private fun extractTranscriptionText(rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return ""
        return try {
            val root = json.parseToJsonElement(trimmed).jsonObject
            (root["text"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
        } catch (_: Exception) {
            // Some plain-text endpoints may return raw text directly
            trimmed
        }
    }

    private fun normalizeAudioTranscriptionsEndpoint(baseUrl: String): String {
        val clean = baseUrl.trim().trimEnd('/')
            .ifEmpty { AiConfig.DEFAULT_SILICONFLOW_BASE_URL }
        return when {
            clean.endsWith("/audio/transcriptions") -> clean
            clean.endsWith("/chat/completions") ->
                clean.removeSuffix("/chat/completions") + "/audio/transcriptions"
            clean.endsWith("/v1") -> "$clean/audio/transcriptions"
            else -> "$clean/v1/audio/transcriptions"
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

    private suspend fun executePostWithTransientRetry(
        url: String,
        apiKey: String,
        jsonBody: String,
        maxTransientRetries: Int = 1
    ): HttpResult {
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .post(jsonBody.toRequestBody(mediaTypeJson))
            .build()
        return executeRequestWithTransientRetry(request, maxTransientRetries)
    }

    private suspend fun executeRequestWithTransientRetry(
        request: Request,
        maxTransientRetries: Int
    ): HttpResult {
        var attempt = 0
        while (true) {
            try {
                val res = executeRequestCancellable(request)
                val isTransientHttp = res.code in setOf(502, 503, 504)
                if (isTransientHttp && attempt < maxTransientRetries) {
                    attempt++
                    delay(350L * attempt)
                    continue
                }
                return res
            } catch (e: ApiCallException) {
                if (e.isRetryable && attempt < maxTransientRetries) {
                    attempt++
                    delay(350L * attempt)
                    continue
                }
                throw e
            }
        }
    }

    private suspend fun executePostSafe(url: String, apiKey: String, jsonBody: String): HttpResult {
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .post(jsonBody.toRequestBody(mediaTypeJson))
            .build()
        return executeRequestCancellable(request)
    }

    private suspend fun executeRequestCancellable(request: Request): HttpResult {
        val call = httpClient.newCall(request)
        return try {
            suspendCancellableCoroutine { cont ->
                cont.invokeOnCancellation {
                    try {
                        call.cancel()
                    } catch (_: Exception) {
                    }
                }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (!cont.isActive) return
                        cont.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.use { resp ->
                            val raw = try {
                                readBoundedUtf8Body(resp.body)
                            } catch (e: IOException) {
                                if (cont.isActive) cont.resumeWithException(e)
                                return
                            }
                            if (cont.isActive) {
                                cont.resume(
                                    HttpResult(
                                        code = resp.code,
                                        isSuccess = resp.isSuccessful,
                                        body = raw
                                    )
                                )
                            }
                        }
                    }
                })
            }
        } catch (e: SocketTimeoutException) {
            throw ApiCallException(
                httpCode = null,
                isRetryable = true,
                friendlyMessage = "模型响应超时，请稍后重试或配置备用模型",
                cause = e
            )
        } catch (e: UnknownHostException) {
            throw ApiCallException(
                httpCode = null,
                isRetryable = false,
                friendlyMessage = "无法连接到模型服务，请检查手机网络或 Base URL",
                cause = e
            )
        } catch (e: IOException) {
            throw ApiCallException(
                httpCode = null,
                isRetryable = true,
                friendlyMessage = "网络波动导致请求中断，请稍后重试",
                cause = e
            )
        }
    }

    private fun readBoundedUtf8Body(body: okhttp3.ResponseBody?): String {
        if (body == null) return ""
        val maxBytes = 2 * 1024 * 1024 // 2 MB cap prevents abnormal responses from OOMing IME
        val source = body.source()
        source.request(maxBytes.toLong() + 1L)
        val buffer = source.buffer
        val bytesToRead = minOf(buffer.size, maxBytes.toLong())
        return buffer.clone().readUtf8(bytesToRead)
    }

    private fun mapHttpFailure(code: Int, rawBody: String, prefix: String = "生成失败"): ApiCallException {
        val retryable = code == 429 || code in 500..599
        val reason = when (code) {
            401, 403 -> "API Key 无效或额度不足，请在「模型」页检查密钥"
            404 -> "模型名称或端点地址不存在，请在「模型」页核对"
            429 -> "请求过于频繁或触发限流（HTTP 429），请稍候重试"
            in 500..599 -> "模型服务端暂时繁忙（HTTP $code），请稍后重试"
            else -> {
                val cleanMsg = extractSafeMessage(rawBody)
                if (cleanMsg.isNotEmpty()) "$prefix（HTTP $code）：$cleanMsg" else "$prefix（HTTP $code）"
            }
        }
        return ApiCallException(httpCode = code, isRetryable = retryable, friendlyMessage = reason)
    }

    private fun extractTokenUsage(rawJson: String): Pair<Int, Int> {
        return try {
            val root = json.parseToJsonElement(rawJson).jsonObject
            val usage = root["usage"] as? JsonObject ?: return 0 to 0
            val prompt = (usage["prompt_tokens"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
            val completion = (usage["completion_tokens"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
            prompt.coerceAtLeast(0) to completion.coerceAtLeast(0)
        } catch (_: Exception) {
            0 to 0
        }
    }

    private fun extractAssistantContent(rawJson: String): String {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val choices = root["choices"]?.jsonArray
            ?: throw ApiCallException(null, false, "模型返回内容为空，请重试")
        val first = choices.firstOrNull()?.jsonObject
            ?: throw ApiCallException(null, false, "模型未返回有效回复，请重试")
        val message = first["message"]?.jsonObject
            ?: throw ApiCallException(null, false, "模型响应格式异常，请重试")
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

    private fun extractSafeMessage(rawBody: String): String {
        return try {
            val root = json.parseToJsonElement(rawBody).jsonObject
            val errObj = root["error"] as? JsonObject
            val msg = (errObj?.get("message") as? JsonPrimitive)?.contentOrNull
                ?: (root["message"] as? JsonPrimitive)?.contentOrNull
            msg?.let { DiagnosticSanitizer.maskSensitiveText(it) }?.take(80).orEmpty()
        } catch (_: Exception) {
            ""
        }
    }
}
