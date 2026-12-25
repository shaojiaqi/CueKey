# CueKey 场景能力包（ScenarioPack）JSON 规范

> 适用版本：**CueKey v2.3.0+**（`schemaVersion = 1`）  
> 场景能力包是 CueKey 的「AI 细胞词库」：你可以为任意垂直沟通场景（外贸跟单、客服安抚、房产带看、教培沟通、独立开发客服等）编写一份纯本地 JSON，导入 CueKey 后即可立刻生效，无需写一行代码。

---

## 一、最小可导入 JSON（只填 3 个核心字段即可导入）

从 `v2.3.0` 开始，CueKey 为所有非核心字段提供了**安全默认值**，且会自动剥离大模型输出外层的 ```` ```json ... ``` ```` 代码块。以下最小 JSON 即可直接导入成功：

```json
{
  "schemaVersion": 1,
  "name": "外贸跟单",
  "judgeSchema": {
    "intents": ["询盘比价", "催交期", "质量异议", "确认下单", "客套寒暄"]
  },
  "tones": [
    { "name": "专业干练", "guidance": "直接给交期节点、MOQ 与下一步确认项，避免冗长客套。" },
    { "name": "温和推进", "guidance": "肯定对方关注点，附带样品或替代方案，低压力推动成交。" }
  ]
}
```

---

## 二、完整字段说明与安全默认值

### 顶层对象 `ScenarioPack`

| 字段 | 类型 | 必填 | 默认值（缺省时自动补齐） | 说明 |
| --- | --- | --- | --- | --- |
| `schemaVersion` | `Int` | 否 | `1` | 规范版本号，当前固定为 `1`。高于应用支持版本时将提示先升级 CueKey。 |
| `id` | `String` | 否 | `custom_<8位随机ID>` | 场景包唯一标识；留空或与内置/已有 ID 冲突时自动分配新 ID，**绝不覆盖已有包**。 |
| `name` | `String` | **是** | — | 场景名称（建议 2–8 字，如 `"外贸跟单"`）。 |
| `icon` | `String` | 否 | `"💬"` | 单个 Emoji 图标，显示在键盘顶部场景切换胶囊中。 |
| `description` | `String` | 否 | `"自定义场景能力包：<name>"` | 场景适用范围与核心风格说明，会注入阶段 1 研判 Prompt。 |
| `defaultLanguage` | `String` | 否 | `"AUTO"` | 默认目标回复语言：`AUTO`（自动跟随）、`ZH`（简体中文）、`ZH_HK`（港式粤语）、`ZH_SH`（上海话）、`EN`（英文）。填写未知值时自动回退 `AUTO`。 |
| `boundPackages` | `String[]` | 否 | `[]` | 可选自动切换的宿主 App 包名列表（如 `["com.whatsapp", "com.tencent.wework"]`）。 |
| `judgeSchema` | `Object` | **是** | 见下表 | 阶段 1 局势研判结构。 |
| `tones` | `Object[]` | **是** | — | 阶段 2 起草策略档位列表，至少 1 项。 |
| `quickRefines` | `Object[]` | 否 | 内置 3 项（短一点 / 更温和 / 拆成两句） | 微调抽屉中的一键微调按钮列表。 |
| `guardrails` | `String[]` | 否 | `[]` | 行业红线与风控禁令（如严禁越权报底价、严禁私自承诺退款）。 |
| `entityFields` | `Object[]` | 否 | `[]` | 该场景扩展的客户档案字段定义（`key` / `label` / `hint`）。 |
| `knowledgeSnippets` | `String[]` | 否 | `[]` | 本地 FAQ / 话术知识片段，CueKey 会按关键词相关性自动精选最多 3 条注入 Prompt（完全本地，不上传整库）。 |
| `quickFollowUps` | `String[]` | 否 | `[]` | 可选快捷追问/快捷短语（一键上屏，不调用 LLM）。 |
| `builtIn` | `Boolean` | 否 | 导入时强置 `false` | 内部标记，导入自定义包时始终为 `false`。 |

### 嵌套对象 `judgeSchema`

| 字段 | 类型 | 必填 | 默认值 | 说明 |
| --- | --- | --- | --- | --- |
| `intents` | `String[]` | **是** | — | 意图分类枚举列表（建议 4–7 项）。 |
| `riskLabel` | `String` | 否 | `"分寸风险"` | 风险维度名称（如 `"商务合规风险"`、`"客诉升级风险"`）。 |
| `riskDescription` | `String` | 否 | `"0 极稳妥，9 极高风险"` | 给研判模型的 0–9 分值定义。 |
| `pacingOptions` | `String[]` | 否 | `["顺势推进", "平缓接话", "适度留白"]` | 节奏建议枚举（建议 3 项）。 |
| `cautionThreshold` | `Int` | 否 | `7` | 触发顶部高风险警示横幅的阈值（自动限制在 `1..9`）。 |
| `cautionHint` | `String` | 否 | `"当前信号偏高风险，建议谨慎核实后再回复或礼貌留白"` | 达到阈值时展示给用户的提醒文案。 |

### 嵌套对象 `tones[]`

| 字段 | 类型 | 必填 | 默认值 | 说明 |
| --- | --- | --- | --- | --- |
| `id` | `String` | 否 | `"tone_1"`, `"tone_2"` … | 档位 ID。 |
| `name` | `String` | **是** | — | 档位短名称（建议 2–6 字，展示在键盘胶囊上）。 |
| `guidance` | `String` | 否 | `"以「<name>」的风格自然得体地回复。"` | 给起草模型的风格指引。 |

### 嵌套对象 `quickRefines[]`

| 字段 | 类型 | 必填 | 默认值 | 说明 |
| --- | --- | --- | --- | --- |
| `id` | `String` | 否 | `"qr_1"`, `"qr_2"` … | 动作 ID。 |
| `label` | `String` | **是** | — | 按钮短文案（建议 2–5 字）。 |
| `instruction` | `String` | 否 | `"按「<label>」的方向微调当前回复，保持口语自然。"` | 微调指令。 |
| `splitIntoTwo` | `Boolean` | 否 | `false` | 设为 `true` 时拆成连续两条极短气泡，支持分条点击上屏。 |

---

## 三、常见防踩坑提示

1. **只导出/导入单个对象**：场景包 JSON 顶层必须是 `{ ... }`，不要包在数组 `[ ... ]` 里。
2. **禁止注释与尾逗号**：标准 JSON 不允许 `//` 注释，也不允许最后一个字段后面多打逗号。
3. **布尔值与整数不加引号**：`"schemaVersion": 1`、`"cautionThreshold": 7`、`"splitIntoTwo": true` 不要写成字符串。
4. **不要把真实客户隐私写进共享包**：`knowledgeSnippets` 只放通用 FAQ、话术原则与合规口径，不要包含真实手机号、微信号、合同金额或 API Key。
5. **如何导入**：在 CueKey 主 App →「档案与场景」→「场景能力包」→「导入 JSON」，支持**直接粘贴 JSON 文本**、**从剪贴板一键导入**或**选择 `.json` 文件**。

---

## 四、一键复制：场景包生成提示词（可粘贴给任意大模型）

把下面整段提示词发给 ChatGPT / Claude / DeepSeek / 豆包等任意大模型，只需替换最后一行括号里的场景描述，就能生成可直接粘贴进 CueKey 的合规 JSON：

```text
请帮我生成一个符合 CueKey v2.3.0 规范（schemaVersion = 1）的场景能力包（ScenarioPack）纯 JSON 文件，要求如下：

1. 严格只输出一个合法 JSON 对象（UTF-8，不要尾逗号，不要注释），可直接粘贴导入 CueKey。
2. 必须包含以下字段：
   - "schemaVersion": 1
   - "id": 简短英文蛇形标识（如 "foreign_trade_followup"）
   - "name": 2~6 字中文场景名
   - "icon": 1 个贴切 Emoji
   - "description": 一句话说明适用场景与核心沟通原则
   - "defaultLanguage": "AUTO" / "ZH" / "ZH_HK" / "ZH_SH" / "EN" 之一
   - "judgeSchema": {
       "intents": [5~6 个该场景高频意图],
       "riskLabel": "4~6 字风险维度名",
       "riskDescription": "0 到 9 分的清晰风险标尺",
       "pacingOptions": [3 个沟通节奏选项],
       "cautionThreshold": 7,
       "cautionHint": "高风险时的简短提醒"
     }
   - "tones": 4~5 个常用策略档位，每项含 id / name(2~5字) / guidance(具体口吻指引)
   - "quickRefines": 4~5 个一键微调按钮，每项含 id / label(2~5字) / instruction / splitIntoTwo(至少 1 个拆两句)
   - "guardrails": 2~3 条行业合规红线与禁止项（严禁捏造未确认数据/价格/承诺）
   - "entityFields": 2~3 个客户档案扩展字段（key / label / hint）
   - "knowledgeSnippets": 3~5 条通用、脱敏的行业 FAQ 或标准口径片段
   - "quickFollowUps": 2~4 条可一键上屏的短促确认/追问句
3. 所有回复指引必须强调口语自然、短平快、去客服腔/去 AI 味、绝不编造未核实的事实。
4. 严禁包含任何真实姓名、手机号、邮箱、公司机密或 API Key。

我需要定制的场景是：【在这里填写你的具体业务/沟通场景，例如：独立站跨境电商售前售后客服 / 二手房经纪人微信跟进】
```

---

## 五、仓库内置垂直样例

可以直接参考或导入仓库 [`community-packs/`](../community-packs/) 下的脱敏样例：

- [`community-packs/foreign-trade-followup.json`](../community-packs/foreign-trade-followup.json) — 外贸跟单（支持英文/自动双语、强调交期与报价边界）
- [`community-packs/customer-care-deescalation.json`](../community-packs/customer-care-deescalation.json) — 客服安抚（强调情绪降温、核实单号与合规赔付边界）
