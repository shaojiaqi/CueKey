<div align="center">

# CueKey · 分寸鍵盤

**先讀懂語境，再畀克制、唔帶模板味回覆嘅標準 Android 輸入法 —— 端側離線 OCR、跨語言語音潤色、自備密鑰私隱可控**

[![Release](https://img.shields.io/github/v/release/shaojiaqi/CueKey?style=flat-square&color=4f6f44)](https://github.com/shaojiaqi/CueKey/releases/latest)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%208.0%2B%20(11%2B%20支援一鍵截圖)-3ddc84?style=flat-square&logo=android&logoColor=white)](#快速上手)
[![Tests](https://img.shields.io/badge/單元測試-174%20全數通過-brightgreen?style=flat-square)](#原始碼建置指南)

[English](README.md) | [简体中文](README.zh-CN.md) | **繁體中文**

[下載安裝包 (v2.6.0)](https://github.com/shaojiaqi/CueKey/releases/latest) · [5 分鐘上手指南](https://jiaqi.chat/cuekey/guide/) · [場景包 JSON 規範](docs/SCENARIO_PACK_SPEC.md) · [產品介紹頁](https://jiaqi.chat/cuekey/) · [中文技術手冊](https://confluence.jiaqi.chat/pages/viewpage.action?pageId=161153045) · [適用場景](#典型適用場景) · [能力分級](#能力按輕重緩急分級) · [實機截圖展示](#實機截圖展示) · [快速上手](#快速上手) · [私隱與安全承諾](#私隱與安全承諾)

iOS 用戶可直接加入 **[TestFlight 公開測試](https://testflight.apple.com/join/AKhtmvSK)**（上限 200 人，開源倉庫見 [shaojiaqi/CueKey-iOS](https://github.com/shaojiaqi/CueKey-iOS)）

</div>

---

## 佢係乜嘢，同埋佢唔係乜嘢

**佢係乜嘢**：CueKey（分寸鍵盤）係一個「**先讀懂語境，再畀克制、唔帶模板味回覆**」嘅標準 Android `InputMethodService` 輸入法。喺微信、飛書、WhatsApp、Telegram、釘釘或者任何 Android 輸入框都零侵入運作，嚴格透過標準 `commitText()` 上屏，絕唔會自動發送。

**佢唔係乜嘢**：CueKey **唔係**用來取代 Gboard / 搜狗手打幾百字長文嘅 26 鍵常規打字鍵盤，而係傾偈軟件入面專門處理**語境研判、跨語種潤色、離線語音速記同隨時問 AI** 嘅隨身輸入助理。需要大段手打文字時，撳底欄一鍵 **「切鍵盤」** 就可以即刻切返常規輸入法。

---

## 典型適用場景

1. **工作同專業回覆**：切換至 `💼 職場溝通`、`🥗 營養師諮詢` 或 `⚖️ 律師合規` 場景包，結合行業紅線與本機常見問答（FAQ）直給結論、界線同排期，去掉客服腔同多餘客套。
2. **跨語種同方言溝通**：撳鍵盤頂欄語言角標彈出緊湊 **5 選 1 選單**（`自動 / 普 / 粵 / 滬 / EN`），鎖定 **`EN`**、**`粵`** 或 **`滬`**（地道上海話），按住大語音鍵切去 **`[潤色]`** 直接講母語，即可產出地道目標語候選並附淺灰母語回譯核對（撳候選只會上屏目標語正文）。
3. **群組傾偈或敏感關係拿捏分寸**：先睇 0–9 風險分、潛台詞同地雷提示先決定點覆；群組需要艾特人時，**長按底欄「`@符`」一鍵打出 `@`** 喚起群成員選單，揀好候選由你自己確認撳發送。
4. **純離線／慳額度語音速記**：喺「模型與語音」切去 **本機離線語音（Sherpa-ONNX）**，按需下載 **SenseVoice 通用包**（普通話／英／粵，Pixel 8 熱解碼 89 ms）或 **WenetSpeech-Wu 滬語包**（上海話／吳語，~111 MB），全離線 0 Token 速記。

---

## 能力按輕重緩急分級

### P0 · 核心主線（日日都會用）
- **v2.6.0 汽車中控台「首屏 3 實體鍵」瘦身、可摺疊二級工具列、盲審 6 項加固與 GitHub Actions CI**：
  - **首屏 3 實體鍵極簡聚焦（`DashboardDeclutterPolicy`）**：預設鍵盤首屏只保留最高頻嘅 3 項確定性主操作——**（1）一鍵讀屏／自動研判**、**（2）按住講嘢語音輸入**、**（3）撳候選直接上屏**；防串台告警、已綁定社交／場景應用切換膠囊同未建檔對象 `+建檔` 提示依然按需零阻斷浮現。
  - **可摺疊二級工具列（工具抽屜）**：將低頻與進階控制（場景／對象切換、目標語言 5 選 1 選單、`[直出 | 潤色]` 切換、共創／微調工具、雲端 VL 兜底開關、讀剪貼板／體檢草稿／破冰開場、私隱清場等）收納入預設摺疊嘅二級抽屜，非預設模式生效時亮起狀態徽標提醒。
  - **獨立盲審 6 項狀態機與佈局加固**：純數字鍵盤自動收起工具抽屜並隱藏入口按鈕；錯誤／舊截圖遮罩生效時精準隱藏共創與微調入口；展開場景／對象浮層、目標語言選單或共創列前自動收起工具抽屜避免疊層擠壓；目標語言清單外包 `ScrollView` 防止緊湊高度截斷；補齊 `DashboardDeclutterPolicyTest` 純 Kotlin 狀態機與 XML 結構單元測試。
  - **GitHub Actions CI（`android-ci`）**：每次向 `main` / `develop` 推送及開 PR 自動執行全量單元測試、Debug APK 建置及確定性明文密鑰防洩漏掃描。
- **v2.5.0 旗艦分寸打磨：鏡像刻度尺、分寸溫標、半拍冷靜艙與底層安全提速**：
  - **鏡像刻度尺（`ConversationMirrorAnalyzer`）**：`<1 ms` 純端側分析對方近 1–5 條訊息（中英詞長單位歸一化 ＋ 融合 Stage 1 風險／意圖），自動校準回覆字數上限（如 `鏡像尺度 · 謹慎試探 ≤24字`），嚴守「對方進半步，我方絕唔撲三步」。
  - **分寸溫標 & 硬件加密半拍冷靜艙（`TactRiskGaugeView` + `CoolDownHoldStore`）**：研判卡頂部新增 `3dp` 動畫風險色階條；高翻車風險（`risk >= 6`）或自然收尾輪次支援一鍵「先存 10 分鐘，暫不發」，經 Android Keystore 硬件加密暫存草稿並清空輸入框，冷靜期內提前取回需二次確認防衝動（無痕輸入框自動禁止落盤）。
  - **Stage 2.5 確定性品質門控 ＋ 24/24 對抗性多 IM 離線 OCR**：正則防捏造硬約束、雙語法自訂禁用詞強攔截、語義撞車去重；多 IM 離線 OCR 通過 24/24 對抗基準（微信利是／轉帳／通話／撤回重編輯、Tinder、WhatsApp、小紅書、IG），並改用 `4 KB` 單行重用緩衝消除整幀堆分配。
  - **Material 3 旗艦視覺、冷啟動提速 33% 與全鏈路安全並發加固**：`ViewStub` 懶載入 Tab ＋ 寫穿單例快取 ＋ 背景 Keystore 預熱，Pixel 8 冷啟動由 `755 ms` 降至 `~503 ms`；120Hz `dt` 歸一化聲紋波形與分級觸感、統一密碼框零繞過與 Android 13+ `EXTRA_IS_SENSITIVE` 敏感剪貼板攔截、`Dispatchers.IO` 引用計數原生引擎安全釋放、以及 APK 簽名證書指紋 ＋ 版本號防降級校驗。
- **先研判、後起草（語境準確＋唔跑偏）**：
  - **249 ms 本機離線 OCR ＋ 無障礙一鍵記憶體截圖與 Android 13+ 受限設定引導（v2.4.0）**：內建 Google ML Kit 中文離線 OCR（Pixel 8 溫啟動實測 249 ms，純文字對話截圖零視覺 Token、圖片唔出裝置）；Android 11+ 可於 **「外觀與系統」** 或 **「主頁」** 主動開啟極克制嘅無障礙一鍵記憶體截圖（基於原生 `AccessibilityService.takeScreenshot()`，預設關閉、`canRetrieveWindowContent="false"`、`canTakeScreenshot="true"`），撳「讀截圖 / 一鍵截圖」自動收起鍵盤避開遮擋並記憶體直傳 OCR／研判（0 寫入相簿、免除舊截圖過期提示），關閉或未開啟時平滑回退相簿讀圖（繼續受 v2.3.2 三檔舊截圖閾值保護）；針對 Android 13+ 側載安裝常見「受限設定」變灰攔截，內建一鍵跳轉「應用程式資訊（`⋮ → 允許受限設定`）」與「系統無障礙設定」嘅分步引導彈窗及返回自動偵測；遇到純圖片或貼圖先按需點「用 VL 睇圖」重用同一幀記憶體截圖。
  - **深色模式多行氣泡與引用條準確歸屬**：結合 RGB／飽和度氣泡底色採樣（覆蓋微信淺／深綠 `#95EC69`/`#49BF88`/`#3EB575`/`#2AAE67`/`#286446`、藍氣泡與深灰對方氣泡）、同氣泡短尾行垂直鄰接繼承、右對齊深灰引用條歸併（摺疊為 `（引用：...）`）以及獨立語音時長氣泡隔離。
  - **繁體書面普通話、粵語與上海話準確區分**：Stage 1 研判明確認定繁體書寫嘅普通話／國語（如「這樣、給我、嗎、解釋」）歸類為 `ZH_CN` 並隱藏冗餘「原意：」列，準確區分粵語口語（`ZH_HK`）與上海話／吳語口語（`ZH_SH`），`自動` 模式下識別對方講滬語會自動跟覆地道上海話。
  - **換人自動解綁防串台、舊截圖三檔阻斷與「可不回」分寸提示（v2.3.2）**：離線 OCR 識別到頂部標題欄暱稱換人且未建檔時，自動解綁返「通用（不綁對象）」模式、突出 `+建檔` 引導，並雙重阻斷將新人資訊寫污舊檔案；相簿讀圖改為三檔新鮮度護欄（`<= 3 分鐘` 無告警、`3–15 分鐘` 狀態列輕提醒、`> 15 分鐘` 於解碼／OCR／LLM 前預設阻斷並提供「仍要讀取舊圖」二次確認卡）；當局勢屬「隨口客套 ＋ 適度留白降溫」且對方末句已屬自然收尾時，研判卡補充「本輪也可直接不回，留白結束」提示並完整保留候選供按需選用。
  - **5 分鐘研判快取／主備容錯／即時時鐘錨點**：「換一批」重用研判省時省額度；主／備文字模型遇 `429/5xx/逾時` 自動容錯切換；OCR 保留對話時間戳並注入裝置即時日期同時段，跨日時間詞準確換算。
- **可匯入匯出場景包（`schemaVersion = 1`）、連續多輪微調與已確認記憶**：
  - 內建 6 套資料驅動場景包，首次開箱預設落到 **`☕ 日常朋友·通用`**（`☕ 日常朋友·通用`、`💘 戀愛社交`、`💼 職場溝通`、`🥗 營養師諮詢`、`⚖️ 律師合規`、`🤖 AI 提問助手`）；支援非核心欄位安全缺省容錯、直白中文報錯、直接貼上 JSON 文字／剪貼板／`.json` 檔案匯入，附完整規範文件 [`docs/SCENARIO_PACK_SPEC.md`](docs/SCENARIO_PACK_SPEC.md)（含大模型一鍵產生提示詞）與 [`community-packs/`](community-packs/) 脫敏垂直範例（外貿跟單、客服安撫）。
  - **連續多輪微調 ＋ `↩ 上一版` 本機瞬時回退**：撳任何候選卡上嘅「微調」即鎖定該卡為基準，累積最近 5 輪修改要求防模型失憶，「提要求改」支援連續多輪追改唔退出，微調態下「換一批」保留既有微調要求，並提供最多 8 版 **`↩ 上一版`** 0 延遲本機快照回退。
  - 本機加密 **「我的檔案」** 預設開啟防捏造硬約束；對話中抽取嘅對象新資訊**絕唔會靜默寫入**，只會喺你手動剔選「確認寫入」後更新。
- **黃金拇指大語音區、兩層無鍵盤語音執錯字 ＋ 跨語種強鎖定**：
  - 待機態由緊湊 `56dp` 2×2 快捷卡 ＋ 底部特大「按住講嘢」主面板組成（結果態／問 AI 態收攏為 `50dp` 語音列），支援 `[直出 | 潤色]` 切換、即時音量回饋同向上推取消。
  - **兩層無鍵盤語音執錯字**：第一層支援本機 `< 1 ms` 確定性「個人常用詞 & 易錯替換表」（如 `CueKey, Odoo, Orca`、`分詞=分寸`、`庫key=CueKey`），全三引擎直出 0 延遲通食並隨無密鑰本機備份同步；第二層喺 `[直出]` 出字後於提示列右側臨時浮出 **「執錯字」** 輕膠囊，撳一下直連快模型（唔走研判）嚴格只修錯別字同標點、唔改原句語氣，並支援底欄「撤銷」一鍵還原原句。
  - 頂欄目標語言 **5 選 1 快捷選單（`自動 / 普 / 粵 / 滬 / EN`）** 具強約束與在途競態保護：鎖定 `普`（簡體中文）時嚴禁混入粵語／滬語詞同繁體字；鎖定 `滬` 時產出地道日常上海話並預設附淺灰母語回譯（上屏只提交上海話正文）；在途 OCR／VL／潤色期間切換語言會即刻取消舊任務並按新設定重算。
  - **端側 20 ms PCM 靜音攔截（VAD Guard）**：本機過濾純靜音、極微弱底噪與誤觸，零 ASR／LLM 額度浪費並清楚顯示原因。

### P1 · 高頻順手能力
- **三引擎語音 ＋ 雙端側離線語音包按需下載（輕巧 58.9 MB APK）**：
  1. **雲端 ASR**（預設）：OpenAI 相容 `/v1/audio/transcriptions`（`SenseVoiceSmall` 或 `Qwen/Qwen3-ASR-1.7B`，如需雲端辨識上海話建議填寫 `Qwen/Qwen3-ASR-1.7B`）。
  2. **系統端側離線語音**：Android 12+ 原生離線語音（0 體積、0 Token）。
  3. **本機離線語音（Sherpa-ONNX）**：雙模型獨立按需下載到應用程式私有目錄（絕唔撐大 58.9 MB 嘅 APK），均支援 GitHub 加速前綴、Material 3 即時 MB/% 進度條、取消下載與一鍵釋放空間：
     - **SenseVoice 通用離線包（~155 MB）**：普通話／英文／粵語 ＋ 自動標點，Pixel 8 熱解碼 89 ms。
     - **WenetSpeech-Wu 滬語離線包（~111 MB）**：專為上海話／吳語優化嘅端側離線模型（`OfflineWenetCtcModelConfig`）。
- **隨處「問 AI」多輪面板**：頂欄一鍵切換 `覆訊息 | 問AI`，隨時喺任何 App 入面讀輸入框、語音、剪貼板或截圖發問；回答只留喺鍵盤面板內，滿意後先追加填入、替換或複製。
- **極簡數字輸入 ＋ 底欄 `@符` 快捷條（零新增底欄常駐鍵）**：偵測到純數字／電話／數字密碼框（`TYPE_CLASS_NUMBER` / `TYPE_CLASS_PHONE`）時自動切出緊湊 4×4 數字輸入面板（`0–9`、`.`、`:`、`-`、`+`、`⌫`、`完成`），切返常規文字框自動還原；平常亦可撳底欄 **`@符`** 喺摺疊條內一鍵切換 `123` / `@符`（長按 `@符` 直接上屏 `@`，均唔覆蓋候選撤銷狀態），旁邊常駐一鍵 **「切鍵盤」**。

### P2 · 底層信任背書、輕量診斷與系統體驗
- **自備密鑰（BYOK）零中轉 ＋ 純本機診斷與用量**：無任何自建中轉伺服器或第三方 SDK，請求由手機直連你設定嘅 OpenAI 相容端點；API Key 與「我的檔案」經 Android Keystore（`AES256-GCM`）驅動嘅 `EncryptedSharedPreferences` 本機加密，匯出備份預設剝離所有密鑰。「外觀與系統 → 診斷與用量」內建純本機 40 條元數據環形緩衝（零聊天正文落盤，支援手動開啟 15 分鐘自動關閉嘅只留記憶體排障模式）與 **「一鍵複製脫敏診斷報告」**（自動遮罩密鑰、鑑權同內網位址）。
- **應用程式內直連 GitHub Releases 更新**：主頁 6 小時節流靜默檢查（或於「外觀與系統」手動檢查），串流下載至私有 `cacheDir/updates/`，校驗 APK 魔數（`PK\x03\x04`）後經 `FileProvider` 覆蓋安裝，支援可選自訂下載鏡像前綴。
- **Material You 日夜主題與三語介面**：Material 3 日夜自適應 ＋ Android 12+ 動態取色（`跟隨系統 / 淺色 / 深色`，`動態取色 / 石墨青灰 / 暖紙米灰`），完整支援 **香港粵語（`zh-rHK`）**、**簡體中文（`zh-rCN`）** 與 **English**，鍵盤高度支援 32%–62% 即時調校。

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
[多源輸入、三引擎語音與快捷符號條]
  ├── 待機緊湊 2×2 卡：一鍵截圖 / 讀剪貼板(+追加) / 體檢草稿 / 破冰開場
  │     └── 預設：端側 ML Kit 離線中文 OCR (249 ms) -> BubbleToneClassifier + ChatScreenshotLayoutParser
  │     └── 兜底：按需雲端 VL（重用單槽記憶體截圖，相簿 0 新增）
  ├── 黃金拇指「按住講嘢」（待機大面板 / 結果態 50dp 語音列）
  │     └── 16kHz 單聲道 PCM -> 20 ms VAD 靜音過濾 -> 雲端 ASR / 系統離線 / 本機 Sherpa-ONNX（SenseVoice & WenetSpeech-Wu）
  │     └── [直出] 直接出字（可撤銷） | [潤色] 講母語想法 -> 目標語言候選 + 母語回譯覆核
  ├── 可摺疊 @符 快捷條（單擊展開 / 長按直出 @）& 一鍵「切鍵盤」
  └── 問 AI 多輪面板（輸入框 / 語音 / 剪貼板 / 截圖 -> 追加填入 / 替換 / 複製）
          │
          ▼
[Stage 1 · 研判層]（介面母語輸出 + ZH_CN / ZH_HK / ZH_SH / EN 識別 + 5 分鐘 TTL 快取 + 主備容錯）
  ├── 軌道 A（預設）：OpenAI 相容介面嚴格 JSON 局勢研判
  └── 軌道 B（可選）：原生 Jev /v1/systemone 機率判斷（異常自動回退軌道 A）
          │
          ├──▶ [已確認記憶] 發現對象新資訊 -> 僅於使用者手動剔選「確認寫入」後更新檔案
          ▼
[Stage 2 · 起草層]
  目標語言 5 選 1 強約束（自動 / 普 / 粵 / 滬 / EN）+ TargetLanguageSwitchCoordinator 競態保護
  + ScenarioPack（紅線 + 本機 FAQ）+ 我的檔案（防捏造）+ 對象檔案 + 真實時間錨點
          │
          ▼
[安全上屏] 嚴格只執行 commitText(candidate.text)（絕唔混入回譯、絕唔自動發送）
```

---

## 快速上手

> 想睇圖文精排版一步步配通？直接閱讀 **[5 分鐘上手指南](https://jiaqi.chat/cuekey/guide/)**；更多介紹同完整技術細節可查閱 [產品介紹頁](https://jiaqi.chat/cuekey/) 同 [中文技術手冊](https://confluence.jiaqi.chat/pages/viewpage.action?pageId=161153045)。

1. **下載安裝**：前往 [GitHub Releases](https://github.com/shaojiaqi/CueKey/releases/latest) 下載最新 `CueKey-v2.6.0.apk`（約 `57 MB`）並安裝（支援 Android 8.0+，建議 Android 11+ 以使用可選無障礙一鍵記憶體截圖）。日後新版本可直接喺 **「外觀與系統 → 檢查更新」** 一鍵升級。
2. **設定自帶 API Key（BYOK）**：
   - 開啟 **CueKey 分寸鍵盤** → **「模型與語音」** 頁 → 一鍵套用 **SiliconFlow 預設**（或填寫任意 OpenAI 相容 Base URL，如 `https://api.siliconflow.cn/v1`）。
   - 推薦 SiliconFlow 模型組合：
     - 主文字模型：`deepseek-ai/DeepSeek-V4.1-Flash`
     - 備用文字模型：`Qwen/Qwen3-30B-A3B-Instruct-2507`
     - 視覺模型（按需 VL）：`Qwen/Qwen3-VL-30B-A3B-Instruct`
     - 語音辨識模型（ASR）：`FunAudioLLM/SenseVoiceSmall` 或 `Qwen/Qwen3-ASR-1.7B`（雲端辨識上海話推薦後者）
   - 貼上你嘅 API Key → **儲存設定** → **測試連線**。
   - *（可選）* 於「語音辨識引擎」切去 **本機離線語音**，按需下載 **SenseVoice 通用包（~155 MB）** 或 **WenetSpeech-Wu 滬語包（~111 MB）**，開啟 0 Token 離線語音速記。
3. **啟用輸入法與權限**：
   - 喺 **「主頁」** 依次完成 **1. 啟用 CueKey 分寸鍵盤** 及 **2. 切換目前輸入法**。
   - 授予 **麥克風權限**（按住講嘢及語音潤色）與 **相簿權限**（未開啟無障礙時讀取最新截圖）。
   - *（可選，預設關閉）* 如需無感一鍵截圖，於 **「外觀與系統 → 無障礙一鍵截圖」** 或主頁快捷引導跟住步驟開啟 **CueKey 一鍵記憶體截圖**（Android 13+ 側載安裝包如遇灰色「受限設定」，可按內建指引先一鍵跳去「應用程式資訊」撳右上角 `⋮ → 允許受限設定`，再開啟無障礙，返回即自動更新生效）；唔開或隨時關閉都會平滑回退相簿讀圖。
4. **即時試玩**：直接撳主頁內建嘅 **即時試玩沙盒** 輸入框，即可體驗讀截圖、讀剪貼板、跨語言回譯、`@符` 快捷條與按住講嘢。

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
執行 **174 項全數通過嘅單元測試**（含 `DashboardDeclutterPolicy` 狀態機與佈局斷言、24/24 對抗性多 IM OCR 基準、跨端黃金夾具差異測試與 2×100 屬性測試；另有 6 項需設定 `SILICONFLOW_API_KEY` 嘅即時聯調測試預設跳過，總計 180 項），建置成品位於 `app/build/outputs/apk/debug/app-debug.apk`（約 58.9 MB，內含離線 ML Kit 中文 OCR 模型及 Sherpa-ONNX 推理函式庫，SenseVoice ~155 MB 與 WenetSpeech-Wu ~111 MB 權重均按需下載、唔內建進安裝包）。同時接入 GitHub Actions（`android-ci`）自動執行單測、建置與確定性密鑰防洩漏掃描。

### 透過 ADB 安裝與授權
```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant com.cuekey.keyboard android.permission.READ_MEDIA_IMAGES
adb shell pm grant com.cuekey.keyboard android.permission.RECORD_AUDIO
adb shell ime enable com.cuekey.keyboard/.ime.AiReplyInputMethodService
adb shell ime set com.cuekey.keyboard/.ime.AiReplyInputMethodService
```

### 執行聲明式端到端測試（Maestro）
安裝 [Maestro CLI](https://maestro.mobile.dev/) 並連接 Android 實機／模擬器後（自動偵測 ADB 裝置，亦可用 `ANDROID_SERIAL` 指定），一鍵執行 `.maestro/` 全套非破壞性 E2E 測試（四分頁瀏覽、三引擎語音切換、外觀／更新／微信二維碼彈窗、本機沙盒 IME 呼出冒煙）：
```sh
./scripts/maestro_qa.sh
```
測試摘要、HTML 報告與截圖預設輸出至已忽略嘅 `app/build/maestro-qa/` 目錄。

---

## 私隱與安全承諾

- **無中轉伺服器**：所有模型推理與語音轉寫請求均由手機直連你自行設定嘅端點，專案不設任何後端伺服器或遙測追蹤。
- **硬體級本機加密**：API Key 及「我的檔案」個人事實均透過 Android Keystore（`AES256-GCM`）驅動嘅 `EncryptedSharedPreferences` 加密保存。
- **克制嘅最小權限邊界**：可選無障礙一鍵截圖服務**預設保持關閉**，只會喺使用者主動開啟並手動撳鍵盤「讀截圖 / 一鍵截圖」嗰一刻透過 Android 11+ `AccessibilityService.takeScreenshot()` 擷取目前畫面一次（只喺記憶體直傳，**唔寫入系統相簿、唔落碟**），並嚴格鎖定 `canRetrieveWindowContent="false"` + `canTakeScreenshot="true"`，**絕唔讀取任何第三方 App 元件樹、唔後台常駐監聽、唔自動上傳、唔自動點擊、絕唔自動發送訊息**。
- **無密鑰本機備份**：匯出嘅 `cuekey-backup.json` 預設嚴格剝離所有 API Key，換機遷移對象檔案與場景包零密鑰洩漏風險。

---

## Open-Core 開源與商業化邊界

CueKey 嘅 Android 客戶端、`InputMethodService` 核心架構、先研判後起草管線、端側離線 OCR 解析器、本機 VAD 靜音過濾以及 `ScenarioPack` JSON 開放格式均以 **MIT 授權條款完全開源**，使用自帶 API Key（BYOK）永久免費且功能完整。

日後如有推出託管中轉、垂直行業場景包市集或端到端加密多裝置同步等雲端增值服務，亦只會作為純粹可選擴充，絕唔限制本機 BYOK 開源功能。

---

## 致謝與免責聲明

- 本專案採用 [MIT License](LICENSE) 開源授權 — Copyright © 2026 Jiaqi Shao。
- 詳見 [NOTICE](NOTICE)：鍵盤互動設計受 [jev-chat/jev-chat-jarvis](https://github.com/jev-chat/jev-chat-jarvis) 與 [jev-chat/jev-chat-jarvis-simple](https://github.com/jev-chat/jev-chat-jarvis-simple)（MIT License）「零第三方侵入、`InputMethodService` + 剪貼板 + `commitText`」理念啟發；端側離線中文 OCR 由 Google ML Kit 驅動，可選離線語音推理基於 `k2-fsa/sherpa-onnx`。
- **免責聲明**：AI 產出之局勢研判、回覆建議及垂直場景包內容（含營養師、律師合規包）僅供輔助參考，並不構成專業醫療、法律或財務意見；任何訊息發送前均請由使用者自行審閱並承擔相應責任。

---

## 聯絡回饋與讚賞支援

如果你有功能建議、Bug 回報，或者想支持 CueKey 持續開源更新，歡迎微信掃碼聯絡作者或請飲杯咖啡：

| 微信聯絡作者（歡迎回饋建議） | 微信讚賞碼（感謝支持開源） |
| :---: | :---: |
| <img src="docs/assets/wechat_contact_qr.jpg" alt="微信個人二維碼" width="220" /> | <img src="docs/assets/wechat_sponsor_qr.jpg" alt="微信讚賞碼" width="220" /> |
| 微信掃碼加作者交流回饋 | 微信掃碼請作者飲杯咖啡 |
