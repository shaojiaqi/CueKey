# AI 研判键盘（Android）

独立构建的 Android Kotlin AI 聊天辅助输入法（`InputMethodService`），坚持 **「先研判局势、后生成建议」** 的双阶段管线，支持剪贴板多轮上下文、草稿风险体检、最新截图视觉解析、破冰续聊与对象档案管理。

- **零无障碍权限、零录屏权限、零 App 适配**：基于标准 `InputMethodService` + 剪贴板 / `MediaStore` + `InputConnection.commitText`，通吃微信、Telegram、飞书、小红书等任意聊天软件。
- **永不自动发送**：点击任意候选回复仅调用 `commitText` 填入输入框，发送权始终由用户掌控。
- **全局「我的档案」与防捏造硬约束**：支持本地加密记录个人真实情况与禁用词，默认开启「严禁编造未写明事实」，杜绝 AI 替用户虚构经历、日程、城市或宠物。
- **自有 API Key 加密存储**：默认内置硅基流动（SiliconFlow）预设并兼容任意 OpenAI 接口，密钥通过 Android Keystore + `EncryptedSharedPreferences` 本地加密保存。

---

## 核心架构

```text
[多源上下文输入]
  ├── 读剪贴板（保留最近 3–5 条多轮历史，可手动清空）
  ├── 读最新截图（MediaStore 最新截图 -> 压缩 Base64 -> Qwen3-VL 多模态还原对话）
  ├── 体检草稿（getTextBeforeCursor / getTextAfterCursor 读取当前输入框）
  └── 破冰续聊（结合对象档案生成低压力开场白）
          │
          ▼
[阶段 1 · 研判层 Judge]  (进程内 5 分钟 TTL 缓存，换一批/切档位直接复用)
  ├── 轨道 A（默认）：OpenAI 兼容 LLM 严格 JSON 研判（默认 deepseek-ai/DeepSeek-V4.1-Flash）
  │     输出：intent（6选1）、confidence、subtext、risk（0–9）、riskReason、pacing、recommendedTones
  └── 轨道 B（可选）：原生 Jev /v1/systemone 概率判断（启用且配置完整时生效，异常自动回退轨道 A）
          │
          ▼
[阶段 2 · 起草层 Draft]
  注入：全局我的档案（事实记忆 + 禁用词 + 防捏造硬约束）+ 研判结论 + 当前对象档案 + 6 档克制策略风格 + 反 AI 味约束 + 换一批避重列表
  输出：2–3 条短平快真人微信口语候选（清洗格式、按适配度降序展示）
          │
          ▼
[安全写入] -> InputConnection.commitText(...)（绝不自动发送）
```

### 6 档克制策略风格（键盘内单手横滑，自动高亮研判推荐档位）
`自然接话` · `轻松幽默` · `情绪承接` · `温和推进` · `留白拉扯` · `礼貌收尾`（可在主 App「风格」页自定义编辑或恢复默认）。

---

## 真机实测截图（Google Pixel 8）

| 引导与权限就绪 | 对象档案管理 | 场景 1：剪贴板研判与推荐档位 |
| :---: | :---: | :---: |
| ![引导页](docs/screenshots/01_guide.png) | ![对象档案](docs/screenshots/06_personas.png) | ![剪贴板研判](docs/screenshots/02_scene1_clipboard_judge.png) |

| 场景 1：`commitText` 填入 + 缓存复用换一批 | 场景 2：草稿体检（高风险预警 + 润色） | 场景 3：读最新截图（Qwen3-VL 视觉研判） |
| :---: | :---: | :---: |
| ![填入与换一批](docs/screenshots/03_scene1_commit_and_refresh.png) | ![草稿体检](docs/screenshots/04_scene2_draft_check.png) | ![截图识图研判](docs/screenshots/05_scene3_screenshot_vision.png) |

| 我的档案（个人事实记忆 + 防捏造开关） | 防捏造真机实测（未写明宠物自然留白反问） |
| :---: | :---: |
| ![我的档案](docs/screenshots/07_self_profile.png) | ![防捏造实测](docs/screenshots/08_no_fabrication_verify.png) |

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
产物路径：`app/build/outputs/apk/debug/app-debug.apk`

### 安装到真机并启用输入法
```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant com.aireply.keyboard android.permission.READ_MEDIA_IMAGES
adb shell ime enable com.aireply.keyboard/.ime.AiReplyInputMethodService
adb shell ime set com.aireply.keyboard/.ime.AiReplyInputMethodService
```

---

## 硅基流动（SiliconFlow）配置指南

1. 打开 App 进入底部 **「模型」** 页，点击 **「硅基流动预设」**，自动填入：
   - **Base URL**：`https://api.siliconflow.cn/v1`
   - **文本模型（研判 + 起草）**：`deepseek-ai/DeepSeek-V4.1-Flash`
   - **多模态视觉模型（读最新截图）**：`Qwen/Qwen3-VL-30B-A3B-Instruct`
   - **扩展参数**：开启 `enable_thinking: false`（防止思考模型耗尽 token，若其他兼容端点不支持该参数会自动回退重试）
2. 粘贴你自己的硅基流动 API Key，点击 **「保存配置」** 与 **「测试连接」**。
3. 如需启用 **轨道 B（Jev `systemone` 判断层）**，可在「模型」页下方开启开关并填写端点、模型与密钥。
4. 进入 **「引导」** 页完成启用输入法、切换键盘与授予相册权限，随后在 **「沙盒」** 页直接试测全流程。

---

## 隐私与安全声明

- **最小权限原则**：应用仅申请 `INTERNET`（请求用户配置的模型接口）与 `READ_MEDIA_IMAGES` / `READ_EXTERNAL_STORAGE`（仅在用户主动点击「读最新截图」时读取最新一张截图）；**不申请**无障碍服务、悬浮窗或屏幕录制权限。
- **主动触发，不做后台监听**：输入法不会在后台记录用户的按键历史或剪贴板内容，仅在点击功能按钮时读取当次上下文。
- **本地加密直连**：API Key 与「我的档案（个人事实记忆 / 表达习惯）」均使用 Android Keystore AES256-GCM 驱动的 `EncryptedSharedPreferences` 加密保存，不落盘日志、不进 Git；请求直接发往用户配置的模型端点，不经过任何第三方中转服务器；且源码、日志与截图均不包含任何明文密钥。

---

## 致谢

本项目为独立实现的 Android Kotlin 应用，产品形态中「基于标准 `InputMethodService` + 剪贴板 + `commitText`、零无障碍与零 App 适配」的极简输入法思路受到了开源项目 [jev-chat/jev-chat-jarvis-simple](https://github.com/jev-chat/jev-chat-jarvis-simple)（MIT License）的启发，特此致谢。
