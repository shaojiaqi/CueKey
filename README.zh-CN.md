<div align="center">

# CueKey · 分寸键盘

**先研判局势，再给出分寸建议 —— 可插拔场景包、端侧离线 OCR、跨语言语音润色、BYOK 隐私可控的 Android AI 输入法**

[![Release](https://img.shields.io/github/v/release/shaojiaqi/CueKey?style=flat-square&color=4f6f44)](https://github.com/shaojiaqi/CueKey/releases/tag/v2.2.2)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%208.0%2B%20(11%2B%20支持一键截屏)-3ddc84?style=flat-square&logo=android&logoColor=white)](#快速上手)
[![Tests](https://img.shields.io/badge/单元测试-91%20全部通过-brightgreen?style=flat-square)](#源码构建指南)

[English](README.md) | **简体中文** | [繁體中文](README.zh-TW.md)

[下载安装包 (v2.2.2)](https://github.com/shaojiaqi/CueKey/releases/tag/v2.2.2) · [核心能力](#核心能力) · [真机实测截图](#真机实测截图) · [快速上手](#快速上手) · [隐私与安全承诺](#隐私与安全承诺)

</div>

---

## 为什么做 CueKey？

市面上大多数「AI 回复键盘」绕不开四个顽疾：
- **只看单句、不懂分寸**：把对方一句话丢给大模型盲目扩写，产出一堆油腻话术或说教长文，看不出潜台词、跨天时间差和关系雷区。
- **强绑闭源会员**：只能按月买固定套餐，无法换模型、无法看清数据流向。
- **过度索权、隐私堪忧**：动辄读取第三方 App 无障碍控件树，或者把整屏聊天截图直接上传中转服务器。
- **语音与跨语言体验割裂**：语音键小到按不准、误触静音也白烧额度；用外语或粤语回复时，生怕 AI 帮自己写了句语气不对的话却看不懂。

**CueKey（分寸键盘）** 以第一性原理从零打造独立 Android `InputMethodService`：
- **先研判、后起草**：先输出结构化局势研判（意图、0–9 风险分、雷区提示、节奏建议、跨天时间换算），再生成 2–3 条短平快、反 AI 味的自然候选。
- **零侵入、永不自动发送**：微信、飞书、钉钉、Telegram、WhatsApp、Tinder、ChatGPT、Claude 或任意 Android 输入框开箱即用，严格只调用标准 `commitText()` 上屏，发不发永远由你决定。
- **BYOK（自有密钥直连）**：无任何自建中转服务器，手机端直接连你自己的 OpenAI 兼容接口（如硅基流动、DeepSeek、OpenAI、自建 vLLM）。

---

## 核心能力

### 1. 先研判后起草 + 跨天时间感知 + 防捏造硬约束
- **Stage 1 研判层**：固定用你的界面母语输出结构化结论（意图与置信度、0–9 风险分与高风险预警、一句话潜台词、雷区与节奏建议）；从聊天中提取的新事实**绝不静默写入**，仅在你手动勾选「确认写入」后才补充进对象档案。
- **Stage 2 起草层**：结合本地加密的 **「我的档案」**（真实情况、表达习惯、禁用词，默认开启「严禁编造未写明事实」防捏造硬约束）生成 2–3 条自然真人短句；支持 5 分钟 TTL 研判缓存（「换一批」复用研判省时省额度）与主/备文本模型 `429/5xx/超时` 自动降级。
- **真实时间锚点与跨天换算**：OCR 完整保留聊天时间戳（如 `昨天 23:40`、`00:14`），全链路注入设备当前日期/星期/时段，昨晚对方说「明天一早去医院」，今早回复时会自动换算成「今天」，告别时空错乱。

### 2. 可插拔 `ScenarioPack` 生态（AI 时代的细胞词库）
- 内置 6 大高频场景包：`💘 恋爱社交`、`💼 职场沟通`、`☕ 日常朋友`、`🥗 营养师咨询`、`⚖️ 律师合规`、`🤖 AI 提问助手`。
- 研判维度、行业红线、策略档位胶囊、单手微调按钮（支持「拆成两句」分段上屏）与本地 FAQ 知识片段全部数据驱动；支持一键复制自定义与单个 JSON 导入/导出。

### 3. 249ms 端侧离线中文 OCR + 可选克制一键内存截屏
- **内置离线 ML Kit 中文识别**（`com.google.mlkit:text-recognition-chinese:16.0.1`）：不依赖 Google Play、断网也能本地秒出（Pixel 8 温启动实测 **249ms**），纯文字聊天截图**零视觉 Token、图片不出设备**。
- **确定性布局解析与自动认人**：自动剔除状态栏、输入栏、微信顶栏未读角标（`268`、`99+`）及忘收键盘时扫到的键盘自身文字；结合左右几何坐标与气泡色调区分 `[对方]` / `[我]`，自动识别顶栏联系人切换本地档案，切 App 或切对象自动清空上轮上下文防串台。
- **可选一键内存截屏（Android 11+）**：默认零无障碍权限，读相册最新截图（针对国产 ROM 做统一毫秒时间戳排序与超 60 秒旧图提醒）。若需极致流畅体验，可在引导页按需开启 `ScreenCaptureAccessibilityService`（严格声明 `canRetrieveWindowContent="false"`、`canTakeScreenshot="true"`）：点「一键截屏」自动 **收起键盘 → 内存静默截屏（0 写相册、0 落盘）→ 弹回离线 OCR 研判**。
- **按需云端 VL 兜底**：遇到纯图片或表情包（有效文字 `< 12` 字）时，一键点「用 VL 看图」直接复用同一帧内存截图走多模态模型（如 `Qwen/Qwen3-VL-30B-A3B-Instruct`）。

### 4. 跨语言母语助手 + 黄金拇指大语音区 + 端侧静音过滤
- **母语意译 + 外语候选附母语回译校验**：自动识别对方语言并在研判卡顶部用你的母语给出 **「原意」意译**；候选自动跟随对方语种（或手动切换 `自动 / 中 / 粤 / EN`），当回复语言与界面母语不同时，每条候选下方自动附浅灰母语回译供核对分寸。**点击候选严格只上屏目标外语正文，绝不混入回译。**
- **黄金拇指大语音区**：待机态采用紧凑 `56dp` 2×2 快捷卡 + 占满底部黄金拇指区的 **超大「按住说话」主面板**（整合 `[直出 | 润色]` 切换、实时音量 dB/条形反馈与上滑取消）；切到研判结果态或「问 AI」态时自动收拢为顺手的 `50dp` 语音条。
- **三引擎语音识别自由切换（v2.2.0 · 真正 0 Token 全离线）**：
  1. **云端 ASR**（默认）：OpenAI 兼容 `/v1/audio/transcriptions`（支持 `SenseVoiceSmall` 与 `Qwen3-ASR-1.7B`，可选轻度去口癖）。
  2. **系统端侧离线语音**：Android 12+ 原生 `SpeechRecognizer.createOnDeviceSpeechRecognizer`（0 体积、0 Token），并实时检测当前设备支持状态。
  3. **本地 Sherpa-ONNX SenseVoice（按需下载、全机型通用）**：APK 保持轻巧（仅 60 MB，绝不内置百兆权重），需要时一键下载量化 `SenseVoice int8` 模型（约 155 MB，复用 GitHub 加速前缀）至私有目录并支持一键删除释放空间；**Pixel 8 实测热推理仅 89ms**，全离线支持中/英/粤语自动识别与标点、零 Token 消耗。
- **语音直出与润色**：`[直出]` 模式下松手即上屏（支持一键撤销）；`[润色]` 模式下直接说母语想法，一键润色成地道目标外语并附母语回译。
- **端侧 20ms PCM 本地静音过滤（VAD Guard）**：录音结束先在本地计算峰值振幅、整体 RMS 与 20ms 有效语音帧，拦截真正的纯静音、极微弱底噪与误触点击，**零 ASR/LLM 额度浪费**并显式提示原因（含 `peak` 诊断值，绝不静默失败）。

### 5. Material You 昼夜主题、三语界面与键盘内「问 AI」
- **Material 3 昼夜自适应 + Android 12+ Material You 动态取色**：支持 `跟随系统 / 浅色 / 深色` 与 `Material You 动态取色 / 石墨青灰 / 暖纸米灰` 三套配色，主 App 与键盘实时同步。
- **原生三语界面**：完整支持 **简体中文**、**香港粤语（`zh-rHK`）** 与 **English**，主 App 收敛为清晰 4-Tab（`首页` / `档案与场景` / `模型与语音` / `外观与系统`）。
- **键盘内「问 AI」多轮对话**：顶栏一键切换 `回消息 | 问AI`，支持读输入框、语音、剪贴板或截屏直接向 AI 提问；回答仅展示在键盘面板内绝不发给对方，满意后一键追加填入、替换输入框或复制。
- **GitHub Releases 应用内自动检查更新（v2.1.0）**：启动时后台 6 小时节流静默检查（仅在有新版本时在首页显示轻提示横幅，绝不强弹），或在「外观与系统」页一键检查更新；流式下载到私有 `cacheDir/updates/`，自动校验 APK 魔数（`PK\x03\x04`）并通过 `FileProvider` 一键唤起系统覆盖安装，支持可选自定义下载加速前缀。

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
[多源输入与语音引擎]
  ├── 待机紧凑 2×2 卡：一键截屏 / 读剪贴板(+追加) / 体检草稿 / 破冰续聊
  │     └── 默认：端侧 ML Kit 离线中文 OCR (249ms) -> ChatScreenshotLayoutParser（自动认人 + 分我/对方）
  │     └── 兜底：按需云端 VL（复用单槽内存截图，相册 0 新增）
  ├── 黄金拇指「按住说话」（待机大面板 / 结果态 50dp 语音条）
  │     └── 16kHz 单声道 PCM -> 端侧 20ms VAD 静音过滤（0 额度拦截）-> /v1/audio/transcriptions
  │     └── [直出] 直接上屏（可撤销） | [润色] 说母语想法 -> 目标语言候选 + 母语回译校验
  └── 问 AI 多轮面板（输入框 / 语音 / 剪贴板 / 截屏 -> 追加填入 / 替换 / 复制）
          │
          ▼
[Stage 1 · 研判层]（界面母语输出 + 5 分钟 TTL 缓存 + 主备模型自动降级）
  ├── 轨道 A（默认）：OpenAI 兼容接口严格 JSON 局势研判
  └── 轨道 B（可选）：原生 Jev /v1/systemone 概率判断（异常自动回退轨道 A）
          │
          ├──▶ [轻记忆确认] 发现对象新事实 -> 仅在用户手动勾选「确认写入」后更新档案
          ▼
[Stage 2 · 起草层]
  ScenarioPack（红线 + 本地 FAQ）+ 我的档案（真实事实 + 防捏造硬约束）
  + 当前对象档案 + 真实时间锚点 + 目标回复语言（自动 / 中 / 粤 / EN）
          │
          ▼
[安全上屏] 严格只执行 commitText(candidate.text)（绝不混入回译、绝不自动发送）
```

---

## 快速上手

1. **下载安装**：前往 [GitHub Releases](https://github.com/shaojiaqi/CueKey/releases/tag/v2.2.2) 下载 `CueKey-v2.2.2.apk` 并安装（支持 Android 8.0+，推荐 Android 11+ 以使用可选一键内存截屏）。后续版本可直接在 **「外观与系统 → 检查更新」** 中一键升级。
2. **配置自有 API Key（BYOK）**：
   - 打开 **CueKey 分寸键盘** → **「模型与语音」** 页 → 一键填入 **硅基流动预设**（或填写任意 OpenAI 兼容 Base URL，如 `https://api.siliconflow.cn/v1`）。
   - 推荐硅基流动模型组合：
     - 主文本模型：`deepseek-ai/DeepSeek-V4.1-Flash`
     - 备用文本模型：`Qwen/Qwen3-30B-A3B-Instruct-2507`
     - 视觉模型（按需 VL）：`Qwen/Qwen3-VL-30B-A3B-Instruct`
     - 语音识别模型（ASR）：`FunAudioLLM/SenseVoiceSmall` 或 `Qwen/Qwen3-ASR-1.7B`
   - 填入你的 API Key → **保存配置** → **测试连接**。
3. **启用输入法与权限**：
   - 在 **「首页」** 依次完成 **1. 启用 CueKey 分寸键盘** 与 **2. 切换当前输入法**。
   - 授予 **麦克风权限**（用于按住说话与语音润色）和 **相册权限**（未开无障碍时读取最新截图）。
   - *（可选）* 在系统无障碍中开启 **CueKey 一键内存截屏**，获得自动收键盘 + 零相册写入的一键截屏研判体验。
4. **即刻试玩**：直接点击首页自带的 **即时体验沙盒** 输入框，零风险体验读截图、读剪贴板、跨语言回译与按住说话。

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
编译产物位于 `app/build/outputs/apk/debug/app-debug.apk`（约 50 MB，内含离线 ML Kit 中文 OCR 模型与多 ABI 原生库，确保无 Google 服务也能本地毫秒识别）。

### 通过 ADB 安装与授权
```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant com.cuekey.keyboard android.permission.READ_MEDIA_IMAGES
adb shell pm grant com.cuekey.keyboard android.permission.RECORD_AUDIO
adb shell ime enable com.cuekey.keyboard/.ime.AiReplyInputMethodService
adb shell ime set com.cuekey.keyboard/.ime.AiReplyInputMethodService
```

---

## 隐私与安全承诺

- **无中转服务器**：全部模型推理与语音转写请求均从你的手机直连自有配置的端点，项目不设任何云端中转或遥测统计。
- **硬件级本地加密**：API Key 与「我的档案」个人事实均通过 Android Keystore（`AES256-GCM`）驱动的 `EncryptedSharedPreferences` 加密保存。
- **克制的最小权限边界**：可选无障碍服务严格锁定 `canRetrieveWindowContent="false"` + `canTakeScreenshot="true"`，**无法读取任何第三方 App 界面控件树、不写入系统相册、不落盘、不自动点击、永不自动发送**。
- **无密钥本地备份**：导出的 `cuekey-backup.json` 默认严格剥离全部 API Key，换机迁移对象档案与场景包零密钥泄露风险。

---

## Open-Core 开源与商业化边界

CueKey 的 Android 客户端、`InputMethodService` 核心架构、先研判后起草管线、端侧离线 OCR 解析器、本地 VAD 静音过滤及 `ScenarioPack` JSON 开放格式均以 **MIT 协议完全开源**，用户使用自有 API Key（BYOK）永久免费且功能完整。

未来若推出托管中转、垂直行业场景包商店或端到端加密多端同步等云端增值服务，将严格作为可选扩展存在，绝不阉割或锁死本地 BYOK 开源能力。

---

## 致谢与免责声明

- 本项目基于 [MIT License](LICENSE) 开源 — Copyright © 2026 Jiaqi Shao。
- 详见 [NOTICE](NOTICE)：交互范式受 [jev-chat/jev-chat-jarvis](https://github.com/jev-chat/jev-chat-jarvis) 与 [jev-chat/jev-chat-jarvis-simple](https://github.com/jev-chat/jev-chat-jarvis-simple)（MIT License）中「零第三方侵入、`InputMethodService` + 剪贴板 + `commitText`」极简思路启发；端侧离线中文 OCR 由 Google ML Kit 驱动。
- **免责声明**：AI 生成的局势研判、回复建议及垂直场景包输出（含营养师、律师合规包）仅供辅助参考，不构成专业医疗、法律或财务意见；任何消息发送前请由使用者自行核对并承担相应责任。

---

## 联系反馈与赞赏支持

如果你有功能建议、Bug 反馈，或想支持 CueKey 持续开源打磨，欢迎微信扫码联系作者或请喝杯咖啡：

| 微信联系作者（欢迎反馈建议） | 微信赞赏码（感谢支持开源） |
| :---: | :---: |
| <img src="docs/assets/wechat_contact_qr.jpg" alt="微信个人二维码" width="220" /> | <img src="docs/assets/wechat_sponsor_qr.jpg" alt="微信赞赏码" width="220" /> |
| 微信扫码添加作者交流反馈 | 微信扫码请作者喝杯咖啡 |
