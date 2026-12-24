# CueKey · 分寸键盘

**Judge First, Draft Second — A Privacy-First, Scenario-Pluggable Android AI Keyboard (`InputMethodService`)**

**CueKey（分寸键盘）** 是一款独立构建的 Android Kotlin AI 辅助输入法，V2.0.0 以第一性原理全面重构：**三层状态机键盘**（`Idle` 2×2 大动作卡 / `Result` 研判与候选 + 按需微调抽屉 / `AskAI`）、**Material 3 昼夜自适应 + Android 12+ Material You 动态取色**、**三语界面（简体中文 / 香港粤语 / English）**、**跨语言母语意译 + 外语候选附母语回译校验 + 母语语音直润成目标外语**，配合 **249ms 端侧离线中文 OCR**、**可选无障碍一键内存截屏** 与 **BYOK（自有密钥直连）隐私可控**。

> Works across **WeChat, Feishu/Lark, DingTalk, Telegram, Tinder, ChatGPT, Claude, DeepSeek, Orca**, and any Android text field — with zero third-party app injection and **never auto-sending** a single message.

---

## Why CueKey / 核心设计理念

1. **先研判、后起草（Judge-First Pipeline）**
   - 拒绝「盲目生成油腻话术」。先由 **Stage 1 研判层** 输出结构化 JSON（场景意图、置信度、一句话潜台词、0–9 风险分与雷区提示、节奏建议、推荐策略档位、待用户勾选确认的新事实），再用 **Stage 2 起草层** 生成 2–3 条短平快、反 AI 味的真人自然口语候选；支持 5 分钟 TTL 研判缓存、「换一批」复用研判、高风险「暂缓/礼貌结束」提醒与随时「停止」。
2. **可插拔场景能力包（`ScenarioPack` · AI 版细胞词库）**
   - 内置 6 大场景包：`💘 恋爱社交`、`💼 职场沟通`、`☕ 日常朋友`、`🥗 营养师咨询`、`⚖️ 律师合规`、`🤖 AI 提问助手`。
   - 研判维度、风险红线、策略胶囊、单手微调按钮与本地 FAQ 知识片段全部数据驱动；支持复制自定义与单个 JSON 导入/导出。
3. **249ms 端侧离线中文 OCR + 自动认人切档 + 按需 VL 兜底**
   - 内置离线 Google ML Kit 中文识别（`com.google.mlkit:text-recognition-chinese:16.0.1`，断网/无 Google Play 也能本地秒出；Pixel 8 实测冷启动 ~590ms、温启动 **249ms**），纯文字聊天截图**零视觉 Token、图片不出设备**。
   - 纯 Kotlin 确定性布局解析（`ChatScreenshotLayoutParser`）：精准过滤状态栏、底部输入栏、居中时间戳、系统提示、**微信顶栏未读角标（`268` / `99+`）**，忘收键盘时自动裁剪键盘区域；结合左右几何坐标与气泡背景像素色调区分 `[对方]` / `[我]` / `[对方·群成员]`，自动识别顶栏联系人并切换本地对象档案。
   - 遇到纯图/表情包（有效字数 `< 12`）或需要看画面细节时，可一键点 **「用 VL 看图」** 按需调用云端多模态模型（如 `Qwen/Qwen3-VL-30B-A3B-Instruct`）。
4. **可选无障碍「一键内存截屏」（零相册写入、零控件树读取）**
   - 默认零无障碍权限，读相册最新截图（支持国产 ROM 统一毫秒时间戳排序与超 60 秒旧图提醒，以及键盘顶栏「收起」快捷隐去键盘）。
   - 如需更极致的一键体验，可在引导页按需开启克制的 `ScreenCaptureAccessibilityService`（严格声明 `canTakeScreenshot="true"`、`canRetrieveWindowContent="false"`）：点 **「一键截屏」** 自动完成 **收起键盘 → 内存静默截屏（不写入系统相册、不落盘）→ 弹回键盘离线 OCR 研判**，且单槽内存缓存可供「用 VL 看图」直接复用，清屏/切对象立即回收释放。
5. **和 AI 对话双栖能力（回消息 ↔ 问 AI）**
   - **形态 A · `🤖 AI 提问助手`**：把零散口语/语音整理成结构化 Prompt，并附带 5 条一键上屏「快捷追问条」。
   - **形态 B · 键盘内「问 AI」多轮对话（Anywhere AI Chat）**：在任意 App 内直接向 AI 发问（`读输入框问`、`🎤 语音问`、`读剪贴板问`、`一键截屏问`），回答仅展示在键盘面板绝不发给对方，满意后一键「追加填入」「替换输入框」或「复制」。
6. **V2.0.0 第一性原理状态机 UI × Material You 昼夜主题 × 三语本地化 × 跨语言母语助手**
   - **三层状态机键盘与黄金拇指大语音区（V2.0.1 优化）**：`Idle` 态采用紧凑精致的 2×2 快捷卡（`56dp` 零空框）+ 占据黄金拇指区的**超大「按住说话」主面板**（整合 `[直出 | 润色]` 切换、大号麦克风图标与实时音量 dB/条形反馈），进入 `Result` 研判态或 `问 AI` 态时自动收拢为顺手的 `50dp` 语音条；顶栏合并为单一 `[场景 · 对象 ▾]` 选择器与 `[目标语]` 徽章；内置 **端侧 PCM 本地静音过滤（`VoiceActivityDetector`）**，全静音或微弱底噪录音在端侧直接拦截（零 ASR/LLM 额度消耗）。主 App 采用标准 Material 3 4-Tab（`首页` / `档案与场景` / `模型与语音` / `外观与系统`）。
   - **Material You 昼夜自适应与三语界面**：支持 `跟随系统 / 浅色 / 深色` 昼夜主题与 `Material You 动态取色 / 石墨青灰 / 暖纸米灰` 三套配色，键盘与主 App 均用语义化主题色实时同步；原生支持 **简体中文 / 香港粤语（`zh-rHK`）/ English** 三语界面。
   - **跨语言沟通全链路**：自动识别对方消息语种并用你的界面母语给出 **「原意」意译** 与全部研判结论；候选自动跟随对方语言（支持手动切 `自动 / 普 / 粤 / EN`），当回复语种与母语不同时自动在候选下方附浅灰母语回译校验，**点击候选严格只上屏目标外语正文，绝不混入回译**；底部语音栏支持 **`[直出 | 润色]`** 切换——说母语（如普通话）按住说话，润色模式直接转成地道目标语言（如英语/港式粤语）并附母语回译！
7. **全局「我的档案」防捏造硬约束、跨天时间感知与跨机型纯语音输入（V1.6.2 – V1.7.0）**
   - **真实时间锚点与跨天换算（V1.6.2）**：OCR 按原顺序保留聊天时间戳（`[时间: 昨天 23:40]` / `[时间: 00:14]`），全链路注入设备当前日期/星期/时段，自动把昨晚消息里的「明天」换算为今早的「今天」，保持当前时段语境一致，并将待确认新事实换算为绝对日期。
   - **跨机型纯语音直出（V1.7.0）**：内置 16kHz 单声道内存 WAV 录音器 + OpenAI 兼容 `/v1/audio/transcriptions` 云端 ASR（支持 `FunAudioLLM/SenseVoiceSmall` 与 `Qwen/Qwen3-ASR-1.7B`，默认开启「轻度去口癖」），无需依赖 Google 语音服务；底部新增「🎤 按住说话（纯语音直出）」上滑取消、松手秒上屏且可一键「撤销」，并统一升级「语音改」与「语音问」（无密钥时自动降级系统 `SpeechRecognizer`）。
   - **防捏造与防串台**：本地加密保存个人事实记忆与禁用词，默认开启「严禁编造未写明事实」；切对象、OCR 自动切新对象或切换前台宿主 App 时自动清空上轮 `+追加` 队列；**32%–62% 实时键盘高度调节**（紧凑 38% / 标准 46% / 舒展 56% + 滑块，底栏固定不裁切）；主/备文本模型 429/5xx/超时自动降级；无密钥本地全量备份与恢复（导出 `cuekey-backup.json`，100% 向前兼容旧版 `ai-reply-keyboard-backup.json`）。

---

## Architecture / 系统架构

```text
[Foreground App Guard] onStartInputView(packageName) -> 防串台自动清空上轮队列 & 匹配场景包
          │
[Multi-Source Input & Co-Editing]
  ├── 读剪贴板 / +追加剪贴板（2–5 条连发消息拼接）
  ├── 一键截屏（可选无障碍内存截屏，0 写相册）/ 读截图（国产 ROM 统一毫秒排序 + >60s 旧图提醒）
  │     └── 默认端侧 ML Kit 离线中文 OCR (249ms) -> ChatScreenshotLayoutParser（去微信角标/裁键盘/分我与对方/自动认人）
  │     └── 纯图或点击「用 VL 看图」-> 复用内存截屏按需调用 Qwen3-VL
  ├── 体检草稿 / 帮我写（关键词扩写） / 破冰续聊
  └── 人机共编：场景微调胶囊（含「拆成两句」分段上屏）/ 🎤 语音改 / 零符号「提要求改」
          │
          ▼
[Stage 1 · Judge Layer] (分阶段先出研判卡 + 5 分钟 TTL 缓存 + 主备模型自动降级 + 支持「停止」)
  ├── Track A（默认）：OpenAI 兼容 LLM 严格 JSON 研判
  └── Track B（可选）：原生 Jev /v1/systemone 概率判断（异常自动回退 Track A）
          │
          ├──▶ [Light Memory] 发现对象新信息 -> 仅在用户手动勾选「确认写入」后追加至对象档案
          ▼
[Stage 2 · Draft Layer]
  ScenarioPack（红线 + 本地 FAQ）+ 全局 SelfProfile（事实记忆 + 禁用词 + 防捏造硬约束）
  + 当前对象档案 + 研判结论 + 选定策略档位 + 回复语言（自动 / 中 / 英）
          │
          ▼
[Safe Commit & Micro-Edit] commitText（永不自动发送） / 撤销 / 退格 / 清空 / 清屏 / 收起
```

---

## Real-Device Verification (Google Pixel 8) / 真机实测截图

### V2.0.0 Material You DayNight, State-Machine Keyboard, Cross-Lingual Engine & Trilingual UI
| 浅色 Material You 主页（4-Tab 收敛 + 即时沙盒） | V2.0.1 深色待机态（紧凑 2×2 卡 + 黄金拇指大语音区 + 静音保护） |
| :---: | :---: |
| ![浅色 Material You 主页](docs/screenshots/25_v20_home_light_material_you.png) | ![V2.0.1 深色大语音待机态](docs/screenshots/29_v201_big_voice_idle_dark.png) |

| 深色模式跨语言实测（英文→中文意译+地道英文候选+浅灰中文回译） | 香港粤语界面实测（`外觀與系統` + 粵語 Idle 鍵盤） |
| :---: | :---: |
| ![深色跨语言研判与回译校验](docs/screenshots/27_v20_ime_dark_crosslingual.png) | ![香港粤语界面实测](docs/screenshots/28_v20_cantonese_ui.png) |

### Core Pipeline & Anti-Fabrication / 核心研判、草稿体检与防捏造
| 引导与权限就绪 | 对象档案管理 | 剪贴板研判与推荐档位 |
| :---: | :---: | :---: |
| ![引导页](docs/screenshots/01_guide.png) | ![对象档案](docs/screenshots/06_personas.png) | ![剪贴板研判](docs/screenshots/02_scene1_clipboard_judge.png) |

| `commitText` 上屏 + 缓存换一批 | 草稿体检（高风险预警 + 润色） | 我的档案与防捏造实测 |
| :---: | :---: | :---: |
| ![填入与换一批](docs/screenshots/03_scene1_commit_and_refresh.png) | ![草稿体检](docs/screenshots/04_scene2_draft_check.png) | ![防捏造实测](docs/screenshots/08_no_fabrication_verify.png) |

### ScenarioPacks, Co-Editing & Ask AI / 场景包生态、人机共编与「问 AI」
| 营养师垂直包（健康红旗 + 手动确认记忆） | 共编「拆成两句」分段上屏 + 本地 FAQ | 形态 A：`🤖 AI 提问助手` + 快捷追问条 |
| :---: | :---: | :---: |
| ![营养师研判与轻记忆](docs/screenshots/11_nutritionist_pack_judge.png) | ![两段式分段上屏](docs/screenshots/12_coedit_split_two.png) | ![AI 提问助手](docs/screenshots/14_v14_ai_prompt_pack.png) |

| 形态 B：`问 AI` 多轮对话（回答不发给对方） | 形态 B：多轮读截图追问 + 替换输入框 | 本地无密钥全量备份与恢复 |
| :---: | :---: | :---: |
| ![问 AI 多轮对话](docs/screenshots/15_v14_ask_ai_chat.png) | ![问 AI 截图追问与替换上屏](docs/screenshots/16_v14_ask_ai_multiturn_replace.png) | ![本地备份与恢复](docs/screenshots/09_guide_local_backup.png) |

### On-Device Offline OCR, Keyboard Height & One-Tap In-Memory Capture / 离线 OCR、高度调节与一键内存截屏
| 离线 ML Kit 中文 OCR（249ms · 自动认人切档） | 点击「用 VL 看图」按需走 `Qwen3-VL` | 键盘高度：紧凑 38%（底栏固定 + 顶栏收起） |
| :---: | :---: | :---: |
| ![离线 OCR 与自动认人切档](docs/screenshots/17_v15_offline_ocr_auto_contact.png) | ![按需 VL 看图兜底](docs/screenshots/18_v15_vl_fallback.png) | ![紧凑 38% 高度](docs/screenshots/19_v151_height_compact_38.png) |

| 键盘高度：舒展 56%（宽敞可读区） | V1.6.0 一键内存截屏（0 写相册 + 离线 OCR） | V1.6.0「用 VL 看图」直接复用内存截屏 |
| :---: | :---: | :---: |
| ![舒展 56% 高度](docs/screenshots/20_v151_height_spacious_56.png) | ![一键内存截屏 OCR](docs/screenshots/21_v160_one_tap_inmemory_ocr.png) | ![VL 复用内存截屏](docs/screenshots/22_v160_vl_reuse_inmemory.png) |

| V1.7.0 顶栏完整对象名 + 底部「🎤 按住说话」纯语音栏 | V1.7.0 模型页云端 ASR（SenseVoiceSmall / Qwen3-ASR）与去口癖开关 |
| :---: | :---: |
| ![按住说话与顶栏完整显示](docs/screenshots/23_v170_voice_bar_and_full_persona.png) | ![云端 ASR 配置](docs/screenshots/24_v170_asr_model_settings.png) |

---

## Build & Install / 构建与安装

### Prerequisites / 环境要求
- **JDK 17** (e.g. Eclipse Temurin 17)
- **Android SDK**: `platforms;android-35`, `build-tools;35.0.0`
- Create `local.properties` in the repo root (git-ignored):
  ```properties
  sdk.dir=/Users/<your-user>/Library/Android/sdk
  ```

### Run Unit Tests & Build Debug APK / 单测与编译
```sh
./gradlew testDebugUnitTest assembleDebug
```
Output APK: `app/build/outputs/apk/debug/app-debug.apk` (~50 MB due to bundled offline ML Kit Chinese OCR weights & multi-ABI native libraries for zero-network, zero-Play-Services instant recognition).

### Install via ADB / ADB 安装启用
```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant com.cuekey.keyboard android.permission.READ_MEDIA_IMAGES
adb shell pm grant com.cuekey.keyboard android.permission.RECORD_AUDIO
adb shell ime enable com.cuekey.keyboard/.ime.AiReplyInputMethodService
adb shell ime set com.cuekey.keyboard/.ime.AiReplyInputMethodService
```

---

## BYOK Model Configuration / 模型与密钥配置（以硅基流动为例）

1. Open **CueKey · 分寸键盘** → **「模型」** tab → tap **「硅基流动预设」** (or enter any OpenAI-compatible endpoint):
   - **Base URL**: `https://api.siliconflow.cn/v1`
   - **Primary Text Model**: `deepseek-ai/DeepSeek-V4.1-Flash`
   - **Fallback Text Model** (auto failover on 429/5xx/timeout): `Qwen/Qwen3-30B-A3B-Instruct-2507`
   - **Vision Model** (on-demand VL fallback): `Qwen/Qwen3-VL-30B-A3B-Instruct`
   - **ASR Voice Model** (`/v1/audio/transcriptions`): `FunAudioLLM/SenseVoiceSmall` (or `Qwen/Qwen3-ASR-1.7B`, with optional filler-word cleaning)
   - **Screenshot Engine**: defaults to **离线 OCR 优先（快且免费）**; switchable to **始终使用云端 VL**
2. Paste your own API Key → **「保存配置」** → **「测试连接」**.
3. Configure **「我的档案」** (personal facts & anti-fabrication guard) and target personas in **「档案」**, adjust keyboard height (32%–62%) or export/import `cuekey-backup.json` in **「引导」**.

---

## Privacy & Security Pledge / 隐私与安全承诺

- **BYOK Direct Connection**：无中转代理服务器，所有请求仅直连用户自己配置的模型端点；API Key 与「我的档案」均经 Android Keystore AES256-GCM 驱动的 `EncryptedSharedPreferences` 本地加密存储。
- **Minimal & Restrained Permissions**：默认仅申请 `INTERNET`、`READ_MEDIA_IMAGES`（未开一键截屏时按需读图）与 `RECORD_AUDIO`（按需语音改写）；可选无障碍服务严格锁定 `canRetrieveWindowContent="false"` + `canTakeScreenshot="true"`，**绝不读取任何第三方 App 界面控件树、绝不写入相册、绝不后台监听、绝不自动点击或自动发送**。
- **Key-Stripped Backups**：导出的 `cuekey-backup.json` 默认严格剥离全部 API Key，确保迁移与分享零密钥泄露。

---

## License & Acknowledgments / 开源协议与致谢

- Licensed under the [MIT License](LICENSE) — Copyright © 2026 Jiaqi Shao.
- See [NOTICE](NOTICE) for attributions: inspired by the minimal `InputMethodService` + clipboard + `commitText` architecture of [jev-chat/jev-chat-jarvis](https://github.com/jev-chat/jev-chat-jarvis) & [jev-chat/jev-chat-jarvis-simple](https://github.com/jev-chat/jev-chat-jarvis-simple) (MIT License).
