package com.aireply.keyboard.model

import kotlinx.serialization.Serializable

/**
 * Six canonical intent categories produced by the Judge stage.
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
 * Pacing guidance produced by the Judge stage.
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

enum class JudgeTrack(val label: String) {
    TRACK_A_LLM("Track A · LLM"),
    TRACK_B_JEV("Track B · Jev")
}

enum class AssistMode(val label: String) {
    CLIPBOARD_REPLY("剪贴板回复"),
    DRAFT_CHECK("草稿体检"),
    SCREENSHOT_REPLY("截图研判"),
    ICEBREAKER("破冰续聊")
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
    val fromCache: Boolean = false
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
 */
@Serializable
data class ReplyCandidate(
    val text: String,
    val fitScore: Int = 85,
    val angle: String = ""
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
    val visionTranscript: String? = null
)

/**
 * Editable restraint strategy tone (6 built-in defaults).
 */
@Serializable
data class ToneStyle(
    val id: String,
    val name: String,
    val guidance: String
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
 * Target persona profile for context-aware judgment and drafting.
 */
@Serializable
data class PersonaProfile(
    val id: String,
    val name: String,
    val relationshipStage: String,
    val preferencesAndTaboos: String,
    val myPositioning: String
) {
    fun fingerprint(): String = "$id|$name|$relationshipStage|$preferencesAndTaboos|$myPositioning"

    companion object {
        fun defaults(): List<PersonaProfile> = listOf(
            PersonaProfile(
                id = "default_friend",
                name = "默认朋友",
                relationshipStage = "熟人/日常朋友",
                preferencesAndTaboos = "喜欢轻松直接的交流，反感客套官话和过度说教",
                myPositioning = "真诚松弛、有分寸感的朋友"
            ),
            PersonaProfile(
                id = "crush_linwan",
                name = "林晚（好感期）",
                relationshipStage = "刚熟悉、有轻度好感，还在彼此观察",
                preferencesAndTaboos = "看重细节与情绪共鸣；雷区是查户口式追问、油腻土味情话和催回消息",
                myPositioning = "克制有趣、有自己生活节奏、不卑不亢"
            ),
            PersonaProfile(
                id = "work_partner",
                name = "重要同事/客户",
                relationshipStage = "职场协作伙伴",
                preferencesAndTaboos = "注重清晰靠谱、尊重边界；雷区是推卸责任和情绪化表达",
                myPositioning = "专业干练、沟通简洁有弹性"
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
    val visionModel: String = DEFAULT_VISION_MODEL,
    val disableThinking: Boolean = true,
    val enableJevTrackB: Boolean = false,
    val jevBaseUrl: String = "",
    val jevModel: String = "systemone"
) {
    companion object {
        const val DEFAULT_SILICONFLOW_BASE_URL = "https://api.siliconflow.cn/v1"
        const val DEFAULT_TEXT_MODEL = "deepseek-ai/DeepSeek-V4.1-Flash"
        const val DEFAULT_VISION_MODEL = "Qwen/Qwen3-VL-30B-A3B-Instruct"
    }
}
