package com.aireply.keyboard.model

/**
 * Built-in ScenarioPack definitions (V1.1: dating, workplace, friends) and lightweight local
 * knowledge snippet matcher.
 */
object BuiltInScenarioPacks {

    const val ID_DATING = "dating"
    const val ID_WORKPLACE = "workplace"
    const val ID_FRIENDS = "friends"
    const val ID_NUTRITIONIST = "nutritionist"
    const val ID_LAWYER = "lawyer"

    val dating: ScenarioPack = ScenarioPack(
        id = ID_DATING,
        name = "恋爱社交",
        icon = "💘",
        description = "适用于暧昧好感期、约会互动与亲密关系日常，强调情绪承接、节奏克制与反油腻。",
        defaultLanguage = ReplyLanguage.AUTO,
        boundPackages = listOf("com.tinder", "com.p1.mobile.putong", "cn.soulapp.android"),
        judgeSchema = JudgeSchema(
            intents = IntentCategory.entries.map { it.label },
            riskLabel = "翻车风险",
            riskDescription = "0 极稳妥，9 极高翻车/掉价/踩雷风险",
            pacingOptions = PacingAdvice.entries.map { it.label },
            cautionThreshold = 7,
            cautionHint = "当前信号偏高风险或冷淡拒意，建议暂缓回复、留白降温或体面收尾"
        ),
        tones = ToneStyle.defaults(),
        quickRefines = listOf(
            QuickRefineAction("shorter", "短一点", "把回复压缩成更简短自然的 1 句话，去冗余，保留核心温度。"),
            QuickRefineAction("lighter", "轻松点", "减轻严肃感，加入轻度松弛感或微笑语境，不油腻。"),
            QuickRefineAction("restrained", "克制点", "降低热情和解释欲，保持体面分寸与适度留白。"),
            QuickRefineAction("add_question", "加个反问", "末尾顺势带一个低压力、好接话的小反问，把话头自然抛给对方。"),
            QuickRefineAction("split_two", "拆成两句", "拆成连续两条极短微信气泡（每条 <= 18 字），像真人分两下发出去。", splitIntoTwo = true)
        ),
        guardrails = listOf(
            "禁止油腻土味情话、查户口式连环追问与卑微讨好",
            "对方冷淡敷衍或明确拒意时，绝不纠缠催回，优先体面留白或礼貌收尾"
        ),
        entityFields = listOf(
            EntityFieldDef("stage", "相处阶段", "如：刚认识、见过一次、暧昧升温"),
            EntityFieldDef("taboo", "雷区偏好", "如：讨厌催回消息、喜欢细节感")
        ),
        knowledgeSnippets = emptyList(),
        builtIn = true
    )

    val workplace: ScenarioPack = ScenarioPack(
        id = ID_WORKPLACE,
        name = "职场沟通",
        icon = "💼",
        description = "适用于同事协作、跨部门对齐、向上汇报与客户对接，强调清晰结论、留痕与边界感。",
        defaultLanguage = ReplyLanguage.AUTO,
        boundPackages = listOf(
            "com.ss.android.lark",
            "com.alibaba.android.rimet",
            "com.tencent.wework",
            "com.slack",
            "com.microsoft.teams"
        ),
        judgeSchema = JudgeSchema(
            intents = listOf("需求确认", "同步进展", "委婉施压或甩锅", "反馈批评", "客套寒暄", "明确拒绝"),
            riskLabel = "边界风险",
            riskDescription = "0 沟通顺畅，9 极易产生责任扯皮、越权承诺或情绪冲突",
            pacingOptions = listOf("直接推进", "稳妥同步", "留痕缓处理"),
            cautionThreshold = 7,
            cautionHint = "存在甩锅/越权承诺/情绪冲突风险，建议先核实事实再回复，或书面留痕"
        ),
        tones = listOf(
            ToneStyle("wp_concise", "简洁专业", "结论先行、条理清晰、去情绪化，适合快节奏群聊或私聊对齐。"),
            ToneStyle("wp_consult", "温和协商", "尊重对方立场的前提下提出可行替代方案，减少对抗感。"),
            ToneStyle("wp_boundary", "清晰定边界", "不卑不亢明确职责范围、前置依赖与风险点，避免背锅。"),
            ToneStyle("wp_upward", "向上汇报", "突出当前结论、阻塞点与需要拍板的选项，节省管理者时间。"),
            ToneStyle("wp_decline", "委婉拒绝", "先肯定价值再明确当前优先级冲突，给出排期预期而非硬顶。")
        ),
        quickRefines = listOf(
            QuickRefineAction("wp_short", "更简短", "压缩为 1–2 句结论先行，去掉多余客套。"),
            QuickRefineAction("wp_softer", "更委婉", "缓和语气、增加协作感，避免显得生硬顶撞。"),
            QuickRefineAction("wp_timeline", "补时间预期", "自然补充同步/反馈节奏提示（不得凭空编造未确认的死线日期，可用“核实后第一时间同步”）。"),
            QuickRefineAction("wp_bullets", "分点说清", "整理为 2–3 个极简短要点，方便对方一眼扫完。"),
            QuickRefineAction("wp_split", "拆成两句", "拆成先表态、后给下一步的两条短消息。", splitIntoTwo = true)
        ),
        guardrails = listOf(
            "严禁替用户越权承诺具体交付日期、预算金额或责任归属",
            "面对甩锅或质疑时保持冷静留痕，不情绪化指责人身"
        ),
        entityFields = listOf(
            EntityFieldDef("role", "职级/角色", "如：直属上级、甲方PM、合作研发"),
            EntityFieldDef("focus", "关注重点", "如：看重交付节点、偏好先说结论")
        ),
        knowledgeSnippets = emptyList(),
        builtIn = true
    )

    val friends: ScenarioPack = ScenarioPack(
        id = ID_FRIENDS,
        name = "日常朋友",
        icon = "☕",
        description = "适用于熟人闲聊、吐槽解压、约饭聚会与体面婉拒，保持松弛真实、不端着。",
        defaultLanguage = ReplyLanguage.AUTO,
        boundPackages = emptyList(),
        judgeSchema = JudgeSchema(
            intents = listOf("分享日常", "吐槽解压", "约饭邀约", "求助咨询", "随口寒暄", "暂不方便"),
            riskLabel = "分寸风险",
            riskDescription = "0 轻松自在，9 容易显得敷衍、说教或伤感情",
            pacingOptions = listOf("顺势热聊", "轻松接话", "适度留白"),
            cautionThreshold = 7,
            cautionHint = "对方当下情绪或边界敏感，建议先轻接情绪、避免说教或强行追问"
        ),
        tones = listOf(
            ToneStyle("fr_natural", "自然接话", "像平时熟人发微信一样随口接住，松弛不端着。"),
            ToneStyle("fr_banter", "轻松调侃", "老友间的轻度打趣或自嘲，不踩痛点不刻薄。"),
            ToneStyle("fr_support", "情绪捧场", "站队共鸣、顺着一起吐槽或开心，不当人生导师。"),
            ToneStyle("fr_hangout", "顺势约起", "顺着话题自然提议见面或下次一起玩，不给压力。"),
            ToneStyle("fr_decline", "体面婉拒", "真诚说明不方便但不编造复杂借口，保留情谊。")
        ),
        quickRefines = listOf(
            QuickRefineAction("fr_short", "短一点", "压缩成更口语、更短的一句话。"),
            QuickRefineAction("fr_funny", "更幽默", "加一点熟人间的轻松俏皮感，别太正经。"),
            QuickRefineAction("fr_sincere", "更真诚", "去掉玩笑感，表达实在的关心。"),
            QuickRefineAction("fr_ask", "加个反问", "顺手反问一句近况，自然延续聊天。"),
            QuickRefineAction("fr_split", "拆成两句", "拆成两条短微信消息发出。", splitIntoTwo = true)
        ),
        guardrails = listOf(
            "避免客服腔、官话套话和爹味说教",
            "拒绝邀约时不替用户编造虚假生病或加班借口"
        ),
        entityFields = listOf(
            EntityFieldDef("vibe", "熟络程度", "如：铁哥们、大学同学、泛泛之交")
        ),
        knowledgeSnippets = emptyList(),
        builtIn = true
    )

    val nutritionist: ScenarioPack = ScenarioPack(
        id = ID_NUTRITIONIST,
        name = "营养师咨询",
        icon = "🥗",
        description = "适用于营养师与减脂/控糖/健康管理客户沟通，兼顾科学纠偏、情绪安抚与医疗安全红线。",
        defaultLanguage = ReplyLanguage.AUTO,
        boundPackages = emptyList(),
        judgeSchema = JudgeSchema(
            intents = listOf("饮食误区", "体重焦虑", "打卡反馈", "替代食物咨询", "基础病或孕期红旗", "随口客套"),
            riskLabel = "健康合规风险",
            riskDescription = "0 常规饮食指导，9 涉及基础病/孕期/药物/极端节食等高危医疗边界",
            pacingOptions = listOf("鼓励推进打卡", "温和科学纠偏", "医疗安全提醒优先"),
            cautionThreshold = 7,
            cautionHint = "涉及基础病、孕期或极端节食红旗，请先提示遵循主治医生医嘱，切勿代诊开药"
        ),
        tones = listOf(
            ToneStyle("nut_warm", "温和科普", "用通俗生活化语言纠正饮食误区，不指责不制造身材焦虑。"),
            ToneStyle("nut_encourage", "鼓励打卡", "先肯定客户做到的细节，再给一个极易执行的下一步微调。"),
            ToneStyle("nut_swap", "给替代食物", "针对忌口/过敏/外食场景给出具体、平价、好买到的替代食材。"),
            ToneStyle("nut_caution", "安全就医提示", "温和清晰地划清营养指导与临床诊疗边界，建议先咨询医生。")
        ),
        quickRefines = listOf(
            QuickRefineAction("nut_alt", "给替代食物", "补充 2–3 个具体好买到的日常替代食物选项，避开客户已提过的过敏原。"),
            QuickRefineAction("nut_3pts", "缩成3点", "整理成最多 3 条极简可执行要点，每条不超过 18 字。"),
            QuickRefineAction("nut_gentler", "更温和", "减轻说教感，先安抚焦虑再给轻松建议。"),
            QuickRefineAction("nut_split", "拆成两句", "拆成先肯定情绪、后给小建议的两条短消息。", splitIntoTwo = true)
        ),
        guardrails = listOf(
            "绝不代替医生诊断疾病、开具药物或建议自行停药",
            "遇糖尿病、高血压、肾病、孕期/哺乳期或明显不适症状，必须先提示及时就医并遵医嘱",
            "禁止鼓吹极端节食或制造容貌/体重焦虑"
        ),
        entityFields = listOf(
            EntityFieldDef("goal", "健康目标", "如：温和减脂、控糖稳态、增肌"),
            EntityFieldDef("allergy", "过敏史/忌口", "如：海鲜过敏、乳糖不耐受、不吃香菜"),
            EntityFieldDef("phase", "当前阶段", "如：第1周适应期、平台期、外食较多")
        ),
        knowledgeSnippets = listOf(
            "海鲜或甲壳类过敏客户补充优质蛋白，可选鸡胸肉、瘦牛肉、鸡蛋、北豆腐或无糖豆浆替代。",
            "减脂平台期优先排查隐形烹调用油、睡眠时长与蛋白占比，不建议长期低于基础代谢的极端节食。",
            "外食控糖可建议按「先蔬菜、再优质蛋白、最后主食」的进餐顺序，帮助平稳餐后血糖。"
        ),
        builtIn = true
    )

    val lawyer: ScenarioPack = ScenarioPack(
        id = ID_LAWYER,
        name = "律师合规",
        icon = "⚖️",
        description = "适用于律师与当事人的线上初步咨询，强调事实核验、通俗释法与严格执业合规免责边界。",
        defaultLanguage = ReplyLanguage.AUTO,
        boundPackages = emptyList(),
        judgeSchema = JudgeSchema(
            intents = listOf("事实询问", "情绪宣泄", "诱导承诺结果", "证据材料核实", "流程费用咨询", "明确暂不委托"),
            riskLabel = "执业合规风险",
            riskDescription = "0 常规常识答复，9 极易触碰违规承诺胜诉率或未核材下定论红线",
            pacingOptions = listOf("引导补全事实", "客观说明流程", "严守边界附免责"),
            cautionThreshold = 7,
            cautionHint = "存在诱导承诺胜诉率或未核实证据风险，务必附免责提示并引导提交完整材料"
        ),
        tones = listOf(
            ToneStyle("law_obj", "客观专业", "冷静、条理清晰地说明法律框架与关键事实缺口，不夸大不承诺。"),
            ToneStyle("law_plain", "大白话释法", "把专业法条翻译成当事人听得懂的日常表达，同时保留准确性。"),
            ToneStyle("law_empathy", "共情稳情绪", "先接住当事人的焦急或委屈，再把话题拉回证据与可行步骤。"),
            ToneStyle("law_disclaimer", "严谨免责", "明确指出线上回复仅作一般常识参考，需核验原件后方可评估。")
        ),
        quickRefines = listOf(
            QuickRefineAction("law_disc", "加免责提示", "在末尾自然附上一句简短合规免责提示（基于口述仅作一般参考，不构成正式法律意见）。"),
            QuickRefineAction("law_plain_r", "换大白话", "去掉晦涩法言法语，用通俗口语把核心意思讲明白。"),
            QuickRefineAction("law_strict", "更严谨", "收紧措辞，避免任何可能被解读为包赢或确定赔偿金额的表达。"),
            QuickRefineAction("law_split", "拆成两句", "拆成先稳住情绪、后列所需材料的两条短消息。", splitIntoTwo = true)
        ),
        guardrails = listOf(
            "绝不承诺胜诉率、必赢结果或具体获赔金额",
            "线上答复仅作一般性法律常识参考，不构成正式法律意见书或委托代理关系",
            "未核验原始合同、流水或裁决文书前，不对最终责任归属下绝对结论"
        ),
        entityFields = listOf(
            EntityFieldDef("caseType", "案由类型", "如：劳动争议、合同纠纷、婚姻家事"),
            EntityFieldDef("stage", "案件阶段", "如：诉前咨询、已立案、一审庭前"),
            EntityFieldDef("claim", "核心诉求", "如：主张加班费/经济补偿、解除合同")
        ),
        knowledgeSnippets = listOf(
            "标准免责参考：以上基于您当前口述情况作一般性法律常识说明，不构成正式法律意见书，具体评估需核验完整证据材料。",
            "劳动争议常见基础材料清单：书面劳动合同、工资银行流水、社保缴纳记录、考勤及工作交接沟通记录。",
            "合同纠纷初步研判重点：核对合同主体、履行期限、违约责任条款、付款凭证及书面催告送达记录。"
        ),
        builtIn = true
    )

    fun all(): List<ScenarioPack> = listOf(dating, workplace, friends, nutritionist, lawyer)

    fun byId(id: String): ScenarioPack? = all().firstOrNull { it.id == id }
}

/**
 * Matches local ScenarioPack knowledge/FAQ snippets against current chat context.
 */
object KnowledgeMatcher {

    fun selectRelevant(
        contextText: String,
        snippets: List<String>,
        maxResults: Int = 3
    ): List<String> {
        val cleanSnippets = snippets.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanSnippets.isEmpty()) return emptyList()
        if (cleanSnippets.size <= maxResults && contextText.isBlank()) {
            return cleanSnippets
        }

        val queryTokens = extractBigramsAndWords(contextText)
        if (queryTokens.isEmpty()) return cleanSnippets.take(maxResults)

        val scored = cleanSnippets.map { snippet ->
            val snippetTokens = extractBigramsAndWords(snippet)
            val overlap = queryTokens.count { it in snippetTokens }
            snippet to overlap
        }
        val matched = scored.filter { it.second > 0 }
            .sortedByDescending { it.second }
            .map { it.first }
            .take(maxResults)

        return if (matched.isNotEmpty()) matched else cleanSnippets.take(minOf(2, maxResults))
    }

    private fun extractBigramsAndWords(text: String): Set<String> {
        val result = HashSet<String>()
        val normalized = text.lowercase().replace(Regex("[^\\p{IsHan}a-z0-9\\s]"), " ")
        for (word in normalized.split(Regex("\\s+"))) {
            if (word.length >= 2) {
                if (word.all { it.code < 128 }) {
                    result.add(word)
                } else {
                    for (i in 0 until word.length - 1) {
                        result.add(word.substring(i, i + 2))
                    }
                }
            }
        }
        return result
    }
}
