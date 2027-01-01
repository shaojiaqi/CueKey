<div align="center">

# CueKey · 分寸键盘

**先读懂语境，再给克制、不带模板味回复的标准 Android 输入法 —— 端侧离线 OCR、跨语种语音润色、自备密钥隐私可控**

[![Release](https://img.shields.io/github/v/release/shaojiaqi/CueKey?style=flat-square&color=4f6f44)](https://github.com/shaojiaqi/CueKey/releases/latest)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%208.0%2B%20(11%2B%20支持一键截屏)-3ddc84?style=flat-square&logo=android&logoColor=white)](#快速上手)
[![Tests](https://img.shields.io/badge/单元测试-174%20全部通过-brightgreen?style=flat-square)](#源码构建指南)

[English](README.md) | **简体中文** | [繁體中文](README.zh-TW.md)

[下载安装包 (v2.6.0)](https://github.com/shaojiaqi/CueKey/releases/latest) · [5 分钟上手指南](https://jiaqi.chat/cuekey/guide/) · [场景包 JSON 规范](docs/SCENARIO_PACK_SPEC.md) · [产品介绍页](https://jiaqi.chat/cuekey/) · [中文技术手册](https://confluence.jiaqi.chat/pages/viewpage.action?pageId=161153045) · [适用场景](#典型适用场景) · [能力分级](#能力按轻重缓急分级) · [真机实测截图](#真机实测截图) · [快速上手](#快速上手) · [隐私与安全承诺](#隐私与安全承诺)

iOS 用户可直接加入 **[TestFlight 公开测试](https://testflight.apple.com/join/AKhtmvSK)**（上限 200 人，开源仓库见 [shaojiaqi/CueKey-iOS](https://github.com/shaojiaqi/CueKey-iOS)）

</div>

---

## 它是什么，以及它不是什么

**它是什么**：CueKey（分寸键盘）是一个「**先读懂语境，再给克制、不带模板味回复**」的标准 Android `InputMethodService` 输入法。它在微信、飞书、WhatsApp、Telegram、钉钉或任意 Android 输入框中零侵入运行，严格通过标准 `commitText()` 上屏，绝不自动发送。

**它不是什么**：CueKey **不是**用来替代 Gboard / 搜狗手打几百字长文的 26 键常规打字键盘，而是聊天软件里专门处理**语境研判、跨语种润色、离线语音速记与随手问 AI** 的随身输入助理。需要大段手打文字时，点底栏一键 **「切键盘」** 即可立刻切回常规输入法。

---

## 典型适用场景

1. **工作与专业回复**：切到 `💼 职场沟通`、`🥗 营养师咨询` 或 `⚖️ 律师合规` 场景包，结合行业红线与本地常见问答（FAQ）直给结论、边界与排期，去掉客服腔和客套废话。
2. **跨语种与方言沟通**：点击键盘顶栏语言角标弹出紧凑 **5 选 1 菜单**（`自动 / 中 / 粤 / 沪 / EN`），锁定 **`EN`**、**`粤`** 或 **`沪`**（地道上海话），按住大语音键切到 **`[润色]`** 直接说普通话，即可生成地道目标语候选并附浅灰母语回译核对（点候选只上屏正文）。
3. **群聊或敏感关系拿捏分寸**：先看 0–9 风险分、潜台词与雷区提示再决定怎么接；群聊需要艾特人时，**长按底栏「`@符`」一键打出 `@`** 唤起群成员选人弹窗，选好候选由你自己确认点发送。
4. **纯离线 / 省额度语音速记**：在「模型与语音」中切到 **本地离线语音（Sherpa-ONNX）**，按需下载 **SenseVoice 通用包**（普通话/英/粤，Pixel 8 热解码 89 ms）或 **WenetSpeech-Wu 沪语包**（上海话/吴语，~111 MB），全离线 0 Token 速记。

---

## 能力按轻重缓急分级

### P0 · 核心主线（每天都在用）
- **v2.6.0 汽车中控台「首屏 3 实体键」瘦身、可折叠二级工具栏、盲审 6 项加固与 GitHub Actions CI**：
  - **首屏 3 实体键极简聚焦（`DashboardDeclutterPolicy`）**：默认键盘首屏仅保留最高频的 3 项确定性主操作——**（1）一键读屏/自动研判**、**（2）按住说话语音输入**、**（3）点击候选直接上屏**；防串台告警、已绑定社交/场景应用切换胶囊及未建档对象 `+建档` 提示仍按需零阻断浮现。
  - **可折叠二级工具栏（工具抽屉）**：将低频与进阶控制（场景/对象切换、目标语言 5 选 1 菜单、`[直出 | 润色]` 切换、共创/微调工具、云端 VL 兜底开关、读剪贴板/体检草稿/破冰续聊、隐私清场等）收纳进默认折叠的二级抽屉，并在非默认模式生效时点亮状态徽标提醒。
  - **独立盲审 6 项状态机与布局加固**：纯数字键盘自动收起工具抽屉并隐藏入口按钮；错误/旧截图遮罩生效时精准隐藏共创与微调入口；展开场景/对象浮层、目标语言菜单或共创栏前自动收起工具抽屉杜绝叠层挤压；目标语言列表外包 `ScrollView` 防紧凑高度截断；补齐 `DashboardDeclutterPolicyTest` 纯 Kotlin 状态机与 XML 结构单测。
  - **GitHub Actions CI（`android-ci`）**：每次向 `main` / `develop` 提交与提 PR 自动运行全量单元测试、Debug APK 编译及确定性明文密钥防泄露扫描。
- **v2.5.0 旗舰分寸打磨：镜像刻度尺、分寸温标、半拍冷静舱与底层安全提速**：
  - **镜像刻度尺（`ConversationMirrorAnalyzer`）**：`<1 ms` 纯端侧分析对方近 1–5 条消息（中英词长单位归一化 + 融合 Stage 1 风险/意图），自动校准回复字数上限（如 `镜像尺度 · 谨慎试探 ≤24字`），严格做到「对方进半步，我方绝不扑三步」。
  - **分寸温标 & 硬件加密半拍冷静舱（`TactRiskGaugeView` + `CoolDownHoldStore`）**：研判卡顶部新增 `3dp` 动画风险色阶条；高翻车风险（`risk >= 6`）或自然收尾轮次支持一键「先存 10 分钟，暂不发」，经 Android Keystore 硬件加密暂存草稿并清空输入框，冷静期内提前取回需二次确认防冲动（无痕输入框自动禁止落盘）。
  - **Stage 2.5 确定性质量门控 + 24/24 对抗性多 IM 离线 OCR**：正则防捏造硬约束、双语法自定义禁用词强拦截、语义撞车去重；多 IM 离线 OCR 通过 24/24 对抗基准（微信红包/转账/通话/撤回重编辑、Tinder、WhatsApp、小红书、IG），并改用 `4 KB` 单行复用缓冲消除整帧堆分配。
  - **Material 3 旗舰视觉、冷启动提速 33% 与全链路安全并发加固**：`ViewStub` 懒加载 Tab + 写穿单例缓存 + 后台 Keystore 预热，Pixel 8 冷启动从 `755 ms` 降至 `~503 ms`；120Hz `dt` 归一化声纹波形与分级触感、统一密码框零绕过与 Android 13+ `EXTRA_IS_SENSITIVE` 敏感剪贴板拦截、`Dispatchers.IO` 引用计数原生引擎安全释放、以及 APK 签名证书指纹 + 版本号防降级校验。
- **先研判、再起草（语境准确 + 不跑偏）**：
  - **249 ms 本地离线 OCR + 无障碍一键内存截屏与 Android 13+ 受限设置引导（v2.4.0）**：内置 Google ML Kit 中文离线 OCR（Pixel 8 温启动实测 249 ms，纯文字聊天截图零视觉 Token、不出设备）；Android 11+ 可在 **「外观与系统」** 或 **「首页」** 主动开启极克制的无障碍一键内存截屏（基于原生 `AccessibilityService.takeScreenshot()`，默认关闭、`canRetrieveWindowContent="false"`、`canTakeScreenshot="true"`），点击「读截图 / 一键截屏」自动收起键盘避开遮挡并内存直传 OCR / 研判（0 写相册、绕开旧截图过期提醒），关闭或未开启时平滑回退相册读图（继续受 v2.3.2 三档旧截图阈值保护）；针对 Android 13+ 侧载安装常见「受限设置」灰色拦截，内置一步跳转「应用信息（`⋮ → 允许受限设置`）」与「系统无障碍设置」的分步引导弹窗及返回自动检测；遇到纯图片/表情包可按需点「用 VL 看图」复用同一帧内存截图。
  - **深色模式多行气泡与引用条准确归属**：结合 RGB/饱和度气泡底色采样（覆盖微信浅/深绿 `#95EC69`/`#49BF88`/`#3EB575`/`#2AAE67`/`#286446`、蓝气泡与深灰对方气泡）、同气泡短末行垂直邻接继承、右对齐深灰引用条归并（折叠为 `（引用：...）`）以及独立语音时长气泡隔离。
  - **繁体书面普通话、粤语与上海话准确区分**：Stage 1 研判明确将繁体字书写的普通话/国语（如「這樣、給我、嗎、解釋」）归类为 `ZH_CN` 并隐藏冗余「原意：」条，准确区分粤语口语（`ZH_HK`）与上海话/吴语口语（`ZH_SH`），`自动` 模式下识别到对方说沪语自动跟回地道上海话。
  - **换人自动解绑防串台、旧截图三档阻断与「可不回」分寸提示（v2.3.2）**：离线 OCR 识别到顶部标题栏昵称换人且未建档时，自动解绑回「通用（不绑对象）」模式、突出 `+建档` 引导，并双重阻断把新人信息写脏到旧档案；相册读图改为三档新鲜度护栏（`<= 3 分钟` 无告警、`3–15 分钟` 状态栏轻提醒、`> 15 分钟` 在解码/OCR/LLM 前默认阻断并提供「仍要读取旧图」二次确认卡）；当局势为「随口客套 + 适度留白降温」且对方末句已属自然收尾时，研判卡补充「本轮也可直接不回，留白结束」提示并完整保留候选供按需选用。
  - **5 分钟研判缓存 / 主备容灾 / 实时时钟锚点**：「换一批」复用研判省时省额度；主/备文本模型遇 `429/5xx/超时` 自动切换；OCR 保留聊天时间戳并注入设备当前日期/时段，跨天时间词准确换算。
- **可导入导出场景包（`schemaVersion = 1`）、连续多轮微调与已确认记忆**：
  - 内置 6 套数据驱动场景包，首次开箱默认即落到 **`☕ 日常朋友·通用`**（`☕ 日常朋友·通用`、`💘 恋爱社交`、`💼 职场沟通`、`🥗 营养师咨询`、`⚖️ 律师合规`、`🤖 AI 提问助手`）；支持非核心字段安全缺省容错、直白中文报错、直接粘贴 JSON 文本 / 剪贴板 / `.json` 文件导入，附完整规范文档 [`docs/SCENARIO_PACK_SPEC.md`](docs/SCENARIO_PACK_SPEC.md)（含大模型一键生成提示词）与 [`community-packs/`](community-packs/) 脱敏垂直样例（外贸跟单、客服安抚）。
  - **连续多轮微调 + `↩ 上一版` 本地瞬时回退**：点击任意候选卡上的「微调」即锁定该卡为基准，累积最近 5 轮修改要求防模型失忆，「提要求改」支持连续多轮追改不退出，微调态下「换一批」保留既有微调要求，且提供最多 8 版 **`↩ 上一版`** 0 延迟本地快照回退。
  - 本地加密 **「我的档案」** 默认开启防捏造硬约束；对话中识别出的对象新事实**绝不静默写入**，仅在你勾选「确认写入」后更新。
- **黄金拇指大语音区、两层无键盘语音纠错 + 跨语种强锁定**：
  - 待机态由紧凑 `56dp` 2×2 快捷卡 + 底部大面积「按住说话」主面板组成（结果态/问 AI 态收敛为 `50dp` 语音条），支持 `[直出 | 润色]` 切换、实时音量反馈与上滑取消。
  - **两层无键盘语音纠错**：第一层支持本地 `< 1 ms` 确定性「个人常用词 & 易错替换表」（如 `CueKey, Odoo, Orca`、`分词=分寸`、`库key=CueKey`），全三引擎直出 0 延迟通吃并随无密钥本地备份同步；第二层在 `[直出]` 上屏后于提示条右侧临时浮出 **「纠错字」** 轻胶囊，点击直连快模型（不走研判）严格只修错别字与标点、不改原句语气，并支持底栏「撤销」一键恢复原句。
  - 顶栏目标语言 **5 选 1 快捷菜单（`自动 / 中 / 粤 / 沪 / EN`）** 带强约束与在途竞态保护：锁定 `中` 时严禁混入粤语/沪语词与繁体字；锁定 `沪` 时输出地道日常上海话并默认附浅灰母语回译（上屏只提交上海话正文）；在途 OCR/VL/润色期间切换语言会立刻取消旧任务并按新配置重算。
  - **端侧 20 ms PCM 静音拦截（VAD Guard）**：本地过滤纯静音、极弱底噪与误触点击，零 ASR/LLM 额度浪费并给出明确提示。

### P1 · 高频顺手能力
- **三引擎语音 + 双端侧离线语音包按需下载（轻巧 58.9 MB APK）**：
  1. **云端 ASR**（默认）：OpenAI 兼容 `/v1/audio/transcriptions`（`SenseVoiceSmall` 或 `Qwen/Qwen3-ASR-1.7B`，如需云端识别上海话推荐填 `Qwen/Qwen3-ASR-1.7B`）。
  2. **系统端侧离线语音**：Android 12+ 原生离线语音（0 体积、0 Token）。
  3. **本地离线语音（Sherpa-ONNX）**：双模型独立按需下载到应用私有目录（绝不撑大 58.9 MB APK），均支持 GitHub 加速前缀、Material 3 实时 MB/% 进度条、取消下载与一键释放空间：
     - **SenseVoice 通用离线包（~155 MB）**：普通话 / 英文 / 粤语 + 自动标点，Pixel 8 热解码 89 ms。
     - **WenetSpeech-Wu 沪语离线包（~111 MB）**：专为上海话 / 吴语优化的端侧离线模型（`OfflineWenetCtcModelConfig`）。
- **随处「问 AI」多轮面板**：顶栏一键切换 `回消息 | 问AI`，在任意 App 里读输入框、语音、剪贴板或截屏发问；回答只留在键盘面板内，确认后再追加填入、替换或复制。
- **极简数字输入 + 底栏 `@符` 快捷条（零新增底栏常驻键）**：检测到纯数字 / 电话 / 数字密码框（`TYPE_CLASS_NUMBER` / `TYPE_CLASS_PHONE`）时自动切出紧凑 4×4 数字输入面板（`0–9`、`.`、`:`、`-`、`+`、`⌫`、`完成`），切回常规文本框自动恢复；常规输入时也可点底栏 **`@符`** 在折叠条内一键切换 `123` / `@符`（长按 `@符` 直接上屏 `@`，均不覆盖候选撤销缓冲），旁边常驻一键 **「切键盘」**。

### P2 · 底层信任背书、轻量诊断与系统体验
- **自备密钥（BYOK）零中转 + 纯本地诊断与用量**：无任何自建中转服务器或第三方 SDK，请求由手机直连你配置的 OpenAI 兼容接口；API Key 与「我的档案」经 Android Keystore（`AES256-GCM`）驱动的 `EncryptedSharedPreferences` 本地加密，导出备份默认剥离全部密钥。「外观与系统 → 诊断与用量」内置纯本地 40 条元数据环形缓冲（零聊天正文落盘，支持手动开启 15 分钟自动关闭的仅内存排障模式）与 **「一键复制脱敏诊断报告」**（自动掩码密钥、鉴权与内网地址）。
- **应用内直连 GitHub Releases 更新**：首页 6 小时节流静默检查（或在「外观与系统」手动检查），流式下载至私有 `cacheDir/updates/`，校验 APK 魔数（`PK\x03\x04`）并通过 `FileProvider` 覆盖安装，支持可选自定义下载镜像前缀。
- **Material You 深浅色与三语界面**：Material 3 昼夜自适应 + Android 12+ 动态取色（`跟随系统 / 浅色 / 深色`，`动态取色 / 石墨青灰 / 暖纸米灰`），完整支持 **简体中文**、**香港粤语（`zh-rHK`）** 与 **English**，键盘高度支持 32%–62% 实时调节。

---

## 真机实测截图

以下截图均在 **Google Pixel 8** 上使用脱敏沙盒数据实拍（零真实私人对话、零密钥泄露）：

| 浅色 Material You 主页（4-Tab 收敛 + 即时沙盒） | 深色待机态（紧凑 2×2 卡 + 黄金拇指大语音区 + 静音保护） |
| :---: | :---: |
| ![浅色 Material You 主页](docs/screenshots/25_v20_home_light_material_you.png) | ![深色待机态大语音区](docs/screenshots/29_v201_big_voice_idle_dark.png) |

| 深色跨语言实测（英文 → 中文意译 + 英文候选 + 浅灰中文回译） | 香港粤语界面（`外觀與系統` + 粵語待機鍵盤） |
| :---: | :---: |
| ![深色跨语言回译](docs/screenshots/27_v20_ime_dark_crosslingual.png) | ![香港粤语界面](docs/screenshots/28_v20_cantonese_ui.png) |

| 可插拔 `ScenarioPack`（营养师红旗提醒 + 手动确认记忆） | 键盘内「问 AI」多轮对话（回答绝不发给对方） |
| :---: | :---: |
| ![营养师场景包](docs/screenshots/11_nutritionist_pack_judge.png) | ![问 AI 多轮对话](docs/screenshots/15_v14_ask_ai_chat.png) |

---

## 系统架构

```text
[Foreground App Guard] onStartInputView(packageName) -> 防串台清空上轮队列 & 自动匹配场景包
          │
[多源输入、三引擎语音与快捷符号条]
  ├── 待机紧凑 2×2 卡：一键截屏 / 读剪贴板(+追加) / 体检草稿 / 破冰续聊
  │     └── 默认：端侧 ML Kit 离线中文 OCR (249 ms) -> BubbleToneClassifier + ChatScreenshotLayoutParser
  │     └── 兜底：按需云端 VL（复用单槽内存截图，相册 0 新增）
  ├── 黄金拇指「按住说话」（待机大面板 / 结果态 50dp 语音条）
  │     └── 16kHz 单声道 PCM -> 20 ms VAD 静音过滤 -> 云端 ASR / 系统离线 / 本地 Sherpa-ONNX（SenseVoice & WenetSpeech-Wu）
  │     └── [直出] 直接上屏（可撤销） | [润色] 说母语想法 -> 目标语言候选 + 母语回译校验
  ├── 可折叠 @符 快捷条（单击展开 / 长按直出 @）& 一键「切键盘」
  └── 问 AI 多轮面板（输入框 / 语音 / 剪贴板 / 截屏 -> 追加填入 / 替换 / 复制）
          │
          ▼
[Stage 1 · 研判层]（界面母语输出 + ZH_CN / ZH_HK / ZH_SH / EN 识别 + 5 分钟 TTL 缓存 + 主备降级）
  ├── 轨道 A（默认）：OpenAI 兼容接口严格 JSON 局势研判
  └── 轨道 B（可选）：原生 Jev /v1/systemone 概率判断（异常自动回退轨道 A）
          │
          ├──▶ [已确认记忆] 发现对象新事实 -> 仅在用户手动勾选「确认写入」后更新档案
          ▼
[Stage 2 · 起草层]
  目标语言 5 选 1 强约束（自动 / 中 / 粤 / 沪 / EN）+ TargetLanguageSwitchCoordinator 竞态保护
  + ScenarioPack（红线 + 本地 FAQ）+ 我的档案（防捏造）+ 对象档案 + 真实时间锚点
          │
          ▼
[安全上屏] 严格只执行 commitText(candidate.text)（绝不混入回译、绝不自动发送）
```

---

## 快速上手

> 想看图文精排版一步步配通？直接阅读 **[5 分钟上手指南](https://jiaqi.chat/cuekey/guide/)**；更多介绍与完整技术细节可查阅 [产品介绍页](https://jiaqi.chat/cuekey/) 与 [中文技术手册](https://confluence.jiaqi.chat/pages/viewpage.action?pageId=161153045)。

1. **下载安装**：前往 [GitHub Releases](https://github.com/shaojiaqi/CueKey/releases/latest) 下载最新 `CueKey-v2.6.0.apk`（约 `57 MB`）并安装（支持 Android 8.0+，推荐 Android 11+ 以使用可选无障碍一键内存截屏）。后续版本可直接在 **「外观与系统 → 检查更新」** 中一键升级。
2. **配置自有 API Key（BYOK）**：
   - 打开 **CueKey 分寸键盘** → **「模型与语音」** 页 → 一键填入 **硅基流动预设**（或填写任意 OpenAI 兼容 Base URL，如 `https://api.siliconflow.cn/v1`）。
   - 推荐硅基流动模型组合：
     - 主文本模型：`deepseek-ai/DeepSeek-V4.1-Flash`
     - 备用文本模型：`Qwen/Qwen3-30B-A3B-Instruct-2507`
     - 视觉模型（按需 VL）：`Qwen/Qwen3-VL-30B-A3B-Instruct`
     - 语音识别模型（ASR）：`FunAudioLLM/SenseVoiceSmall` 或 `Qwen/Qwen3-ASR-1.7B`（云端识别上海话推荐后者）
   - 填入你的 API Key → **保存配置** → **测试连接**。
   - *（可选）* 在「语音识别引擎」中切换为 **本地离线语音**，按需下载 **SenseVoice 通用包（~155 MB）** 或 **WenetSpeech-Wu 沪语包（~111 MB）**，开启 0 Token 离线语音速记。
3. **启用输入法与权限**：
   - 在 **「首页」** 依次完成 **1. 启用 CueKey 分寸键盘** 与 **2. 切换当前输入法**。
   - 授予 **麦克风权限**（按住说话与语音润色）和 **相册权限**（未开无障碍时读取最新截图）。
   - *（可选，默认关闭）* 如需无感一键截屏，在 **「外观与系统 → 无障碍一键截屏」** 或首页快捷引导中按分步指引开启 **CueKey 一键内存截屏**（Android 13+ 侧载安装包若遇到灰色「受限设置」，可按内置引导先一键跳「应用信息」点右上角 `⋮ → 允许受限设置`，再开启无障碍，返回即自动刷新生效）；不开启或随时关闭均平滑回退相册读图。
4. **即刻试玩**：直接点击首页自带的 **即时体验沙盒** 输入框，体验读截图、读剪贴板、跨语言回译、`@符` 快捷条与按住说话。

---

## 源码构建指南

### 环境要求
- **JDK 17**（推荐 Eclipse Temurin 17）
- **Android SDK**：`platforms;android-35`、`build-tools;35.0.0`
- 在仓库根目录新建 `local.properties`（已被 `.gitignore` 忽略）：
  ```properties
  sdk.dir=/你的/Android/sdk/路径
  ```

### 运行单测与编译 Debug APK
```sh
./gradlew testDebugUnitTest assembleDebug
```
运行 **174 项全部通过的单元测试**（含 `DashboardDeclutterPolicy` 状态机与布局断言、24/24 对抗性多 IM OCR 基准、跨端黄金夹具差异测试与 2×100 属性测试；另有 6 项需配置 `SILICONFLOW_API_KEY` 的实时联调测试默认跳过，总计 180 项），编译产物位于 `app/build/outputs/apk/debug/app-debug.apk`（约 58.9 MB，内含离线 ML Kit 中文 OCR 模型与 Sherpa-ONNX 推理库，SenseVoice ~155 MB 与 WenetSpeech-Wu ~111 MB 权重均按需下载、不内置进安装包）。同时接入 GitHub Actions（`android-ci`）自动执行单测、构建与确定性密钥防泄露扫描。

### 通过 ADB 安装与授权
```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant com.cuekey.keyboard android.permission.READ_MEDIA_IMAGES
adb shell pm grant com.cuekey.keyboard android.permission.RECORD_AUDIO
adb shell ime enable com.cuekey.keyboard/.ime.AiReplyInputMethodService
adb shell ime set com.cuekey.keyboard/.ime.AiReplyInputMethodService
```

### 运行声明式端到端测试（Maestro）
安装 [Maestro CLI](https://maestro.mobile.dev/) 并连接 Android 真机/模拟器后（自动识别 ADB 设备，也可用 `ANDROID_SERIAL` 指定），一键运行 `.maestro/` 全套非破坏性 E2E 用例（四 Tab 遍历、三引擎语音切换、外观/更新/微信二维码弹窗、本地沙盒 IME 呼出冒烟）：
```sh
./scripts/maestro_qa.sh
```
测试汇总、HTML 报告与截图默认输出至已忽略的 `app/build/maestro-qa/` 目录。

---

## 隐私与安全承诺

- **无中转服务器**：全部模型推理与语音转写请求均从你的手机直连自有配置的端点，项目不设任何云端中转或遥测统计。
- **硬件级本地加密**：API Key 与「我的档案」个人事实均通过 Android Keystore（`AES256-GCM`）驱动的 `EncryptedSharedPreferences` 加密保存。
- **克制的最小权限边界**：可选无障碍一键截屏服务**默认保持关闭**，仅在用户主动开启并手动点击键盘「读截图 / 一键截屏」瞬间通过 Android 11+ `AccessibilityService.takeScreenshot()` 截取当前画面一次（仅内存直传，**不写入系统相册、不落盘**），并严格锁定 `canRetrieveWindowContent="false"` + `canTakeScreenshot="true"`，**绝不读取任何第三方 App 界面控件树、不后台常驻监听、不自动上传、不自动点击、永不自动发送**。
- **无密钥本地备份**：导出的 `cuekey-backup.json` 默认严格剥离全部 API Key，换机迁移对象档案与场景包零密钥泄露风险。

---

## Open-Core 开源与商业化边界

CueKey 的 Android 客户端、`InputMethodService` 核心架构、先研判后起草管线、端侧离线 OCR 解析器、本地 VAD 静音过滤及 `ScenarioPack` JSON 开放格式均以 **MIT 协议完全开源**，用户使用自有 API Key（BYOK）永久免费且功能完整。

未来若推出托管中转、垂直行业场景包商店或端到端加密多端同步等云端增值服务，将严格作为可选扩展存在，绝不阉割或锁死本地 BYOK 开源能力。

---

## 致谢与免责声明

- 本项目基于 [MIT License](LICENSE) 开源 — Copyright © 2026 Jiaqi Shao。
- 详见 [NOTICE](NOTICE)：交互范式受 [jev-chat/jev-chat-jarvis](https://github.com/jev-chat/jev-chat-jarvis) 与 [jev-chat/jev-chat-jarvis-simple](https://github.com/jev-chat/jev-chat-jarvis-simple)（MIT License）中「零第三方侵入、`InputMethodService` + 剪贴板 + `commitText`」极简思路启发；端侧离线中文 OCR 由 Google ML Kit 驱动，可选离线语音推理基于 `k2-fsa/sherpa-onnx`。
- **免责声明**：AI 生成的局势研判、回复建议及垂直场景包输出（含营养师、律师合规包）仅供辅助参考，不构成专业医疗、法律或财务意见；任何消息发送前请由使用者自行核对并承担相应责任。

---

## 联系反馈与赞赏支持

如果你有功能建议、Bug 反馈，或想支持 CueKey 持续开源打磨，欢迎微信扫码联系作者或请喝杯咖啡：

| 微信联系作者（欢迎反馈建议） | 微信赞赏码（感谢支持开源） |
| :---: | :---: |
| <img src="docs/assets/wechat_contact_qr.jpg" alt="微信个人二维码" width="220" /> | <img src="docs/assets/wechat_sponsor_qr.jpg" alt="微信赞赏码" width="220" /> |
| 微信扫码添加作者交流反馈 | 微信扫码请作者喝杯咖啡 |
