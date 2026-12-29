# CueKey Android Engineering Review & Verification Checklist (`REVIEW.md`)

> Baseline branch guardrail for `shaojiaqi/CueKey` (Android). Every PR / release review MUST check the diff against this baseline copy on `main` and pass the standard `verify` entrypoints below.

## Standard `verify` Entrypoints

```sh
# 1. Fast JVM unit, cross-platform golden differential & property-based suite (mandatory on every change)
./gradlew testDebugUnitTest

# 2. Build check (mandatory whenever Android production code or resources change)
./gradlew assembleDebug

# 3. Real-device declarative E2E QA via Maestro (auto-detects ADB device / ANDROID_SERIAL)
./scripts/maestro_qa.sh
```

---

## High-Hit Diff Review Checklist (`Trigger Path/Pattern → Must Check → Historical Incident`)

1. **`PcmWavVoiceRecorder.kt` / `VoiceAudioUtils.kt` (AudioRecord / VAD / Voice Feedback)**
   - **Must check**: `AudioRecord` audio source prioritizes `MediaRecorder.AudioSource.MIC` (never prioritize `VOICE_RECOGNITION`, which disables AGC on Chinese OEM ROMs and yields silent PCM); keep 20 ms VAD low-gain threshold calibrated; guarantee visible loading and actionable error states across every voice failure path (too short, silent, network/ASR failure).
   - **Historical incident**: `v2.0.1` voice press-to-talk produced zero text and zero visible status/error feedback on real devices.

2. **`LocalAsrModelManager.kt` / `MainActivity.kt` (On-Demand Offline ASR Download & Coroutines)**
   - **Must check**: Guard coroutine UI state transitions under `Dispatchers.Main.immediate` with an explicit `isDownloadingLocalModel` / active-model state flag so progress bars and cancel actions never disappear due to launch-ordering races; offline ASR weights (SenseVoice / WenetSpeech-Wu) MUST remain strictly on-demand downloads and NEVER be bundled into `app/src/main/assets/` or the APK.
   - **Historical incident**: `v2.2.0` downloading local offline SenseVoice model showed no progress bar due to `Dispatchers.Main.immediate` state race.

3. **`ScreenshotReader.kt` / `ScreenshotSelector.kt` / MediaStore Query**
   - **Must check**: Handle `IS_PENDING=1` and `SIZE=0` with short bounded retry/polling; never rely on SQL `sortOrder` `LIMIT` alone on Chinese OEM ROMs—sort candidate rows in Kotlin by unified millisecond timestamp `max(DATE_TAKEN, DATE_ADDED*1000, DATE_MODIFIED*1000)` and `_ID` descending; detect Android 14/15 `READ_MEDIA_VISUAL_USER_SELECTED` partial photo access; keep stale-screenshot warnings (`> 60s` / 3-tier freshness guard) intact.
   - **Historical incident**: `v1.5.1` switching apps and reading screenshots returned an 8-minute-old screenshot from another chat on non-Pixel Chinese ROMs.

4. **`AiReplyInputMethodService.kt` / `CrossTalkSessionGuard.kt` (Cross-Talk Isolation)**
   - **Must check**: Switching persona, detecting a new OCR contact header, or changing foreground host `packageName` MUST immediately clear stale reply candidates, judge banners, and Ask AI context; top-bar unread count badges (`(3)`, `99+`, `268`) MUST never become the detected contact name.
   - **Historical incident**: `v1.5.1` cross-chat bleed carried candidates/persona from a previous conversation into a newly opened chat.

5. **`ChatScreenshotLayoutParser.kt` / `OfflineScreenshotOcrEngine.kt` (iOS/Android OCR Layout Parity)**
   - **Must check**: Preserve wide green `SELF` bubbles with short wrapped tails starting at `leftRatio >= 0.15f`; filter WeChat group pinned announcement banners directly below group headers; fold neutral-gray reply quote bars underneath `SELF`/`OTHER` bubbles into their parent message; drop stray embedded screenshot microtext (`heightRatio <= 0.0095f`) and sticker/emoji OCR shards (`小）`, `ZZZ`) while keeping 3+ line dense screenshot thumbnails isolated; do not misparse non-chat system settings pages as conversations. Verify against `app/src/test/resources/shared_golden_corpus.json`.
   - **Historical incident**: Cross-platform OCR drift misattributed wide self-bubble tails, leaked group pinned banners / sticker shards, or split gray quote bars into fake `[对方]` turns.

6. **`PromptBuilder.kt` / `CandidateSanitizer.kt` / `TimeContextProvider.kt` (Perspective, Punctuation & Time)**
   - **Must check**: Keep the first-person voice polish perspective lock (user speech is ALWAYS `[我]`, never answered as `[对方]`); keep trailing-`[我]` first-person follow-up lock (never reply to oneself); preserve natural internal Chinese commas `，` and question marks `？` in both prompts/Few-Shots and sanitizer (strip only formal trailing `。` in informal `friends`/`dating` scenarios, never replace commas with spaces); keep sanitizer strictly idempotent (`clean(clean(x)) == clean(x)`); preserve real-time cross-day date/period anchoring.
   - **Historical incident**: `v2.2.0` voice polish on `"WhatsApp也能用啊"` flipped perspective and answered the user as the other party; early Few-Shots substituted spaces for natural Chinese punctuation.

7. **`LocalBackupCodec.kt` / `Models.kt` (`AiConfig` / `AppBackupBundle` Compatibility)**
   - **Must check**: Backward-compatible decoding of minimal legacy v1.0 `cuekey-backup.json` files (missing newer optional fields use safe defaults) AND bidirectional interoperability with iOS `cuekey-backup.json` containing iOS-specific fields (`ignoreUnknownKeys = true`, `coerceInputValues = true`); exported backups MUST always enforce `apiKeysExcluded = true` and omit every API key.
   - **Historical incident**: Cross-platform or version-skewed backups failing deserialization when new config fields or platform-specific keys are added.

8. **`QuickSymbolCatalog.kt` / `AiReplyInputMethodService.kt` (Undo Buffer Isolation)**
   - **Must check**: Committing single punctuation, `@`, or numeric pad characters MUST call `commitText(symbol, 1)` without overwriting `lastCommittedText` candidate/voice undo state.
   - **Historical incident**: Inserting `@` or a symbol overwrote the undo buffer for previously committed AI candidates or voice dictation.

9. **Anti-Weakening & 3-Round Stop-Loss Discipline (Anthropic Meta-Verification)**
   - **Must check**: Review every diff against `main`'s `REVIEW.md`. Strictly forbid deleting tests, relaxing assertions, bypassing golden corpus cases, or paper-over fixes (`Thread.sleep` / blind retries) to turn red checks green. If the same verification gate fails after **3 consecutive fix rounds**, stop immediately and escalate to a human with root-cause diagnostics.
   - **Historical incident**: Test dilution hides regressions instead of surfacing real product bugs.

10. **Security, Privacy & Pixel 8 Remote Test Discipline**
    - **Must check**: Zero API keys (`pk-`, `sk-`), zero `local.properties`, zero `.env` secrets, zero `.aar`/`.onnx` binaries, and zero real private chat screenshots or personal WeChat IDs in git history or test fixtures. On Pixel 8 (`43290DLJH003U3`), preserve `stay_on_while_plugged_in=3` and `screen_brightness=1`, use `adb install -r` to protect BYOK keys, and never interact with real external chats.
    - **Historical incident**: Accidental secret/private-data leakage or remote test device entering lock/sleep state mid-QA.
