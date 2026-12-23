# AI 研判键盘（Android）

独立构建的 Android Kotlin AI 聊天辅助输入法（`InputMethodService`），采用 **「场景能力包（ScenarioPack）+ 可选无障碍一键内存截屏 + 端侧离线 OCR 优先 + 全局事实防捏造 + 先研判后起草 + 键盘内自由问 AI」** 的双栖架构，现已完整实现 **V1.0 → V1.6.0** 全路线图并在 Google Pixel 8 完成端到端真机实测。

- **默认零无障碍 / 零录屏权限，并支持可选无障碍「一键内存截屏」（V1.6.0）**：
  - 默认基于标准 `InputMethodService` + 剪贴板 / `MediaStore` + `InputConnection.commitText`，通吃微信、飞书、钉钉、Telegram、ChatGPT、Claude、DeepSeek、Orca 等任意 App。
  - **可选无障碍一键截屏（`ScreenCaptureAccessibilityService`）**：严格限定 `canTakeScreenshot="true"`、`canRetrieveWindowContent="false"`，**严禁读取任何第三方 App 控件树、严禁自动点击或发送**；开启后点键盘「一键截屏」自动完成 **收起键盘 → 内存静默截屏（不写相册、不落盘）→ 弹回键盘离线 OCR 研判**，且单槽内存缓存可供「用 VL 看图」直接复用，清屏/切对象立即回收销毁；未开启时无缝回退相册读图。
- **端侧离线中文 OCR + 微信顶栏认人加固 + 防串台 + 键盘高度调节（V1.5.0 – V1.5.1）**：
  - 内置 Google ML Kit 离线中文识别（`com.google.mlkit:text-recognition-chinese:16.0.1`，断网/无 Google Play 也能本地秒出；Pixel 8 实测冷启动 ~590ms、温启动 ~249ms，纯文字截图**零视觉 Token、图片不出设备**）。
  - 纯 Kotlin 确定性布局解析（`ChatScreenshotLayoutParser`）：自动过滤状态栏、底部输入栏、居中时间戳、系统提示与**微信顶栏未读角标（如 `268`/`99+`）**；若忘收键盘直接截屏则自动裁剪忽略本键盘自身文字；结合气泡左右几何坐标与气泡背景像素色调辅助判定 `[对方]` / `[我]` / `[对方·昵称]`（兼容群聊与单字短消息）。
  - **顶栏自动认人 & 防串台自动清队列**：提取顶栏联系人自动切换对应对象档案（未建档提供 `+建档` 防乱切）；手动切对象、OCR 自动切新对象或前台宿主 App 变化时自动清空上轮 `+追加` 队列与残留上下文；支持国产 ROM 统一毫秒时间戳排序（`max(DATE_TAKEN, DATE_ADDED*1000, DATE_MODIFIED*1000)`）与超 60 秒旧截图显式提醒。
  - **键盘高度实时调节 + 一键「收起」**：支持 32%–62% 屏高比例调节（紧凑 38% / 标准 46% / 舒展 56% + 滑块，含备份兼容），内部可滚动且底部微编辑栏始终固定可见；顶栏提供「收起」一键隐去键盘露出完整聊天记录。
  - **双引擎与智能兜底**：模型页可选「离线 OCR 优先（快且免费）」或「始终使用云端 VL」；纯图/表情包（有效字数 `< 12`）自动提示或一键点 `用 VL 看图` / 长按 `一键截屏` 按需调用 `Qwen3-VL` 看画面。
- **「和 AI 对话」双栖能力（V1.4）**：
  - **形态 A · `🤖 AI 提问助手`（`ai_prompt` 场景包）**：把零散口语一键整理为「背景 + 目标 + 约束 + 输出格式」结构化 Prompt，内置 6 档提示词策略、5 个专属微调按钮，以及仅在该包激活时展示的 5 条一键上屏「快捷追问条」。
  - **形态 B · 键盘内「问 AI」多轮模式（Anywhere AI Chat）**：顶栏一键切换 `回消息 ↔ 问 AI`，支持 `读输入框问`、`🎤 语音问`、`读剪贴板问`、`读截图问` 四种无嵌套冲突输入，回答仅展示在面板内绝不发给对方，并支持「追加填入」「替换输入框」「复制」与滑动窗口多轮追问。
- **永不自动发送**：点击候选（或两段式短消息分段上屏）仅调用 `commitText` 填入输入框，支持「撤销上屏」与「一键隐私清屏」，发送权始终由用户掌控。
- **可插拔场景能力包（AI 版细胞词库）**：内置 6 个场景包（`💘 恋爱社交`、`💼 职场沟通`、`☕ 日常朋友`、`🥗 营养师咨询`、`⚖️ 律师合规`、`🤖 AI 提问助手`），研判维度、风险红线、策略胶囊、微调按钮与本地 FAQ 全部数据驱动；支持复制自定义与单个 JSON 导入/导出。
- **全局「我的档案」与防捏造硬约束**：本地加密记录个人事实记忆与禁用词，默认开启「严禁编造未写明事实」，既不虚构肯定事实也不擅自替用户下否定结论。
- **生产级稳健性与数据迁移**：支持主/备文本模型自动降级（429/5xx/超时无缝切换）、友好中文报错、前台 App 自动防串台、用户确认式聊天新事实沉淀，以及严格剥离全部 API Key 的本地全量备份与恢复。

---

## 核心架构（V1.1 – V1.5）

```text
[前台 App 感知防串台] onStartInputView(info.packageName) -> 自动匹配/记忆该 App 场景包
          │
[多源上下文 & 人机共编入口]
  ├── 读剪贴板 / +追加剪贴板（拼接 2–5 条连发短消息）
  ├── 读截图（MediaStore 最新截图 -> 默认端侧 ML Kit 离线中文 OCR + 几何/底色分 [对方]/[我] + 顶栏自动认人切档；纯图或点「用 VL 看图」按需回退 Qwen3-VL）
  ├── 体检草稿（getTextBeforeCursor / getTextAfterCursor 读取当前输入框）
  ├── 帮我写（关键词扩写为自然口语） / 破冰续聊
  └── 共编微调：场景专属微调胶囊（含「拆成两句」）/ 🎤 语音提要求 / 零符号「提要求改」
          │
          ▼
[阶段 1 · 研判层 Judge]  (分阶段先出卡 + 5 分钟 TTL 缓存 + 支持「停止」中断)
  ├── 轨道 A（默认）：OpenAI 兼容 LLM 严格 JSON 研判（主备模型 429/5xx/超时自动降级）
  │     数据驱动输出：场景意图、置信度、潜台词、风险分/高危暂缓提示、节奏、推荐档位、待确认新事实
  └── 轨道 B（可选）：原生 Jev /v1/systemone 概率判断（失败自动回退轨道 A）
          │
          ├──▶ [轻记忆闭环] 发现对象新信息 -> 仅在用户勾选「确认写入」后追加至当前对象档案
          ▼
[阶段 2 · 起草层 Draft]
  分层注入：ScenarioPack（红线 + 本地 FAQ 匹配）+ 全局 SelfProfile（事实记忆 + 禁用词 + 防捏造硬约束）
          + 当前对象档案 + 研判结论 + 选定策略档位 + 回复语言（自动/中/英）
  输出：2–3 条反 AI 味短平快候选（支持两段式短消息分段点击上屏）
          │
          ▼
[安全写入与微编辑] -> commitText / 撤销上屏 / 退格 / 清空 / 一键隐私清屏
```

---

## 真机实测截图（Google Pixel 8）

### V1.0 核心链路：引导、剪贴板研判、草稿体检、截图识图与防捏造
| 引导与权限就绪 | 对象档案管理 | 场景 1：剪贴板研判与推荐档位 |
| :---: | :---: | :---: |
| ![引导页](docs/screenshots/01_guide.png) | ![对象档案](docs/screenshots/06_personas.png) | ![剪贴板研判](docs/screenshots/02_scene1_clipboard_judge.png) |

| 场景 1：`commitText` + 缓存复用换一批 | 场景 2：草稿体检（高风险预警 + 润色） | 场景 3：读最新截图（Qwen3-VL 视觉研判） |
| :---: | :---: | :---: |
| ![填入与换一批](docs/screenshots/03_scene1_commit_and_refresh.png) | ![草稿体检](docs/screenshots/04_scene2_draft_check.png) | ![截图识图研判](docs/screenshots/05_scene3_screenshot_vision.png) |

| 我的档案（事实记忆 + 防捏造开关） | 防捏造真机实测（未写明宠物留白反问） |
| :---: | :---: |
| ![我的档案](docs/screenshots/07_self_profile.png) | ![防捏造实测](docs/screenshots/08_no_fabrication_verify.png) |

### V1.1 – V1.3 升级验收：场景能力包生态、人机共编、轻记忆与无密钥备份
| 场景能力包管理（5 大内置包 + FAQ + JSON 导入导出） | 本地全量备份与恢复（默认剥离全部 API Key） |
| :---: | :---: |
| ![场景能力包](docs/screenshots/10_scenario_packs_json.png) | ![本地备份与恢复](docs/screenshots/09_guide_local_backup.png) |

| 营养师垂直包（健康红旗预警 + 新事实勾选沉淀） | 共编「拆成两句」两段式分段上屏 + 本地 FAQ 命中 | 一键隐私清屏 + 切换律师合规包（动态红线/微调） |
| :---: | :---: | :---: |
| ![营养师研判与轻记忆](docs/screenshots/11_nutritionist_pack_judge.png) | ![两段式分段上屏](docs/screenshots/12_coedit_split_two.png) | ![清屏与律师合规包](docs/screenshots/13_lawyer_pack_and_clear.png) |

### V1.4 双栖验收：AI 提问助手（形态 A）与键盘内「问 AI」多轮对话（形态 B）
| 形态 A：`🤖 AI 提问助手`（结构化 Prompt 上屏 + 快捷追问条） | 形态 B：`问 AI` 读输入框发问（回答仅在面板内） | 形态 B：`问 AI` 多轮读截图追问 + 一键替换输入框 |
| :---: | :---: | :---: |
| ![AI 提问助手](docs/screenshots/14_v14_ai_prompt_pack.png) | ![问 AI 多轮对话](docs/screenshots/15_v14_ask_ai_chat.png) | ![问 AI 截图追问与替换上屏](docs/screenshots/16_v14_ask_ai_multiturn_replace.png) |

### V1.5.0 – V1.6.0 端侧离线 OCR、键盘高度调节与一键内存截屏验收
| 离线 ML Kit 中文 OCR（249ms · 自动切换「林晚」档案 · 零视觉 Token） | 点击「用 VL 看图」一键兜底走 `Qwen3-VL` 看画面 |
| :---: | :---: |
| ![离线 OCR 与自动认人切档](docs/screenshots/17_v15_offline_ocr_auto_contact.png) | ![按需 VL 看图兜底](docs/screenshots/18_v15_vl_fallback.png) |

| V1.5.1 键盘高度：紧凑 38%（底栏固定不裁切 + 顶栏「收起」） | V1.5.1 键盘高度：舒展 56%（宽敞可读区 + 底栏固定可见） |
| :---: | :---: |
| ![紧凑 38% 高度](docs/screenshots/19_v151_height_compact_38.png) | ![舒展 56% 高度](docs/screenshots/20_v151_height_spacious_56.png) |

| V1.6.0 一键内存截屏（自动收键盘→内存截屏 0 写相册→弹回离线 OCR） | V1.6.0 点击「用 VL 看图」直接复用同一张内存截屏 |
| :---: | :---: |
| ![一键内存截屏 OCR](docs/screenshots/21_v160_one_tap_inmemory_ocr.png) | ![VL 复用内存截屏](docs/screenshots/22_v160_vl_reuse_inmemory.png) |

---

## 环境要求与构建方法

### 前置依赖
- **JDK 17**（如 Eclipse Temurin 17）
- **Android SDK**：`platforms;android-35`、`build-tools;35.0.0`
- 在项目根目录配置 `local.properties`（已被 `.gitignore` 忽略）：
  ```properties
  sdk.dir=/Users/<your-user>/Library/Android/sdk
  ```

### 运行单元测试与构建 Debug APK
```sh
./gradlew testDebugUnitTest assembleDebug
```
产物路径：`app/build/outputs/apk/debug/app-debug.apk`（V1.5.0 因内置 ML Kit 离线中文 OCR 模型与多架构原生库，Debug APK 体积约为 50 MB，相比 V1.4.0 的 7.8 MB 增加约 42 MB，换取断网/全 ROM 毫秒级离线 OCR 与零视觉 Token 成本）。

### 安装到真机并启用输入法
```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant com.aireply.keyboard android.permission.READ_MEDIA_IMAGES
adb shell pm grant com.aireply.keyboard android.permission.RECORD_AUDIO
adb shell ime enable com.aireply.keyboard/.ime.AiReplyInputMethodService
adb shell ime set com.aireply.keyboard/.ime.AiReplyInputMethodService
```

---

## 硅基流动（SiliconFlow）配置指南

1. 打开 App 进入 **「模型」** 页，点击 **「硅基流动预设」**，自动填入：
   - **Base URL**：`https://api.siliconflow.cn/v1`
   - **主文本模型**：`deepseek-ai/DeepSeek-V4.1-Flash`
   - **备用文本模型（429/5xx/超时自动降级）**：`Qwen/Qwen3-30B-A3B-Instruct-2507`（可按需改为 `zai-org/GLM-5.3-Flash`）
   - **多模态视觉模型**：`Qwen/Qwen3-VL-30B-A3B-Instruct`
   - **截图识别引擎**：默认 **`离线 OCR 优先（快且免费）`**，可按需切换为 **`始终使用云端 VL`**
   - **回复语言**：支持 `自动跟随 / 中文 / 英文`；附带 `enable_thinking: false` 防止思考模型耗尽 token。
2. 粘贴自有 API Key，点击 **「保存配置」** 与 **「测试连接」**；如需启用 **轨道 B（Jev `systemone`）** 可在同页下方开启。
3. 在 **「档案」** 页配置「我的档案（全局事实与防捏造）」及对象档案；在 **「风格」** 页切换/自定义场景包、编辑本地 FAQ 或导入导出 JSON。

---

## 隐私与安全声明

- **最小权限原则**：仅申请 `INTERNET`（直连用户配置端点）、`READ_MEDIA_IMAGES`（仅未开一键截屏且点「读截图」时读取最新截图）与 `RECORD_AUDIO`（仅点「语音改」时调用系统语音识别）；可选无障碍服务（`ScreenCaptureAccessibilityService`）严格限定 `canRetrieveWindowContent="false"` 与 `canTakeScreenshot="true"`，仅在主动点「一键截屏」瞬间内存截屏，绝不读取第三方界面控件树、绝不写入相册、绝不自动点击或发送。
- **主动触发，一键清屏**：不做后台按键记录或剪贴板监听，键盘顶栏提供「清屏」一键抹除当次上下文、研判与候选。
- **本地加密与无密钥迁移**：API Key 与「我的档案」均通过 Android Keystore AES256-GCM 驱动的 `EncryptedSharedPreferences` 加密存储；全量本地备份 JSON 默认严格剥离全部 API Key，源码、日志与截图均零明文密钥泄露。

---

## 致谢

本项目为独立实现的 Android Kotlin 应用，产品形态中「基于标准 `InputMethodService` + 剪贴板 + `commitText`、零无障碍与零 App 适配」的极简输入法思路受到了开源项目 [jev-chat/jev-chat-jarvis-simple](https://github.com/jev-chat/jev-chat-jarvis-simple)（MIT License）的启发，特此致谢。
