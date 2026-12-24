<div align="center">

# CueKey · 分寸键盘

**Judge first, then reply — a pluggable Scenario-Pack Android AI keyboard with on-device offline OCR, cross-lingual voice polish, and BYOK privacy.**

[![Release](https://img.shields.io/github/v/release/shaojiaqi/CueKey?style=flat-square&color=4f6f44)](https://github.com/shaojiaqi/CueKey/releases/tag/v2.2.0)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%208.0%2B%20(11%2B%20One--Tap%20Capture)-3ddc84?style=flat-square&logo=android&logoColor=white)](#quick-start)
[![Tests](https://img.shields.io/badge/Unit%20Tests-90%20Passing-brightgreen?style=flat-square)](#build-from-source)

**English** | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md)

[Download APK (v2.2.0)](https://github.com/shaojiaqi/CueKey/releases/tag/v2.2.0) · [Features](#key-capabilities) · [Screenshots](#real-device-screenshots) · [Quick Start](#quick-start) · [Privacy Pledge](#privacy--security-pledge)

</div>

---

## Why CueKey?

Most "AI reply keyboards" make the same four mistakes:
- **No situational judgment**: They react to a single pasted line with generic, overly eager, or cringe-worthy replies that misread subtext, timing, or relationship boundaries.
- **Locked-in cloud subscriptions**: They force you into opaque monthly memberships with proprietary relay servers and no control over which model runs.
- **Privacy-hostile screen scraping**: They read third-party app accessibility trees or upload raw chat screenshots directly to third-party servers by default.
- **Awkward cross-lingual & voice ergonomics**: They bury voice input in tiny buttons, burn ASR tokens on silent accidental taps, or leave you guessing whether an AI-generated foreign reply actually means what you intended.

**CueKey** is built from first principles as a standard Android `InputMethodService`:
- **Judge before drafting**: Every reply starts with a structured situational assessment (intent, 0–9 risk score, blind spots, pacing advice, and cross-day time reasoning) before generating 2–3 concise, human-sounding candidates.
- **Zero app injection, never auto-sends**: Works in WeChat, Feishu/Lark, Telegram, WhatsApp, DingTalk, Tinder, ChatGPT, Claude, or any Android text box via standard `commitText()`. You always review and hit Send yourself.
- **BYOK (Bring Your Own Key)**: Connects directly from your phone to any OpenAI-compatible API endpoint (e.g. SiliconFlow, OpenAI, DeepSeek, local vLLM) — no CueKey relay server exists.

---

## Key Capabilities

### 1. Judge-First Pipeline & Cross-Day Time Awareness
- **Stage 1 (Judge)**: Outputs structured JSON in your native UI language — detected intent & confidence, 0–9 risk score with explicit red-flag warnings, subtext summary, pacing recommendation, and candidate facts (only saved to a contact profile if you explicitly check and confirm them).
- **Stage 2 (Draft)**: Generates 2–3 natural, anti-AI-slop replies constrained by your local **Self Profile** (real personal facts, style preferences, taboo words, and strict **anti-fabrication guard** enabled by default).
- **Real-Time Clock Anchor**: Preserves chat timestamps during OCR (e.g. `Yesterday 23:40`, `00:14`) and injects current local date/day/time-of-day so "tomorrow morning" mentioned last night is accurately reasoned as "this morning" today.
- **5-Minute Judge Cache & Model Failover**: "Refresh batch" reuses cached judgment to save latency and tokens; primary/fallback text models automatically fail over on `429` / `5xx` / timeout.

### 2. Pluggable `ScenarioPack` Ecosystem (AI-Era "Cell Dictionaries")
- Ships with 6 built-in Scenario Packs: `💘 Dating & Social`, `💼 Workplace`, `☕ Daily Friends`, `🥗 Nutritionist Consultation`, `⚖️ Legal & Compliance`, and `🤖 AI Prompt Assistant`.
- Judge dimensions, risk redlines, strategy tone pills, one-tap co-edit actions (including **Split into Two Messages**), and local FAQ snippets are 100% data-driven.
- Duplicate, customize, or import/export individual packs as clean JSON files.

### 3. 249ms On-Device Offline OCR + Optional Restrained One-Tap Capture
- **Offline ML Kit Chinese OCR** (`com.google.mlkit:text-recognition-chinese:16.0.1`): Runs completely on-device (~249ms warm start on Pixel 8), zero vision tokens, works without Google Play Services, and **pure-text screenshots never leave your phone**.
- **Deterministic Chat Layout Parser**: Strips status bars, bottom input bars, WeChat unread badges (`268`, `99+`), and accidental keyboard regions; uses bubble geometry and background color cues to distinguish `[Other]` vs `[Me]`, auto-detects the top-bar contact name to switch profiles, and guards against cross-talk when switching apps/contacts.
- **Optional One-Tap In-Memory Capture (Android 11+)**: Disabled by default. If you opt in to `ScreenCaptureAccessibilityService` (strictly declaring `canRetrieveWindowContent="false"` and `canTakeScreenshot="true"`), tapping **One-Tap Capture** automatically hides the keyboard → takes an in-memory screenshot (zero gallery writes, zero disk writes) → restores the keyboard and runs offline OCR.
- **On-Demand Cloud VL Fallback**: For image-heavy chats or stickers (`< 12` OCR chars), tap **Use VL** to reuse the same in-memory frame with a multimodal model (e.g. `Qwen/Qwen3-VL-30B-A3B-Instruct`).

### 4. Cross-Lingual Communication & Golden-Thumb Voice Engine
- **Native Gist + Back-Translation Verification**: Automatically detects the other party's language, shows a native-language **Meaning (Gist)** inside the Judge card, drafts idiomatic replies in the target language (`Auto / Mandarin / HK Cantonese / English`), and renders a light-gray native back-translation underneath. **Tapping a candidate strictly commits ONLY the target-language reply text — never the back-translation.**
- **Ergonomic Voice-First State Machine**: Idle mode pairs compact `56dp` 2×2 action cards with a full-width golden-thumb **Press-to-Talk Hero Panel** (live dB & bar loudness meter, `[Direct | Polish]` toggle, slide up to cancel). In Result / Ask AI modes, it collapses smoothly to a comfortable `50dp` voice bar.
- **3-Engine Voice Recognition (v2.2.0 — 0-Token Offline Ready)**: Freely switch between:
  1. **Cloud ASR** (default): OpenAI-compatible `/v1/audio/transcriptions` (`SenseVoiceSmall` / `Qwen3-ASR-1.7B`).
  2. **System On-Device Speech**: Android 12+ `SpeechRecognizer.createOnDeviceSpeechRecognizer` (`0 MB`, `0 tokens`) with real-time device capability detection.
  3. **Local Sherpa-ONNX SenseVoice (On-Demand Offline)**: Downloads quantized `SenseVoice int8` (~155 MB archive, never bloated into the APK) directly to app-private storage (`filesDir/asr_models/sensevoice/`), delivering **89ms warm offline inference on Pixel 8** with ZH/EN/Cantonese auto-detection, auto-punctuation, and one-tap model deletion.
- **Speak Native → Polish into Target Language**: Hold to talk in `[Direct]` mode for instant dictation — or switch to `[Polish]` to speak your rough thoughts in your native language and get polished target-language replies with back-translation.
- **Local 20ms-Frame PCM Silence / VAD Guard**: Analyzes peak amplitude, overall RMS, and 20ms voiced frames on-device before uploading. True silence, ultra-quiet floor noise, or accidental taps are blocked locally with **0 ASR / LLM tokens spent** and explicit diagnostic feedback.

### 5. Material You DayNight, Trilingual UI & Anywhere "Ask AI"
- **Material 3 DayNight + Android 12+ Material You Dynamic Color**: Supports `System / Light / Dark` modes and `Material You Dynamic / Slate Blue / Warm Paper` palettes, synchronized live between the companion app and the IME.
- **Native Trilingual UI**: Full localization in **Simplified Chinese (`zh-CN`)**, **Hong Kong Cantonese (`zh-HK`)**, and **English (`en`)**.
- **Built-in "Ask AI" Multi-Turn Mode**: Toggle `Reply | Ask AI` on the keyboard top bar to query AI from your input box, voice, clipboard, or screenshot inside any app — responses stay strictly inside the keyboard panel until you choose Append, Replace, or Copy.
- **In-App GitHub Releases Auto-Update (v2.1.0)**: Quietly checks `shaojiaqi/CueKey` Releases (throttled to 6 hours on launch, non-intrusive Home banner only when newer) or manually under **Appearance & System**, streams verified APKs (`PK\x03\x04` magic-byte check) into app-private `cacheDir/updates/` with optional custom mirror prefix, and invokes Android's native installer via `FileProvider`.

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
[Multi-Source Input & Voice Engine]
  ├── Compact 2×2 Idle Cards: One-Tap Capture / Read Clipboard (+Append) / Check Draft / Icebreaker
  │     └── Default: On-device ML Kit Chinese OCR (249ms) -> ChatScreenshotLayoutParser (auto contact + [Other]/[Me])
  │     └── Fallback: On-demand Cloud VL (reuses single-slot in-memory Bitmap, 0 gallery writes)
  ├── Golden-Thumb Hold-to-Talk (Idle Hero Panel / 50dp Result Bar)
  │     └── 16kHz Mono PCM -> Local 20ms VAD Silence Guard (0-token block) -> /v1/audio/transcriptions
  │     └── [Direct] commitText (with Undo) | [Polish] native thought -> target-language candidates + back-translation
  └── Ask AI Multi-Turn Panel (Input / Voice / Clipboard / Screenshot -> Append / Replace / Copy)
          │
          ▼
[Stage 1 · Judge Layer] (Native UI Language + 5-min TTL Cache + Primary/Fallback Model Failover)
  ├── Track A (Default): OpenAI-compatible strict JSON situational judgment
  └── Track B (Optional): Native Jev /v1/systemone probabilistic judge (auto-fallback to Track A)
          │
          ├──▶ [Confirmed Memory] Candidate facts saved ONLY after explicit user checkbox confirmation
          ▼
[Stage 2 · Draft Layer]
  ScenarioPack (redlines + local FAQ) + SelfProfile (real facts + anti-fabrication guard)
  + Contact Persona + Real-Time Clock Anchor + Target Language (Auto / ZH / ZH_HK / EN)
          │
          ▼
[Safe Commit] commitText(candidate.text) ONLY (never back-translation, never auto-send)
```

---

## Quick Start

1. **Download & Install**: Grab `CueKey-v2.2.0.apk` from [GitHub Releases](https://github.com/shaojiaqi/CueKey/releases/tag/v2.2.0) and install on Android 8.0+ (Android 11+ recommended for optional One-Tap In-Memory Capture). Future updates can be downloaded and installed right inside **Appearance & System → Check for Updates**.
2. **Configure Your Own API Key (BYOK)**:
   - Open **CueKey** → **Models & Voice** tab → tap the SiliconFlow preset (or enter any OpenAI-compatible Base URL such as `https://api.siliconflow.cn/v1` or `https://api.openai.com/v1`).
   - Example SiliconFlow stack:
     - Primary Text: `deepseek-ai/DeepSeek-V4.1-Flash`
     - Fallback Text: `Qwen/Qwen3-30B-A3B-Instruct-2507`
     - Vision (on-demand VL): `Qwen/Qwen3-VL-30B-A3B-Instruct`
     - Cloud ASR: `FunAudioLLM/SenseVoiceSmall` or `Qwen/Qwen3-ASR-1.7B`
   - Paste your API key → **Save** → **Test Connection**.
3. **Enable Keyboard & Permissions**:
   - In the **Home** tab, tap **1. Enable CueKey** and **2. Switch Keyboard**.
   - Grant **Microphone** (for Hold-to-Talk & Voice Polish) and **Photos/Media** (for reading latest screenshots when Accessibility is off).
   - *(Optional)* Enable **CueKey One-Tap In-Memory Capture** in Android Accessibility settings for zero-gallery-write instant screenshot analysis.
4. **Try It Immediately**: Tap the built-in **Live Sandbox** text field on the Home tab to test screenshot/clipboard analysis, cross-lingual replies, and Hold-to-Talk right away.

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
The compiled APK is emitted at `app/build/outputs/apk/debug/app-debug.apk` (~50 MB due to bundled offline ML Kit Chinese OCR models and multi-ABI native libraries for instant, zero-Play-Services recognition).

### Install via ADB
```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant com.cuekey.keyboard android.permission.READ_MEDIA_IMAGES
adb shell pm grant com.cuekey.keyboard android.permission.RECORD_AUDIO
adb shell ime enable com.cuekey.keyboard/.ime.AiReplyInputMethodService
adb shell ime set com.cuekey.keyboard/.ime.AiReplyInputMethodService
```

---

## Privacy & Security Pledge

- **Zero Relay Servers**: All model and ASR calls go directly from your device to the endpoint you configure. CueKey runs no backend and collects no telemetry.
- **Hardware-Backed Encryption**: API keys and your personal `SelfProfile` are stored locally in `EncryptedSharedPreferences` backed by Android Keystore (`AES256-GCM`).
- **Strict Permission Boundaries**: The optional `ScreenCaptureAccessibilityService` enforces `canRetrieveWindowContent="false"` + `canTakeScreenshot="true"` — it **cannot** read third-party app view hierarchies, **never** writes screenshots to disk/gallery, and **never** clicks or auto-sends messages.
- **Key-Stripped Backups**: Local JSON backups (`cuekey-backup.json`) automatically strip all API keys before export so you can safely migrate personas and ScenarioPacks across devices.

---

## Open-Core & Sustainability

CueKey's Android client, `InputMethodService` core, Judge-First pipeline, on-device OCR parser, local VAD engine, and built-in `ScenarioPack` JSON format are **100% open source under the MIT License** and fully usable with your own API key forever.

If managed cloud relays, curated vertical ScenarioPack marketplaces, or cross-device encrypted sync are introduced in the future, they will remain strictly optional value-added services — never paywalling local BYOK functionality.

---

## Acknowledgments & Disclaimer

- Licensed under the [MIT License](LICENSE) — Copyright © 2026 Jiaqi Shao.
- See [NOTICE](NOTICE) for third-party attributions: inspired by the minimal, non-invasive `InputMethodService` + clipboard + `commitText` interaction paradigm of [jev-chat/jev-chat-jarvis](https://github.com/jev-chat/jev-chat-jarvis) & [jev-chat/jev-chat-jarvis-simple](https://github.com/jev-chat/jev-chat-jarvis-simple) (MIT License), with offline Chinese OCR powered by Google ML Kit.
- **Disclaimer**: AI-generated situational assessments, replies, and domain-specific ScenarioPack suggestions (including Nutritionist and Legal/Compliance packs) are provided for reference only and do not constitute professional medical, legal, or financial advice. Users are solely responsible for reviewing and sending any message.

---

## Feedback & Support

Questions, feature ideas, bug reports, or want to buy the author a coffee to support continued open-source development? Reach out or sponsor via WeChat:

| Contact Author (Feedback & Suggestions) | Sponsor Open-Source Development |
| :---: | :---: |
| <img src="docs/assets/wechat_contact_qr.jpg" alt="WeChat Contact QR" width="220" /> | <img src="docs/assets/wechat_sponsor_qr.jpg" alt="WeChat Sponsor QR" width="220" /> |
| Scan on WeChat to share feedback or ideas | Scan on WeChat to support CueKey |
