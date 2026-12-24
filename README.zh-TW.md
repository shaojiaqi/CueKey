<div align="center">

# CueKey · 分寸鍵盤

**先睇局勢，再畀有分寸嘅建議 —— 可插拔場景包、端側離線 OCR、跨語言語音潤色、BYOK 私隱可控嘅 Android AI 輸入法**

[![Release](https://img.shields.io/github/v/release/shaojiaqi/CueKey?style=flat-square&color=4f6f44)](https://github.com/shaojiaqi/CueKey/releases/tag/v2.2.0)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%208.0%2B%20(11%2B%20支援一鍵截圖)-3ddc84?style=flat-square&logo=android&logoColor=white)](#快速上手)
[![Tests](https://img.shields.io/badge/單元測試-88%20全數通過-brightgreen?style=flat-square)](#原始碼建置指南)

[English](README.md) | [简体中文](README.zh-CN.md) | **繁體中文**

[下載安裝包 (v2.2.0)](https://github.com/shaojiaqi/CueKey/releases/tag/v2.2.0) · [核心能力](#核心能力) · [實機截圖展示](#實機截圖展示) · [快速上手](#快速上手) · [私隱與安全承諾](#私隱與安全承諾)

</div>

---

## 點解要做 CueKey？

市面上大多數「AI 回覆鍵盤」普遍存在四個痛點：
- **只睇單句、缺乏分寸**：盲目根據單一訊息生成油膩話術或說教長文，忽略潛台詞、跨日時間差同關係界線。
- **強制綁定雲端月費**：無得自選模型、亦睇唔清資料實際送去邊度。
- **過度索取權限、私隱風險高**：動輒讀取第三方 App 無障礙元件樹，或者預設將整張聊天截圖直接上傳中轉伺服器。
- **語音同跨語言體驗割裂**：語音按鈕細到難撳、誤觸靜音白白消耗額度；想用外語或廣東話回覆時，又擔心 AI 寫出語氣失準嘅句子而無從覆核。

**CueKey（分寸鍵盤）** 以第一性原理從零建構獨立 Android `InputMethodService`：
- **先研判、後起草**：先產出結構化局勢分析（意圖、0–9 風險評分、地雷提示、節奏建議、跨日時間換算），再生成 2–3 條簡潔自然、無 AI 味嘅真人回覆候選。
- **零侵入、絕唔自動發送**：適用於 WhatsApp、WeChat、Telegram、LINE、Feishu/Lark、Tinder、ChatGPT、Claude 或任何 Android 輸入框；嚴格只透過標準 `commitText()` 填入文字，發唔發送永遠由你決定。
- **BYOK（自帶 API Key 直連）**：無任何自建中轉伺服器，手機端直接連線至你指定嘅 OpenAI 相容端點（如 SiliconFlow、DeepSeek、OpenAI、自架 vLLM）。

---

## 核心能力

### 1. 先研判後起草 + 跨日時間推理 + 防捏造硬約束
- **Stage 1 研判層**：統一以你嘅介面母語輸出結構化判斷（意圖與信心指數、0–9 風險分數與高風險警示、一句話潛台詞、分寸地雷與節奏建議）；從對話抽取嘅對象新資訊**絕唔會靜默寫入**，只會喺你手動剔選「確認寫入」後先更新至檔案。
- **Stage 2 起草層**：結合本機加密儲存嘅 **「個人檔案（我的檔案）」**（真實背景、表達習慣、禁用詞，預設開啟「嚴禁編造未寫明事實」防捏造硬約束）產出 2–3 條自然短句；支援 5 分鐘 TTL 研判快取（「換一批」重用研判節省時間與額度）及主/備模型 `429/5xx/逾時` 自動容錯切換。
- **真實時間錨點與跨日換算**：OCR 完整保留對話時間戳（如 `昨天 23:40`、`00:14`），全鏈路注入裝置即時日期、星期與時段，昨晚提到嘅「聽朝」喺今朝回覆時自動換算為「今朝」，避免時空錯位。

### 2. 可插拔 `ScenarioPack` 生態（AI 時代嘅細胞詞庫）
- 內建 6 大高頻場景包：`💘 戀愛社交`、`💼 職場溝通`、`☕ 日常朋友`、`🥗 營養師諮詢`、`⚖️ 律師合規`、`🤖 AI 提問助手`。
- 研判維度、風險紅線、策略語氣膠囊、單手微調快捷鍵（含「拆成兩句」分段上屏）與本機 FAQ 知識片段全部資料驅動；支援複製自訂及單一 JSON 匯入／匯出。

### 3. 249ms 端側離線中文 OCR + 可選克制一鍵記憶體截圖
- **內建離線 ML Kit 中文辨識**（`com.google.mlkit:text-recognition-chinese:16.0.1`）：無需 Google Play、離線依然本機秒出（Pixel 8 溫啟動實測 **249ms**），純文字對話截圖**零視覺 Token、圖片唔出裝置**。
- **確定性版面解析與自動認人**：精準過濾狀態列、底部輸入列、WeChat 頂部未讀數字角標（`268`、`99+`）及忘記收起鍵盤時掃到嘅鍵盤文字；透過左右幾何座標與氣泡色調區分 `[對方]` / `[我]`，自動辨識頂欄聯絡人切換本機對象檔案，並於切換 App 或對象時自動清空上輪佇列防止串台。
- **可選一鍵記憶體截圖（Android 11+）**：預設零無障礙權限，讀取相簿最新截圖（支援統一毫秒時間戳排序及逾 60 秒舊圖提醒）。如需極致流暢體驗，可按需啟用 `ScreenCaptureAccessibilityService`（嚴格鎖定 `canRetrieveWindowContent="false"`、`canTakeScreenshot="true"`）：撳「一鍵截圖」自動完成 **收起鍵盤 → 記憶體靜默截圖（0 寫入相簿、0 落碟）→ 彈回鍵盤離線 OCR 研判**。
- **按需雲端 VL 兜底**：遇到純圖片或貼圖表情包（有效字數 `< 12`）時，可一鍵點選「用 VL 睇圖」直接重用同一幀記憶體截圖呼叫多模態模型（如 `Qwen/Qwen3-VL-30B-A3B-Instruct`）。

### 4. 跨語言母語助手 + 黃金拇指大語音區 + 端側靜音過濾
- **母語意譯 + 外語候選附母語回譯覆核**：自動辨識對方語言並於研判卡頂部以母語顯示 **「原意」意譯**；候選自動跟隨對方語言（支援手動切換 `自動 / 普 / 粵 / EN`），當回覆語種與介面母語不同時，每條候選下方自動附上淺灰母語回譯方便核對語氣分寸。**點選候選嚴格只會上屏目標外語正文，絕唔會混入回譯文字。**
- **黃金拇指大語音區**：待機狀態採用緊湊 `56dp` 2×2 快捷卡 + 佔據下方黃金拇指區嘅 **特大「按住講嘢」主面板**（整合 `[直出 | 潤色]` 切換、即時音量 dB／條形指示與向上推取消）；進入研判結果或「問 AI」狀態時自動收攏為順手嘅 `50dp` 語音列。
- **三引擎語音辨識自由切換（v2.2.0 · 真正 0 Token 全離線）**：
  1. **雲端 ASR**（預設）：OpenAI 相容 `/v1/audio/transcriptions`（支援 `SenseVoiceSmall` 及 `Qwen3-ASR-1.7B`，可選輕度去口癖）。
  2. **系統端側離線語音**：Android 12+ 原生 `SpeechRecognizer.createOnDeviceSpeechRecognizer`（0 體積、0 Token），即時偵測目前裝置支援度。
  3. **本機 Sherpa-ONNX SenseVoice（按需下載、全機型通用）**：APK 保持輕巧（約 60 MB，絕不內建百兆模型），按需一鍵下載量化 `SenseVoice int8` 模型（約 155 MB，支援沿用 GitHub 加速前綴）至私有目錄並可隨時刪除釋放空間；**Pixel 8 實測熱推理僅 89ms**，全離線支援中／英／粵語自動辨識與標點、0 Token 消耗。
- **語音直出與潤色**：`[直出]` 放手即刻出字並支援一鍵撤銷；`[潤色]` 直接講出母語想法，一鍵潤色成地道目標語言並附母語回譯。
- **端側 20ms PCM 本機靜音過濾（VAD Guard）**：錄音結束即時於本機分析峰值振幅、整體 RMS 及 20ms 有效語音幀，自動攔截純靜音、極微弱底噪與誤觸，**零 ASR／LLM 額度浪費**並於面板清楚顯示原因（含 `peak` 診斷值，絕唔靜默無反應）。

### 5. Material You 日夜主題、三語介面與鍵盤內「問 AI」
- **Material 3 日夜自適應 + Android 12+ Material You 動態取色**：支援 `跟隨系統 / 淺色 / 深色` 與 `Material You 動態取色 / 石墨青灰 / 暖紙米灰` 三套配色，主 App 與鍵盤即時同步。
- **原生三語介面**：完整支援 **香港粵語（`zh-rHK`）**、**簡體中文（`zh-rCN`）** 與 **English**；主 App 收斂為簡潔 4-Tab（`主頁` / `對象與場景` / `模型與語音` / `外觀與系統`）。
- **鍵盤內「問 AI」多輪對話**：頂欄一鍵切換 `覆訊息 | 問AI`，隨時喺任何 App 內透過輸入框、語音、剪貼板或截圖直接問 AI；回答只顯示於鍵盤面板內絕唔發畀對方，滿意後可一鍵追加填入、替換輸入框或複製。
- **GitHub Releases 應用程式內自動更新（v2.1.0）**：啟動時背景 6 小時節流靜默檢查（只有新版本時先喺主頁顯示輕巧提示條，絕唔強彈），或於「外觀與系統」頁一鍵檢查更新；串流下載至私有 `cacheDir/updates/`，校驗 APK 魔數（`PK\x03\x04`）後經 `FileProvider` 一鍵喚起系統覆蓋安裝，支援可選自訂下載加速前綴。

---

## 實機截圖展示

以下截圖全部於 **Google Pixel 8** 以脫敏沙盒資料實測擷取（零真實私人對話、零 API Key 洩漏）：

| 淺色 Material You 主頁（4-Tab 收斂 + 即時試玩沙盒） | 深色待機態（緊湊 2×2 卡 + 黃金拇指大語音區 + 靜音保護） |
| :---: | :---: |
| ![淺色 Material You 主頁](docs/screenshots/25_v20_home_light_material_you.png) | ![深色待機大語音區](docs/screenshots/29_v201_big_voice_idle_dark.png) |

| 深色跨語言實測（英文 → 母語意譯 + 英文候選 + 淺灰回譯） | 香港粵語介面（`外觀與系統` + 粵語待機鍵盤） |
| :---: | :---: |
| ![深色跨語言回譯](docs/screenshots/27_v20_ime_dark_crosslingual.png) | ![香港粵語介面](docs/screenshots/28_v20_cantonese_ui.png) |

| 可插拔 `ScenarioPack`（營養師健康警示 + 手動確認記憶） | 鍵盤內「問 AI」多輪對話（回答絕唔發畀對方） |
| :---: | :---: |
| ![營養師場景包](docs/screenshots/11_nutritionist_pack_judge.png) | ![問 AI 多輪對話](docs/screenshots/15_v14_ask_ai_chat.png) |

---

## 系統架構

```text
[Foreground App Guard] onStartInputView(packageName) -> 防串台清空上輪佇列 & 自動匹配場景包
          │
[多源輸入與語音引擎]
  ├── 待機緊湊 2×2 卡：一鍵截圖 / 讀剪貼板(+追加) / 體檢草稿 / 破冰開場
  │     └── 預設：端側 ML Kit 離線中文 OCR (249ms) -> ChatScreenshotLayoutParser（自動認人 + 分我/對方）
  │     └── 兜底：按需雲端 VL（重用單槽記憶體截圖，相簿 0 新增）
  ├── 黃金拇指「按住講嘢」（待機大面板 / 結果態 50dp 語音列）
  │     └── 16kHz 單聲道 PCM -> 端側 20ms VAD 靜音過濾（0 額度攔截）-> /v1/audio/transcriptions
  │     └── [直出] 直接出字（可撤銷） | [潤色] 講母語想法 -> 目標語言候選 + 母語回譯覆核
  └── 問 AI 多輪面板（輸入框 / 語音 / 剪貼板 / 截圖 -> 追加填入 / 替換 / 複製）
          │
          ▼
[Stage 1 · 研判層]（介面母語輸出 + 5 分鐘 TTL 快取 + 主備模型自動容錯）
  ├── 軌道 A（預設）：OpenAI 相容介面嚴格 JSON 局勢研判
  └── 軌道 B（可選）：原生 Jev /v1/systemone 機率判斷（異常自動回退軌道 A）
          │
          ├──▶ [輕記憶確認] 發現對象新資訊 -> 僅於使用者手動剔選「確認寫入」後更新檔案
          ▼
[Stage 2 · 起草層]
  ScenarioPack（紅線 + 本機 FAQ）+ 個人檔案（真實事實 + 防捏造硬約束）
  + 當前對象檔案 + 真實時間錨點 + 目標回覆語言（自動 / 普 / 粵 / EN）
          │
          ▼
[安全上屏] 嚴格只執行 commitText(candidate.text)（絕唔混入回譯、絕唔自動發送）
```

---

## 快速上手

1. **下載安裝**：前往 [GitHub Releases](https://github.com/shaojiaqi/CueKey/releases/tag/v2.2.0) 下載 `CueKey-v2.2.0.apk` 並安裝（支援 Android 8.0+，建議 Android 11+ 以使用可選一鍵記憶體截圖）。日後新版本可直接喺 **「外觀與系統 → 檢查更新」** 一鍵升級。
2. **設定自帶 API Key（BYOK）**：
   - 開啟 **CueKey 分寸鍵盤** → **「模型與語音」** 頁 → 一鍵套用 **SiliconFlow 預設**（或填寫任意 OpenAI 相容 Base URL，如 `https://api.siliconflow.cn/v1`）。
   - 推薦 SiliconFlow 模型組合：
     - 主文字模型：`deepseek-ai/DeepSeek-V4.1-Flash`
     - 備用文字模型：`Qwen/Qwen3-30B-A3B-Instruct-2507`
     - 視覺模型（按需 VL）：`Qwen/Qwen3-VL-30B-A3B-Instruct`
     - 語音辨識模型（ASR）：`FunAudioLLM/SenseVoiceSmall` 或 `Qwen/Qwen3-ASR-1.7B`
   - 貼上你嘅 API Key → **儲存設定** → **測試連線**。
3. **啟用輸入法與權限**：
   - 喺 **「主頁」** 依次完成 **1. 啟用 CueKey 分寸鍵盤** 及 **2. 切換目前輸入法**。
   - 授予 **麥克風權限**（支援按住講嘢及語音潤色）與 **相簿權限**（未開啟無障礙時讀取最新截圖）。
   - *（可選）* 於系統無障礙啟用 **CueKey 一鍵記憶體截圖**，享受自動收鍵盤、零相簿寫入嘅一鍵截圖研判體驗。
4. **即時試玩**：直接撳主頁內建嘅 **即時試玩沙盒** 輸入框，即可零風險測試讀截圖、讀剪貼板、跨語言回譯與按住講嘢。

---

## 原始碼建置指南

### 環境需求
- **JDK 17**（建議 Eclipse Temurin 17）
- **Android SDK**：`platforms;android-35`、`build-tools;35.0.0`
- 於專案根目錄建立 `local.properties`（已列入 `.gitignore`）：
  ```properties
  sdk.dir=/你的/Android/sdk/路徑
  ```

### 執行單元測試與建置 Debug APK
```sh
./gradlew testDebugUnitTest assembleDebug
```
建置成品位於 `app/build/outputs/apk/debug/app-debug.apk`（約 50 MB，內含離線 ML Kit 中文 OCR 模型及多 ABI 原生函式庫，無需 Google 服務亦可本機毫秒辨識）。

### 透過 ADB 安裝與授權
```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant com.cuekey.keyboard android.permission.READ_MEDIA_IMAGES
adb shell pm grant com.cuekey.keyboard android.permission.RECORD_AUDIO
adb shell ime enable com.cuekey.keyboard/.ime.AiReplyInputMethodService
adb shell ime set com.cuekey.keyboard/.ime.AiReplyInputMethodService
```

---

## 私隱與安全承諾

- **無中轉伺服器**：所有模型推理與語音轉寫請求均由手機直連你自行設定嘅端點，專案不設任何後端伺服器或遙測追蹤。
- **硬體級本機加密**：API Key 及「我的檔案」個人事實均透過 Android Keystore（`AES256-GCM`）驅動嘅 `EncryptedSharedPreferences` 加密保存。
- **克制嘅最小權限邊界**：可選無障礙服務嚴格鎖定 `canRetrieveWindowContent="false"` + `canTakeScreenshot="true"`，**無法讀取任何第三方 App 元件樹、唔會寫入系統相簿、唔落碟、唔自動點擊、絕唔自動發送訊息**。
- **無密鑰本機備份**：匯出嘅 `cuekey-backup.json` 預設嚴格剝離所有 API Key，換機遷移對象檔案與場景包零密鑰洩漏風險。

---

## Open-Core 開源與商業化邊界

CueKey 嘅 Android 客戶端、`InputMethodService` 核心架構、先研判後起草管線、端側離線 OCR 解析器、本機 VAD 靜音過濾以及 `ScenarioPack` JSON 開放格式均以 **MIT 授權條款完全開源**，使用自帶 API Key（BYOK）永久免費且功能完整。

日後如有推出託管中轉、垂直行業場景包市集或端到端加密多裝置同步等雲端增值服務，亦只會作為純粹可選擴充，絕唔限制本機 BYOK 開源功能。

---

## 致謝與免責聲明

- 本專案採用 [MIT License](LICENSE) 開源授權 — Copyright © 2026 Jiaqi Shao。
- 詳見 [NOTICE](NOTICE)：鍵盤互動設計受 [jev-chat/jev-chat-jarvis](https://github.com/jev-chat/jev-chat-jarvis) 與 [jev-chat/jev-chat-jarvis-simple](https://github.com/jev-chat/jev-chat-jarvis-simple)（MIT License）「零第三方侵入、`InputMethodService` + 剪貼板 + `commitText`」理念啟發；端側離線中文 OCR 由 Google ML Kit 驅動。
- **免責聲明**：AI 產出之局勢研判、回覆建議及垂直場景包內容（含營養師、律師合規包）僅供輔助參考，並不構成專業醫療、法律或財務意見；任何訊息發送前均請由使用者自行審閱並承擔相應責任。

---

## 聯絡回饋與讚賞支援

如果你有功能建議、Bug 回報，或者想支持 CueKey 持續開源更新，歡迎微信掃碼聯絡作者或請飲杯咖啡：

| 微信聯絡作者（歡迎回饋建議） | 微信讚賞碼（感謝支持開源） |
| :---: | :---: |
| <img src="docs/assets/wechat_contact_qr.jpg" alt="微信個人二維碼" width="220" /> | <img src="docs/assets/wechat_sponsor_qr.jpg" alt="微信讚賞碼" width="220" /> |
| 微信掃碼加作者交流回饋 | 微信掃碼請作者飲杯咖啡 |
