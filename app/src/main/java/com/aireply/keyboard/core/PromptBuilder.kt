package com.aireply.keyboard.core

import com.aireply.keyboard.model.AssistMode
import com.aireply.keyboard.model.IntentCategory
import com.aireply.keyboard.model.JudgeResult
import com.aireply.keyboard.model.PacingAdvice
import com.aireply.keyboard.model.PersonaProfile
import com.aireply.keyboard.model.SelfProfile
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
        persona: PersonaProfile,
        selfProfile: SelfProfile = SelfProfile()
    ): String {
        val selfBlock = formatSelfProfile(selfProfile)
        val personaBlock = formatPersona(persona)
        val taskDesc = when (mode) {
            AssistMode.CLIPBOARD_REPLY -> "对方发来的聊天记录（按时间从早到晚，最后一条最关键）："
            AssistMode.DRAFT_CHECK -> "用户正准备发给对方的草稿（请重点评估这条草稿发出去的潜在翻车风险、语气盲区和节奏问题）："
            AssistMode.SCREENSHOT_REPLY -> "从最新聊天截图提取的多轮对话与情绪上下文："
            AssistMode.ICEBREAKER -> "当前处于冷场/久未联系状态，准备重新破冰或续聊的背景信息："
        }
        return """
$selfBlock

$personaBlock

【当前场景】${mode.label}
【$taskDesc】
$contextText

请严格按 JSON Schema 输出研判结论。
""".trimIndent()
    }

    fun buildDraftSystemPrompt(selfProfile: SelfProfile = SelfProfile()): String {
        val noFabricationRule = if (selfProfile.strictNoFabrication) {
            """
5. 【防捏造硬约束（最高优先级）】只能引用「全局我的档案」和「当前对话上下文」里明确出现过的个人事实；凡是未写明的个人经历、日程、所在城市/位置、宠物、饮食、作息、职业等，严禁编造或替用户默认作答——既不能虚构肯定事实（如“我养了猫/我去爬山”），也不能擅自替用户下否定结论（如“我没养宠物/我没去过”）。若对方问到未写明的个人细节，直接自然留白、承接对方兴趣或反问对方（例如“怎么突然问起宠物，你家有毛孩子吗？”），把未写明的细节留给用户自己补充。
""".trimIndent()
        } else {
            ""
        }

        val styleRule = if (selfProfile.hasStyleOrTaboos()) {
            """
6. 【用户表达习惯与禁用词（严格遵守）】必须严格遵守「全局我的档案」中的表达习惯，禁用词绝对不可在候选回复中出现。
""".trimIndent()
        } else {
            ""
        }

        val extraRules = listOf(noFabricationRule, styleRule)
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .let { if (it.isNotEmpty()) "\n$it" else "" }

        return """
你是高情商真人聊天起草助手，专为手机微信/社交软件写短平快的真实回复。
你必须严格遵循以下「反 AI 味」铁律：
1. 每条候选 1～2 句，自然口语，像真人随手打出来的微信消息，绝不写小作文。
2. 禁止排比句、禁止堆感叹号、禁止空泛鸡汤、禁止说教、禁止油腻土味情话。
3. 禁止使用 AI 高频套话（例如：“完全理解你的感受”“这听起来太棒了”“无论发生什么我都支持你”“确实如此”）。
4. 严格服从给定研判结论中的雷区提示与节奏建议，不要为了讨好而越界。$extraRules
只输出严格 JSON 对象，包含 3 条按适配度从高到低排序的候选回复。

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
        avoidReplies: List<String> = emptyList(),
        selfProfile: SelfProfile = SelfProfile()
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

        val strictChecklist = if (selfProfile.strictNoFabrication) {
            "\n【生成前强制自检】逐条核对每条候选：凡是「我的真实情况」和「上下文」中未写明的个人细节（例如是否养宠物、具体周末行程、城市、饮食等），严禁替用户给出“养了/没养/还没养/没有/去了/没去”等任何肯定或否定回答，直接留白或反问对方即可。"
        } else {
            ""
        }

        return """
${formatSelfProfile(selfProfile)}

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
$avoidSection$strictChecklist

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

    private fun formatSelfProfile(selfProfile: SelfProfile): String {
        val factsLine = if (selfProfile.hasFacts()) {
            "- 我的真实情况：${selfProfile.facts.trim()}"
        } else {
            "- 我的真实情况：（未填写，不得自行假设或补全用户背景）"
        }
        val styleLine = if (selfProfile.hasStyleOrTaboos()) {
            "- 表达习惯与禁用词（必须严格遵守）：${selfProfile.styleAndTaboos.trim()}"
        } else {
            "- 表达习惯与禁用词：（未特别指定，默认克制自然短句）"
        }
        val guardLine = if (selfProfile.strictNoFabrication) {
            "- 防捏造硬约束：已开启——仅可引用上方「我的真实情况」与当前对话中明确出现的个人事实；严禁编造任何未写明的经历、日程、城市/位置、宠物、饮食、职业等（既不虚构“养了/去了”，也不擅自替用户回答“没养/没去”）；遇到未写明的个人提问时，宁可自然留白、承接情绪或反问对方，绝不替用户下结论。"
        } else {
            "- 防捏造硬约束：已关闭（可按常规对话习惯适度发挥，但仍应贴合真实口语）。"
        }
        return """
【全局我的档案（个人事实记忆）】
$factsLine
$styleLine
$guardLine
""".trimIndent()
    }

    private fun formatPersona(persona: PersonaProfile): String {
        return """
【当前对象档案】
- 昵称：${persona.name}
- 关系阶段：${persona.relationshipStage}
- 性格偏好与雷区：${persona.preferencesAndTaboos}
- 我的定位：${persona.myPositioning}
""".trimIndent()
    }
}
