package com.cuekey.keyboard.model

import kotlinx.serialization.Serializable

/**
 * Six canonical dating intent categories (kept for backward compatibility and dating ScenarioPack).
 */
enum class IntentCategory(val label: String) {
    SERIOUS_SHARING("认真分享"),
    CASUAL_POLITENESS("随口客套"),
    SEEKING_COMFORT("求情绪安抚"),
    SUBTLE_PROBING("隐性试探或不满"),
    COLD_PERFUNCTORY("冷淡敷衍"),
    CLEAR_REJECTION("明确拒意");

    companion object {
        fun fromLabel(raw: String?): IntentCategory {
            if (raw.isNullOrBlank()) return CASUAL_POLITENESS
            val trimmed = raw.trim()
            entries.firstOrNull { it.label == trimmed }?.let { return it }
            return when {
                trimmed.contains("认真") || trimmed.contains("分享") -> SERIOUS_SHARING
                trimmed.contains("安抚") || trimmed.contains("情绪") || trimmed.contains("倾诉") -> SEEKING_COMFORT
                trimmed.contains("试探") || trimmed.contains("不满") || trimmed.contains("抱怨") || trimmed.contains("阴阳") -> SUBTLE_PROBING
                trimmed.contains("冷淡") || trimmed.contains("敷衍") || trimmed.contains("冷") -> COLD_PERFUNCTORY
                trimmed.contains("拒") || trimmed.contains("拒绝") || trimmed.contains("结束") -> CLEAR_REJECTION
                else -> CASUAL_POLITENESS
            }
        }
    }
}

/**
 * Pacing guidance (kept for backward compatibility and dating ScenarioPack).
 */
enum class PacingAdvice(val label: String) {
    WARM_UP("顺势升温"),
    STEADY("平缓接话"),
    COOL_DOWN("适度留白降温");

    companion object {
        fun fromLabel(raw: String?): PacingAdvice {
            if (raw.isNullOrBlank()) return STEADY
            val trimmed = raw.trim()
            entries.firstOrNull { it.label == trimmed }?.let { return it }
            return when {
                trimmed.contains("升温") || trimmed.contains("推进") -> WARM_UP
                trimmed.contains("降温") || trimmed.contains("留白") || trimmed.contains("克制") || trimmed.contains("后退") -> COOL_DOWN
                else -> STEADY
            }
        }
    }
}

@Serializable
enum class ReplyLanguage(val label: String, val shortBadge: String, val promptInstruction: String) {
    AUTO("自动跟随", "自动", "跟随对方最新消息所使用的语言回复（对方用普通话或繁体书面普通话就回简体中文，对方明确用粤语口语就回地道港式粤语，对方明确用上海话/吴语口语就回地道日常上海话，对方用英文就回自然英文）。"),
    ZH("简体中文", "中", "严格且仅使用自然口语化的简体中文普通话输出（包括候选正文 text 与 angle 标签）：严禁混入任何粤语口语词（如 係/佢/咩/咁/邊個/嚟/啲/冇/唔/嘅/咗/啦喎 等）、上海话/吴语口语词（如 侬/阿拉/啥事体/覅/哪能 等）及繁体字；即使聊天上下文出现繁体字、香港粤语、上海话或正在讨论方言，也绝不可被带偏，必须 100% 输出简体普通话。"),
    ZH_HK("港式粤语", "粤", "統一使用自然地道嘅香港廣東話口語回覆（用『係/唔係/冇/嘅/咗/啲/啦/喎』等自然港式口語，絕對唔好用書面語硬譯）。"),
    ZH_SH(
        "上海话",
        "沪",
        "统一使用现代上海人微信里真会打出来的自然轻口语上海话回复（自然运用『侬、阿拉、伊、啥、啥事体、伐、覅、晓得了、蛮好额、勿要紧、哪能、勿大灵光、勿来三、一般般、夜里厢、迭个、明朝』，句尾语气词优先用『伐 / 啦 / 呀 / 嘛』）。" +
            "严禁写成『普通话硬塞两个阿拉』的假上海话，严禁使用生僻方言辞典字与字面硬拼词（禁用「搿个」「勿哪能」「夜到」「呢」）。" +
            "高频现代微信表达映射：不怎么样→「勿大灵光 / 勿来三 / 一般般」；今晚吃什么→「今朝夜里吃啥好呀 / 夜里厢吃点啥」；这个→「迭个 / 这个或省略」；好的/知道了→「晓得了 / 蛮好额 / 勿要紧」。" +
            "6 组地道微信正反例：" +
            "1) 问吃过没：❌「阿拉问侬吃了没呢」→ ✅「侬吃过饭伐」；" +
            "2) 没关系别客气：❌「阿拉觉得没关系的」→ ✅「勿要紧额 覅客气」；" +
            "3) 问什么事/怎么了：❌「阿拉看侬有啥事呢」→ ✅「啥事体呀 哪能啦」；" +
            "4) 评价不怎么样：❌「搿个东西勿哪能呢」→ ✅「迭个勿大灵光 一般般啦」；" +
            "5) 约今晚吃什么：❌「夜到吃啥呢」→ ✅「今朝夜里吃啥好呀 / 夜里厢吃点啥」；" +
            "6) 知道了/挺好的：❌「阿拉知道了搿个蛮不错」→ ✅「晓得了 蛮好额 勿要紧」。"
    ),
    EN("English", "EN", "Respond in concise, natural, idiomatic everyday English without stiff textbook phrasing.");

    fun next(): ReplyLanguage {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }
}

@Serializable
enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

@Serializable
enum class ColorPalette {
    DYNAMIC,
    SLATE_BLUE,
    WARM_PAPER
}

@Serializable
enum class AppLanguage(val languageTag: String) {
    ZH_CN("zh-CN"),
    ZH_HK("zh-HK"),
    EN("en")
}

@Serializable
enum class ScreenshotEngineMode(val label: String) {
    OFFLINE_OCR_FIRST("离线 OCR 优先（快且免费）"),
    ALWAYS_CLOUD_VL("始终使用云端 VL")
}

@Serializable
enum class OneTapCapturePreference {
    /** Active whenever Android 11+ AccessibilityService is explicitly enabled by the user (OFF by default). */
    FOLLOW_SYSTEM,
    /** Explicitly paused in CueKey settings; falls back to MediaStore gallery even if OS service is enabled. */
    DISABLED_BY_USER
}

@Serializable
enum class VoiceEngineType {
    CLOUD_ASR,
    SYSTEM_ON_DEVICE,
    LOCAL_SHERPA_SENSEVOICE
}

@Serializable
enum class LocalAsrModelType {
    SENSEVOICE_MULTI,
    WENETSPEECH_WU
}

enum class JudgeTrack(val label: String) {
    TRACK_A_LLM("Track A · LLM"),
    TRACK_B_JEV("Track B · Jev")
}

enum class AssistMode(val label: String) {
    CLIPBOARD_REPLY("剪贴板回复"),
    DRAFT_CHECK("草稿体检"),
    SCREENSHOT_REPLY("截图研判"),
    ICEBREAKER("破冰续聊"),
    KEYWORD_EXPAND("关键词扩写"),
    REFINE("微调改写")
}

/**
 * Scenario-specific Judge schema driving Stage 1 prompts, parsing, and UI labels.
 */
@Serializable
data class JudgeSchema(
    val intents: List<String> = emptyList(),
    val riskLabel: String = "分寸风险",
    val riskDescription: String = "0 极稳妥，9 极高风险",
    val pacingOptions: List<String> = DEFAULT_PACING_OPTIONS,
    val cautionThreshold: Int = 7,
    val cautionHint: String = "高风险或低投入信号，建议暂缓回复或礼貌结束"
) {
    companion object {
        val DEFAULT_PACING_OPTIONS = listOf("顺势推进", "平缓接话", "适度留白")
    }
}

/**
 * One-tap co-editing quick-refine action bound to a ScenarioPack.
 */
@Serializable
data class QuickRefineAction(
    val id: String = "",
    val label: String = "",
    val instruction: String = "",
    val splitIntoTwo: Boolean = false
)

/**
 * Extensible entity/client field definition for a ScenarioPack.
 */
@Serializable
data class EntityFieldDef(
    val key: String = "",
    val label: String = "",
    val hint: String = ""
)

/**
 * Standard pluggable AI Scenario Capability Pack ("AI cell lexicon").
 */
@Serializable
data class ScenarioPack(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val id: String = "",
    val name: String = "",
    val icon: String = DEFAULT_ICON,
    val description: String = "",
    val defaultLanguage: ReplyLanguage = ReplyLanguage.AUTO,
    val boundPackages: List<String> = emptyList(),
    val judgeSchema: JudgeSchema = JudgeSchema(),
    val tones: List<ToneStyle> = emptyList(),
    val quickRefines: List<QuickRefineAction> = emptyList(),
    val guardrails: List<String> = emptyList(),
    val entityFields: List<EntityFieldDef> = emptyList(),
    val knowledgeSnippets: List<String> = emptyList(),
    val quickFollowUps: List<String> = emptyList(),
    val builtIn: Boolean = true
) {
    fun fingerprint(): String = buildString {
        append(id).append('|')
        append(name).append('|')
        append(defaultLanguage.name).append('|')
        append(judgeSchema.intents.joinToString(",")).append('|')
        append(guardrails.joinToString(",")).append('|')
        append(knowledgeSnippets.size)
    }

    fun shortTitle(): String = "$icon $name"

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val DEFAULT_ICON = "💬"
    }
}

/**
 * Stage 1 output: structured situational judgment before any drafting.
 */
@Serializable
data class JudgeResult(
    val intent: String,
    val confidence: Float,
    val subtext: String,
    val risk: Int,
    val riskReason: String,
    val pacing: String,
    val recommendedTones: List<String>,
    val track: String = JudgeTrack.TRACK_A_LLM.label,
    val fromCache: Boolean = false,
    val riskLabel: String = "翻车风险",
    val cautionBanner: String? = null,
    val optionalNoReplyHint: String? = null,
    val extractedFacts: List<String> = emptyList(),
    val detectedOtherLanguage: String = "",
    val originalGistInUiLang: String = ""
) {
    val intentCategory: IntentCategory
        get() = IntentCategory.fromLabel(intent)

    val pacingAdvice: PacingAdvice
        get() = PacingAdvice.fromLabel(pacing)

    val riskLevelLabel: String
        get() = when {
            risk >= 7 -> "高风险"
            risk >= 4 -> "需留意"
            else -> "较稳妥"
        }
}

/**
 * Single reply candidate produced by Stage 2 Draft.
 * When splitIntoTwo is triggered (or model returns 2-part micro-messages), `segments` holds each part.
 */
@Serializable
data class ReplyCandidate(
    val text: String,
    val fitScore: Int = 85,
    val angle: String = "",
    val segments: List<String> = emptyList(),
    val backTranslation: String = ""
)

/**
 * Combined pipeline output rendered by the keyboard UI.
 */
data class PipelineResponse(
    val mode: AssistMode,
    val contextSummary: String,
    val judge: JudgeResult,
    val activeTone: String,
    val candidates: List<ReplyCandidate>,
    val visionTranscript: String? = null,
    val scenarioPackId: String = "friends",
    val fallbackUsedNotice: String? = null,
    val mirrorTelemetry: com.cuekey.keyboard.core.MirrorTelemetry? = null
)

/**
 * Editable restraint strategy tone.
 */
@Serializable
data class ToneStyle(
    val id: String = "",
    val name: String = "",
    val guidance: String = ""
) {
    companion object {
        val DEFAULT_NAMES = listOf(
            "自然接话",
            "轻松幽默",
            "情绪承接",
            "温和推进",
            "留白拉扯",
            "礼貌收尾"
        )

        fun defaults(): List<ToneStyle> = listOf(
            ToneStyle(
                id = "natural",
                name = "自然接话",
                guidance = "像熟人日常聊天，顺着对方话头自然回应，不端着、不刻意讨好，留一点可继续聊的话口。"
            ),
            ToneStyle(
                id = "humorous",
                name = "轻松幽默",
                guidance = "轻度调侃或自嘲化解压力，点到为止，绝对不油腻、不讲冷笑话、不开冒犯玩笑。"
            ),
            ToneStyle(
                id = "empathy",
                name = "情绪承接",
                guidance = "先接住对方的委屈、疲惫或开心，给具体共鸣而不是空泛鸡汤，不急着说教或给解决方案。"
            ),
            ToneStyle(
                id = "gentle_advance",
                name = "温和推进",
                guidance = "在氛围融洽时轻推一步（如顺手约饭、延续共同话题或表达恰当好感），低压力、给对方留台阶。"
            ),
            ToneStyle(
                id = "space_pull",
                name = "留白拉扯",
                guidance = "收住热情、短句克制，给对方空间和一点好奇心，不追问、不解释、不显得迫切。"
            ),
            ToneStyle(
                id = "polite_close",
                name = "礼貌收尾",
                guidance = "得体收束当前话题或温柔退场，不冷暴力也不纠缠，体面保留后续联系的余地。"
            )
        )
    }
}

/**
 * Global user self-profile (personal facts memory & strict anti-fabrication guard).
 * Stored locally in encrypted preferences; never logged or committed.
 */
@Serializable
data class SelfProfile(
    val facts: String = "",
    val styleAndTaboos: String = "",
    val strictNoFabrication: Boolean = true
) {
    fun fingerprint(): String =
        "${facts.trim()}|${styleAndTaboos.trim()}|$strictNoFabrication"

    fun hasFacts(): Boolean = facts.isNotBlank()

    fun hasStyleOrTaboos(): Boolean = styleAndTaboos.isNotBlank()
}

/**
 * Target persona/client profile for context-aware judgment and drafting.
 */
@Serializable
data class PersonaProfile(
    val id: String,
    val name: String,
    val relationshipStage: String,
    val preferencesAndTaboos: String,
    val myPositioning: String,
    val scenarioId: String = "friends",
    val extraFields: Map<String, String> = emptyMap()
) {
    fun fingerprint(): String {
        val extras = extraFields.entries.sortedBy { it.key }.joinToString(";") { "${it.key}=${it.value}" }
        return "$id|$name|$relationshipStage|$preferencesAndTaboos|$myPositioning|$scenarioId|$extras"
    }

    val isGeneric: Boolean
        get() = id == GENERIC_ID

    companion object {
        const val GENERIC_ID = "__generic__"

        val GENERIC = PersonaProfile(
            id = GENERIC_ID,
            name = "通用（不绑对象）",
            relationshipStage = "通用/未指定具体对象",
            preferencesAndTaboos = "保持基本礼貌与分寸，避免过度假设双方熟稔度",
            myPositioning = "真诚自然、克制得体",
            scenarioId = ""
        )

        fun defaults(): List<PersonaProfile> = listOf(
            PersonaProfile(
                id = "default_friend",
                name = "默认朋友",
                relationshipStage = "熟人/日常朋友",
                preferencesAndTaboos = "喜欢轻松直接的交流，反感客套官话和过度说教",
                myPositioning = "真诚松弛、有分寸感的朋友",
                scenarioId = "friends"
            ),
            PersonaProfile(
                id = "crush_linwan",
                name = "林晚（好感期）",
                relationshipStage = "刚熟悉、有轻度好感，还在彼此观察",
                preferencesAndTaboos = "看重细节与情绪共鸣；雷区是查户口式追问、油腻土味情话和催回消息",
                myPositioning = "克制有趣、有自己生活节奏、不卑不亢",
                scenarioId = "dating"
            ),
            PersonaProfile(
                id = "work_partner",
                name = "重要同事/客户",
                relationshipStage = "职场协作伙伴",
                preferencesAndTaboos = "注重清晰靠谱、尊重边界；雷区是推卸责任和情绪化表达",
                myPositioning = "专业干练、沟通简洁有弹性",
                scenarioId = "workplace"
            )
        )
    }
}

/**
 * Model & dual-track endpoint configuration (API keys stored separately in EncryptedSharedPreferences).
 */
@Serializable
data class AiConfig(
    val baseUrl: String = DEFAULT_SILICONFLOW_BASE_URL,
    val textModel: String = DEFAULT_TEXT_MODEL,
    val fallbackTextModel: String = "",
    val visionModel: String = DEFAULT_VISION_MODEL,
    val asrModel: String = DEFAULT_ASR_MODEL,
    val voiceEngineType: VoiceEngineType = VoiceEngineType.CLOUD_ASR,
    val localAsrModelType: LocalAsrModelType = LocalAsrModelType.SENSEVOICE_MULTI,
    val voiceAutoCleanFillers: Boolean = true,
    val voiceHotwordsAndReplacements: String = "",
    val disableThinking: Boolean = true,
    val enableJevTrackB: Boolean = false,
    val jevBaseUrl: String = "",
    val jevModel: String = "systemone",
    val replyLanguage: ReplyLanguage = ReplyLanguage.AUTO,
    val screenshotEngineMode: ScreenshotEngineMode = ScreenshotEngineMode.OFFLINE_OCR_FIRST,
    val oneTapCapturePreference: OneTapCapturePreference = OneTapCapturePreference.FOLLOW_SYSTEM,
    val keyboardHeightPercent: Int = DEFAULT_KEYBOARD_HEIGHT_PERCENT,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val colorPalette: ColorPalette = ColorPalette.DYNAMIC,
    val appLanguage: AppLanguage = AppLanguage.ZH_CN,
    val updateMirrorPrefix: String = ""
) {
    fun normalizedKeyboardHeightPercent(): Int = clampKeyboardHeightPercent(keyboardHeightPercent)

    fun withNormalizedKeyboardHeight(): AiConfig =
        copy(keyboardHeightPercent = normalizedKeyboardHeightPercent())

    companion object {
        const val DEFAULT_SILICONFLOW_BASE_URL = "https://api.siliconflow.cn/v1"
        const val DEFAULT_TEXT_MODEL = "deepseek-ai/DeepSeek-V4.1-Flash"
        const val DEFAULT_FALLBACK_TEXT_MODEL = "Qwen/Qwen3-30B-A3B-Instruct-2507"
        const val DEFAULT_VISION_MODEL = "Qwen/Qwen3-VL-30B-A3B-Instruct"
        const val DEFAULT_ASR_MODEL = "FunAudioLLM/SenseVoiceSmall"
        const val ALT_ASR_MODEL_QWEN3 = "Qwen/Qwen3-ASR-1.7B"

        const val MIN_KEYBOARD_HEIGHT_PERCENT = 32
        const val DEFAULT_KEYBOARD_HEIGHT_PERCENT = 46
        const val MAX_KEYBOARD_HEIGHT_PERCENT = 62
        const val COMPACT_KEYBOARD_HEIGHT_PERCENT = 38
        const val SPACIOUS_KEYBOARD_HEIGHT_PERCENT = 56

        fun clampKeyboardHeightPercent(percent: Int): Int =
            percent.coerceIn(MIN_KEYBOARD_HEIGHT_PERCENT, MAX_KEYBOARD_HEIGHT_PERCENT)
    }
}
