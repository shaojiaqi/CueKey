package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.AssistMode
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.JudgeResult
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.PipelineResponse
import com.cuekey.keyboard.model.ReplyLanguage
import com.cuekey.keyboard.model.ScenarioPack
import com.cuekey.keyboard.model.SelfProfile
import com.cuekey.keyboard.model.ToneStyle
import java.time.Clock
import java.time.ZonedDateTime

/**
 * Core Judge-First orchestrator driven by pluggable ScenarioPack + SelfProfile + PersonaProfile.
 * - Supports staged delivery via `onJudgeReady` so the UI renders Stage 1 Judge immediately while
 *   Stage 2 Draft streams/completes asynchronously.
 * - Reuses Stage 1 Judge via 5-minute TTL cache on tone switch, "换一批", and co-editing refinements.
 */
class JudgeDraftPipeline(
    private val gateway: LlmGateway,
    private val judgeCache: JudgeCache = JudgeCache(),
    private val clock: Clock = Clock.systemDefaultZone()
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
        selfProfile: SelfProfile = SelfProfile(),
        scenarioPack: ScenarioPack = BuiltInScenarioPacks.dating,
        onJudgeReady: (suspend (JudgeResult) -> Unit)? = null
    ): PipelineResponse {
        val safeTones = tones.ifEmpty { scenarioPack.tones.ifEmpty { ToneStyle.defaults() } }
        val toneNames = safeTones.map { it.name }
        val effectiveContext = contextText.trim().ifEmpty {
            if (mode == AssistMode.ICEBREAKER) {
                "目前有一段时间没有聊天，想自然开启一个轻松、低压力的新话题。"
            } else {
                throw IllegalArgumentException("输入上下文为空，请先复制对方消息或输入关键词/草稿。")
            }
        }

        val now = TimeContextProvider.now(clock)
        val timeBucket = TimeContextProvider.anchor(now).cacheBucketKey()
        val uiLanguage = config.appLanguage
        val configuredLanguage = resolveLanguage(config, scenarioPack)
        val useTrackB = isTrackBReady(config, jevApiKey)
        val trackKey = if (useTrackB) {
            "trackB:${config.jevBaseUrl}:${config.jevModel}"
        } else {
            "trackA:${config.textModel}"
        }
        val cacheKey = judgeCache.buildKey(
            mode = mode,
            contextText = effectiveContext,
            personaFingerprint = "${scenarioPack.fingerprint()}||${persona.fingerprint()}||${selfProfile.fingerprint()}||${uiLanguage.name}||$timeBucket",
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
            scenarioPack = scenarioPack,
            tones = safeTones,
            toneNames = toneNames,
            config = config,
            apiKey = apiKey,
            jevApiKey = jevApiKey,
            useTrackB = useTrackB,
            now = now
        ).also { fresh ->
            judgeCache.put(cacheKey, fresh)
        }

        // Staged rendering: notify UI immediately as soon as Stage 1 Judge is ready
        if (onJudgeReady != null) {
            onJudgeReady(judgeResult)
        }

        val effectiveTargetLanguage = CrossLingualResolver.resolveTargetReplyLanguage(
            configured = configuredLanguage,
            detectedOtherLanguage = judgeResult.detectedOtherLanguage,
            uiLanguage = uiLanguage
        )
        val requireBackTranslation = CrossLingualResolver.needsBackTranslation(
            targetReplyLanguage = effectiveTargetLanguage,
            uiLanguage = uiLanguage
        )

        val selectedTone = resolveSelectedTone(
            preferredToneName = preferredToneName,
            recommendedTones = judgeResult.recommendedTones,
            allTones = safeTones
        )

        val draftSystem = PromptBuilder.buildDraftSystemPrompt(
            selfProfile = selfProfile,
            scenarioPack = scenarioPack,
            replyLanguage = effectiveTargetLanguage,
            splitIntoTwo = false,
            uiLanguage = uiLanguage,
            requireBackTranslation = requireBackTranslation
        )
        val draftUser = PromptBuilder.buildDraftUserPrompt(
            mode = mode,
            contextText = effectiveContext,
            persona = persona,
            judge = judgeResult,
            selectedTone = selectedTone,
            avoidReplies = avoidReplies,
            selfProfile = selfProfile,
            scenarioPack = scenarioPack,
            now = now,
            replyLanguage = effectiveTargetLanguage
        )

        val rawDraft = gateway.chatCompletion(
            config = config,
            apiKey = apiKey,
            systemPrompt = draftSystem,
            userPrompt = draftUser,
            temperature = if (avoidReplies.isEmpty()) 0.65 else 0.85,
            maxTokens = 460,
            jsonMode = true
        )

        val candidates = CandidateSanitizer.parseAndClean(
            rawContent = rawDraft,
            maxCount = 3,
            scenarioPackId = scenarioPack.id
        )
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
            visionTranscript = visionTranscript,
            scenarioPackId = scenarioPack.id,
            fallbackUsedNotice = gateway.consumeLastFailoverNotice()
        )
    }

    /**
     * Co-editing refine pass: reuses an existing JudgeResult (zero Stage 1 latency) to apply
     * one-tap QuickRefineAction, voice instruction, or plain-text step-by-step rewrite.
     */
    suspend fun executeRefine(
        baseReply: String,
        refineInstruction: String,
        contextText: String,
        existingJudge: JudgeResult,
        persona: PersonaProfile,
        tones: List<ToneStyle>,
        activeToneName: String?,
        config: AiConfig,
        apiKey: String,
        selfProfile: SelfProfile = SelfProfile(),
        scenarioPack: ScenarioPack = BuiltInScenarioPacks.dating,
        splitIntoTwo: Boolean = false
    ): PipelineResponse {
        val safeTones = tones.ifEmpty { scenarioPack.tones.ifEmpty { ToneStyle.defaults() } }
        val selectedTone = resolveSelectedTone(
            preferredToneName = activeToneName,
            recommendedTones = existingJudge.recommendedTones,
            allTones = safeTones
        )
        val uiLanguage = config.appLanguage
        val effectiveLanguage = CrossLingualResolver.resolveTargetReplyLanguage(
            configured = resolveLanguage(config, scenarioPack),
            detectedOtherLanguage = existingJudge.detectedOtherLanguage,
            uiLanguage = uiLanguage
        )
        val requireBackTranslation = CrossLingualResolver.needsBackTranslation(effectiveLanguage, uiLanguage)
        val cachedJudge = existingJudge.copy(fromCache = true)

        val draftSystem = PromptBuilder.buildDraftSystemPrompt(
            selfProfile = selfProfile,
            scenarioPack = scenarioPack,
            replyLanguage = effectiveLanguage,
            splitIntoTwo = splitIntoTwo,
            uiLanguage = uiLanguage,
            requireBackTranslation = requireBackTranslation
        )
        val draftUser = PromptBuilder.buildRefineUserPrompt(
            baseReply = baseReply,
            refineInstruction = refineInstruction,
            contextText = contextText.ifBlank { baseReply },
            persona = persona,
            judge = cachedJudge,
            selectedTone = selectedTone,
            selfProfile = selfProfile,
            scenarioPack = scenarioPack,
            now = TimeContextProvider.now(clock),
            replyLanguage = effectiveLanguage
        )

        val rawDraft = gateway.chatCompletion(
            config = config,
            apiKey = apiKey,
            systemPrompt = draftSystem,
            userPrompt = draftUser,
            temperature = 0.72,
            maxTokens = 480,
            jsonMode = true
        )

        val candidates = CandidateSanitizer.parseAndClean(
            rawContent = rawDraft,
            maxCount = 3,
            expectSplitTwo = splitIntoTwo,
            scenarioPackId = scenarioPack.id
        ).ifEmpty {
            throw IllegalStateException("微调未生成有效候选，请重试。")
        }

        return PipelineResponse(
            mode = AssistMode.REFINE,
            contextSummary = "微调：${refineInstruction.take(22)}",
            judge = cachedJudge,
            activeTone = selectedTone.name,
            candidates = candidates,
            scenarioPackId = scenarioPack.id,
            fallbackUsedNotice = gateway.consumeLastFailoverNotice()
        )
    }

    /**
     * V2.0 Native-Language Voice -> Polish into Target Language + Native Back-Translation.
     */
    suspend fun executeVoicePolish(
        spokenNativeThought: String,
        chatContext: String,
        existingJudge: JudgeResult?,
        persona: PersonaProfile,
        tones: List<ToneStyle>,
        activeToneName: String?,
        config: AiConfig,
        apiKey: String,
        selfProfile: SelfProfile = SelfProfile(),
        scenarioPack: ScenarioPack = BuiltInScenarioPacks.dating
    ): PipelineResponse {
        val safeTones = tones.ifEmpty { scenarioPack.tones.ifEmpty { ToneStyle.defaults() } }
        val uiLanguage = config.appLanguage
        val targetLanguage = CrossLingualResolver.resolveTargetReplyLanguage(
            configured = resolveLanguage(config, scenarioPack),
            detectedOtherLanguage = existingJudge?.detectedOtherLanguage,
            uiLanguage = uiLanguage
        )
        val requireBackTranslation = CrossLingualResolver.needsBackTranslation(targetLanguage, uiLanguage)
        val selectedTone = resolveSelectedTone(
            preferredToneName = activeToneName,
            recommendedTones = existingJudge?.recommendedTones.orEmpty(),
            allTones = safeTones
        )

        val effectiveJudge = existingJudge?.copy(fromCache = true) ?: JudgeResult(
            intent = scenarioPack.judgeSchema.intents.firstOrNull() ?: "自然沟通",
            confidence = 0.85f,
            subtext = "将母语语音想法润色为地道「${targetLanguage.label}」",
            risk = 1,
            riskReason = "忠实保留原意，不编造未提及事实",
            pacing = scenarioPack.judgeSchema.pacingOptions.firstOrNull() ?: "平缓接话",
            recommendedTones = listOf(selectedTone.name),
            riskLabel = scenarioPack.judgeSchema.riskLabel,
            fromCache = true,
            detectedOtherLanguage = when (targetLanguage) {
                ReplyLanguage.EN -> "EN"
                ReplyLanguage.ZH_HK -> "ZH_HK"
                ReplyLanguage.ZH_SH -> "ZH_SH"
                else -> "ZH_CN"
            }
        )

        val draftSystem = PromptBuilder.buildVoicePolishSystemPrompt(
            selfProfile = selfProfile,
            scenarioPack = scenarioPack,
            replyLanguage = targetLanguage,
            uiLanguage = uiLanguage,
            requireBackTranslation = requireBackTranslation
        )
        val draftUser = PromptBuilder.buildVoicePolishUserPrompt(
            spokenNativeThought = spokenNativeThought,
            chatContext = chatContext,
            persona = persona,
            judge = effectiveJudge,
            selectedTone = selectedTone,
            targetLanguage = targetLanguage,
            selfProfile = selfProfile,
            scenarioPack = scenarioPack,
            now = TimeContextProvider.now(clock)
        )

        val rawDraft = gateway.chatCompletion(
            config = config,
            apiKey = apiKey,
            systemPrompt = draftSystem,
            userPrompt = draftUser,
            temperature = 0.6,
            maxTokens = 560,
            jsonMode = true
        )

        val candidates = CandidateSanitizer.parseAndClean(
            rawContent = rawDraft,
            maxCount = 3,
            scenarioPackId = scenarioPack.id
        )
            .ifEmpty { throw IllegalStateException("语音润色未生成有效候选，请重试。") }

        return PipelineResponse(
            mode = AssistMode.KEYWORD_EXPAND,
            contextSummary = "语音润色：${spokenNativeThought.take(22)}",
            judge = effectiveJudge,
            activeTone = selectedTone.name,
            candidates = candidates,
            scenarioPackId = scenarioPack.id,
            fallbackUsedNotice = gateway.consumeLastFailoverNotice()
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
        selfProfile: SelfProfile = SelfProfile(),
        scenarioPack: ScenarioPack = BuiltInScenarioPacks.dating,
        forceRefreshJudge: Boolean = false,
        onJudgeReady: (suspend (JudgeResult) -> Unit)? = null
    ): PipelineResponse {
        val visionPrompt = PromptBuilder.buildVisionExtractionPrompt()
        val transcript = gateway.visionCompletion(
            config = config,
            apiKey = apiKey,
            prompt = visionPrompt,
            base64Jpeg = base64Jpeg,
            maxTokens = 680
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
            forceRefreshJudge = forceRefreshJudge,
            visionTranscript = transcript,
            selfProfile = selfProfile,
            scenarioPack = scenarioPack,
            onJudgeReady = onJudgeReady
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
        scenarioPack: ScenarioPack,
        tones: List<ToneStyle>,
        toneNames: List<String>,
        config: AiConfig,
        apiKey: String,
        jevApiKey: String,
        useTrackB: Boolean,
        now: ZonedDateTime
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
                val parsed = JudgeParser.parseTrackBJev(rawJev, toneNames, scenarioPack)
                if (parsed != null) return parsed
            } catch (_: Exception) {
                // Fall through cleanly to Track A LLM judge; never degrade to blind drafting
            }
        }

        val systemPrompt = PromptBuilder.buildJudgeSystemPrompt(tones, scenarioPack, config.appLanguage)
        val userPrompt = PromptBuilder.buildJudgeUserPrompt(mode, contextText, persona, selfProfile, scenarioPack, now)
        val rawJudge = gateway.chatCompletion(
            config = config,
            apiKey = apiKey,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            temperature = 0.2,
            maxTokens = 420,
            jsonMode = true
        )
        return JudgeParser.parseTrackA(rawJudge, toneNames, scenarioPack)
    }

    private fun resolveLanguage(config: AiConfig, scenarioPack: ScenarioPack): ReplyLanguage {
        return if (config.replyLanguage != ReplyLanguage.AUTO) {
            config.replyLanguage
        } else {
            scenarioPack.defaultLanguage
        }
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
