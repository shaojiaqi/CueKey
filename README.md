<div align="center">

# CueKey · 分寸键盘

**Read the context first, then draft concise, template-free replies — a standard Android AI IME with on-device offline OCR, cross-lingual voice polish, and BYOK privacy.**

[![Release](https://img.shields.io/github/v/release/shaojiaqi/CueKey?style=flat-square&color=4f6f44)](https://github.com/shaojiaqi/CueKey/releases/latest)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%208.0%2B%20(11%2B%20One--Tap%20Capture)-3ddc84?style=flat-square&logo=android&logoColor=white)](#quick-start)
[![Tests](https://img.shields.io/badge/Unit%20Tests-174%20Passing-brightgreen?style=flat-square)](#build-from-source)

**English** | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md)

[Download APK (v2.6.0)](https://github.com/shaojiaqi/CueKey/releases/latest) · [5-Min Guide](https://jiaqi.chat/en/cuekey/guide/) · [ScenarioPack Spec](docs/SCENARIO_PACK_SPEC.md) · [Product Page](https://jiaqi.chat/cuekey/) · [Chinese Tech Handbook](https://confluence.jiaqi.chat/pages/viewpage.action?pageId=161153045) · [Use Cases](#typical-use-cases) · [Capabilities](#capabilities-by-priority) · [Screenshots](#real-device-screenshots) · [Quick Start](#quick-start) · [Privacy Pledge](#privacy--security-pledge)

Using iOS? Join the **[TestFlight public beta](https://testflight.apple.com/join/AKhtmvSK)** directly (limited to 200 testers; open-source repo at [shaojiaqi/CueKey-iOS](https://github.com/shaojiaqi/CueKey-iOS))

</div>

---

## What CueKey Is — and What It Is NOT

**What it is:** CueKey is a standard Android `InputMethodService` built to **read conversation context first, then propose concise, template-free replies**. It works across WeChat, Feishu/Lark, WhatsApp, Telegram, DingTalk, or any Android text field using standard `commitText()` — zero app injection, and it never auto-sends.

**What it is NOT:** CueKey is **not** a 26-key QWERTY replacement for Gboard or Sogou when manually typing hundreds of words. It is a dedicated sidekick keyboard for context judgment, cross-lingual voice polishing, offline voice dictation, and in-place "Ask AI" queries. Whenever you need full manual typing, tap **Switch** on the bottom bar to jump back to your regular keyboard in one tap.

---

## Typical Use Cases

1. **Work & Professional Replies**: Switch to `💼 Workplace`, `🥗 Nutritionist`, or `⚖️ Legal & Compliance` Scenario Packs with domain guardrails and local FAQ snippets so replies stay concise, bounded, and direct.
2. **Cross-Lingual & Dialect Communication**: Tap the top-bar target language badge to open the compact 5-in-1 menu (`Auto / ZH / HK / SH / EN`), lock to **`EN`**, **`粤`** (Cantonese), or **`沪`** (Shanghainese), hold to talk in your native language under **`[Polish]`**, and get idiomatic candidates with native back-translation underneath for verification.
3. **Group Chats & Sensitive Boundaries**: Inspect the 0–9 risk score, subtext, and red flags before drafting; **long-press `@#`** on the bottom bar to insert `@` directly and trigger native group mention pickers, then tap a candidate and press Send yourself.
4. **Offline / Zero-Token Voice Dictation**: Switch the voice engine to **Local Offline (`sherpa-onnx`)** for on-demand **SenseVoice** (Mandarin / English / Cantonese, ~89 ms warm decode on Pixel 8) or **WenetSpeech-Wu** (Shanghainese / Wu dialect, ~111 MB on-demand) — 0 tokens, fully on-device.

---

## Capabilities by Priority

### P0 · Core Workflow
- **v2.6.0 Car-Dashboard 3-Key First Screen, Collapsible Tools Drawer, Blind-Review Hardening & GitHub Actions CI**:
  - **First-Screen 3 Physical Keys (`DashboardDeclutterPolicy`)**: Declutters the default IME cockpit down to the 3 highest-frequency deterministic actions — **(1) One-Tap Screen Read / Auto-Analyze**, **(2) Hold-to-Talk Voice Input**, and **(3) One-Tap Candidate Commit** — eliminating idle visual noise while keeping cross-talk alerts, bound social/scenario target capsules, and unmatched-contact `+Profile` prompts surfacing on demand.
  - **Collapsible Secondary Tools Drawer**: Houses low-frequency & advanced controls (scenario/persona picker, 5-in-1 target language menu, `[Direct | Polish]` toggle, Co-Edit / Rewrite tools, Cloud VL fallback switch, Clipboard / Draft / Icebreaker, Privacy Clear) in a default-collapsed drawer with an active-state badge indicator when non-default modes are armed.
  - **6 Blind-Review State-Machine & Overlay Layout Hardening Fixes**: Auto-collapses the Tools drawer and hides the toggle on numeric pads; suppresses Co-Edit / Rewrite entrypoints while error or stale-screenshot overlays block results; dismisses the Tools drawer before opening Context Picker, Target Language menu, or Co-Edit to prevent cramped stacking; wraps the 5-in-1 target language menu in a `ScrollView` to prevent compact-height clipping; backed by comprehensive pure-Kotlin `DashboardDeclutterPolicyTest` coverage.
  - **GitHub Actions CI (`android-ci`)**: Runs unit tests, Debug APK assembly, and a deterministic plaintext secret leak scan on every PR/push to `main` and `develop`.
- **v2.5.0 Flagship Restraint Craft — Mirroring Ruler, Tact Risk Gauge & Encrypted Cool-Down Hold**:
  - **Mirroring Ruler (`ConversationMirrorAnalyzer`)**: `<1 ms` on-device cadence analyzer normalizes CJK vs. Latin word units and fuses Stage 1 risk/intent signals to calibrate reply length automatically (e.g., `镜像尺度 · 谨慎试探 ≤24字`), ensuring CueKey never over-invests on cool or tentative replies.
  - **Tact Risk Gauge & Encrypted 10-Minute Cool-Down Hold (`TactRiskGaugeView` + `CoolDownHoldStore`)**: A `3dp` animated semantic risk bar tops the Judge card; on high conflict/impulse risk (`risk >= 6`) or natural closing turns, tap **"Hold 10 min, don't send yet"** to encrypt-stash the draft in Android Keystore, clear the host input, and step away (with 2-tap recall guard during countdown and `IME_FLAG_NO_PERSONALIZED_LEARNING` incognito respect).
  - **Stage 2.5 Deterministic Quality Gate & 24/24 Multi-IM Offline OCR**: Regex anti-fabrication filtering, dual quoted/unquoted custom taboo blocking, semantic deduplication, and `24/24 (100%)` adversarial multi-IM OCR accuracy (WeChat red packets/transfers/calls/recalls, Tinder, WhatsApp, Xiaohongshu, Instagram) using a `4 KB` single-row pixel buffer.
  - **Flagship Material 3 Polish, -33% Cold Start & Security Hardening**: Lazy `ViewStub` tab inflation + write-through cached Keystore singleton cut Pixel 8 cold start from `755 ms` to `~503 ms`; `120 Hz` dt-normalized voice waveform, semantic haptics, zero-bypass password-field & Android 13+ `EXTRA_IS_SENSITIVE` clipboard blocking, IO-safe refcounted native engine release, and APK signing certificate + version anti-downgrade verification.
- **Judge-First Pipeline & Context Accuracy**:
  - **249 ms On-Device Offline OCR + One-Tap In-Memory Capture & Android 13+ Restricted Settings Guide (v2.4.0)**: Bundled ML Kit Chinese OCR (`com.google.mlkit:text-recognition-chinese:16.0.1`) runs locally without Google Play Services; pure-text chat screenshots never leave your phone. On Android 11+, users can opt in under **System → One-Tap Accessibility Capture** (off by default, built on native `AccessibilityService.takeScreenshot()` with `canRetrieveWindowContent="false"` and `canTakeScreenshot="true"`): tapping Screenshot / Capture hides the keyboard to avoid self-occlusion and streams the screen strictly in RAM with 0 gallery writes (bypassing stale-screenshot prompts), while turning it off smoothly falls back to MediaStore gallery reading with v2.3.2's 3-tier stale guard. Includes a built-in step-by-step **Android 13+ sideloaded APK "Restricted Settings"** walkthrough (one-tap jump to App Info `⋮ → Allow restricted settings`, then Accessibility Settings, with automatic status refresh on return) and reuses the cached RAM frame when falling back to Cloud VL for image-heavy screens.
  - **Dark-Mode Bubble & Quote-Bar Attribution**: Combines RGB/chroma bubble sampling (`#2AAE67` / `#3EB575` / `#49BF88` dark green, blue, and dark gray), vertical same-bubble continuation merging (fixing short trailing lines with `centerX < 0.5`), attached reply quote-bar folding (`（引用：...）`), and standalone voice-bubble isolation.
  - **Traditional Mandarin, Cantonese & Shanghainese Distinction**: Stage 1 Judge classifies Traditional-script Mandarin (`這樣/給我/嗎/解釋`) as `ZH_CN` rather than mislabeling it as `ZH_HK`, distinguishes genuine Cantonese (`ZH_HK`) and Shanghainese / Wu dialect (`ZH_SH`), auto-follows `ZH_SH` in `Auto` mode, and suppresses redundant "Meaning" banners when both sides share Mandarin.
  - **Anti-Mixup Auto-Unbind, 3-Tier Stale Screenshot Guard & Optional No-Reply Hint (v2.3.2)**: When OCR detects a top-bar contact header that does not match any saved persona, CueKey automatically unbinds back to **Generic**, highlights **`+Profile`**, and blocks dirty fact writes into the previous contact's profile. Gallery screenshots use 3-tier freshness thresholds (`<= 3 min` silent fresh; `3–15 min` mild notice; `> 15 min` blocked before decoding/OCR/LLM with an explicit **"Read Old Anyway"** confirmation card). When Stage 1 judges casual politeness + cool-down pacing on a natural closing reply, the judge card adds a calm **"本轮也可直接不回，留白结束"** strategy hint while keeping all candidate replies available.
  - **5-Minute Judge Cache, Failover & Real-Time Clock Anchor**: Preserves OCR timestamps and injects local date/time-of-day for accurate cross-day wording; reuses Stage 1 cache on batch refreshes; auto-fails over primary/fallback text models on `429` / `5xx` / timeout.
- **Pluggable `ScenarioPack` (`schemaVersion = 1`), Multi-Turn Refinement & Confirmed Memory**:
  - 6 built-in data-driven packs defaulting out-of-the-box to **`☕ Daily Friends · General`** (`☕ Daily Friends`, `💘 Dating`, `💼 Workplace`, `🥗 Nutritionist`, `⚖️ Legal`, `🤖 AI Prompt`), with editable tones, guardrails, local FAQ snippets, safe-default tolerant JSON import (direct paste, clipboard, or `.json` file with friendly Chinese errors), and [`docs/SCENARIO_PACK_SPEC.md`](docs/SCENARIO_PACK_SPEC.md) + sanitized vertical packs under [`community-packs/`](community-packs/) (`foreign-trade-followup.json`, `customer-care-deescalation.json`).
  - **Continuous Multi-Turn Refinement + Instant Local Undo**: Tap **Tune** on any candidate card to lock that specific card as the refine target, iterate across rounds with 5-turn instruction memory (so prior constraints stick), keep **Rewrite** open across rounds, refresh within refine mode, and roll back instantaneously via **`↩ Prev`** (up to 8 local snapshots, 0 network calls).
  - Local **Self Profile** enforces an anti-fabrication guard by default; newly detected contact facts are saved **only** after explicit checkbox confirmation.
- **Golden-Thumb Voice Direct, Two-Layer Voice Typo Correction & Cross-Lingual Polish**:
  - Full-width idle Press-to-Talk panel (collapsing to a `50dp` bar in Result / Ask AI modes) with `[Direct | Polish]` toggle, live loudness feedback, and slide-up cancel.
  - **Two-Layer Keyboard-Free Voice Typo Correction**: Layer 1 applies `< 1 ms` deterministic local personal hotwords & replacement rules (e.g., `CueKey, Odoo, Orca`, `wrong=right`) across all 3 voice engines (backed up cleanly without keys); Layer 2 pops a temporary **`Fix Typos`** light pill right after `[Direct]` dictation to fix obvious homophone typos & punctuation via the fast model (zero Judge stage, never rewrites tone/structure) with one-tap Undo to restore the original sentence.
  - Top-bar target language compact 5-in-1 menu (`Auto / ZH / HK / SH / EN`) enforces strict output language constraints (authentic spoken Shanghainese for `ZH_SH` with native back-translation across all UI languages; zero Cantonese/Shanghainese/Traditional drift when locked to `ZH`), cancels superseded in-flight requests cleanly, and strictly commits ONLY `candidate.text` (never `backTranslation`).
  - **20 ms Local PCM Silence / VAD Guard**: Blocks silent taps and low floor noise on-device with **0 ASR / LLM tokens spent** and explicit diagnostic feedback.

### P1 · High-Frequency Daily Utilities
- **3-Engine Voice Recognition & Dual On-Demand Offline Packs (Lean 58.9 MB APK)**:
  1. **Cloud ASR** (default): OpenAI-compatible `/v1/audio/transcriptions` (`SenseVoiceSmall` or `Qwen/Qwen3-ASR-1.7B` — recommended for cloud Shanghainese / Wu ASR).
  2. **System On-Device Speech**: Android 12+ `SpeechRecognizer.createOnDeviceSpeechRecognizer` (`0 MB`, `0 tokens`).
  3. **Local Offline (`sherpa-onnx`)**: On-demand download (never bundled into the 58.9 MB APK) to app-private storage with live MB/% progress, cancel, mirror prefix, and one-tap deletion:
     - **SenseVoice int8** (~155 MB archive): Mandarin / English / Cantonese + auto-punctuation (**89 ms warm decode on Pixel 8**).
     - **WenetSpeech-Wu int8** (~111 MB archive): Dedicated Shanghainese / Wu dialect offline CTC model (`OfflineWenetCtcModelConfig`).
- **Anywhere "Ask AI" Multi-Turn Panel**: Switch `Reply | Ask AI` on the top bar to ask from the input field, voice, clipboard, or screenshot inside any app; answers stay strictly inside the keyboard until you tap Append, Replace, or Copy.
- **Minimal Numeric Input & Dedicated `@#` Quick Symbol Strip (Zero New Bottom-Bar Buttons)**: Automatically switches to a compact 4×4 numeric pad (`0–9`, `.`, `:`, `-`, `+`, `⌫`, `Done`) on `NUMBER` / `PHONE` fields and restores the AI panel on regular text boxes; manually toggle `123` / `@#` inside the collapsible `32dp` quick symbol strip (long-press `@#` to insert `@` directly via `commitText`, never overwriting candidate Undo state) alongside one-tap **Switch**.

### P2 · Trust, Diagnostics, Updates & System Experience
- **BYOK Zero-Relay, Local Observability & One-Tap Sanitized Diagnostics**: Direct device-to-endpoint requests with no CueKey backend and zero third-party SDKs; API keys and `SelfProfile` are encrypted locally via Android Keystore (`AES256-GCM`) `EncryptedSharedPreferences`, and JSON backups automatically strip all keys. Under **Appearance & System → Diagnostics & Usage**, a pure-local 40-entry metadata-only ring buffer tracks latency, model/fallback, cache hits, tokens, and error codes (zero chat body persisted; optional manual 15-min RAM-only debug mode clears on timeout/background) with one-tap **Copy Sanitized Report** (auto-masking keys, credentials, and private hosts).
- **In-App GitHub Releases Updater**: Quiet 6-hour throttled check or manual check under **Appearance & System**, streaming verified APKs (`PK\x03\x04` magic-byte check) into private `cacheDir/updates/` with optional custom mirror prefix and `FileProvider` install.
- **Material You DayNight & Trilingual UI**: Material 3 DayNight + Android 12+ Dynamic Color (`System / Light / Dark`, `Dynamic / Slate Blue / Warm Paper`) with full **English**, **Simplified Chinese (`zh-CN`)**, and **Hong Kong Cantonese (`zh-HK`)** localization.

---

## Real-Device Screenshots

All screenshots were captured on a **Google Pixel 8** using desensitized sandbox data (zero real private chats, zero API keys).

| Light Material You Home (4-Tab App & Live Sandbox) | Dark Mode Idle (Compact 2×2 Cards + Golden-Thumb Voice Hero) |
| :---: | :---: |
| ![Light Material You Home](docs/screenshots/25_v20_home_light_material_you.png) | ![Dark Mode Idle Big Voice Hero](docs/screenshots/29_v201_big_voice_idle_dark.png) |

| Dark Mode Cross-Lingual (EN → Native Gist + EN Drafts + Back-Translation) | Hong Kong Cantonese UI (`Appearance & System` + Idle Keyboard) |
| :---: | :---: |
| ![Dark Cross-Lingual Reply](docs/screenshots/27_v20_ime_dark_crosslingual.png) | ![Hong Kong Cantonese UI](docs/screenshots/28_v20_cantonese_ui.png) |

| Pluggable `ScenarioPack` (Nutritionist Red-Flag + Confirmed Fact Memory) | Built-in "Ask AI" Multi-Turn Chat Inside Any App |
| :---: | :---: |
| ![Nutritionist Pack Judge](docs/screenshots/11_nutritionist_pack_judge.png) | ![Ask AI Multi-Turn](docs/screenshots/15_v14_ask_ai_chat.png) |

---

## Architecture

```text
[Foreground App Guard] onStartInputView(packageName) -> Cross-talk reset & ScenarioPack auto-match
          │
[Multi-Source Input, 3-Engine Voice & Quick Symbol Strip]
  ├── Compact 2×2 Idle Cards: One-Tap Capture / Read Clipboard (+Append) / Check Draft / Icebreaker
  │     └── Default: On-device ML Kit OCR (249 ms) -> BubbleToneClassifier + ChatScreenshotLayoutParser
  │     └── Fallback: On-demand Cloud VL (reuses single-slot in-memory Bitmap, 0 gallery writes)
  ├── Golden-Thumb Hold-to-Talk (Idle Hero Panel / 50dp Result Bar)
  │     └── 16kHz Mono PCM -> 20 ms VAD Silence Guard -> Cloud ASR / System Offline / Local Sherpa-ONNX (SenseVoice & WenetSpeech-Wu)
  │     └── [Direct] commitText (with Undo) | [Polish] native thought -> target-language drafts + back-translation
  ├── Collapsible @# Quick Symbol Bar (tap to toggle / long-press @# -> commitText("@", 1)) & One-Tap Switch
  └── Ask AI Multi-Turn Panel (Input / Voice / Clipboard / Screenshot -> Append / Replace / Copy)
          │
          ▼
[Stage 1 · Judge Layer] (Native UI Language + ZH_CN / ZH_HK / ZH_SH / EN + 5-min Cache + Failover)
  ├── Track A (Default): OpenAI-compatible strict JSON situational judgment
  └── Track B (Optional): Native Jev /v1/systemone probabilistic judge (auto-fallback to Track A)
          │
          ├──▶ [Confirmed Memory] Candidate facts saved ONLY after explicit user checkbox confirmation
          ▼
[Stage 2 · Draft Layer]
  Strict Target Language Guard (5-in-1 Menu: Auto / ZH / ZH_HK / ZH_SH / EN) + TargetLanguageSwitchCoordinator
  + ScenarioPack (redlines + local FAQ) + SelfProfile (anti-fabrication) + Persona + Real-Time Clock Anchor
          │
          ▼
[Safe Commit] commitText(candidate.text) ONLY (never back-translation, never auto-send)
```

---

## Quick Start

> Prefer an illustrated step-by-step walkthrough? Read the **[5-Min Guide](https://jiaqi.chat/en/cuekey/guide/)** on [jiaqi.chat](https://jiaqi.chat/cuekey/), or check the [Chinese Tech Handbook](https://confluence.jiaqi.chat/pages/viewpage.action?pageId=161153045) for full technical details.

1. **Download & Install**: Grab `CueKey-v2.6.0.apk` (`~57 MB`) from [GitHub Releases](https://github.com/shaojiaqi/CueKey/releases/latest) and install on Android 8.0+ (Android 11+ recommended for optional One-Tap In-Memory Capture). Future releases can be installed directly via **Appearance & System → Check for Updates**.
2. **Configure Your Own API Key (BYOK)**:
   - Open **CueKey** → **Models & Voice** tab → tap the SiliconFlow preset (or enter any OpenAI-compatible Base URL such as `https://api.siliconflow.cn/v1` or `https://api.openai.com/v1`).
   - Example SiliconFlow stack:
     - Primary Text: `deepseek-ai/DeepSeek-V4.1-Flash`
     - Fallback Text: `Qwen/Qwen3-30B-A3B-Instruct-2507`
     - Vision (on-demand VL): `Qwen/Qwen3-VL-30B-A3B-Instruct`
     - Cloud ASR: `FunAudioLLM/SenseVoiceSmall` or `Qwen/Qwen3-ASR-1.7B` (recommended for cloud Shanghainese)
   - Paste your API key → **Save** → **Test Connection**.
   - *(Optional)* Under **Voice Recognition Engine**, switch to **Local Offline** and download **SenseVoice** (~155 MB, ZH/EN/YUE) and/or **WenetSpeech-Wu** (~111 MB, Shanghainese/Wu) on demand for zero-token dictation.
3. **Enable Keyboard & Permissions**:
   - In the **Home** tab, tap **1. Enable CueKey** and **2. Switch Keyboard**.
   - Grant **Microphone** (Hold-to-Talk & Voice Polish) and **Photos/Media** (reading latest screenshots when Accessibility is off).
   - *(Optional, off by default)* Enable **One-Tap Accessibility Capture** under **System → One-Tap Accessibility Capture** (or Home Quick Setup) for zero-gallery-write instant RAM capture. On Android 13+ sideloaded installs, follow the built-in 2-step **Restricted Settings** guide (`App Info → ⋮ → Allow restricted settings` → `Accessibility Settings`); CueKey auto-detects and refreshes status on return, and disabling it smoothly falls back to gallery reading.
4. **Try It Immediately**: Tap the built-in **Live Sandbox** text field on the Home tab to test screenshot/clipboard analysis, cross-lingual replies, `@#` quick symbols, and Hold-to-Talk right away.

---

## Build from Source

### Prerequisites
- **JDK 17** (e.g. Eclipse Temurin 17)
- **Android SDK**: `platforms;android-35`, `build-tools;35.0.0`
- Create a git-ignored `local.properties` in the repository root:
  ```properties
  sdk.dir=/path/to/Android/sdk
  ```

### Test & Build Debug APK
```sh
./gradlew testDebugUnitTest assembleDebug
```
Runs **174 passing unit tests** (including `DashboardDeclutterPolicy` state-machine & layout tests, 24/24 adversarial multi-IM OCR benchmarks, cross-platform golden differential & 2×100 deterministic property tests, plus 6 live-API tests skipped unless `SILICONFLOW_API_KEY` is set; 180 total) and emits `app/build/outputs/apk/debug/app-debug.apk` (~58.9 MB, bundling offline ML Kit Chinese OCR models and Sherpa-ONNX native libraries while keeping both SenseVoice ~155 MB and WenetSpeech-Wu ~111 MB weights strictly on-demand). Also verified automatically via GitHub Actions (`android-ci`) together with a deterministic secret leak scan.

### Install via ADB
```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant com.cuekey.keyboard android.permission.READ_MEDIA_IMAGES
adb shell pm grant com.cuekey.keyboard android.permission.RECORD_AUDIO
adb shell ime enable com.cuekey.keyboard/.ime.AiReplyInputMethodService
adb shell ime set com.cuekey.keyboard/.ime.AiReplyInputMethodService
```

### Declarative E2E Tests (Maestro)
With [Maestro CLI](https://maestro.mobile.dev/) installed and an Android device/emulator connected via ADB (auto-detected, or set `ANDROID_SERIAL`), run the non-destructive `.maestro/` E2E suite (4-tab navigation, 3-engine voice controls, appearance/updates/QR dialogs, and local Live Sandbox IME smoke check):
```sh
./scripts/maestro_qa.sh
```
Reports and screenshots are saved under the git-ignored `app/build/maestro-qa/` directory.

---

## Privacy & Security Pledge

- **Zero Relay Servers**: All model and ASR calls go directly from your device to the endpoint you configure. CueKey runs no backend and collects no telemetry.
- **Hardware-Backed Encryption**: API keys and your personal `SelfProfile` are stored locally in `EncryptedSharedPreferences` backed by Android Keystore (`AES256-GCM`).
- **Strict Permission Boundaries**: The optional `ScreenCaptureAccessibilityService` stays **off by default** and triggers **only once in RAM** when you explicitly opt in and tap Screenshot / Capture on the keyboard via Android 11+ `AccessibilityService.takeScreenshot()` (**0 gallery writes, never saved to disk**). It enforces `canRetrieveWindowContent="false"` + `canTakeScreenshot="true"` — it **cannot** read third-party app view hierarchies, **never** monitors in background, **never** auto-uploads, and **never** clicks or auto-sends messages.
- **Key-Stripped Backups**: Local JSON backups (`cuekey-backup.json`) automatically strip all API keys before export so you can safely migrate personas and ScenarioPacks across devices.

---

## Open-Core & Sustainability

CueKey's Android client, `InputMethodService` core, Judge-First pipeline, on-device OCR parser, local VAD engine, and built-in `ScenarioPack` JSON format are **100% open source under the MIT License** and fully usable with your own API key forever.

If managed cloud relays, curated vertical ScenarioPack marketplaces, or cross-device encrypted sync are introduced in the future, they will remain strictly optional value-added services — never paywalling local BYOK functionality.

---

## Acknowledgments & Disclaimer

- Licensed under the [MIT License](LICENSE) — Copyright © 2026 Jiaqi Shao.
- See [NOTICE](NOTICE) for third-party attributions: inspired by the minimal, non-invasive `InputMethodService` + clipboard + `commitText` interaction paradigm of [jev-chat/jev-chat-jarvis](https://github.com/jev-chat/jev-chat-jarvis) & [jev-chat/jev-chat-jarvis-simple](https://github.com/jev-chat/jev-chat-jarvis-simple) (MIT License), with offline Chinese OCR powered by Google ML Kit and optional offline ASR powered by `k2-fsa/sherpa-onnx`.
- **Disclaimer**: AI-generated situational assessments, replies, and domain-specific ScenarioPack suggestions (including Nutritionist and Legal/Compliance packs) are provided for reference only and do not constitute professional medical, legal, or financial advice. Users are solely responsible for reviewing and sending any message.

---

## Feedback & Support

Questions, feature ideas, bug reports, or want to buy the author a coffee to support continued open-source development? Reach out or sponsor via WeChat:

| Contact Author (Feedback & Suggestions) | Sponsor Open-Source Development |
| :---: | :---: |
| <img src="docs/assets/wechat_contact_qr.jpg" alt="WeChat Contact QR" width="220" /> | <img src="docs/assets/wechat_sponsor_qr.jpg" alt="WeChat Sponsor QR" width="220" /> |
| Scan on WeChat to share feedback or ideas | Scan on WeChat to support CueKey |
