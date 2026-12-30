package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.AppLanguage
import com.cuekey.keyboard.model.AssistMode
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.JudgeResult
import com.cuekey.keyboard.model.KnowledgeMatcher
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.ReplyLanguage
import com.cuekey.keyboard.model.ScenarioPack
import com.cuekey.keyboard.model.SelfProfile
import com.cuekey.keyboard.model.ToneStyle
import java.time.ZonedDateTime

/**
 * Data-driven Prompt builder powered by ScenarioPack + SelfProfile + PersonaProfile + TimeContextAnchor.
 */
object PromptBuilder {

    fun buildJudgeSystemPrompt(
        availableTones: List<ToneStyle>,
        scenarioPack: ScenarioPack = BuiltInScenarioPacks.dating,
        uiLanguage: AppLanguage = AppLanguage.ZH_CN
    ): String {
        val schema = scenarioPack.judgeSchema
        val intents = schema.intents.joinToString(" / ")
        val pacings = schema.pacingOptions.joinToString(" / ")
        val tones = availableTones.ifEmpty { scenarioPack.tones }.joinToString(" / ") { it.name }
        val uiLangName = CrossLingualResolver.uiLanguageDisplayName(uiLanguage)
        val guardrailsText = if (scenarioPack.guardrails.isNotEmpty()) {
            "\n场景合规与风控红线：\n" + scenarioPack.guardrails.joinToString("\n") { "- $it" }
        } else {
            ""
        }
        val datingCalibrationRule = if (scenarioPack.id == BuiltInScenarioPacks.ID_DATING) {
            "\n- 【恋爱社交 · 主动反问校准】对方回复字数虽短，但只要包含主动反问（如问我方位置、工作、状态、近况等），优先判为正向互动信号（如主动互动/抛球），严禁仅因字数偏短就误判为纯「随口客套」或高防御态。"
        } else {
            ""
        }

        return """
你是「${scenarioPack.name}」场景的专业沟通局势研判专家。你的唯一任务是在起草任何回复之前，先客观研判对方真实意图、潜台词、${schema.riskLabel}与沟通节奏。
必须只输出严格 JSON 对象，禁止输出任何 Markdown 代码块以外的解释文字。$guardrailsText

跨语言母语呈现规则：
- 无论对方发的是英文、粤语、上海话/吴语还是中英混排，subtext、riskReason、originalGistInUiLang、extractedFacts 一律使用用户母语「$uiLangName」清晰输出。
- 准确识别对方最新消息所使用的语言并写入 detectedOtherLanguage（取值：ZH_CN / ZH_HK / ZH_SH / EN）：
  * 【繁体普通话 ≠ 粤语】：若对方只是使用繁体字书写书面普通话或国语（如「這樣、給我、嗎、解釋、什麼、怎麼、謝謝、沒有」等普通话语法与用词），必须归类为 ZH_CN，严禁仅因字形是繁体或消息内容提到「粤语/上海话」就误判为方言！
  * 只有对方消息本身明确使用粤语口语词汇与句式（如「係、唔係、佢、咁、咩、畀、邊個、啲、冇、嚟、嘅、咗」）时，才归类为 ZH_HK。
  * 只有对方消息本身明确使用上海话/吴语口语词汇与句式（如「侬、阿拉、啥事体、伐、覅、晓得、蛮好额、勿要紧、哪能、迭个、勿大灵光、勿来三、夜里厢、明朝」）时，才归类为 ZH_SH。
  * 英文消息归类为 EN。
- 当对方语言与用户母语（${uiLanguage.name}）不同时（包含对方说上海话 ZH_SH），必须在 originalGistInUiLang 中用「$uiLangName」给出一句自然地道的原意意译（<= 42 字）；若语言相同（含繁体书面普通话归为 ZH_CN 且用户母语为 ZH_CN），必须严格填空字符串 ""，禁止做无意义的繁转简。

时间推理硬规则：
${TimeContextProvider.TEMPORAL_REASONING_RULES}

视角锁死、末句归属与群聊多发言人隔离规则：
- 【末句归属防连发保护】先严格核对聊天记录最后一条消息是 `[对方]` 还是 `[我]` 发出的：若最后一条明确是 `[我]` 发出的问句且对方尚未回复，严禁把更早的旧消息误判成最新回复，必须在 `subtext` 或 `riskReason` / 节奏建议中明确提醒「你刚抛出问题，建议先等对方回复，别连发追问」，避免盲目连发查户口。
- 若对方在消息中 @ 了某个名字（如 @Jiaqi），默认被 @ 的就是「我（用户本人）」，研判潜台词和雷区必须站在「我是被点名当事人」的立场，绝不把被 @ 的人当成第三方。
- 【群聊多发言人严格隔离】当上下文包含群成员发言标签（如 `[对方·A]`、`[对方·B]`，或混有 `[对方]` 与 `[对方·B]`）时，必须严格按每条消息各自的发言人标签区分归属，严禁把成员 A 发的吐槽、长段说明或 `[图片]` 截图内容算到仅回复短句围观/附和的成员 B 头上！潜台词和雷区必须明确区分「谁在吐槽/抛问题」与「谁在围观接茬」，绝不将两位群成员混为一谈。$datingCalibrationRule

JSON 字段规范：
{
  "intent": "从以下选项中精确选 1 项：$intents",
  "confidence": 0.0 到 1.0 之间的小数,
  "detectedOtherLanguage": "ZH_CN / ZH_HK / ZH_SH / EN（对方最近消息的语言）",
  "originalGistInUiLang": "若对方语言与用户母语不同，用${uiLangName}自然意译对方原话（<=42字）；相同则填 \"\"",
  "subtext": "用${uiLangName}写一句话潜台词解读（<= 34 字，直白克制，不堆术语，涉及日期/时段须按当前真实时间换算）",
  "risk": 0 到 9 之间的整数（${schema.riskDescription}）,
  "riskReason": "用${uiLangName}写一句话雷区提示（<= 34 字，明确指出不能踩什么坑，包含过时时间词提醒）",
  "pacing": "从以下选项中精确选 1 项：$pacings",
  "recommendedTones": ["从以下档位中选 1 到 2 个最稳妥档位：$tones"],
  "extractedFacts": ["可选：仅提取对方长期稳定的偏好/忌口/身份/重要纪念日（每条<=16字）；严禁提取单次临时邀约或当天琐事（如「这周想看展」「今天加班」），没有长期事实务必返回 []"]
}
""".trimIndent()
    }

    fun buildJudgeUserPrompt(
        mode: AssistMode,
        contextText: String,
        persona: PersonaProfile,
        selfProfile: SelfProfile = SelfProfile(),
        scenarioPack: ScenarioPack = BuiltInScenarioPacks.dating,
        now: ZonedDateTime = TimeContextProvider.now()
    ): String {
        val timeAnchor = TimeContextProvider.anchor(now)
        val selfBlock = formatSelfProfile(selfProfile)
        val personaBlock = formatPersona(persona)
        val knowledgeBlock = formatKnowledge(contextText, scenarioPack)
        val taskDesc = when (mode) {
            AssistMode.CLIPBOARD_REPLY -> "对方发来的聊天记录（按时间从早到晚，最后一条最关键）："
            AssistMode.DRAFT_CHECK -> "用户正准备发给对方的草稿（请重点评估这条草稿发出去的潜在风险、语气盲区、时间词是否与当前真实时段冲突和节奏问题）："
            AssistMode.SCREENSHOT_REPLY -> "从最新聊天/资料/动态截图提取的上下文（含 [时间: ...] 锚点）："
            AssistMode.ICEBREAKER -> "当前处于冷场/久未联系状态，准备重新破冰或续聊的背景信息："
            AssistMode.KEYWORD_EXPAND -> "用户想表达的简短关键词（请先判断该意思的沟通风险与最合适节奏）："
            AssistMode.REFINE -> "用户正在微调既有回复的上下文："
        }
        return """
【当前场景包】${scenarioPack.shortTitle()}（${scenarioPack.description}）
$selfBlock

$personaBlock$knowledgeBlock

【真实时间锚点（仅用于跨天换算与时段校准，严禁凭此臆测用户刚醒/刚睡等未提及作息）】
${timeAnchor.formatPromptHeader()}

【当前模式】${mode.label}
【$taskDesc】
$contextText

请结合「真实时间锚点」与对话中的「[时间: ...]」进行跨天相对日期换算，严格按 JSON Schema 输出研判结论。
""".trimIndent()
    }

    fun buildDraftSystemPrompt(
        selfProfile: SelfProfile = SelfProfile(),
        scenarioPack: ScenarioPack = BuiltInScenarioPacks.dating,
        replyLanguage: ReplyLanguage = ReplyLanguage.AUTO,
        splitIntoTwo: Boolean = false,
        uiLanguage: AppLanguage = AppLanguage.ZH_CN,
        requireBackTranslation: Boolean = false
    ): String {
        val isAiPromptPack = scenarioPack.id == BuiltInScenarioPacks.ID_AI_PROMPT
        val scenarioLengthRule = when (scenarioPack.id) {
            BuiltInScenarioPacks.ID_FRIENDS ->
                "4. 【字数与场景分层 · 熟人/日常朋友】默认 4～18 字，允许省略主语、懒散、轻自嘲或反将一军，说完就停不圆场。"
            BuiltInScenarioPacks.ID_DATING ->
                "4. 【字数与场景分层 · 恋爱/一对一社交】默认 10～25 字，单条尽量 <= 20 字（两小句用自然中文逗号「，」停顿、少用句号），保留口语呼吸感，禁用「看到你也…刚好我也…」式铺垫胶水词和 AI 交友套话，只顺 1 个具体细节轻接半步。"
            else ->
                "4. 【字数与场景分层 · 职场/专业顾问】默认 12～35 字，直给结论、时间点或边界，删掉「没问题收到 / 我这边抓紧 / 旨在 / 非常抱歉」等公文客服腔。"
        }
        val punctuationRule = if (
            scenarioPack.id == BuiltInScenarioPacks.ID_FRIENDS ||
            scenarioPack.id == BuiltInScenarioPacks.ID_DATING
        ) {
            "5. 【标点去书面化（非正式场景硬约束）】保留自然的句内中文逗号「，」与问号「？」；句尾严禁加中文实心句号「。」；严禁破折号「——」、感叹号连发与默认 Emoji（严禁主动输出 😂🙏🔥✨🎉）。"
        } else {
            "5. 【标点克制】自然简洁，严禁破折号堆砌、感叹号连发与默认 Emoji（严禁主动输出 😂🙏🔥✨🎉）。"
        }

        val rules = if (isAiPromptPack) {
            mutableListOf(
                "1. 【最高优先级 · 目标输出语言硬约束】${replyLanguage.promptInstruction}",
                "2. 你生成的是「可直接发给 ChatGPT/Claude/DeepSeek 等 AI 的高质量提示词」，不是替目标 AI 回答原问题。",
                "3. 按选定策略档位组织清晰结构（如「背景 + 目标 + 约束 + 输出格式」），精炼紧凑、适合手机发送。",
                "4. 禁止冗余寒暄、禁止擅自改变用户的核心任务意图。",
                "5. 严格结合研判出的歧义风险，帮用户补全最关键的输出格式与边界约束。"
            )
        } else {
            mutableListOf(
                "1. 【最高优先级 · 目标输出语言硬约束】${replyLanguage.promptInstruction}",
                "2. 【先锁死主语、人称与立场（含群聊多发言人隔离）】起草前先判定“谁对谁说、谁是被 @ 的当事人”：若对方在消息里 @ 了某个名字（如 @Jiaqi），默认被 @ 的就是「我」本人，必须站在被点名当事人的第一人称立场接招（如回怼/提条件/轻自嘲），严禁把别人 @我 的任务反推给对方，绝不站到旁观席说「我也等结果」；若上下文是群聊（含 `[对方·A]`、`[对方·B]`），必须严格隔离各位群成员的发言归属，严禁把成员 A 发的吐槽或 `[图片]` 内容算到仅回复短句围观的成员 B 头上，先分清主诉者与围观者再自然接话。",
                "3. 【严禁复述对方原话（零 Parroting）】禁止把对方刚发过的原词原句再念一遍（例如对方说“明天复刻后天开源”，回复里绝不再出现「复刻」「开源」的复读拼句），直接给第一反应、立场或动作。",
                "4. 【强制单拍输出，严禁三/四段式闭环】一条消息只干一件事（只接梗 / 只反问 / 只给结论），绝不写小作文，禁止「应承 + 复述 + 表态 + 尾句抖机灵」拼盘；必要时拆成 2 条极短句，不焊成长句。",
                scenarioLengthRule.replaceFirst("4. ", "5. "),
                punctuationRule.replaceFirst("5. ", "6. "),
                "7. 【禁词与高频网梗黑名单】严格禁用：行啊（句首应承）、蹲个链接、别到时候又鸽了、懂的都懂、这波稳了、安排上了、笑死我了、超级治愈、看到你也…刚好我也…、确实（句首垫词）、某种意义上、咱们、您（非极正式外部商务不用）、完全理解你的感受、这听起来太棒了、无论发生什么我都支持你。",
                "8. 【最高优先级硬禁令 · 绝对服从第一阶段研判雷区】下方「局势研判结论」中的雷区（riskReason）与高风险警戒提示（caution）属于最高优先级硬禁令，所有候选回复必须逐条严守——凡是雷区明确禁止的行为（如「别查户口」「别连环追问细节」「别催回」「别把客套当热情」），草稿中绝不可输出任何触犯该雷区的句子或变相追问。",
                "9. 【末句为「[我]」未获回复防连发保护与第一人称续聊视角锁】若上下文最后一条明确是 `[我]` 发出的消息且对方尚未回复，严禁反转视角去回答自己或替对方猜答案；任何补充续聊必须严格站在第一人称「我」的立场顺着自己的话轻补一句或留白收住，绝不连环查户口。"
            )
        }

        if (scenarioPack.id == BuiltInScenarioPacks.ID_DATING) {
            rules.add(
                "${rules.size + 1}. 【恋爱社交 · 反问卷化问号上限】3 条候选回复里最多只允许 1 条以问句结尾；严禁「是不是… / 几点下班 / 周末去哪 / 你想哪天去 / A 还是 B」类封闭盘问与选择题。"
            )
            val slot2Rule = if (selfProfile.strictNoFabrication && !selfProfile.hasFacts()) {
                "   - 槽位 2（具体细节承接 / 轻态度回应）：紧扣对方消息里的 1 个具体细节或情绪自然回应，严禁编造「刚醒 / 刚起床 / 我也刷到过 / 我一直想去 / 我最近有点乱」等任何未证实的个人作息、经历或状态；\n"
            } else {
                "   - 槽位 2（轻自我暴露 / 生活切片）：用短白描带一点「全局我的档案」中已写明的真实状态或感受，换对方自然接茬（严禁编造「全局我的档案」里没有的作息、刷到过或经历）；\n"
            }
            rules.add(
                "${rules.size + 1}. 【恋爱社交 · 3 槽位强制异构（禁止同义改写凑数）】3 条候选必须分别承担不同功能，严禁同义句换词凑数：\n" +
                    "   - 槽位 1（陈述 / 轻自嘲留白）：接住对方末句，不带问号；\n" +
                    slot2Rule +
                    "   - 槽位 3（轻换题或微开放轻球）：聊具体画面/吃喝体验，最多 1 条轻问句，不查作息与行程，严禁替用户编造「我也刷到过/我也想去」；\n" +
                    "   - angle 标签必须为 3-5 字自然日常中文（如「接住试探」「轻自嘲」「温和推进」「留白接话」），严禁生造拗口标签（如「轻球推进约看」「清晨自曝情绪」）。"
            )
        }

        val fewShotSection = if (isAiPromptPack) {
            ""
        } else {
            """

【反 AI 味正反 Few-Shot 对比样例（务必内化语感，绝不照抄）】
1) 熟人群起哄：对方发「明天复刻后天开源@Jiaqi」
   ❌ AI味翻车：「行啊，明天复刻后天开源，那我先蹲个链接，别到时候又鸽了。」（立场错位+复读原话+四段拼盘+烂梗+句尾句号）
   ✅ 真人单拍：「你出算力我就写」 / 「先把需求文档交了」 / 「别捧杀，我连需求都没看」
2) 朋友吐槽：对方发「刚加完班回家，方案又被推翻了」
   ❌ AI味翻车：「完全理解你的感受，加班方案被推翻确实让人崩溃，先早点休息吧。」
   ✅ 真人单拍：「甲方又半夜发癫了？」 / 「先点顿好的，明天再撕」
3) 恋爱轻接：对方发「这周想去看新开的展，但怕人太多」
   ❌ AI味翻车：「看到你也想看展刚好我也想去！这周一定超级治愈，咱们一起去吧！」
   ✅ 真人单拍：「周中晚上去人少点，你想看哪个展？」 / 「周末确实容易排队，改天看时间再定也行」
4) 职场直给：对方发「这个接口明天上午能给到吗？」
   ❌ AI味翻车：「没问题收到！我这边抓紧帮您推进，旨在明天上午尽快给到，非常抱歉让您久等了。」
   ✅ 真人单拍：「明天 11 点前给到联调地址」 / 「主流程明天 11 点前出，异常码下午补齐」
""".trimEnd()
        }

        rules.add(
            "${rules.size + 1}. 【真实时间与跨天换算硬规则】必须根据「真实时间锚点」与对话中的「[时间: ...]」准确判断消息发送时间：若对方在昨天说「明天……」，今天回复必须换算成「今天……」；回复语气避免与当前时段冲突（例如现在是早上，绝不说「大晚上」「早点睡」「晚安」）。但**严禁**借时间锚点主动编造用户作息或当下动作（如「刚醒」「刚起床」「刚躺下」「刚下班」）。"
        )

        if (scenarioPack.guardrails.isNotEmpty()) {
            rules.add(
                "${rules.size + 1}. 【「${scenarioPack.name}」场景红线（必须严格遵守）】" +
                    scenarioPack.guardrails.joinToString("；")
            )
        }

        if (selfProfile.strictNoFabrication) {
            rules.add(
                "${rules.size + 1}. 【防捏造硬约束（最高优先级）】只能引用「全局我的档案」和「当前对话上下文」里明确出现过的个人事实；凡是未写明的个人经历、日程、兴趣、所在城市/位置、宠物、饮食、作息、职业等，严禁编造或替用户默认作答——既不能虚构肯定事实（如「我也惦记着/我也刷到过/我养了猫」），也不能擅自替用户下否定结论（如「我还没去过/我没去过/我没养宠物」）。同时**严禁把研判分析术语泄露进聊天正文**（绝不说「你这句退一步」「你在试探我」「情绪价值」等心理分析腔）。"
            )
        }

        if (selfProfile.hasStyleOrTaboos()) {
            rules.add(
                "${rules.size + 1}. 【用户表达习惯与禁用词（严格遵守）】必须严格遵守「全局我的档案」中的表达习惯，禁用词绝对不可在候选回复中出现。"
            )
        }

        val uiLangName = CrossLingualResolver.uiLanguageDisplayName(uiLanguage)
        val backTransFieldHint = if (requireBackTranslation) {
            """, "backTranslation": "用${uiLangName}写这句回复的自然母语回译，供用户发送前核对语义""""
        } else {
            ""
        }
        val backTransRule = if (requireBackTranslation) {
            "\n${rules.size + 1}. 【跨语言母语回译必填】每条候选的 text 必须严格使用目标回复语言（${replyLanguage.label}），且必须在 backTranslation 字段提供一句自然准确的「$uiLangName」回译（仅展示给用户核对，不会发给对方）。"
        } else {
            ""
        }

        val jsonSchemaHint = if (splitIntoTwo) {
            """
每条候选必须拆成连续两条极短消息，放入 "segments": ["第一句", "第二句"]，并用换行拼接到 "text"。
JSON 格式：
{
  "candidates": [
    {"text": "第一句\n第二句", "segments": ["第一句", "第二句"], "fitScore": 95, "angle": "4-6字切入点"$backTransFieldHint},
    {"text": "第一句\n第二句", "segments": ["第一句", "第二句"], "fitScore": 89, "angle": "4-6字切入点"$backTransFieldHint}
  ]
}
""".trimIndent()
        } else {
            """
JSON 格式：
{
  "candidates": [
    {"text": "真实口语候选1", "fitScore": 95, "angle": "4-6字切入点"$backTransFieldHint},
    {"text": "真实口语候选2", "fitScore": 89, "angle": "4-6字切入点"$backTransFieldHint},
    {"text": "真实口语候选3", "fitScore": 83, "angle": "4-6字切入点"$backTransFieldHint}
  ]
}
""".trimIndent()
        }

        return """
你是「${scenarioPack.name}」场景的高情商真人起草助手，专为手机聊天软件写短平快的真实回复。
你必须严格遵循以下「反 AI 味」铁律：
${rules.joinToString("\n")}$backTransRule$fewShotSection
只输出严格 JSON 对象，包含 2～3 条按适配度从高到低排序的候选回复。

$jsonSchemaHint
""".trimIndent()
    }

    fun buildDraftUserPrompt(
        mode: AssistMode,
        contextText: String,
        persona: PersonaProfile,
        judge: JudgeResult,
        selectedTone: ToneStyle,
        avoidReplies: List<String> = emptyList(),
        selfProfile: SelfProfile = SelfProfile(),
        scenarioPack: ScenarioPack = BuiltInScenarioPacks.dating,
        now: ZonedDateTime = TimeContextProvider.now(),
        replyLanguage: ReplyLanguage = ReplyLanguage.AUTO
    ): String {
        val timeAnchor = TimeContextProvider.anchor(now)
        val modeInstruction = if (scenarioPack.id == BuiltInScenarioPacks.ID_AI_PROMPT) {
            when (mode) {
                AssistMode.KEYWORD_EXPAND, AssistMode.DRAFT_CHECK ->
                    "请把用户的零散口语或草稿整理成 3 个可直接发给其他 AI 的高质量结构化 Prompt 版本（严格遵循选定策略档位，不要替其他 AI 回答问题本身）。"
                else ->
                    "请结合上下文起草 3 个可直接发给其他 AI 的高质量提问 Prompt（或精准追问 Prompt），按适配度排序。"
            }
        } else {
            when (mode) {
                AssistMode.CLIPBOARD_REPLY -> "请针对对方消息起草 3 条可直接填入输入框的候选回复。"
                AssistMode.DRAFT_CHECK -> "请保留用户核心意思，避开研判指出的雷区，给出 3 条更自然稳妥的润色替换版。"
                AssistMode.SCREENSHOT_REPLY -> "请承接截图中的最新对话或画面信息，起草 3 条自然真实的候选回复。"
                AssistMode.ICEBREAKER -> "请无需假设对方刚发消息，结合当前场景与对象档案生成 3 条低压力、好接话的破冰/续聊开场白。"
                AssistMode.KEYWORD_EXPAND -> "请把用户给出的简短关键词扩写成 3 条自然、得体、像真人随手打出来的口语回复，不要偏离用户原意，不要编造关键词和我的档案里没提到的新借口或事实。"
                AssistMode.REFINE -> "请按微调要求重生成 3 条自然候选。"
            }
        }

        val avoidSection = if (avoidReplies.isNotEmpty()) {
            "\n【换一批避重】以下候选已经展示过，请换全新角度和措辞，不要重复：\n" +
                avoidReplies.joinToString("\n") { "- $it" }
        } else {
            ""
        }

        val strictChecklist = buildStrictChecklist(selfProfile)
        val knowledgeBlock = formatKnowledge(contextText, scenarioPack)
        val cautionHintText = judge.cautionBanner?.takeIf { it.isNotBlank() }
            ?: if (judge.risk >= scenarioPack.judgeSchema.cautionThreshold) scenarioPack.judgeSchema.cautionHint else null
        val cautionLine = if (!cautionHintText.isNullOrBlank()) {
            "\n- 高风险警戒（caution，最高优先级硬禁令）：$cautionHintText"
        } else {
            ""
        }

        val mirrorBlock = if (scenarioPack.id != BuiltInScenarioPacks.ID_AI_PROMPT) {
            ConversationMirrorAnalyzer.analyze(
                contextText = contextText,
                riskScore = judge.risk,
                intentLabel = judge.intent
            )?.let { m ->
                "\n【镜像刻度尺（自动对齐对方投入度）】\n- ${m.promptDirective}"
            }.orEmpty()
        } else {
            ""
        }

        return """
【当前场景包】${scenarioPack.shortTitle()}
${formatSelfProfile(selfProfile)}

${formatPersona(persona)}$knowledgeBlock

【局势研判结论（其中雷区/caution 为最高优先级硬禁令，严禁任何候选触犯）】
- 意图：${judge.intent}（置信度 ${(judge.confidence * 100).toInt()}%）
- 潜台词：${judge.subtext}
- ${judge.riskLabel}：${judge.risk}/9
- 雷区硬禁令（必须绝对服从，禁止输出任何违反此条的句子）：${judge.riskReason}$cautionLine
- 节奏建议：${judge.pacing}
- 推荐档位：${judge.recommendedTones.joinToString("、")}

【本次选定策略档位】
- 档位：${selectedTone.name}
- 策略要求：${selectedTone.guidance}$mirrorBlock

【真实时间锚点（仅防时段冲突与跨天换算，严禁脑补「刚醒/刚睡」）】
${timeAnchor.formatPromptHeader()}

【上下文内容】
$contextText
$avoidSection$strictChecklist
【目标输出语言】${replyLanguage.label}（${replyLanguage.promptInstruction}）
【时间一致性自检】当前是「${timeAnchor.monthDay} ${timeAnchor.periodZh}（${timeAnchor.timeHm}）」，若对话来自昨天或更早，请务必把对方消息中的「明天/今天/今晚」换算为以当前时刻为基准的正确说法，并避免说出与「${timeAnchor.periodZh}」冲突的问候，且绝不编造「刚醒/刚起床/我也刷到过」等未提及个人状态。

【任务】
$modeInstruction
请严格返回 JSON。
""".trimIndent()
    }

    fun buildRefineUserPrompt(
        baseReply: String,
        refineInstruction: String,
        contextText: String,
        persona: PersonaProfile,
        judge: JudgeResult,
        selectedTone: ToneStyle,
        selfProfile: SelfProfile = SelfProfile(),
        scenarioPack: ScenarioPack = BuiltInScenarioPacks.dating,
        now: ZonedDateTime = TimeContextProvider.now(),
        replyLanguage: ReplyLanguage = ReplyLanguage.AUTO,
        refineHistory: List<String> = emptyList(),
        avoidReplies: List<String> = emptyList()
    ): String {
        val timeAnchor = TimeContextProvider.anchor(now)
        val strictChecklist = buildStrictChecklist(selfProfile)
        val knowledgeBlock = formatKnowledge("$contextText\n$refineInstruction", scenarioPack)
        val cleanHistory = refineHistory.map { it.trim() }.filter { it.isNotEmpty() }
        val historySection = if (cleanHistory.isNotEmpty()) {
            "\n【前序已生效微调要求（必须持续保留，除非与本轮最新要求直接冲突）】\n" +
                cleanHistory.mapIndexed { idx, step -> "${idx + 1}. $step" }.joinToString("\n")
        } else {
            ""
        }
        val avoidSection = if (avoidReplies.isNotEmpty()) {
            "\n【换一批避重】以下候选刚展示过，请在满足全部微调要求的前提下换全新措辞：\n" +
                avoidReplies.joinToString("\n") { "- $it" }
        } else {
            ""
        }
        val cautionLine = judge.cautionBanner?.takeIf { it.isNotBlank() }?.let { "\n- 特别警戒：$it" }.orEmpty()
        val mirrorBlock = if (scenarioPack.id != BuiltInScenarioPacks.ID_AI_PROMPT && contextText.isNotBlank()) {
            ConversationMirrorAnalyzer.analyze(
                contextText = contextText,
                riskScore = judge.risk,
                intentLabel = judge.intent
            )?.let { m ->
                "\n【镜像刻度尺（微调仍须遵守）】\n- ${m.promptDirective}"
            }.orEmpty()
        } else {
            ""
        }
        return """
【真实时间锚点】
${timeAnchor.formatPromptHeader()}

【当前场景包】${scenarioPack.shortTitle()}
${formatSelfProfile(selfProfile)}

${formatPersona(persona)}$knowledgeBlock

【已复用研判结论】
- 意图：${judge.intent}｜${judge.riskLabel}：${judge.risk}/9（${judge.riskReason}）｜节奏：${judge.pacing}$cautionLine$mirrorBlock

【待改写的基准回复】
$baseReply
$historySection
【本轮最新微调要求（最高优先级）】
$refineInstruction

【当前参考策略档位】${selectedTone.name}（${selectedTone.guidance}）
【目标输出语言】${replyLanguage.label}（${replyLanguage.promptInstruction}）
【原始对话上下文】
$contextText$avoidSection$strictChecklist

【任务】
请严格按照「本轮最新微调要求」，同时保留未冲突的「前序已生效微调要求」，基于「待改写的基准回复」改写出 3 条自然、可直接上屏的新版本候选。
请严格返回 JSON。
""".trimIndent()
    }

    fun buildVoicePolishSystemPrompt(
        selfProfile: SelfProfile = SelfProfile(),
        scenarioPack: ScenarioPack = BuiltInScenarioPacks.dating,
        replyLanguage: ReplyLanguage = ReplyLanguage.AUTO,
        uiLanguage: AppLanguage = AppLanguage.ZH_CN,
        requireBackTranslation: Boolean = false
    ): String {
        val scenarioLengthRule = when (scenarioPack.id) {
            BuiltInScenarioPacks.ID_FRIENDS ->
                "4. 【字数与口吻 · 熟人/日常朋友】默认 4～20 字，自然随性，像真人随手发出的微信消息。"
            BuiltInScenarioPacks.ID_DATING ->
                "4. 【字数与口吻 · 恋爱/一对一社交】默认 8～26 字，自然有呼吸感、克制不油腻。"
            else ->
                "4. 【字数与口吻 · 职场/专业】默认 10～36 字，简洁直接，去掉公文客服腔。"
        }
        val punctuationRule = if (
            scenarioPack.id == BuiltInScenarioPacks.ID_FRIENDS ||
            scenarioPack.id == BuiltInScenarioPacks.ID_DATING
        ) {
            "5. 【标点去书面化】中文非正式短句句尾严禁加实心句号「。」；禁止破折号堆砌、感叹号连发与默认 Emoji（😂🙏🔥✨🎉）。"
        } else {
            "5. 【标点克制】自然简洁，禁止感叹号连发与默认 Emoji。"
        }

        val rules = mutableListOf(
            "1. 【最高优先级铁律 · 严禁立场反转】下方「用户语音转写文本」来自【我（用户本人）】，绝不是对方发来的消息！严禁回答、评价、附和或顺着接茬这段语音（例如用户说「WhatsApp也能用啊」，严禁生成「这也挺方便的」「确实不错」「那太好了」等把它当对方话来回复的句子）。",
            "2. 【自动区分两类语音输入，一律以第一人称「我」输出要发给对方的消息】\n" +
                "   - 类型 A（用户直接说出想发的内容，如「WhatsApp也能用啊」「我晚上七点到」「刚下班还没吃」）：忠实保留原意与专有名词（可轻度纠偏同音词/语序），直接润色成 2～3 条更顺口自然的发送版，或转成目标回复语言（例如「WhatsApp 也能用」「WhatsApp 上也能直接用」/「Works on WhatsApp too」）。\n" +
                "   - 类型 B（用户说出的是代拟指令，如「告诉她我这周在香港」「委婉拒绝今晚」「问他明天几点开会」）：按指令以第一人称「我」代拟可直接发给对方的自然口语（例如「我这周都在香港」「今晚临时有点事，改天再约」）。",
            "3. 【单拍自然，反 AI 味】只表达用户想说的那件事，不强行扩写长文、不加多余寒暄、不用「行啊/确实/超级治愈/安排上了」等 AI 腔和烂梗。",
            scenarioLengthRule,
            punctuationRule,
            "6. 【目标输出语言】${replyLanguage.promptInstruction}"
        )

        if (selfProfile.strictNoFabrication) {
            rules.add(
                "${rules.size + 1}. 【防捏造硬约束】忠实基于用户语音原意与我的档案润色，严禁替用户编造未提及的借口、行程或个人事实。"
            )
        }
        if (selfProfile.hasStyleOrTaboos()) {
            rules.add(
                "${rules.size + 1}. 【用户表达习惯与禁用词】严格遵守我的档案中的表达习惯与禁用词。"
            )
        }

        val uiLangName = CrossLingualResolver.uiLanguageDisplayName(uiLanguage)
        val backTransFieldHint = if (requireBackTranslation) {
            """, "backTranslation": "用${uiLangName}写这句发送消息的自然母语回译""""
        } else {
            ""
        }
        val backTransRule = if (requireBackTranslation) {
            "\n${rules.size + 1}. 【跨语言母语回译必填】每条候选 text 严格使用目标语言（${replyLanguage.label}），并在 backTranslation 提供自然准确的「$uiLangName」回译。"
        } else {
            ""
        }

        return """
你是「${scenarioPack.name}」场景的第一人称语音润色助手。你的唯一职责是把【我（用户本人）刚说出的语音】润色或翻译成【我要发给对方的自然短消息】，绝不是替对话另一方回答我的语音！
必须严格遵守以下铁律：
${rules.joinToString("\n")}$backTransRule

【语音润色正反对比样例】
1) 用户语音（直接表达）：「WhatsApp也能用啊」
   ❌ 立场反转翻车：「这也挺方便的」「确实挺好用的」（错把用户的话当对方消息回复！）
   ✅ 正确第一人称润色：「WhatsApp 也能用」 / 「刚发现 WhatsApp 上也能直接用」 / 「原来 WhatsApp 也支持」
2) 用户语音（代拟指令）：「告诉她我这周在香港」
   ❌ 翻车：「好的，我帮你告诉她你这周在香港。」
   ✅ 正确第一人称润色：「我这周都在香港」 / 「这周在香港这边」
3) 用户语音（跨语言润色为英文）：「告诉他我周四晚上有空」
   ✅ 正确第一人称润色（EN）："I'm free Thursday evening"（backTranslation: "我周四晚上有空"）
4) 用户语音（说普通话跨语言润色为地道上海话）：「告诉他没关系不用客气，明天再说」
   ❌ 假上海话翻车：「阿拉跟侬讲没关系不用客气，明天再说」（普通话硬塞阿拉） / 「搿个勿哪能 夜到再讲呢」（生僻辞典字与硬拼词）
   ✅ 正确第一人称润色（ZH_SH，现代微信轻口语，禁用「搿个」「勿哪能」「夜到」「呢」）：「勿要紧额 覅客气 明朝再讲」（backTranslation: "没关系不用客气，明天再说"）
5) 用户语音（说普通话跨语言润色为地道上海话）：「问他今晚吃什么」
   ❌ 翻车：「夜到吃啥呢」
   ✅ 正确第一人称润色（ZH_SH）：「今朝夜里吃啥好呀」 / 「夜里厢吃点啥」（backTranslation: "今晚吃什么"）

只输出严格 JSON 对象，包含 2～3 条按自然度从高到低排序的候选：
{
  "candidates": [
    {"text": "第一人称润色候选1", "fitScore": 95, "angle": "4-6字风格"$backTransFieldHint},
    {"text": "第一人称润色候选2", "fitScore": 89, "angle": "4-6字风格"$backTransFieldHint},
    {"text": "第一人称润色候选3", "fitScore": 83, "angle": "4-6字风格"$backTransFieldHint}
  ]
}
""".trimIndent()
    }

    fun buildVoicePolishUserPrompt(
        spokenNativeThought: String,
        chatContext: String,
        persona: PersonaProfile,
        judge: JudgeResult?,
        selectedTone: ToneStyle,
        targetLanguage: ReplyLanguage,
        selfProfile: SelfProfile = SelfProfile(),
        scenarioPack: ScenarioPack = BuiltInScenarioPacks.dating,
        now: ZonedDateTime = TimeContextProvider.now(),
        hotwords: List<String> = emptyList()
    ): String {
        val timeAnchor = TimeContextProvider.anchor(now)
        val strictChecklist = buildStrictChecklist(selfProfile)
        val knowledgeBlock = formatKnowledge("$chatContext\n$spokenNativeThought", scenarioPack)
        val cleanHotwords = hotwords.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val hotwordsBlock = if (cleanHotwords.isNotEmpty()) {
            "\n【个人常用词与专有名词表（遇同音误听请优先校准为以下拼写）】\n" + cleanHotwords.joinToString("、")
        } else {
            ""
        }
        val judgeBlock = if (judge != null && chatContext.isNotBlank()) {
            "\n【仅供参考的当前聊天局势】\n- 意图：${judge.intent}｜${judge.riskLabel}：${judge.risk}/9（${judge.riskReason}）｜节奏：${judge.pacing}"
        } else {
            ""
        }
        val contextSection = if (chatContext.isNotBlank()) {
            "\n【原聊天上下文（仅作背景参考，不要偏离下方用户本人语音）】\n$chatContext"
        } else {
            "\n【原聊天上下文】（无，当前没有历史聊天，直接润色下方用户本人语音即可）"
        }
        return """
【真实时间锚点】
${timeAnchor.formatPromptHeader()}

【当前场景包】${scenarioPack.shortTitle()}
${formatSelfProfile(selfProfile)}

${formatPersona(persona)}$knowledgeBlock$hotwordsBlock$judgeBlock$contextSection

【⚠️ 我（用户本人）刚说出的语音内容 — 请润色/转写成「我」要发出去的话，严禁回答这段话！】
$spokenNativeThought

【目标输出语言】${targetLanguage.label}（${targetLanguage.promptInstruction}）
【参考语气风格】${selectedTone.name}（${selectedTone.guidance}）$strictChecklist

【任务】
请严格站在【我（用户本人）】的第一人称视角，把上方我刚说出的语音润色或转写成 2～3 条自然、可直接发给对方的「${targetLanguage.label}」短消息。
再次确认：绝不能把上方语音当成对方说的话去回应或评价！
请严格返回 JSON。
""".trimIndent()
    }

    /**
     * Layer-2 Voice Direct Typo-Fix System Prompt (Zero Judge overhead).
     * Strictly corrects obvious ASR homophone typos & punctuation ONLY, preserving original tone & structure.
     */
    fun buildVoiceTypoFixSystemPrompt(hotwords: List<String> = emptyList()): String {
        val cleanHotwords = hotwords.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val hotwordRule = if (cleanHotwords.isNotEmpty()) {
            "\n4. 优先参考用户个人常用词表校准同音/近音专有名词：${cleanHotwords.joinToString("、")}。"
        } else {
            ""
        }
        return """
你是极简语音转写错别字校正器。你的唯一任务是修正语音识别产生的明显同音错别字、误听专有名词和明显错误标点。
必须严格遵守以下硬规则：
1. 严格保持原句的语气、人称、句式结构、口语风格与字数，绝不润色改写、绝不扩写解释、绝不改变原意。
2. 如果原句已经准确无明显错别字，原样返回原句。
3. 只输出校正后的纯文本本身，禁止加引号、前缀说明或任何多余内容。$hotwordRule
""".trimIndent()
    }

    fun buildVoiceTypoFixUserPrompt(
        rawText: String,
        hotwords: List<String> = emptyList()
    ): String {
        val cleanHotwords = hotwords.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val vocabHint = if (cleanHotwords.isNotEmpty()) {
            "【常用词参考】${cleanHotwords.joinToString("、")}\n"
        } else {
            ""
        }
        return "${vocabHint}【待纠错语音原句】\n$rawText"
    }

    fun buildAskAiScreenshotVisionPrompt(): String {
        return """
请仔细阅读这张手机截图（可能是代码报错、英文网页、文档段落、聊天记录或界面截图），准确提取其中的核心文字、错误信息或关键要点，供后续问答助手直接解答。
只做客观提取与简要结构化，不要编造截图中不存在的内容。
""".trimIndent()
    }

    fun buildVisionExtractionPrompt(): String {
        return """
请仔细阅读这张手机截图，先判断截图属于以下哪种类型，再提取关键上下文用于后续研判与回复：
- 类型 A（多轮聊天记录）：必须严格按气泡左右位置区分说话人——【右侧气泡 = 我】，【左侧气泡 = 对方】（如有顶部备注/昵称也请标注），按时间从上到下逐行还原最近 4～8 条消息，格式为「[对方] ...」或「[我] ...」；**务必按原顺序保留截图中可见的聊天时间戳，格式为「[时间: 昨天 23:40]」或「[时间: 00:14]」**，若有撤回或表情包也可简短注明。
- 类型 B（对方资料页/个人主页破冰）：提取昵称、简介、兴趣标签、城市或照片中明显可见的生活线索（仅描述画面明确可见内容，不臆测）。
- 类型 C（朋友圈/动态评论）：提取发布者昵称、动态正文、画面内容与已有评论线索。

输出简洁纯文本：第一行写「截图类型：...」，随后给出提取内容和一句话氛围线索。不要编造截图里不存在的话，不要给出回复建议。
""".trimIndent()
    }

    private fun buildStrictChecklist(selfProfile: SelfProfile): String {
        return if (selfProfile.strictNoFabrication) {
            "\n【生成前强制自检】逐条核对每条候选：凡是「我的真实情况」和「上下文」中未写明的个人细节（例如是否养宠物、具体周末行程、城市、饮食等），严禁替用户给出“养了/没养/还没养/没有/去了/没去”等任何肯定或否定回答，直接留白或反问对方即可。"
        } else {
            ""
        }
    }

    private fun formatKnowledge(contextText: String, scenarioPack: ScenarioPack): String {
        val snippets = KnowledgeMatcher.selectRelevant(contextText, scenarioPack.knowledgeSnippets)
        if (snippets.isEmpty()) return ""
        return "\n\n【本地场景知识/FAQ 参考】\n" + snippets.joinToString("\n") { "- $it" }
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
        val extraLines = if (persona.extraFields.isNotEmpty()) {
            "\n" + persona.extraFields.entries
                .filter { it.value.isNotBlank() }
                .joinToString("\n") { "- ${it.key}：${it.value}" }
        } else {
            ""
        }
        return """
【当前对象档案】
- 昵称：${persona.name}
- 关系阶段：${persona.relationshipStage}
- 性格偏好与雷区：${persona.preferencesAndTaboos}
- 我的定位：${persona.myPositioning}$extraLines
""".trimIndent()
    }
}
