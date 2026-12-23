package com.aireply.keyboard.core

import com.aireply.keyboard.model.AssistMode
import com.aireply.keyboard.model.IntentCategory
import com.aireply.keyboard.model.JudgeResult
import com.aireply.keyboard.model.PacingAdvice
import com.aireply.keyboard.model.PersonaProfile
import com.aireply.keyboard.model.ToneStyle

/**
 * Constructs Stage 1 (Judge), Stage 2 (Draft), and Vision OCR prompts.
 */
object PromptBuilder {

    fun buildJudgeSystemPrompt(availableTones: List<ToneStyle>): String {
        val intents = IntentCategory.entries.joinToString(" / ") { it.label }
        val pacings = PacingAdvice.entries.joinToString(" / ") { it.label }
        val tones = availableTones.joinToString(" / ") { it.name }
        return """
你是微信/社交聊天局势研判专家。你的唯一任务是在起草任何回复之前，先客观研判对方真实意图、潜台词、翻车风险与沟通节奏。
必须只输出严格 JSON 对象，禁止输出任何 Markdown 代码块以外的解释文字。

JSON 字段规范：
{
  "intent": "从以下 6 项中精确选 1 项：$intents",
  "confidence": 0.0 到 1.0 之间的小数,
  "subtext": "一句话潜台词解读（<= 32 字，直白克制，不堆术语）",
  "risk": 0 到 9 之间的整数（0 极稳妥，9 极高翻车风险）,
  "riskReason": "一句话雷区提示（<= 32 字，明确指出不能踩什么坑）",
  "pacing": "从以下 3 项中精确选 1 项：$pacings",
  "recommendedTones": ["从以下 6 档中选 1 到 2 个最稳妥档位：$tones"]
}
""".trimIndent()
    }

    fun buildJudgeUserPrompt(
        mode: AssistMode,
        contextText: String,
        persona: PersonaProfile
    ): String {
        val personaBlock = formatPersona(persona)
        val taskDesc = when (mode) {
            AssistMode.CLIPBOARD_REPLY -> "对方发来的聊天记录（按时间从早到晚，最后一条最关键）："
            AssistMode.DRAFT_CHECK -> "用户正准备发给对方的草稿（请重点评估这条草稿发出去的潜在翻车风险、语气盲区和节奏问题）："
            AssistMode.SCREENSHOT_REPLY -> "从最新聊天截图提取的多轮对话与情绪上下文："
            AssistMode.ICEBREAKER -> "当前处于冷场/久未联系状态，准备重新破冰或续聊的背景信息："
        }
        return """
$personaBlock

【当前场景】${mode.label}
【$taskDesc】
$contextText

请严格按 JSON Schema 输出研判结论。
""".trimIndent()
    }

    fun buildDraftSystemPrompt(): String {
        return """
你是高情商真人聊天起草助手，专为手机微信/社交软件写短平快的真实回复。
你必须严格遵循以下「反 AI 味」铁律：
1. 每条候选 1～2 句，自然口语，像真人随手打出来的微信消息，绝不写小作文。
2. 禁止排比句、禁止堆感叹号、禁止空泛鸡汤、禁止说教、禁止油腻土味情话。
3. 禁止使用 AI 高频套话（例如：“完全理解你的感受”“这听起来太棒了”“无论发生什么我都支持你”“确实如此”）。
4. 严格服从给定研判结论中的雷区提示与节奏建议，不要为了讨好而越界。
5. 只输出严格 JSON 对象，包含 3 条按适配度从高到低排序的候选回复。

JSON 格式：
{
  "candidates": [
    {"text": "真实口语候选1", "fitScore": 95, "angle": "4-6字切入点"},
    {"text": "真实口语候选2", "fitScore": 89, "angle": "4-6字切入点"},
    {"text": "真实口语候选3", "fitScore": 83, "angle": "4-6字切入点"}
  ]
}
""".trimIndent()
    }

    fun buildDraftUserPrompt(
        mode: AssistMode,
        contextText: String,
        persona: PersonaProfile,
        judge: JudgeResult,
        selectedTone: ToneStyle,
        avoidReplies: List<String> = emptyList()
    ): String {
        val modeInstruction = when (mode) {
            AssistMode.CLIPBOARD_REPLY -> "请针对对方消息起草 3 条可直接填入微信输入框的候选回复。"
            AssistMode.DRAFT_CHECK -> "请保留用户核心意思，避开研判指出的雷区，给出 3 条更自然稳妥的润色替换版。"
            AssistMode.SCREENSHOT_REPLY -> "请承接截图中的最新对话，起草 3 条自然真实的候选回复。"
            AssistMode.ICEBREAKER -> "请无需假设对方刚发消息，结合对象档案生成 3 条低压力、好接话的破冰/续聊开场白。"
        }

        val avoidSection = if (avoidReplies.isNotEmpty()) {
            "\n【换一批避重】以下候选已经展示过，请换全新角度和措辞，不要重复：\n" +
                avoidReplies.joinToString("\n") { "- $it" }
        } else {
            ""
        }

        return """
${formatPersona(persona)}

【局势研判结论】
- 意图：${judge.intent}（置信度 ${(judge.confidence * 100).toInt()}%）
- 潜台词：${judge.subtext}
- 风险分：${judge.risk}/9（${judge.riskReason}）
- 节奏建议：${judge.pacing}
- 推荐档位：${judge.recommendedTones.joinToString("、")}

【本次选定策略档位】
- 档位：${selectedTone.name}
- 策略要求：${selectedTone.guidance}

【上下文内容】
$contextText
$avoidSection

【任务】
$modeInstruction
请严格返回 JSON。
""".trimIndent()
    }

    fun buildVisionExtractionPrompt(): String {
        return """
请仔细阅读这张手机聊天截图，提取关键聊天上下文用于后续回复研判。
输出简洁纯文本，包含：
1. 聊天对象昵称/顶部备注（如可见）
2. 最近 4～8 条对话按时间顺序逐行还原，使用「对方: ...」和「我: ...」标注（通常左侧气泡为对方、右侧气泡为我；若能看到时间间隔或撤回/表情包也请简短注明）
3. 一句话概括画面中可见的氛围线索（如回复间隔、未读状态、情绪词）

不要编造截图里不存在的话，不要给出回复建议。
""".trimIndent()
    }

    private fun formatPersona(persona: PersonaProfile): String {
        return """
【对象档案】
- 昵称：${persona.name}
- 关系阶段：${persona.relationshipStage}
- 性格偏好与雷区：${persona.preferencesAndTaboos}
- 我的定位：${persona.myPositioning}
""".trimIndent()
    }
}
