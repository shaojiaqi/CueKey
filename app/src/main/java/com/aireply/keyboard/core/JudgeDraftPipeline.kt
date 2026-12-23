package com.aireply.keyboard.core

import com.aireply.keyboard.model.AiConfig
import com.aireply.keyboard.model.AssistMode
import com.aireply.keyboard.model.JudgeResult
import com.aireply.keyboard.model.PersonaProfile
import com.aireply.keyboard.model.PipelineResponse
import com.aireply.keyboard.model.SelfProfile
import com.aireply.keyboard.model.ToneStyle

/**
 * Core Judge-First orchestrator:
 * - Always runs Stage 1 Judge (Track B Jev if enabled & configured, else Track A LLM) before Stage 2 Draft.
 * - Never degrades to blind drafting: if Track B fails, cleanly falls back to Track A.
 * - Reuses Stage 1 Judge via 5-minute TTL cache when refreshing candidates ("换一批") or switching tones.
 */
class JudgeDraftPipeline(
    private val gateway: LlmGateway,
    private val judgeCache: JudgeCache = JudgeCache()
) {
    suspend fun execute(
        mode: AssistMode,
        contextText: String,
        persona: PersonaProfile,
        tones: List<ToneStyle>,
        config: AiConfig,
        apiKey: String,
        jevApiKey: String = "",
        preferredToneName: String? = null,
        avoidReplies: List<String> = emptyList(),
        forceRefreshJudge: Boolean = false,
        visionTranscript: String? = null,
        selfProfile: SelfProfile = SelfProfile()
    ): PipelineResponse {
        val safeTones = tones.ifEmpty { ToneStyle.defaults() }
        val toneNames = safeTones.map { it.name }
        val effectiveContext = contextText.trim().ifEmpty {
            if (mode == AssistMode.ICEBREAKER) {
                "目前有一段时间没有聊天，想自然开启一个轻松、低压力的新话题。"
            } else {
                throw IllegalArgumentException("输入上下文为空，请先复制对方消息或输入草稿。")
            }
        }

        val useTrackB = isTrackBReady(config, jevApiKey)
        val trackKey = if (useTrackB) "trackB:${config.jevBaseUrl}:${config.jevModel}" else "trackA:${config.textModel}"
        val cacheKey = judgeCache.buildKey(
            mode = mode,
            contextText = effectiveContext,
            personaFingerprint = "${persona.fingerprint()}||${selfProfile.fingerprint()}",
            trackKey = trackKey
        )

        val judgeResult: JudgeResult = if (!forceRefreshJudge) {
            judgeCache.get(cacheKey)
        } else {
            null
        } ?: runJudge(
            mode = mode,
            contextText = effectiveContext,
            persona = persona,
            selfProfile = selfProfile,
            tones = safeTones,
            toneNames = toneNames,
            config = config,
            apiKey = apiKey,
            jevApiKey = jevApiKey,
            useTrackB = useTrackB
        ).also { fresh ->
            judgeCache.put(cacheKey, fresh)
        }

        val selectedTone = resolveSelectedTone(
            preferredToneName = preferredToneName,
            recommendedTones = judgeResult.recommendedTones,
            allTones = safeTones
        )

        val draftSystem = PromptBuilder.buildDraftSystemPrompt(selfProfile)
        val draftUser = PromptBuilder.buildDraftUserPrompt(
            mode = mode,
            contextText = effectiveContext,
            persona = persona,
            judge = judgeResult,
            selectedTone = selectedTone,
            avoidReplies = avoidReplies,
            selfProfile = selfProfile
        )

        val rawDraft = gateway.chatCompletion(
            config = config,
            apiKey = apiKey,
            systemPrompt = draftSystem,
            userPrompt = draftUser,
            temperature = if (avoidReplies.isEmpty()) 0.65 else 0.85,
            maxTokens = 420,
            jsonMode = true
        )

        val candidates = CandidateSanitizer.parseAndClean(rawDraft, maxCount = 3)
            .ifEmpty {
                throw IllegalStateException("未生成有效候选回复，请点击「换一批」重试。")
            }

        val summary = buildContextSummary(mode, effectiveContext)
        return PipelineResponse(
            mode = mode,
            contextSummary = summary,
            judge = judgeResult,
            activeTone = selectedTone.name,
            candidates = candidates,
            visionTranscript = visionTranscript
        )
    }

    suspend fun executeFromScreenshot(
        base64Jpeg: String,
        persona: PersonaProfile,
        tones: List<ToneStyle>,
        config: AiConfig,
        apiKey: String,
        jevApiKey: String = "",
        preferredToneName: String? = null,
        selfProfile: SelfProfile = SelfProfile()
    ): PipelineResponse {
        val visionPrompt = PromptBuilder.buildVisionExtractionPrompt()
        val transcript = gateway.visionCompletion(
            config = config,
            apiKey = apiKey,
            prompt = visionPrompt,
            base64Jpeg = base64Jpeg,
            maxTokens = 650
        ).trim()

        if (transcript.isBlank()) {
            throw IllegalStateException("未能从最新截图中识别出聊天内容。")
        }

        return execute(
            mode = AssistMode.SCREENSHOT_REPLY,
            contextText = transcript,
            persona = persona,
            tones = tones,
            config = config,
            apiKey = apiKey,
            jevApiKey = jevApiKey,
            preferredToneName = preferredToneName,
            visionTranscript = transcript,
            selfProfile = selfProfile
        )
    }

    fun clearCache() {
        judgeCache.clear()
    }

    private suspend fun runJudge(
        mode: AssistMode,
        contextText: String,
        persona: PersonaProfile,
        selfProfile: SelfProfile,
        tones: List<ToneStyle>,
        toneNames: List<String>,
        config: AiConfig,
        apiKey: String,
        jevApiKey: String,
        useTrackB: Boolean
    ): JudgeResult {
        if (useTrackB) {
            try {
                val rawJev = gateway.jevSystemOneJudge(
                    config = config,
                    jevApiKey = jevApiKey,
                    mode = mode,
                    contextText = contextText,
                    persona = persona
                )
                val parsed = JudgeParser.parseTrackBJev(rawJev, toneNames)
                if (parsed != null) return parsed
            } catch (_: Exception) {
                // Fall through cleanly to Track A LLM judge; never degrade to blind drafting
            }
        }

        val systemPrompt = PromptBuilder.buildJudgeSystemPrompt(tones)
        val userPrompt = PromptBuilder.buildJudgeUserPrompt(mode, contextText, persona, selfProfile)
        val rawJudge = gateway.chatCompletion(
            config = config,
            apiKey = apiKey,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            temperature = 0.2,
            maxTokens = 380,
            jsonMode = true
        )
        return JudgeParser.parseTrackA(rawJudge, toneNames)
    }

    private fun resolveSelectedTone(
        preferredToneName: String?,
        recommendedTones: List<String>,
        allTones: List<ToneStyle>
    ): ToneStyle {
        if (!preferredToneName.isNullOrBlank()) {
            allTones.firstOrNull { it.name == preferredToneName }?.let { return it }
        }
        for (rec in recommendedTones) {
            allTones.firstOrNull { it.name == rec }?.let { return it }
        }
        return allTones.first()
    }

    private fun isTrackBReady(config: AiConfig, jevApiKey: String): Boolean {
        return config.enableJevTrackB &&
            config.jevBaseUrl.isNotBlank() &&
            config.jevModel.isNotBlank() &&
            jevApiKey.isNotBlank()
    }

    private fun buildContextSummary(mode: AssistMode, contextText: String): String {
        val singleLine = contextText.replace(Regex("\\s+"), " ").trim()
        val preview = if (singleLine.length > 42) singleLine.take(42) + "…" else singleLine
        return "${mode.label}：$preview"
    }
}
