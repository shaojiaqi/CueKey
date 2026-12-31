package com.cuekey.keyboard.ime

import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.transition.Fade
import androidx.transition.TransitionManager
import com.cuekey.keyboard.R
import com.cuekey.keyboard.core.SharedHttpClients
import com.cuekey.keyboard.capture.AccessibilityCaptureException
import com.cuekey.keyboard.capture.CachedFrame
import com.cuekey.keyboard.capture.CaptureFailureReason
import com.cuekey.keyboard.capture.InMemoryScreenshotCache
import com.cuekey.keyboard.capture.ScreenCaptureAccessibilityService
import com.cuekey.keyboard.capture.ScreenshotCaptureRoute
import com.cuekey.keyboard.capture.ScreenshotRouteResolver
import com.cuekey.keyboard.core.AiApiClient
import com.cuekey.keyboard.core.ApiCallException
import com.cuekey.keyboard.core.AskAiSession
import com.cuekey.keyboard.core.ClipboardContextBuffer
import com.cuekey.keyboard.core.ContactPersonaMatcher
import com.cuekey.keyboard.core.CrossTalkResetReason
import com.cuekey.keyboard.core.CrossTalkSessionGuard
import com.cuekey.keyboard.core.FactMemoryMerger
import com.cuekey.keyboard.core.JudgeCache
import com.cuekey.keyboard.core.JudgeDraftPipeline
import com.cuekey.keyboard.core.KeyboardHeightCalculator
import com.cuekey.keyboard.core.ObservabilityHub
import com.cuekey.keyboard.core.ObservabilityStore
import com.cuekey.keyboard.core.OcrContactBindingAction
import com.cuekey.keyboard.core.PromptBuilder
import com.cuekey.keyboard.core.RefineSession
import com.cuekey.keyboard.core.RefineTurn
import com.cuekey.keyboard.core.TargetLanguageSwitchAction
import com.cuekey.keyboard.core.TargetLanguageSwitchCoordinator
import com.cuekey.keyboard.core.TelemetryEntryType
import com.cuekey.keyboard.core.TelemetryEvent
import com.cuekey.keyboard.media.ChatScreenshotLayoutParser
import com.cuekey.keyboard.media.OfflineScreenshotOcrEngine
import com.cuekey.keyboard.media.ScreenshotFreshnessTier
import com.cuekey.keyboard.media.ScreenshotReader
import com.cuekey.keyboard.media.ScreenshotSelector
import com.cuekey.keyboard.model.AssistMode
import com.cuekey.keyboard.model.JudgeResult
import com.cuekey.keyboard.model.LocalAsrModelType
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.PipelineResponse
import com.cuekey.keyboard.model.QuickRefineAction
import com.cuekey.keyboard.model.ReplyCandidate
import com.cuekey.keyboard.model.ReplyLanguage
import com.cuekey.keyboard.model.ScreenshotEngineMode
import com.cuekey.keyboard.model.VoiceEngineType
import com.cuekey.keyboard.storage.SecurePrefsRepository
import com.cuekey.keyboard.ui.MainActivity
import com.cuekey.keyboard.ui.ThemeAndLocaleHelper
import com.cuekey.keyboard.voice.LocalAsrModelManager
import com.cuekey.keyboard.voice.LocalSenseVoiceRecognizer
import com.cuekey.keyboard.voice.PcmWavVoiceRecorder
import com.cuekey.keyboard.voice.SystemVoiceAvailability
import com.cuekey.keyboard.voice.SystemVoiceSupportStatus
import com.cuekey.keyboard.voice.VoiceActivityDetector
import com.cuekey.keyboard.voice.VoiceHotwordReplacer
import com.cuekey.keyboard.voice.VoiceRecordingResult
import com.cuekey.keyboard.voice.VoiceStatusFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * CueKey V2.0 State-Machine AI Keyboard (InputMethodService):
 * - Material 3 DayNight + DynamicColors + Trilingual (ZH_CN / ZH_HK / EN) live theming.
 * - 3-Layer State Machine: Minimal Top Bar -> Idle (2x2 cards) / Result (Judge + Candidates + on-demand Co-Edit) / AskAI -> Always-reachable Voice (Direct / Polish) + Micro-Edit Bar.
 * - Never auto-sends; clicking any candidate strictly commits ONLY target-language `candidate.text` (never `backTranslation`).
 */
class AiReplyInputMethodService : InputMethodService() {

    private enum class KeyboardMode { REPLY, ASK_AI }
    private enum class ReplyPanelState { IDLE, RESULT }
    private enum class VoiceInputMode { DIRECT, POLISH }
    private enum class VoiceTarget { DIRECT_DICTATION, POLISH_VOICE, REFINE_REPLY, ASK_AI }

    private lateinit var repository: SecurePrefsRepository
    private val apiClient = AiApiClient()
    private val judgeCache = JudgeCache()
    private val observability: ObservabilityStore by lazy { ObservabilityHub.get(applicationContext) }
    private val pipeline by lazy { JudgeDraftPipeline(apiClient, judgeCache, observability = observability) }
    private val refineSession = RefineSession()
    private val clipboardBuffer = ClipboardContextBuffer(maxTurns = 5)
    private val crossTalkGuard = CrossTalkSessionGuard()
    private val askAiSession = AskAiSession(maxHistoryMessages = 10)
    private val langSwitchCoordinator = TargetLanguageSwitchCoordinator()
    private val configPrefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        rootView?.post {
            if (!rebuildInputViewIfThemeChanged()) {
                applyKeyboardHeight()
                refreshHeaderAndChips()
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeJob: Job? = null
    private var askJob: Job? = null
    private var voiceTranscribeJob: Job? = null
    private var voiceFeedbackResetJob: Job? = null
    private var voiceStopJob: Job? = null
    private var voiceStartJob: Job? = null
    private var idleReleaseJob: Job? = null
    private var backspaceRepeatJob: Job? = null
    private val voiceSessionSeq = java.util.concurrent.atomic.AtomicLong(0L)
    private lateinit var voiceRecorder: PcmWavVoiceRecorder
    private var speechRecognizer: SpeechRecognizer? = null

    private var themedContext: Context = this
    private var appliedThemeSignature: String = ""

    private var isListeningVoice = false
    private var isRecordingCloudVoice = false
    private var isTranscribingVoice = false
    private var holdToTalkActive = false
    private var holdToTalkCancelling = false
    private var holdToTalkDownY = 0f
    private var holdToTalkStartMs = 0L
    private var lastVoiceElapsedMs = 0L
    private var pendingVoiceRefineBase = ""
    private var voiceTarget = VoiceTarget.DIRECT_DICTATION
    private var voiceInputMode = VoiceInputMode.DIRECT
    private var currentMode = KeyboardMode.REPLY
    private var replyPanelState = ReplyPanelState.IDLE
    private var toolsDrawerExpanded = false
    private var coEditExpanded = false
    private var symbolsBarExpanded = false
    private var symbolsNumericMode = false
    private var numericPadAutoActive = false
    private var hasActiveCrossTalkAlert = false
    private var hasAppAutoSwitchedScenario = false
    private var lastResultSupportsVlFallback = false

    // Shared header & mode views
    private var rootView: View? = null
    private lateinit var middleCanvas: ViewGroup
    private lateinit var btnModeReply: TextView
    private lateinit var btnModeAskAi: TextView
    private lateinit var btnToggleTools: TextView
    private lateinit var btnHeaderSafetyCapsule: TextView
    private lateinit var toolsDrawer: LinearLayout
    private lateinit var toolsContextRow: LinearLayout
    private lateinit var btnHideForScreenshot: TextView
    private lateinit var replyHeaderControls: LinearLayout
    private lateinit var askHeaderControls: LinearLayout
    private lateinit var replyModeContainer: LinearLayout
    private lateinit var askAiModeContainer: LinearLayout

    // Tools drawer controls (Scenario/Persona, Target Lang, Clear, Secondary actions)
    private lateinit var btnContextPicker: TextView
    private lateinit var btnTargetLang: TextView
    private lateinit var btnPrivacyClear: TextView
    private lateinit var btnToolsRewrite: TextView
    private lateinit var btnToolsClipboard: TextView
    private lateinit var btnToolsDraft: TextView
    private lateinit var btnToolsIcebreaker: TextView

    // Context status & overlay picker
    private lateinit var contextStatusRow: LinearLayout
    private lateinit var btnBackToIdle: TextView
    private lateinit var tvContextBanner: TextView
    private lateinit var btnQuickTypoFix: TextView
    private lateinit var btnQuickCreatePersona: TextView
    private lateinit var btnFallbackToVl: TextView
    private lateinit var btnToggleCoEdit: TextView
    private lateinit var numericPadContainer: LinearLayout
    private lateinit var numericPadGrid: LinearLayout
    private lateinit var btnNumericExitToAi: TextView
    private lateinit var contextPickerOverlay: LinearLayout
    private lateinit var btnCloseContextPicker: TextView
    private lateinit var btnPickerCreatePersona: TextView
    private lateinit var pickerScenarioList: LinearLayout
    private lateinit var pickerPersonaList: LinearLayout
    private lateinit var targetLangMenuOverlay: FrameLayout
    private lateinit var targetLangMenuList: LinearLayout

    // Idle 2-physical-key primary cockpit + hold-to-talk hero views
    private lateinit var idleActionGrid: LinearLayout
    private lateinit var coolDownIdleStrip: LinearLayout
    private lateinit var tvCoolDownIdleText: TextView
    private lateinit var btnCoolDownRecall: TextView
    private lateinit var btnCoolDownDiscard: TextView
    private lateinit var idleFollowUpsScroll: HorizontalScrollView
    private lateinit var idleFollowUpsContainer: LinearLayout
    private lateinit var cardIdleScreenshot: LinearLayout
    private lateinit var tvIdleScreenshotTitle: TextView
    private lateinit var tvIdleScreenshotSub: TextView
    private lateinit var btnIdleAppendClip: TextView
    private lateinit var idleVoiceHeroCard: LinearLayout
    private lateinit var tvHeroVoiceBadge: TextView
    private lateinit var btnHeroHoldToTalk: LinearLayout
    private lateinit var ivHeroMic: ImageView
    private lateinit var heroVoiceWaveform: VoiceWaveformView
    private lateinit var pbHeroVoiceLoading: ProgressBar
    private lateinit var tvHeroVoiceTitle: TextView
    private lateinit var tvHeroVoiceSub: TextView

    // Result state & co-edit drawer views
    private lateinit var resultPanelContainer: LinearLayout
    private lateinit var coEditDrawer: LinearLayout
    private lateinit var toneChipsContainer: LinearLayout
    private lateinit var quickRefineContainer: LinearLayout
    private lateinit var quickFollowUpsScroll: HorizontalScrollView
    private lateinit var quickFollowUpsContainer: LinearLayout
    private lateinit var rewriteStepBanner: LinearLayout
    private lateinit var tvRewriteTarget: TextView
    private lateinit var btnApplyRewrite: TextView
    private lateinit var btnCancelRewrite: TextView
    private lateinit var loadingContainer: LinearLayout
    private lateinit var tvLoadingStatus: TextView
    private lateinit var btnStopRequest: TextView
    private lateinit var panelScrollView: ScrollView
    private lateinit var errorStateCard: LinearLayout
    private lateinit var errorRecoveryRow: LinearLayout
    private lateinit var tvPlaceholder: TextView
    private lateinit var staleScreenshotCard: LinearLayout
    private lateinit var tvStaleCardTitle: TextView
    private lateinit var tvStaleCardBody: TextView
    private lateinit var btnStaleForceRead: TextView
    private lateinit var btnStaleHideAndCapture: TextView
    private lateinit var judgeCard: LinearLayout
    private lateinit var tactRiskGauge: TactRiskGaugeView
    private lateinit var judgeDetailsContainer: LinearLayout
    private lateinit var judgeRestraintRow: LinearLayout
    private lateinit var tvMirrorBadge: TextView
    private lateinit var btnCoolDownHold: TextView
    private lateinit var tvJudgeIntent: TextView
    private lateinit var tvJudgeRisk: TextView
    private lateinit var tvJudgePacing: TextView
    private lateinit var tvJudgeMeta: TextView
    private lateinit var tvJudgeOriginalGist: TextView
    private lateinit var tvCautionBanner: TextView
    private lateinit var tvJudgeSubtext: TextView
    private lateinit var tvJudgeRiskReason: TextView
    private lateinit var tvNoReplyHint: TextView
    private lateinit var factConfirmCard: LinearLayout
    private lateinit var factConfirmHeader: LinearLayout
    private lateinit var tvFactSummaryTitle: TextView
    private lateinit var btnToggleFactPreview: TextView
    private lateinit var factConfirmBody: LinearLayout
    private lateinit var factChipsContainer: LinearLayout
    private lateinit var btnConfirmFacts: TextView
    private lateinit var btnDismissFacts: TextView
    private var lastCoolDownRecallTapMs: Long = 0L
    private lateinit var candidatesContainer: LinearLayout

    // Ask AI mode views
    private lateinit var tvAskHeaderStatus: TextView
    private lateinit var btnAskNewChat: TextView
    private lateinit var btnAskFromInput: TextView
    private lateinit var btnAskVoice: TextView
    private lateinit var btnAskClipboard: TextView
    private lateinit var btnAskScreenshot: TextView
    private lateinit var askLoadingContainer: LinearLayout
    private lateinit var tvAskLoadingStatus: TextView
    private lateinit var btnAskStop: TextView
    private lateinit var askAiScrollView: ScrollView
    private lateinit var askEmptyCard: LinearLayout
    private lateinit var tvAskPlaceholder: TextView
    private lateinit var btnAskQuickSubtext: TextView
    private lateinit var btnAskQuickTranslate: TextView
    private lateinit var btnAskQuickShorten: TextView
    private lateinit var btnAskQuickRefuse: TextView
    private lateinit var btnAskQuickToneCheck: TextView
    private lateinit var btnAskQuickSummary: TextView
    private lateinit var askAiMessagesContainer: LinearLayout

    // Bottom voice, quick symbol strip & micro-edit bar
    private lateinit var voiceThumbBar: LinearLayout
    private lateinit var voiceModeToggleGroup: LinearLayout
    private lateinit var btnVoiceModeDirect: TextView
    private lateinit var btnVoiceModePolish: TextView
    private lateinit var btnHoldToTalk: TextView
    private lateinit var quickSymbolBar: HorizontalScrollView
    private lateinit var quickSymbolContainer: LinearLayout
    private lateinit var btnToggleSymbols: TextView
    private lateinit var btnUndoCommit: TextView
    private lateinit var btnBackspace: View
    private lateinit var btnClearInput: TextView
    private lateinit var btnSwitchKeyboard: TextView
    private lateinit var btnOpenSettings: TextView

    // Session state
    private var lastMode: AssistMode? = null
    private var lastContextText: String = ""
    private var lastJudge: JudgeResult? = null
    private var lastMirrorTelemetry: com.cuekey.keyboard.core.MirrorTelemetry? = null
    private var selectedToneName: String? = null
    private var lastCandidates: List<ReplyCandidate> = emptyList()
    private var lastVisionTranscript: String? = null
    private var lastProcessedScreenshotKey: String? = null
    private var lastAskScreenshotKey: String? = null
    private var lastScreenshotDetectedContactName: String? = null
    private var unmatchedDetectedContactName: String? = null
    private var pendingStaleForceCloudVl: Boolean = false
    private var approvedStaleScreenshotKey: String? = null
    private var lastCommittedText: String = ""
    private var lastUndoRestoreText: String? = null
    private var pendingRewriteBase: String? = null
    private var currentHostPackage: String = ""
    private var lastAutoSwitchedHostPackage: String = ""
    private val pendingFactSelections = LinkedHashMap<String, Boolean>()

    override fun onCreate() {
        super.onCreate()
        repository = SecurePrefsRepository.getInstance(applicationContext)
        repository.warmupSecretsAsync()
        com.cuekey.keyboard.core.CoolDownHoldStore.init(applicationContext)
        voiceRecorder = PcmWavVoiceRecorder(applicationContext)
        crossTalkGuard.syncInitialPersona(repository.getActivePersonaId())
        repository.registerConfigChangeListener(configPrefListener)
    }

    override fun onCreateInputView(): View {
        return inflateThemedInputView()
    }

    private fun inflateThemedInputView(): View {
        val config = repository.getConfig()
        themedContext = ThemeAndLocaleHelper.createThemedImeContext(this, config)
        appliedThemeSignature = ThemeAndLocaleHelper.themeSignature(config, resources.configuration.uiMode)

        val view = LayoutInflater.from(themedContext).inflate(R.layout.ime_keyboard_view, null)
        rootView = view
        bindViews(view)
        setupClickListeners()
        applyImeWindowStyle(config, view)
        applyKeyboardHeight()
        applyKeyboardMode(currentMode)
        applyReplyPanelState(replyPanelState)
        applyVoiceInputMode(voiceInputMode)
        renderQuickSymbolBar()
        renderNumericPad()
        setSymbolsBarExpanded(symbolsBarExpanded)
        applyNumericPadVisibility(numericPadAutoActive)
        refreshHeaderAndChips()
        syncDashboardDeclutterState()
        renderAskAiHistory()
        if (lastJudge != null && replyPanelState == ReplyPanelState.RESULT) {
            renderJudgeOnly(lastJudge!!)
            if (lastCandidates.isNotEmpty()) {
                renderCandidates(lastCandidates, selectedToneName ?: "")
            }
        }
        return view
    }

    private fun applyImeWindowStyle(config: com.cuekey.keyboard.model.AiConfig, view: View) {
        val isNight = ThemeAndLocaleHelper.isNightActive(config, resources.configuration.uiMode)
        val canvasColor = ThemeAndLocaleHelper.resolveColor(
            themedContext,
            R.attr.cueCanvasBg,
            ContextCompat.getColor(themedContext, R.color.bg_ime)
        )
        window?.window?.let { win ->
            try {
                @Suppress("DEPRECATION")
                win.navigationBarColor = canvasColor
                WindowInsetsControllerCompat(win, win.decorView).isAppearanceLightNavigationBars = !isNight
            } catch (_: Exception) {
            }
        }
        val dp = themedContext.resources.displayMetrics.density
        val minBottom = (40 * dp).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val targetBottom = maxOf(navBottom + (4 * dp).toInt(), minBottom)
            if (v.paddingBottom != targetBottom) {
                v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, targetBottom)
            }
            insets
        }
    }

    private fun rebuildInputViewIfThemeChanged(): Boolean {
        val config = repository.getConfig()
        val sig = ThemeAndLocaleHelper.themeSignature(config, resources.configuration.uiMode)
        if (sig == appliedThemeSignature && rootView != null) return false
        val newView = inflateThemedInputView()
        setInputView(newView)
        return true
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        idleReleaseJob?.cancel()
        idleReleaseJob = null
        rebuildInputViewIfThemeChanged()
        val pkg = info?.packageName.orEmpty()
        currentHostPackage = pkg
        var bannerMessage: String? = null

        val hostResetReason = crossTalkGuard.onHostPackageObserved(pkg)
        if (hostResetReason == CrossTalkResetReason.HOST_APP_CHANGED) {
            val hadQueue = clipboardBuffer.count() > 0 || lastJudge != null || lastContextText.isNotEmpty()
            resetContextForCrossTalk(hostResetReason, cancelActiveJob = true)
            if (hadQueue) {
                hasActiveCrossTalkAlert = true
                bannerMessage = "防串台：切换应用已自动清空上轮队列与上下文"
            } else {
                hasActiveCrossTalkAlert = false
            }
        }

        val personaResetReason = crossTalkGuard.onPersonaActivated(
            newPersonaId = repository.getActivePersonaId(),
            fromOcrAutoSwitch = false
        )
        if (personaResetReason == CrossTalkResetReason.PERSONA_MANUALLY_SWITCHED) {
            resetContextForCrossTalk(personaResetReason, cancelActiveJob = true)
        }

        if (pkg.isNotEmpty() && pkg != lastAutoSwitchedHostPackage) {
            lastAutoSwitchedHostPackage = pkg
            val resolved = repository.resolveScenarioPackForPackage(pkg)
            if (resolved != null && resolved.id != repository.getActiveScenarioPackId()) {
                repository.setActiveScenarioPackId(resolved.id)
                selectedToneName = null
                lastJudge = null
                hasAppAutoSwitchedScenario = true
                bannerMessage = "防串台：已按当前应用切换为 ${resolved.shortTitle()}"
            } else if (resolved == null) {
                hasAppAutoSwitchedScenario = false
            }
        }
        if (rootView != null) {
            applyImeWindowStyle(repository.getConfig(), rootView!!)
            clearTransientVoiceFeedback()
            refreshCoolDownIdleBanner()
            applyKeyboardHeight()
            refreshHeaderAndChips()
            val shouldShowNumeric = NumericInputDetector.shouldAutoShowNumericPad(info?.inputType ?: 0)
            applyNumericPadVisibility(shouldShowNumeric)
            syncDashboardDeclutterState()
            if (!bannerMessage.isNullOrBlank()) {
                setReplyStatusBanner(bannerMessage)
            }
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        // Release mic & audio focus immediately whenever keyboard hides or loses focus
        voiceSessionSeq.incrementAndGet()
        voiceStartJob?.cancel()
        stopVoiceListening()
        clearTransientVoiceFeedback()
        toolsDrawerExpanded = false
        if (rootView != null) {
            toolsDrawer.visibility = View.GONE
            contextPickerOverlay.visibility = View.GONE
            targetLangMenuOverlay.visibility = View.GONE
            syncDashboardDeclutterState()
        }
        // Schedule delayed release of heavy native OCR / local ASR engines off Main Thread after 45s idle
        idleReleaseJob?.cancel()
        idleReleaseJob = serviceScope.launch(Dispatchers.IO) {
            delay(45_000L)
            OfflineScreenshotOcrEngine.release()
            LocalSenseVoiceRecognizer.release()
            SharedHttpClients.evictIdleConnections()
        }
        super.onFinishInputView(finishingInput)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            observability.onAppBackgrounded()
            serviceScope.launch(Dispatchers.IO) {
                SharedHttpClients.evictIdleConnections()
            }
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            InMemoryScreenshotCache.clear()
            judgeCache.clear()
            serviceScope.launch(Dispatchers.IO) {
                OfflineScreenshotOcrEngine.release()
                LocalSenseVoiceRecognizer.release()
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!rebuildInputViewIfThemeChanged()) {
            applyKeyboardHeight()
        }
    }

    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return true
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onDestroy() {
        observability.onAppBackgrounded()
        repository.unregisterConfigChangeListener(configPrefListener)
        InMemoryScreenshotCache.clear()
        voiceRecorder.cancelAsync()
        voiceFeedbackResetJob?.cancel()
        voiceStopJob?.cancel()
        voiceStartJob?.cancel()
        idleReleaseJob?.cancel()
        backspaceRepeatJob?.cancel()
        voiceTranscribeJob?.cancel()
        stopVoiceListening()
        speechRecognizer?.destroy()
        speechRecognizer = null
        activeJob?.cancel()
        askJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun applyKeyboardHeight() {
        val root = rootView ?: return
        val screenHeightPx = resources.displayMetrics.heightPixels
        if (screenHeightPx <= 0) return
        val dp = resources.displayMetrics.density
        val minHeightPx = minOf((270 * dp).toInt(), (screenHeightPx * 0.55f).toInt())
        val percent = repository.getConfig().normalizedKeyboardHeightPercent()
        val targetHeightPx = KeyboardHeightCalculator.computeHeightPx(
            screenHeightPx = screenHeightPx,
            heightPercent = percent,
            minHeightPx = minHeightPx
        )
        val lp = root.layoutParams
        if (lp == null) {
            root.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                targetHeightPx
            )
        } else if (lp.height != targetHeightPx) {
            lp.height = targetHeightPx
            root.layoutParams = lp
        }
        root.requestLayout()
    }

    private fun resetContextForCrossTalk(
        reason: CrossTalkResetReason,
        cancelActiveJob: Boolean,
        clearInMemoryScreenshot: Boolean = true
    ) {
        if (reason == CrossTalkResetReason.NONE) return
        if (cancelActiveJob) {
            langSwitchCoordinator.invalidate()
            activeJob?.cancel()
            activeJob = null
        }
        if (clearInMemoryScreenshot) {
            InMemoryScreenshotCache.clear()
        }
        clipboardBuffer.clear()
        refineSession.clear()
        lastMode = null
        lastContextText = ""
        lastJudge = null
        lastMirrorTelemetry = null
        lastCandidates = emptyList()
        lastVisionTranscript = null
        selectedToneName = null
        lastUndoRestoreText = null
        pendingFactSelections.clear()
        lastScreenshotDetectedContactName = null
        unmatchedDetectedContactName = null
        lastResultSupportsVlFallback = false

        if (rootView != null) {
            if (cancelActiveJob) {
                setLoading(false)
            }
            hideQuickTypoFix()
            btnQuickCreatePersona.visibility = View.GONE
            cancelPendingRewrite()
            staleScreenshotCard.visibility = View.GONE
            judgeCard.visibility = View.GONE
            tvJudgeOriginalGist.visibility = View.GONE
            tvCautionBanner.visibility = View.GONE
            tvNoReplyHint.visibility = View.GONE
            factConfirmCard.visibility = View.GONE
            candidatesContainer.removeAllViews()
            errorStateCard.visibility = View.GONE
            errorRecoveryRow.removeAllViews()
            tvPlaceholder.visibility = View.GONE
            if (cancelActiveJob) {
                applyReplyPanelState(ReplyPanelState.IDLE)
            }
            renderToneChips()
            renderQuickRefineChips()
            updateIdleAppendBadge()
            syncDashboardDeclutterState()
        }
    }

    private fun bindViews(view: View) {
        middleCanvas = view.findViewById(R.id.middleCanvas)
        btnModeReply = view.findViewById(R.id.btnModeReply)
        btnModeAskAi = view.findViewById(R.id.btnModeAskAi)
        btnToggleTools = view.findViewById(R.id.btnToggleTools)
        btnHeaderSafetyCapsule = view.findViewById(R.id.btnHeaderSafetyCapsule)
        toolsDrawer = view.findViewById(R.id.toolsDrawer)
        toolsContextRow = view.findViewById(R.id.toolsContextRow)
        btnHideForScreenshot = view.findViewById(R.id.btnHideForScreenshot)
        replyHeaderControls = view.findViewById(R.id.replyHeaderControls)
        askHeaderControls = view.findViewById(R.id.askHeaderControls)
        replyModeContainer = view.findViewById(R.id.replyModeContainer)
        askAiModeContainer = view.findViewById(R.id.askAiModeContainer)

        btnContextPicker = view.findViewById(R.id.btnContextPicker)
        btnTargetLang = view.findViewById(R.id.btnTargetLang)
        btnPrivacyClear = view.findViewById(R.id.btnPrivacyClear)
        btnToolsRewrite = view.findViewById(R.id.btnToolsRewrite)
        btnToolsClipboard = view.findViewById(R.id.btnToolsClipboard)
        btnToolsDraft = view.findViewById(R.id.btnToolsDraft)
        btnToolsIcebreaker = view.findViewById(R.id.btnToolsIcebreaker)

        contextStatusRow = view.findViewById(R.id.contextStatusRow)
        btnBackToIdle = view.findViewById(R.id.btnBackToIdle)
        tvContextBanner = view.findViewById(R.id.tvContextBanner)
        btnQuickTypoFix = view.findViewById(R.id.btnQuickTypoFix)
        btnQuickCreatePersona = view.findViewById(R.id.btnQuickCreatePersona)
        btnFallbackToVl = view.findViewById(R.id.btnFallbackToVl)
        btnToggleCoEdit = view.findViewById(R.id.btnToggleCoEdit)
        numericPadContainer = view.findViewById(R.id.numericPadContainer)
        numericPadGrid = view.findViewById(R.id.numericPadGrid)
        btnNumericExitToAi = view.findViewById(R.id.btnNumericExitToAi)
        contextPickerOverlay = view.findViewById(R.id.contextPickerOverlay)
        btnCloseContextPicker = view.findViewById(R.id.btnCloseContextPicker)
        btnPickerCreatePersona = view.findViewById(R.id.btnPickerCreatePersona)
        pickerScenarioList = view.findViewById(R.id.pickerScenarioList)
        pickerPersonaList = view.findViewById(R.id.pickerPersonaList)
        targetLangMenuOverlay = view.findViewById(R.id.targetLangMenuOverlay)
        targetLangMenuList = view.findViewById(R.id.targetLangMenuList)

        idleActionGrid = view.findViewById(R.id.idleActionGrid)
        coolDownIdleStrip = view.findViewById(R.id.coolDownIdleStrip)
        tvCoolDownIdleText = view.findViewById(R.id.tvCoolDownIdleText)
        btnCoolDownRecall = view.findViewById(R.id.btnCoolDownRecall)
        btnCoolDownDiscard = view.findViewById(R.id.btnCoolDownDiscard)
        idleFollowUpsScroll = view.findViewById(R.id.idleFollowUpsScroll)
        idleFollowUpsContainer = view.findViewById(R.id.idleFollowUpsContainer)
        cardIdleScreenshot = view.findViewById(R.id.cardIdleScreenshot)
        tvIdleScreenshotTitle = view.findViewById(R.id.tvIdleScreenshotTitle)
        tvIdleScreenshotSub = view.findViewById(R.id.tvIdleScreenshotSub)
        btnIdleAppendClip = view.findViewById(R.id.btnIdleAppendClip)
        idleVoiceHeroCard = view.findViewById(R.id.idleVoiceHeroCard)
        tvHeroVoiceBadge = view.findViewById(R.id.tvHeroVoiceBadge)
        btnHeroHoldToTalk = view.findViewById(R.id.btnHeroHoldToTalk)
        ivHeroMic = view.findViewById(R.id.ivHeroMic)
        heroVoiceWaveform = view.findViewById(R.id.heroVoiceWaveform)
        pbHeroVoiceLoading = view.findViewById(R.id.pbHeroVoiceLoading)
        tvHeroVoiceTitle = view.findViewById(R.id.tvHeroVoiceTitle)
        tvHeroVoiceSub = view.findViewById(R.id.tvHeroVoiceSub)

        resultPanelContainer = view.findViewById(R.id.resultPanelContainer)
        coEditDrawer = view.findViewById(R.id.coEditDrawer)
        toneChipsContainer = view.findViewById(R.id.toneChipsContainer)
        quickRefineContainer = view.findViewById(R.id.quickRefineContainer)
        quickFollowUpsScroll = view.findViewById(R.id.quickFollowUpsScroll)
        quickFollowUpsContainer = view.findViewById(R.id.quickFollowUpsContainer)
        rewriteStepBanner = view.findViewById(R.id.rewriteStepBanner)
        tvRewriteTarget = view.findViewById(R.id.tvRewriteTarget)
        btnApplyRewrite = view.findViewById(R.id.btnApplyRewrite)
        btnCancelRewrite = view.findViewById(R.id.btnCancelRewrite)
        loadingContainer = view.findViewById(R.id.loadingContainer)
        tvLoadingStatus = view.findViewById(R.id.tvLoadingStatus)
        btnStopRequest = view.findViewById(R.id.btnStopRequest)
        panelScrollView = view.findViewById(R.id.panelScrollView)
        errorStateCard = view.findViewById(R.id.errorStateCard)
        errorRecoveryRow = view.findViewById(R.id.errorRecoveryRow)
        tvPlaceholder = view.findViewById(R.id.tvPlaceholder)
        staleScreenshotCard = view.findViewById(R.id.staleScreenshotCard)
        tvStaleCardTitle = view.findViewById(R.id.tvStaleCardTitle)
        tvStaleCardBody = view.findViewById(R.id.tvStaleCardBody)
        btnStaleForceRead = view.findViewById(R.id.btnStaleForceRead)
        btnStaleHideAndCapture = view.findViewById(R.id.btnStaleHideAndCapture)
        judgeCard = view.findViewById(R.id.judgeCard)
        tactRiskGauge = view.findViewById(R.id.tactRiskGauge)
        judgeDetailsContainer = view.findViewById(R.id.judgeDetailsContainer)
        judgeRestraintRow = view.findViewById(R.id.judgeRestraintRow)
        tvMirrorBadge = view.findViewById(R.id.tvMirrorBadge)
        btnCoolDownHold = view.findViewById(R.id.btnCoolDownHold)
        tvJudgeIntent = view.findViewById(R.id.tvJudgeIntent)
        tvJudgeRisk = view.findViewById(R.id.tvJudgeRisk)
        tvJudgePacing = view.findViewById(R.id.tvJudgePacing)
        tvJudgeMeta = view.findViewById(R.id.tvJudgeMeta)
        tvJudgeOriginalGist = view.findViewById(R.id.tvJudgeOriginalGist)
        tvCautionBanner = view.findViewById(R.id.tvCautionBanner)
        tvJudgeSubtext = view.findViewById(R.id.tvJudgeSubtext)
        tvJudgeRiskReason = view.findViewById(R.id.tvJudgeRiskReason)
        tvNoReplyHint = view.findViewById(R.id.tvNoReplyHint)
        factConfirmCard = view.findViewById(R.id.factConfirmCard)
        factConfirmHeader = view.findViewById(R.id.factConfirmHeader)
        tvFactSummaryTitle = view.findViewById(R.id.tvFactSummaryTitle)
        btnToggleFactPreview = view.findViewById(R.id.btnToggleFactPreview)
        factConfirmBody = view.findViewById(R.id.factConfirmBody)
        factChipsContainer = view.findViewById(R.id.factChipsContainer)
        btnConfirmFacts = view.findViewById(R.id.btnConfirmFacts)
        btnDismissFacts = view.findViewById(R.id.btnDismissFacts)
        candidatesContainer = view.findViewById(R.id.candidatesContainer)

        tvAskHeaderStatus = view.findViewById(R.id.tvAskHeaderStatus)
        btnAskNewChat = view.findViewById(R.id.btnAskNewChat)
        btnAskFromInput = view.findViewById(R.id.btnAskFromInput)
        btnAskVoice = view.findViewById(R.id.btnAskVoice)
        btnAskClipboard = view.findViewById(R.id.btnAskClipboard)
        btnAskScreenshot = view.findViewById(R.id.btnAskScreenshot)
        askLoadingContainer = view.findViewById(R.id.askLoadingContainer)
        tvAskLoadingStatus = view.findViewById(R.id.tvAskLoadingStatus)
        btnAskStop = view.findViewById(R.id.btnAskStop)
        askAiScrollView = view.findViewById(R.id.askAiScrollView)
        askEmptyCard = view.findViewById(R.id.askEmptyCard)
        tvAskPlaceholder = view.findViewById(R.id.tvAskPlaceholder)
        btnAskQuickSubtext = view.findViewById(R.id.btnAskQuickSubtext)
        btnAskQuickTranslate = view.findViewById(R.id.btnAskQuickTranslate)
        btnAskQuickShorten = view.findViewById(R.id.btnAskQuickShorten)
        btnAskQuickRefuse = view.findViewById(R.id.btnAskQuickRefuse)
        btnAskQuickToneCheck = view.findViewById(R.id.btnAskQuickToneCheck)
        btnAskQuickSummary = view.findViewById(R.id.btnAskQuickSummary)
        askAiMessagesContainer = view.findViewById(R.id.askAiMessagesContainer)

        voiceThumbBar = view.findViewById(R.id.voiceThumbBar)
        voiceModeToggleGroup = view.findViewById(R.id.voiceModeToggleGroup)
        btnVoiceModeDirect = view.findViewById(R.id.btnVoiceModeDirect)
        btnVoiceModePolish = view.findViewById(R.id.btnVoiceModePolish)
        btnHoldToTalk = view.findViewById(R.id.btnHoldToTalk)
        quickSymbolBar = view.findViewById(R.id.quickSymbolBar)
        quickSymbolContainer = view.findViewById(R.id.quickSymbolContainer)
        btnToggleSymbols = view.findViewById(R.id.btnToggleSymbols)
        btnUndoCommit = view.findViewById(R.id.btnUndoCommit)
        btnBackspace = view.findViewById(R.id.btnBackspace)
        btnClearInput = view.findViewById(R.id.btnClearInput)
        btnSwitchKeyboard = view.findViewById(R.id.btnSwitchKeyboard)
        btnOpenSettings = view.findViewById(R.id.btnOpenSettings)
    }

    private fun setupClickListeners() {
        ImeHaptics.attachPressScale(cardIdleScreenshot)
        ImeHaptics.attachPressScale(btnToggleTools, 0.96f)
        ImeHaptics.attachPressScale(btnToggleSymbols, 0.95f)
        ImeHaptics.attachPressScale(btnUndoCommit, 0.97f)
        ImeHaptics.attachPressScale(btnClearInput, 0.97f)
        ImeHaptics.attachPressScale(btnSwitchKeyboard, 0.97f)
        ImeHaptics.attachPressScale(btnOpenSettings, 0.95f)
        factConfirmHeader.setOnClickListener {
            ImeHaptics.subtleTick(it)
            val showBody = factConfirmBody.visibility != View.VISIBLE
            factConfirmBody.visibility = if (showBody) View.VISIBLE else View.GONE
            btnToggleFactPreview.text = if (showBody) "收起 ▴" else "查看确认 ▾"
            if (showBody) {
                panelScrollView.post { panelScrollView.fullScroll(View.FOCUS_DOWN) }
            }
        }

        btnModeReply.setOnClickListener {
            ImeHaptics.subtleTick(it)
            applyKeyboardMode(KeyboardMode.REPLY)
        }
        btnModeAskAi.setOnClickListener {
            ImeHaptics.subtleTick(it)
            applyKeyboardMode(KeyboardMode.ASK_AI)
        }
        btnToggleTools.setOnClickListener {
            ImeHaptics.subtleTick(it)
            setToolsDrawerExpanded(!toolsDrawerExpanded)
        }
        btnHeaderSafetyCapsule.setOnClickListener {
            ImeHaptics.subtleTick(it)
            hasActiveCrossTalkAlert = false
            hasAppAutoSwitchedScenario = false
            syncDashboardDeclutterState()
            toggleContextPicker()
        }
        btnHideForScreenshot.setOnClickListener {
            ImeHaptics.keyTap(it)
            setToolsDrawerExpanded(false)
            requestHideSelf(0)
            Toast.makeText(applicationContext, "已收起，截屏后点输入框读截图", Toast.LENGTH_SHORT).show()
        }

        // Merged ScenarioPack + Persona picker overlay
        btnContextPicker.setOnClickListener {
            ImeHaptics.subtleTick(it)
            toggleContextPicker()
        }
        btnCloseContextPicker.setOnClickListener {
            ImeHaptics.subtleTick(it)
            contextPickerOverlay.visibility = View.GONE
        }
        btnPickerCreatePersona.setOnClickListener {
            ImeHaptics.keyTap(it)
            contextPickerOverlay.visibility = View.GONE
            openPersonaCreationScreen(unmatchedDetectedContactName.orEmpty())
        }

        // Target reply language compact 5-in-1 popup menu
        btnTargetLang.setOnClickListener {
            ImeHaptics.subtleTick(it)
            toggleTargetLangMenu()
        }
        targetLangMenuOverlay.setOnClickListener { targetLangMenuOverlay.visibility = View.GONE }

        btnPrivacyClear.setOnClickListener {
            ImeHaptics.keyTap(it)
            setToolsDrawerExpanded(false)
            performPrivacyClear()
        }
        btnBackToIdle.setOnClickListener {
            ImeHaptics.subtleTick(it)
            applyReplyPanelState(ReplyPanelState.IDLE)
        }
        btnToggleCoEdit.setOnClickListener {
            ImeHaptics.subtleTick(it)
            val nextExpanded = !coEditExpanded
            if (nextExpanded && toolsDrawerExpanded) {
                setToolsDrawerExpanded(false)
            }
            setCoEditExpanded(nextExpanded)
            if (lastCandidates.isNotEmpty() &&
                errorStateCard.visibility != View.VISIBLE &&
                staleScreenshotCard.visibility != View.VISIBLE
            ) {
                renderCandidates(lastCandidates, selectedToneName ?: "")
            }
        }
        btnToolsRewrite.setOnClickListener {
            ImeHaptics.keyTap(it)
            val target = refineSession.currentTarget(lastCandidates)
            if (target.isNotBlank()) {
                setToolsDrawerExpanded(false)
                startPlainTextRewrite(target)
            }
        }
        judgeCard.setOnClickListener {
            ImeHaptics.subtleTick(it)
            beginSubtleTransition(resultPanelContainer)
            judgeDetailsContainer.visibility =
                if (judgeDetailsContainer.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        btnCoolDownHold.setOnClickListener {
            ImeHaptics.confirm(it)
            handleStashCoolDownHold()
        }
        btnCoolDownRecall.setOnClickListener {
            ImeHaptics.keyTap(it)
            handleRecallCoolDownHold()
        }
        btnCoolDownDiscard.setOnClickListener {
            ImeHaptics.subtleTick(it)
            com.cuekey.keyboard.core.CoolDownHoldStore.clear()
            refreshCoolDownIdleBanner()
            setReplyStatusBanner("已清空冷静舱暂存")
        }
        btnQuickTypoFix.setOnClickListener {
            ImeHaptics.keyTap(it)
            handleQuickVoiceTypoFix()
        }
        btnNumericExitToAi.setOnClickListener {
            ImeHaptics.subtleTick(it)
            applyNumericPadVisibility(false)
        }

        // Physical Key #1: Full-width One-Tap Screen Read / Auto-Analyze Hero Card
        cardIdleScreenshot.setOnClickListener {
            ImeHaptics.keyTap(it)
            setToolsDrawerExpanded(false)
            handleReadScreenshot(forceCloudVl = false, reuseInMemoryIfAvailable = false)
        }
        cardIdleScreenshot.setOnLongClickListener {
            ImeHaptics.voicePress(it)
            setToolsDrawerExpanded(false)
            handleReadScreenshot(forceCloudVl = true, reuseInMemoryIfAvailable = false)
            true
        }

        // Secondary & Advanced Controls inside Collapsible Tools Drawer
        btnToolsClipboard.setOnClickListener {
            ImeHaptics.keyTap(it)
            setToolsDrawerExpanded(false)
            handleReadClipboard()
        }
        btnIdleAppendClip.setOnClickListener {
            ImeHaptics.subtleTick(it)
            handleAppendClipboardOnly()
            updateIdleAppendBadge()
            renderQuickRefineChips()
        }
        btnToolsDraft.setOnClickListener {
            ImeHaptics.keyTap(it)
            setToolsDrawerExpanded(false)
            handleSmartDraftOrKeyword()
        }
        btnToolsIcebreaker.setOnClickListener {
            ImeHaptics.keyTap(it)
            setToolsDrawerExpanded(false)
            handleIcebreaker()
        }

        btnFallbackToVl.setOnClickListener {
            ImeHaptics.keyTap(it)
            setToolsDrawerExpanded(false)
            val staleApproved = approvedStaleScreenshotKey != null &&
                approvedStaleScreenshotKey == lastProcessedScreenshotKey
            val reuseInMemory = replyPanelState == ReplyPanelState.RESULT
            handleReadScreenshot(
                forceCloudVl = true,
                reuseInMemoryIfAvailable = reuseInMemory,
                allowStaleOverride = staleApproved
            )
        }
        btnStaleHideAndCapture.setOnClickListener {
            staleScreenshotCard.visibility = View.GONE
            applyReplyPanelState(ReplyPanelState.IDLE)
            requestHideSelf(0)
            Toast.makeText(applicationContext, "已收起，重新截屏后点输入框再点「读截图」", Toast.LENGTH_SHORT).show()
        }
        btnStaleForceRead.setOnClickListener {
            handleReadScreenshot(
                forceCloudVl = pendingStaleForceCloudVl,
                reuseInMemoryIfAvailable = false,
                allowStaleOverride = true
            )
        }
        btnQuickCreatePersona.setOnClickListener {
            openPersonaCreationScreen(unmatchedDetectedContactName.orEmpty())
        }

        btnConfirmFacts.setOnClickListener { handleConfirmFacts() }
        btnDismissFacts.setOnClickListener {
            pendingFactSelections.clear()
            factConfirmCard.visibility = View.GONE
        }

        btnApplyRewrite.setOnClickListener { handleApplyPlainTextRewrite() }
        btnCancelRewrite.setOnClickListener { cancelPendingRewrite() }

        btnStopRequest.setOnClickListener {
            langSwitchCoordinator.invalidate()
            activeJob?.cancel()
            activeJob = null
            if (isTranscribingVoice) {
                voiceTranscribeJob?.cancel()
                voiceTranscribeJob = null
                isTranscribingVoice = false
                resetHoldToTalkVisual()
            }
            setLoading(false)
            tvContextBanner.text = "已停止当前处理"
        }

        // Ask AI listeners
        btnAskNewChat.setOnClickListener {
            ImeHaptics.subtleTick(it)
            handleAskNewChat()
        }
        btnAskFromInput.setOnClickListener {
            ImeHaptics.keyTap(it)
            handleAskFromInput()
        }
        btnAskVoice.setOnClickListener {
            ImeHaptics.keyTap(it)
            toggleVoiceCapture(VoiceTarget.ASK_AI)
        }
        btnAskClipboard.setOnClickListener {
            ImeHaptics.keyTap(it)
            handleAskFromClipboard()
        }
        btnAskScreenshot.setOnClickListener {
            ImeHaptics.keyTap(it)
            handleAskFromScreenshot(forceCloudVl = false)
        }
        btnAskScreenshot.setOnLongClickListener {
            ImeHaptics.voicePress(it)
            handleAskFromScreenshot(forceCloudVl = true)
            true
        }
        btnAskQuickSubtext.setOnClickListener {
            ImeHaptics.keyTap(it)
            handleAskQuickStarter("请客观解读这句话的真实潜台词和需要注意的分寸边界：", "解读潜台词")
        }
        btnAskQuickTranslate.setOnClickListener {
            ImeHaptics.keyTap(it)
            handleAskQuickStarter("请把下面这段内容翻译成自然地道的日常英文，给出 2 个版本：", "地道英文")
        }
        btnAskQuickShorten.setOnClickListener {
            ImeHaptics.keyTap(it)
            handleAskQuickStarter("请帮我把下面这段话精简得更克制、自然、像真人随手打出来的：", "精简润色")
        }
        btnAskQuickRefuse.setOnClickListener {
            ImeHaptics.keyTap(it)
            handleAskQuickStarter("请帮我针对下面这段内容写 2 个体面、不伤和气但立场清晰的拒绝说法：", "体面拒绝")
        }
        btnAskQuickToneCheck.setOnClickListener {
            ImeHaptics.keyTap(it)
            handleAskQuickStarter("请帮我检查下面这段话有没有容易引发误会、说教或过于强硬的语气雷区：", "查语气雷区")
        }
        btnAskQuickSummary.setOnClickListener {
            ImeHaptics.keyTap(it)
            handleAskQuickStarter("请用 3 条以内短句提炼下面这段内容的核心诉求与关键信息：", "提炼重点")
        }
        btnAskStop.setOnClickListener {
            ImeHaptics.keyTap(it)
            askJob?.cancel()
            askJob = null
            setAskLoading(false)
            tvAskHeaderStatus.text = "已停止当前回答"
        }

        // Voice mode toggle (inside Tools drawer) + Hold-to-Talk + Micro-edit bar
        btnVoiceModeDirect.setOnClickListener {
            ImeHaptics.subtleTick(it)
            applyVoiceInputMode(VoiceInputMode.DIRECT)
        }
        btnVoiceModePolish.setOnClickListener {
            ImeHaptics.subtleTick(it)
            applyVoiceInputMode(VoiceInputMode.POLISH)
        }
        setupHoldToTalkListener()

        btnToggleSymbols.setOnClickListener {
            ImeHaptics.keyTap(it)
            setSymbolsBarExpanded(!symbolsBarExpanded)
        }
        btnToggleSymbols.setOnLongClickListener {
            ImeHaptics.voicePress(it)
            insertQuickSymbol("@", "@")
            true
        }

        btnUndoCommit.setOnClickListener {
            ImeHaptics.keyTap(it)
            undoLastCommit()
        }
        btnClearInput.setOnClickListener {
            ImeHaptics.keyTap(it)
            clearCurrentInputField()
            lastCommittedText = ""
            setStatusBannerForActiveMode("已清空输入框")
        }
        setupBackspaceLongPressListener()
        btnSwitchKeyboard.setOnClickListener {
            ImeHaptics.keyTap(it)
            switchToSystemKeyboard()
        }
        btnOpenSettings.setOnClickListener {
            ImeHaptics.keyTap(it)
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }

    private fun beginSubtleTransition(sceneRoot: ViewGroup?) {
        val target = sceneRoot ?: return
        try {
            val transition = Fade(Fade.IN).apply {
                duration = 140L
            }
            TransitionManager.beginDelayedTransition(target, transition)
        } catch (_: Exception) {
        }
    }

    private fun openPersonaCreationScreen(prefillName: String) {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("tab", "personas")
            if (prefillName.isNotBlank()) putExtra("prefill_persona_name", prefillName)
        }
        startActivity(intent)
    }

    private fun setToolsDrawerExpanded(expanded: Boolean, dismissOverlays: Boolean = true) {
        val effectiveExpanded = expanded && !numericPadAutoActive
        val changed = toolsDrawerExpanded != effectiveExpanded
        toolsDrawerExpanded = effectiveExpanded
        if (!effectiveExpanded && dismissOverlays && rootView != null) {
            contextPickerOverlay.visibility = View.GONE
            targetLangMenuOverlay.visibility = View.GONE
        }
        if (changed) {
            beginSubtleTransition(rootView as? ViewGroup)
        }
        syncDashboardDeclutterState()
    }

    private fun buildDashboardVisibilityInput(): DashboardVisibilityInput {
        val config = repository.getConfig()
        val isBoundApp = currentHostPackage.isNotEmpty() &&
            repository.resolveScenarioPackForPackage(currentHostPackage) != null
        val isBlockedOverlay = rootView != null &&
            (errorStateCard.visibility == View.VISIBLE || staleScreenshotCard.visibility == View.VISIBLE)
        return DashboardVisibilityInput(
            isReplyMode = currentMode == KeyboardMode.REPLY,
            isResultState = replyPanelState == ReplyPanelState.RESULT,
            isNumericPadActive = numericPadAutoActive,
            toolsDrawerExpanded = toolsDrawerExpanded,
            coEditExpanded = coEditExpanded,
            hasCandidates = lastCandidates.isNotEmpty(),
            isResultBlockedByOverlay = isBlockedOverlay,
            hasRewriteBanner = rootView != null && rewriteStepBanner.visibility == View.VISIBLE,
            hasActiveCrossTalkAlert = hasActiveCrossTalkAlert,
            isBoundSocialOrScenarioApp = isBoundApp,
            hasAppAutoSwitchedScenario = hasAppAutoSwitchedScenario,
            hasUnmatchedOcrContact = !unmatchedDetectedContactName.isNullOrBlank(),
            hasVlFallbackAvailable = lastResultSupportsVlFallback,
            hasClipboardQueue = clipboardBuffer.count() > 0,
            isVoicePolishMode = voiceInputMode == VoiceInputMode.POLISH,
            isNonAutoTargetLanguage = config.replyLanguage != ReplyLanguage.AUTO
        )
    }

    private fun syncDashboardDeclutterState() {
        if (rootView == null) return
        val spec = DashboardDeclutterPolicy.resolve(buildDashboardVisibilityInput())

        btnToggleTools.visibility = if (spec.showToolsToggleButton) View.VISIBLE else View.GONE
        toolsDrawer.visibility = if (spec.showToolsDrawer) View.VISIBLE else View.GONE
        toolsContextRow.visibility = if (spec.showToolsContextRow) View.VISIBLE else View.GONE

        val colorOnPrimary = ThemeAndLocaleHelper.resolveColor(
            themedContext, com.google.android.material.R.attr.colorOnPrimary
        )
        val colorPrimary = ThemeAndLocaleHelper.resolveColor(
            themedContext, com.google.android.material.R.attr.colorPrimary
        )
        if (spec.showToolsDrawer) {
            btnToggleTools.setBackgroundResource(R.drawable.bg_chip_selected)
            btnToggleTools.setTextColor(colorOnPrimary)
            btnToggleTools.text = "${themedContext.getString(R.string.ime_btn_tools_close)} ▴"
        } else {
            btnToggleTools.setBackgroundResource(R.drawable.bg_keycap_subtle)
            btnToggleTools.setTextColor(colorPrimary)
            val label = if (spec.showToolsBadgeIndicator) {
                themedContext.getString(R.string.ime_tools_hint_active)
            } else {
                themedContext.getString(R.string.ime_btn_tools)
            }
            btnToggleTools.text = "$label ▾"
        }

        // On-demand top-bar safety / social-target switch capsule (quiet by default!)
        val pack = repository.getActiveScenarioPack()
        val persona = repository.getActivePersona()
        when (spec.headerSafetyCapsuleKind) {
            HeaderSafetyCapsuleKind.CROSS_TALK_ALERT -> {
                btnHeaderSafetyCapsule.visibility = View.VISIBLE
                btnHeaderSafetyCapsule.setBackgroundResource(R.drawable.bg_badge_risk_mid)
                val warnColor = ContextCompat.getColor(themedContext, R.color.risk_mid_text)
                btnHeaderSafetyCapsule.setTextColor(warnColor)
                btnHeaderSafetyCapsule.compoundDrawableTintList = android.content.res.ColorStateList.valueOf(warnColor)
                btnHeaderSafetyCapsule.text = themedContext.getString(
                    R.string.ime_safety_crosstalk_chip,
                    persona.name
                )
            }
            HeaderSafetyCapsuleKind.SOCIAL_TARGET_SWITCH -> {
                btnHeaderSafetyCapsule.visibility = View.VISIBLE
                btnHeaderSafetyCapsule.setBackgroundResource(R.drawable.bg_chip_recommended)
                val onContainer = ThemeAndLocaleHelper.resolveColor(
                    themedContext, com.google.android.material.R.attr.colorOnPrimaryContainer
                )
                btnHeaderSafetyCapsule.setTextColor(onContainer)
                btnHeaderSafetyCapsule.compoundDrawableTintList = android.content.res.ColorStateList.valueOf(onContainer)
                btnHeaderSafetyCapsule.text = "${pack.icon} ${pack.name.take(4)} · ${persona.name}"
            }
            HeaderSafetyCapsuleKind.NONE -> {
                btnHeaderSafetyCapsule.visibility = View.GONE
            }
        }

        // Secondary & advanced tools inside collapsible drawer
        btnToggleCoEdit.visibility = if (spec.showResultCoEditTool) View.VISIBLE else View.GONE
        btnToolsRewrite.visibility = if (spec.showResultRewriteTool) View.VISIBLE else View.GONE
        btnFallbackToVl.visibility = if (spec.showToolsVlSwitch) View.VISIBLE else View.GONE
        if (replyPanelState == ReplyPanelState.IDLE) {
            btnFallbackToVl.text = themedContext.getString(R.string.ime_btn_vl_capture)
        }
        btnPrivacyClear.visibility = if (spec.showToolsPrivacyClear) View.VISIBLE else View.GONE
        val assistVis = if (spec.showToolsIdleAssistActions) View.VISIBLE else View.GONE
        btnToolsClipboard.visibility = assistVis
        btnIdleAppendClip.visibility = assistVis
        btnToolsDraft.visibility = assistVis
        btnToolsIcebreaker.visibility = assistVis

        // On-demand unmatched contact quick-create prompt in status strip
        btnQuickCreatePersona.visibility = if (spec.showQuickCreatePersonaOnDemand) View.VISIBLE else View.GONE

        // Keep candidate cards pure 1-tap physical keys unless tools / co-edit / rewrite is active
        val rewriteVis = if (spec.showCandidateRewriteAction) View.VISIBLE else View.GONE
        for (i in 0 until candidatesContainer.childCount) {
            val child = candidatesContainer.getChildAt(i)
            child.findViewById<View>(R.id.btnRewriteThis)?.visibility = rewriteVis
        }
        syncContextStatusRowVisibility()
    }

    private fun setReplyStatusBanner(msg: String?) {
        val text = msg?.trim().orEmpty()
        tvContextBanner.text = text
        syncContextStatusRowVisibility()
    }

    private fun syncContextStatusRowVisibility() {
        val hasActionButtons = btnBackToIdle.visibility == View.VISIBLE ||
            btnQuickTypoFix.visibility == View.VISIBLE ||
            btnQuickCreatePersona.visibility == View.VISIBLE
        val hasBannerText = tvContextBanner.text.isNotBlank()
        contextStatusRow.visibility = if (replyPanelState == ReplyPanelState.RESULT || hasActionButtons || hasBannerText) {
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    private fun applyKeyboardMode(mode: KeyboardMode) {
        val changed = currentMode != mode
        currentMode = mode
        numericPadAutoActive = false
        numericPadContainer.visibility = View.GONE
        hideQuickTypoFix()
        clearTransientVoiceFeedback()
        contextPickerOverlay.visibility = View.GONE
        targetLangMenuOverlay.visibility = View.GONE
        if (changed) beginSubtleTransition(middleCanvas)
        val isReply = mode == KeyboardMode.REPLY
        replyHeaderControls.visibility = if (isReply) View.VISIBLE else View.GONE
        askHeaderControls.visibility = if (isReply) View.GONE else View.VISIBLE
        replyModeContainer.visibility = if (isReply) View.VISIBLE else View.GONE
        askAiModeContainer.visibility = if (isReply) View.GONE else View.VISIBLE

        val colorOnPrimary = ThemeAndLocaleHelper.resolveColor(themedContext, com.google.android.material.R.attr.colorOnPrimary)
        val colorVariant = ThemeAndLocaleHelper.resolveColor(themedContext, com.google.android.material.R.attr.colorOnSurfaceVariant)
        if (isReply) {
            btnModeReply.setBackgroundResource(R.drawable.bg_chip_selected)
            btnModeReply.setTextColor(colorOnPrimary)
            btnModeAskAi.background = null
            btnModeAskAi.setTextColor(colorVariant)
        } else {
            btnModeAskAi.setBackgroundResource(R.drawable.bg_chip_selected)
            btnModeAskAi.setTextColor(colorOnPrimary)
            btnModeReply.background = null
            btnModeReply.setTextColor(colorVariant)
            renderAskAiHistory()
        }
        syncVoiceBarVisibility()
        syncDashboardDeclutterState()
    }

    private fun applyReplyPanelState(state: ReplyPanelState) {
        val changed = replyPanelState != state
        replyPanelState = state
        clearTransientVoiceFeedback()
        if (changed) beginSubtleTransition(replyModeContainer)
        val isIdle = state == ReplyPanelState.IDLE
        idleActionGrid.visibility = if (isIdle) View.VISIBLE else View.GONE
        resultPanelContainer.visibility = if (isIdle) View.GONE else View.VISIBLE
        btnBackToIdle.visibility = if (isIdle) View.GONE else View.VISIBLE
        if (isIdle) {
            setCoEditExpanded(false)
            refineSession.clear()
            lastResultSupportsVlFallback = false
            staleScreenshotCard.visibility = View.GONE
            errorStateCard.visibility = View.GONE
            tvContextBanner.text = ""
            refreshCoolDownIdleBanner()
        }
        syncContextStatusRowVisibility()
        syncVoiceBarVisibility()
        syncDashboardDeclutterState()
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setupBackspaceLongPressListener() {
        btnBackspace.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(70L).start()
                    ImeHaptics.keyTap(v)
                    performSingleBackspace()
                    backspaceRepeatJob?.cancel()
                    backspaceRepeatJob = serviceScope.launch {
                        delay(360L)
                        var stepDelay = 95L
                        while (true) {
                            ImeHaptics.subtleTick(v)
                            performSingleBackspace()
                            delay(stepDelay)
                            stepDelay = (stepDelay - 6L).coerceAtLeast(42L)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    v.animate().scaleX(1f).scaleY(1f).setDuration(130L).start()
                    backspaceRepeatJob?.cancel()
                    backspaceRepeatJob = null
                    true
                }
                else -> false
            }
        }
    }

    private fun handleStashCoolDownHold() {
        val judge = lastJudge
        val draft = readCurrentInputFieldText().trim()
        val personaName = repository.getActivePersona().name
        com.cuekey.keyboard.core.CoolDownHoldStore.hold(
            draftText = draft,
            contextSummary = lastContextText.take(60),
            riskScore = judge?.risk ?: 6,
            riskReason = judge?.riskReason.orEmpty(),
            personaName = personaName,
            persistToDisk = !isIncognitoInputField()
        )
        if (draft.isNotEmpty()) {
            clearCurrentInputField()
        }
        Toast.makeText(applicationContext, "已存进冷静舱（10 分钟后再决定是否发送）", Toast.LENGTH_SHORT).show()
        applyReplyPanelState(ReplyPanelState.IDLE)
        requestHideSelf(0)
    }

    private fun handleRecallCoolDownHold() {
        val item = com.cuekey.keyboard.core.CoolDownHoldStore.peek() ?: return
        val now = System.currentTimeMillis()
        if (!item.isCoolDownComplete(now) && now - lastCoolDownRecallTapMs > 4_000L) {
            lastCoolDownRecallTapMs = now
            setReplyStatusBanner("仍在冷静倒计时内（${item.formatCountdownLabel(now)}），再点一次「回看」确认提前取回")
            return
        }
        lastCoolDownRecallTapMs = 0L
        com.cuekey.keyboard.core.CoolDownHoldStore.clear()
        refreshCoolDownIdleBanner()
        if (item.draftText.isNotEmpty()) {
            insertTextIntoInput(item.draftText, replaceDraft = false)
            setReplyStatusBanner("已从冷静舱取回草稿（未发送）")
        } else if (item.contextSummary.isNotEmpty()) {
            setReplyStatusBanner("冷静回看 · 风险 ${item.riskScore}/9：${item.riskReason.take(24)}")
        }
    }

    private fun refreshCoolDownIdleBanner() {
        if (rootView == null) return
        val item = com.cuekey.keyboard.core.CoolDownHoldStore.peek()
        if (item == null) {
            coolDownIdleStrip.visibility = View.GONE
            return
        }
        coolDownIdleStrip.visibility = View.VISIBLE
        val snippet = item.previewSnippet()
        val countdown = item.formatCountdownLabel()
        tvCoolDownIdleText.text = if (snippet.isNotEmpty()) {
            "⏸ $countdown · 「$snippet」"
        } else {
            "⏸ $countdown · ${item.personaName}"
        }
    }

    /**
     * In Reply Idle state, the giant Idle Hero Voice Panel owns the golden thumb zone (compact voiceThumbBar hidden).
     * In Result or AskAI states, voiceThumbBar expands to a comfortable 50dp strip while main space goes to content.
     * In auto-detected numeric input fields, both AI canvas and voiceThumbBar yield to the compact numeric pad.
     */
    private fun syncVoiceBarVisibility() {
        val showCompactVoiceBar = !numericPadAutoActive &&
            (currentMode == KeyboardMode.ASK_AI || replyPanelState == ReplyPanelState.RESULT)
        voiceThumbBar.visibility = if (showCompactVoiceBar) View.VISIBLE else View.GONE
        if (showCompactVoiceBar) {
            val isAskAi = currentMode == KeyboardMode.ASK_AI
            if (!isRecordingCloudVoice && !isListeningVoice && !isTranscribingVoice) {
                btnHoldToTalk.text = if (isAskAi) "按住说话 · 直接问 AI" else idleVoiceTitleText()
            }
        }
    }

    private fun applyNumericPadVisibility(show: Boolean) {
        numericPadAutoActive = show
        if (show) {
            toolsDrawerExpanded = false
            hideQuickTypoFix()
            contextPickerOverlay.visibility = View.GONE
            targetLangMenuOverlay.visibility = View.GONE
            replyModeContainer.visibility = View.GONE
            askAiModeContainer.visibility = View.GONE
            numericPadContainer.visibility = View.VISIBLE
        } else {
            numericPadContainer.visibility = View.GONE
            val isReply = currentMode == KeyboardMode.REPLY
            replyModeContainer.visibility = if (isReply) View.VISIBLE else View.GONE
            askAiModeContainer.visibility = if (isReply) View.GONE else View.VISIBLE
        }
        syncVoiceBarVisibility()
        syncDashboardDeclutterState()
    }

    private fun renderNumericPad() {
        numericPadGrid.removeAllViews()
        val dp = themedContext.resources.displayMetrics.density
        val colorOnSurface = ThemeAndLocaleHelper.resolveColor(
            themedContext, com.google.android.material.R.attr.colorOnSurface
        )
        val colorPrimary = ThemeAndLocaleHelper.resolveColor(
            themedContext, com.google.android.material.R.attr.colorPrimary
        )
        val colorOnPrimary = ThemeAndLocaleHelper.resolveColor(
            themedContext, com.google.android.material.R.attr.colorOnPrimary
        )

        val rows = NumericInputDetector.padRows
        for ((rowIdx, row) in rows.withIndex()) {
            val rowView = LinearLayout(themedContext).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                ).apply {
                    if (rowIdx < rows.lastIndex) bottomMargin = (5 * dp).toInt()
                }
            }
            for ((colIdx, key) in row.withIndex()) {
                val isDone = key == NumericInputDetector.KEY_DONE
                val isBackspace = key == NumericInputDetector.KEY_BACKSPACE
                val label = if (isDone) themedContext.getString(R.string.ime_numeric_done) else key
                val keyBtn = TextView(themedContext).apply {
                    text = label
                    textSize = when {
                        isDone -> 13f
                        isBackspace -> 16f
                        else -> 18f
                    }
                    gravity = Gravity.CENTER
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    when {
                        isDone -> {
                            setBackgroundResource(R.drawable.bg_chip_selected)
                            setTextColor(colorOnPrimary)
                        }
                        isBackspace || key in setOf("-", "+", ":", ".") -> {
                            setBackgroundResource(R.drawable.bg_pill_action)
                            setTextColor(colorPrimary)
                        }
                        else -> {
                            setBackgroundResource(R.drawable.bg_card)
                            setTextColor(colorOnSurface)
                        }
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        1f
                    ).apply {
                        if (colIdx < row.lastIndex) marginEnd = (5 * dp).toInt()
                    }
                    setOnClickListener {
                        when {
                            isDone -> performNumericDoneAction()
                            isBackspace -> performSingleBackspace()
                            else -> insertQuickSymbol(key, key)
                        }
                    }
                }
                rowView.addView(keyBtn)
            }
            numericPadGrid.addView(rowView)
        }
    }

    private fun performSingleBackspace() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
        } else {
            ic.deleteSurroundingText(1, 0)
        }
    }

    private fun performNumericDoneAction() {
        val handled = sendDefaultEditorAction(true)
        if (!handled) {
            val ic = currentInputConnection
            val actionId = currentInputEditorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION)
                ?: EditorInfo.IME_ACTION_DONE
            val targetAction = if (actionId == EditorInfo.IME_ACTION_NONE || actionId == EditorInfo.IME_ACTION_UNSPECIFIED) {
                EditorInfo.IME_ACTION_DONE
            } else {
                actionId
            }
            ic?.performEditorAction(targetAction)
        }
    }

    private fun hideQuickTypoFix() {
        if (rootView != null) {
            btnQuickTypoFix.visibility = View.GONE
        }
    }

    private fun setCoEditExpanded(expanded: Boolean) {
        coEditExpanded = expanded
        beginSubtleTransition(resultPanelContainer)
        val showDrawer = expanded && replyPanelState == ReplyPanelState.RESULT
        coEditDrawer.visibility = if (showDrawer) View.VISIBLE else View.GONE
        // Auto-collapse verbose judge details when co-edit drawer opens so all candidates stay visible
        if (judgeCard.visibility == View.VISIBLE) {
            judgeDetailsContainer.visibility = if (showDrawer) View.GONE else View.VISIBLE
        }
        val baseLabel = themedContext.getString(R.string.ime_btn_tune)
        btnToggleCoEdit.text = if (expanded) "$baseLabel ▴" else "$baseLabel ▾"
        syncDashboardDeclutterState()
    }

    private fun setSymbolsBarExpanded(expanded: Boolean) {
        symbolsBarExpanded = expanded
        beginSubtleTransition(rootView as? ViewGroup)
        quickSymbolBar.visibility = if (expanded) View.VISIBLE else View.GONE
        val colorOnPrimary = ThemeAndLocaleHelper.resolveColor(
            themedContext, com.google.android.material.R.attr.colorOnPrimary
        )
        val colorPrimary = ThemeAndLocaleHelper.resolveColor(
            themedContext, com.google.android.material.R.attr.colorPrimary
        )
        if (expanded) {
            btnToggleSymbols.setBackgroundResource(R.drawable.bg_chip_selected)
            btnToggleSymbols.setTextColor(colorOnPrimary)
            quickSymbolBar.post { quickSymbolBar.scrollTo(0, 0) }
        } else {
            btnToggleSymbols.setBackgroundResource(R.drawable.bg_keycap_subtle)
            btnToggleSymbols.setTextColor(colorPrimary)
        }
    }

    private fun renderQuickSymbolBar() {
        quickSymbolContainer.removeAllViews()
        val dp = themedContext.resources.displayMetrics.density
        val colorOnPrimary = ThemeAndLocaleHelper.resolveColor(
            themedContext, com.google.android.material.R.attr.colorOnPrimary
        )
        val colorOnPrimaryContainer = ThemeAndLocaleHelper.resolveColor(
            themedContext, com.google.android.material.R.attr.colorOnPrimaryContainer
        )
        val colorOnSurface = ThemeAndLocaleHelper.resolveColor(
            themedContext, com.google.android.material.R.attr.colorOnSurface
        )

        // Inline 123 <-> @符 switch inside collapsible strip (zero extra permanent bottom bar buttons)
        val modeToggle = TextView(themedContext).apply {
            text = if (symbolsNumericMode) {
                themedContext.getString(R.string.ime_btn_symbols)
            } else {
                themedContext.getString(R.string.ime_btn_numbers_toggle)
            }
            textSize = 11.5f
            gravity = Gravity.CENTER
            minWidth = (42 * dp).toInt()
            setPadding((9 * dp).toInt(), 0, (9 * dp).toInt(), 0)
            setBackgroundResource(R.drawable.bg_chip_selected)
            setTextColor(colorOnPrimary)
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            ).apply { marginEnd = (5 * dp).toInt() }
            setOnClickListener {
                symbolsNumericMode = !symbolsNumericMode
                renderQuickSymbolBar()
                quickSymbolBar.post { quickSymbolBar.scrollTo(0, 0) }
            }
        }
        quickSymbolContainer.addView(modeToggle)

        val activeItems = if (symbolsNumericMode) QuickSymbolCatalog.numericItems else QuickSymbolCatalog.items
        for (item in activeItems) {
            val displayLabel = when (item.kind) {
                QuickSymbolKind.SPACE -> themedContext.getString(R.string.ime_symbol_space)
                QuickSymbolKind.NEWLINE -> themedContext.getString(R.string.ime_symbol_newline)
                QuickSymbolKind.LITERAL -> item.literalLabel ?: item.commitText
            }
            val isWideLabel = item.kind != QuickSymbolKind.LITERAL || displayLabel.length > 1
            val keyView = TextView(themedContext).apply {
                text = displayLabel
                textSize = if (item.isPrimary) 14f else if (isWideLabel) 11.5f else 13.5f
                gravity = Gravity.CENTER
                minWidth = ((if (isWideLabel) 46 else 36) * dp).toInt()
                setPadding((9 * dp).toInt(), 0, (9 * dp).toInt(), 0)
                if (item.isPrimary) {
                    setBackgroundResource(R.drawable.bg_chip_recommended)
                    setTextColor(colorOnPrimaryContainer)
                    setTypeface(null, android.graphics.Typeface.BOLD)
                } else {
                    setBackgroundResource(R.drawable.bg_pill_action)
                    setTextColor(colorOnSurface)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.MATCH_PARENT
                ).apply { marginEnd = (4 * dp).toInt() }
                setOnClickListener { insertQuickSymbol(item.commitText, displayLabel) }
            }
            quickSymbolContainer.addView(keyView)
        }
    }

    private fun insertQuickSymbol(symbol: String, displayLabel: String) {
        val ic = currentInputConnection
        if (ic == null) {
            setStatusBannerForActiveMode(themedContext.getString(R.string.ime_symbol_no_focus))
            return
        }
        val (committed, preservedUndo) = QuickSymbolCatalog.commitPreservingUndoState(
            symbol = symbol,
            currentLastCommittedText = lastCommittedText,
            commitText = { text, pos -> ic.commitText(text, pos) }
        )
        lastCommittedText = preservedUndo
        if (committed) {
            setStatusBannerForActiveMode(themedContext.getString(R.string.ime_symbol_inserted, displayLabel))
        }
    }

    private fun applyVoiceInputMode(mode: VoiceInputMode) {
        voiceInputMode = mode
        val colorOnPrimary = ThemeAndLocaleHelper.resolveColor(themedContext, com.google.android.material.R.attr.colorOnPrimary)
        val colorVariant = ThemeAndLocaleHelper.resolveColor(themedContext, com.google.android.material.R.attr.colorOnSurfaceVariant)
        if (mode == VoiceInputMode.DIRECT) {
            btnVoiceModeDirect.setBackgroundResource(R.drawable.bg_chip_selected)
            btnVoiceModeDirect.setTextColor(colorOnPrimary)
            btnVoiceModePolish.background = null
            btnVoiceModePolish.setTextColor(colorVariant)
        } else {
            btnVoiceModePolish.setBackgroundResource(R.drawable.bg_chip_selected)
            btnVoiceModePolish.setTextColor(colorOnPrimary)
            btnVoiceModeDirect.background = null
            btnVoiceModeDirect.setTextColor(colorVariant)
        }
        resetHoldToTalkVisual()
        syncDashboardDeclutterState()
    }

    private fun toggleContextPicker() {
        targetLangMenuOverlay.visibility = View.GONE
        if (contextPickerOverlay.visibility == View.VISIBLE) {
            contextPickerOverlay.visibility = View.GONE
            return
        }
        if (toolsDrawerExpanded) {
            setToolsDrawerExpanded(false, dismissOverlays = false)
        }
        renderContextPickerLists()
        contextPickerOverlay.visibility = View.VISIBLE
    }

    private fun toggleTargetLangMenu() {
        contextPickerOverlay.visibility = View.GONE
        if (targetLangMenuOverlay.visibility == View.VISIBLE) {
            targetLangMenuOverlay.visibility = View.GONE
            return
        }
        if (toolsDrawerExpanded) {
            setToolsDrawerExpanded(false, dismissOverlays = false)
        }
        renderTargetLangMenuItems()
        targetLangMenuOverlay.visibility = View.VISIBLE
    }

    private fun renderTargetLangMenuItems() {
        targetLangMenuList.removeAllViews()
        val currentLang = repository.getConfig().replyLanguage
        val dp = themedContext.resources.displayMetrics.density
        val colorOnPrimary = ThemeAndLocaleHelper.resolveColor(
            themedContext, com.google.android.material.R.attr.colorOnPrimary
        )
        val colorOnSurface = ThemeAndLocaleHelper.resolveColor(
            themedContext, com.google.android.material.R.attr.colorOnSurface
        )

        val options = listOf(
            ReplyLanguage.AUTO to themedContext.getString(R.string.ime_target_lang_menu_auto),
            ReplyLanguage.ZH to themedContext.getString(R.string.ime_target_lang_menu_zh),
            ReplyLanguage.ZH_HK to themedContext.getString(R.string.ime_target_lang_menu_hk),
            ReplyLanguage.ZH_SH to themedContext.getString(R.string.ime_target_lang_menu_sh),
            ReplyLanguage.EN to themedContext.getString(R.string.ime_target_lang_menu_en)
        )

        for ((lang, label) in options) {
            val selected = lang == currentLang
            val item = TextView(themedContext).apply {
                text = if (selected) "✓  $label" else "    $label"
                textSize = 12f
                gravity = Gravity.CENTER_VERTICAL
                setPadding((8 * dp).toInt(), (7 * dp).toInt(), (8 * dp).toInt(), (7 * dp).toInt())
                if (selected) {
                    setBackgroundResource(R.drawable.bg_chip_selected)
                    setTextColor(colorOnPrimary)
                    setTypeface(null, android.graphics.Typeface.BOLD)
                } else {
                    setBackgroundResource(R.drawable.bg_pill_action)
                    setTextColor(colorOnSurface)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (3 * dp).toInt() }
                setOnClickListener { selectTargetLanguage(lang) }
            }
            targetLangMenuList.addView(item)
        }
    }

    private fun selectTargetLanguage(nextLang: ReplyLanguage) {
        targetLangMenuOverlay.visibility = View.GONE
        val current = repository.getConfig()
        if (current.replyLanguage == nextLang) return

        repository.saveConfig(current.copy(replyLanguage = nextLang))
        refreshHeaderAndChips()
        tvContextBanner.text = "目标回复语言：${nextLang.label}"

        val action = langSwitchCoordinator.onTargetLanguageSwitched(
            inResultPanel = replyPanelState == ReplyPanelState.RESULT,
            hasLastContext = lastMode != null && lastContextText.isNotBlank(),
            hasInMemoryScreenshot = InMemoryScreenshotCache.peek() != null
        )
        when (action) {
            is TargetLanguageSwitchAction.CancelAndRestartScreenshot -> {
                activeJob?.cancel()
                activeJob = null
                handleReadScreenshot(
                    forceCloudVl = action.forceCloudVl,
                    reuseInMemoryIfAvailable = action.reuseInMemory
                )
            }
            is TargetLanguageSwitchAction.CancelAndRestartVoicePolish -> {
                activeJob?.cancel()
                activeJob = null
                handleVoicePolishIntoTargetLanguage(action.spokenText)
            }
            TargetLanguageSwitchAction.RerunLastContext -> {
                runPipelineTask(
                    mode = lastMode!!,
                    contextText = lastContextText,
                    preferredTone = selectedToneName,
                    avoidReplies = emptyList(),
                    loadingLabel = "按「${nextLang.label}」重新生成候选…",
                    visionTranscript = lastVisionTranscript
                )
            }
            TargetLanguageSwitchAction.CancelInFlightOnly -> {
                activeJob?.cancel()
                activeJob = null
                setLoading(false)
            }
            TargetLanguageSwitchAction.NoOp -> Unit
        }
    }

    private fun renderContextPickerLists() {
        val dp = themedContext.resources.displayMetrics.density
        val colorOnPrimary = ThemeAndLocaleHelper.resolveColor(themedContext, com.google.android.material.R.attr.colorOnPrimary)
        val colorOnSurface = ThemeAndLocaleHelper.resolveColor(themedContext, com.google.android.material.R.attr.colorOnSurface)

        val activePackId = repository.getActiveScenarioPackId()
        pickerScenarioList.removeAllViews()
        for (pack in repository.getScenarioPacks()) {
            val selected = pack.id == activePackId
            val chip = TextView(themedContext).apply {
                text = pack.shortTitle()
                textSize = 12f
                setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
                setBackgroundResource(if (selected) R.drawable.bg_chip_selected else R.drawable.bg_chip_default)
                setTextColor(if (selected) colorOnPrimary else colorOnSurface)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (6 * dp).toInt() }
                setOnClickListener {
                    repository.setActiveScenarioPackId(pack.id)
                    if (currentHostPackage.isNotEmpty()) {
                        repository.bindPackageToScenario(currentHostPackage, pack.id)
                    }
                    selectedToneName = null
                    lastJudge = null
                    refreshHeaderAndChips()
                    renderContextPickerLists()
                    tvContextBanner.text = "已切换场景：${pack.shortTitle()}"
                }
            }
            pickerScenarioList.addView(chip)
        }

        val activePersonaId = repository.getActivePersonaId()
        val allPersonas = repository.getPersonas() + PersonaProfile.GENERIC
        pickerPersonaList.removeAllViews()
        for (persona in allPersonas) {
            val selected = persona.id == activePersonaId
            val chip = TextView(themedContext).apply {
                text = persona.name
                textSize = 12f
                setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
                setBackgroundResource(if (selected) R.drawable.bg_chip_selected else R.drawable.bg_chip_default)
                setTextColor(if (selected) colorOnPrimary else colorOnSurface)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (6 * dp).toInt() }
                setOnClickListener {
                    val hadPrev = clipboardBuffer.count() > 0 || lastJudge != null || lastContextText.isNotEmpty()
                    repository.setActivePersonaId(persona.id)
                    hasActiveCrossTalkAlert = false
                    unmatchedDetectedContactName = null
                    val reason = crossTalkGuard.onPersonaActivated(persona.id, fromOcrAutoSwitch = false)
                    if (reason != CrossTalkResetReason.NONE) {
                        resetContextForCrossTalk(reason, cancelActiveJob = true)
                    }
                    refreshHeaderAndChips()
                    renderContextPickerLists()
                    tvContextBanner.text = if (hadPrev) {
                        "已切换对象：${persona.name}（已清空上轮队列）"
                    } else {
                        "已切换对象：${persona.name}"
                    }
                }
            }
            pickerPersonaList.addView(chip)
        }
    }

    // =========================================================================
    // MODE B: IN-KEYBOARD ASK AI MULTI-TURN CHAT
    // =========================================================================

    private fun handleAskNewChat() {
        askJob?.cancel()
        askJob = null
        askAiSession.clear()
        lastAskScreenshotKey = null
        setAskLoading(false)
        renderAskAiHistory()
        tvAskHeaderStatus.text = "已开启新对话"
    }

    private fun isIncognitoInputField(): Boolean {
        val info = currentInputEditorInfo ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        } else {
            false
        }
    }

    private fun isSensitivePasswordInputField(): Boolean {
        val info = currentInputEditorInfo ?: return false
        val inputType = info.inputType
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (cls) {
            InputType.TYPE_CLASS_TEXT ->
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER ->
                variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    private fun readClipboardTextSafe(): Pair<String, Boolean> {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return "" to false
        val clip = clipboard.primaryClip ?: return "" to false
        val extras = clip.description?.extras
        val isSensitive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
        } else {
            extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true
        }
        if (isSensitive) {
            return "" to true
        }
        val text = clip.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        return text to false
    }

    private fun handleAskFromInput() {
        if (isSensitivePasswordInputField()) {
            showAskError("隐私保护：当前为密码输入框，已禁止读取或发送至云端。")
            return
        }
        val question = readCurrentInputFieldText().trim()
        if (question.isEmpty()) {
            showAskError("宿主输入框为空，请先打一段问题或使用语音/剪贴板/截屏发问。")
            return
        }
        sendAskAiQuestion(question = question, sourceTag = "输入框问")
    }

    private fun handleAskQuickStarter(promptPrefix: String, sourceTag: String) {
        if (isSensitivePasswordInputField()) {
            showAskError("隐私保护：当前为密码输入框，已禁止读取或发送至云端。")
            return
        }
        val inputText = readCurrentInputFieldText().trim()
        val (clipText, clipSensitive) = readClipboardTextSafe()
        if (inputText.isEmpty() && clipSensitive) {
            showAskError("隐私保护：剪贴板内容被系统标记为敏感信息（如密码/验证码），已拦截上传。")
            return
        }
        val payload = inputText.ifEmpty { clipText }
        if (payload.isEmpty()) {
            showAskError("输入框和剪贴板均为空，请先复制一段消息或打一句话再点「$sourceTag」。")
            return
        }
        sendAskAiQuestion(question = "$promptPrefix\n$payload", sourceTag = sourceTag)
    }

    private fun handleAskFromClipboard() {
        val (text, isSensitive) = readClipboardTextSafe()
        if (isSensitive) {
            showAskError("隐私保护：剪贴板内容被系统标记为敏感信息（如密码/验证码），已拦截上传。")
            return
        }
        if (text.isEmpty()) {
            showAskError("剪贴板为空，请先复制需要分析的内容。")
            return
        }
        sendAskAiQuestion(question = "请分析或直接解答下面这段内容：\n$text", sourceTag = "剪贴板问")
    }

    private fun handleAskFromScreenshot(
        forceCloudVl: Boolean = false,
        allowStaleOverride: Boolean = false
    ) {
        val apiKey = repository.getApiKey()
        if (apiKey.isBlank()) {
            showAskError("请先在「设置 → 模型与语音」配置 API Key。")
            return
        }
        askJob?.cancel()
        val config = repository.getConfig()
        val preferOfflineOcr = !forceCloudVl && config.screenshotEngineMode == ScreenshotEngineMode.OFFLINE_OCR_FIRST
        val useOneTapCapture = ScreenshotRouteResolver.resolve(
            accessibilityServiceRunning = ScreenCaptureAccessibilityService.isEnabled(),
            sdkInt = Build.VERSION.SDK_INT,
            preference = config.oneTapCapturePreference
        ) == ScreenshotCaptureRoute.ONE_TAP_ACCESSIBILITY

        setAskLoading(
            true,
            when {
                useOneTapCapture -> "自动收起键盘并内存截屏…"
                preferOfflineOcr -> "端侧离线 OCR 识图中…"
                else -> "云端 VL 解析截图中…"
            }
        )

        val job = serviceScope.launch {
            try {
                val bitmap: Bitmap
                val ownedLocally: Boolean
                val capturedAtMs: Long
                val sourceIsInMemory: Boolean

                if (useOneTapCapture) {
                    captureOneTapInMemoryScreenshot()
                    val borrowed = InMemoryScreenshotCache.borrowSnapshot()
                        ?: throw IllegalStateException("内存截屏缓存已失效，请重新点「读截图问」。")
                    bitmap = borrowed.value
                    capturedAtMs = borrowed.capturedAtMs
                    ownedLocally = true
                    sourceIsInMemory = true
                } else {
                    val meta = withContext(Dispatchers.IO) {
                        ScreenshotReader.selectLatestScreenshotMeta(
                            context = applicationContext,
                            previousScreenshotKey = if (forceCloudVl || allowStaleOverride) null else lastAskScreenshotKey
                        )
                    }
                    val freshness = ScreenshotSelector.assessFreshness(meta.capturedAtMs)
                    if (freshness.shouldBlockByDefault && !allowStaleOverride) {
                        showAskStaleScreenshotPrompt(
                            title = freshness.blockTitle ?: "检测到旧截图（${freshness.ageShortLabel}）",
                            body = freshness.blockBody ?: "已默认暂停读取，防止浪费 Token。",
                            forceCloudVl = forceCloudVl
                        )
                        return@launch
                    }
                    val loaded = withContext(Dispatchers.IO) {
                        ScreenshotReader.decodeScreenshotBitmap(
                            context = applicationContext,
                            meta = meta,
                            maxDimension = 1440
                        )
                    }
                    lastAskScreenshotKey = loaded.uniqueKey
                    bitmap = loaded.bitmap
                    capturedAtMs = loaded.capturedAtMs
                    ownedLocally = true
                    sourceIsInMemory = false
                }

                val freshness = if (sourceIsInMemory) null else ScreenshotSelector.assessFreshness(capturedAtMs)
                val ageShort = if (sourceIsInMemory) "内存截屏" else freshness?.ageShortLabel ?: "刚截屏"
                val mildNotice = freshness?.mildNotice

                var engineBadge = "云端 VL"
                val extracted: String
                try {
                    if (preferOfflineOcr) {
                        val ocr = OfflineScreenshotOcrEngine.recognize(bitmap)
                        val parsed = ChatScreenshotLayoutParser.parse(ocr.lines)
                        val rawJoined = ocr.lines.joinToString("\n") { it.text }.trim()
                        val bestOfflineText = if (parsed.totalCharCount >= 12) parsed.formattedTranscript else rawJoined
                        if (bestOfflineText.replace(Regex("\\s+"), "").length >= 12) {
                            extracted = bestOfflineText
                            engineBadge = if (sourceIsInMemory) "一键截屏 ${ocr.elapsedMs}ms" else "离线 OCR ${ocr.elapsedMs}ms · $ageShort"
                        } else {
                            setAskLoading(true, "文字较少，自动切换云端 VL 看画面…")
                            val base64 = withContext(Dispatchers.IO) { ScreenshotReader.encodeBitmapToBase64Jpeg(bitmap) }
                            extracted = apiClient.visionCompletion(
                                config = config,
                                apiKey = apiKey,
                                prompt = PromptBuilder.buildAskAiScreenshotVisionPrompt(),
                                base64Jpeg = base64,
                                maxTokens = 680
                            ).trim()
                            engineBadge = "VL 兜底 · $ageShort"
                        }
                    } else {
                        val base64 = withContext(Dispatchers.IO) { ScreenshotReader.encodeBitmapToBase64Jpeg(bitmap) }
                        extracted = apiClient.visionCompletion(
                            config = config,
                            apiKey = apiKey,
                            prompt = PromptBuilder.buildAskAiScreenshotVisionPrompt(),
                            base64Jpeg = base64,
                            maxTokens = 680
                        ).trim()
                        engineBadge = "云端 VL · $ageShort"
                    }
                } finally {
                    if (ownedLocally && !bitmap.isRecycled) bitmap.recycle()
                }

                if (extracted.isBlank()) throw IllegalStateException("未能从截图中识别出有效内容。")
                val extraQ = readCurrentInputFieldText().trim()
                val userPrompt = if (extraQ.isNotEmpty()) {
                    "结合下面截图内容回答我的问题：$extraQ\n\n【截图提取内容】\n$extracted"
                } else {
                    "请解读下面截图的核心内容：\n\n$extracted"
                }

                askAiSession.addUserTurn(userPrompt, sourceTag = engineBadge)
                renderAskAiHistory()
                setAskLoading(true, "AI 正在生成解答…")

                val messages = askAiSession.buildRequestMessages(repository.getSelfProfile(), config.replyLanguage)
                val askStartMs = System.currentTimeMillis()
                val answer = apiClient.chatCompletionMessages(config, apiKey, messages, 0.4, 760).trim()
                val askMetrics = apiClient.consumeLastCallMetrics()
                observability.record(
                    TelemetryEvent(
                        timestampMs = System.currentTimeMillis(),
                        entryType = TelemetryEntryType.ASK_AI,
                        durationMs = (System.currentTimeMillis() - askStartMs).coerceAtLeast(0L),
                        model = askMetrics?.modelUsed?.ifBlank { config.textModel } ?: config.textModel,
                        usedFallbackModel = askMetrics?.usedFallback ?: false,
                        scenarioPackId = repository.getActiveScenarioPackId(),
                        targetLanguage = config.replyLanguage.name,
                        promptTokens = askMetrics?.promptTokens ?: 0,
                        completionTokens = askMetrics?.completionTokens ?: 0,
                        httpStatus = askMetrics?.httpStatus ?: 200,
                        success = true
                    )
                )
                askAiSession.addAssistantTurn(answer)
                renderAskAiHistory()
                val failover = apiClient.consumeLastFailoverNotice()
                tvAskHeaderStatus.text = when {
                    mildNotice != null -> "$mildNotice · ${askAiSession.turnCount()} 轮"
                    failover != null -> failover
                    else -> "$engineBadge · ${askAiSession.turnCount()} 轮"
                }
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                observability.record(
                    TelemetryEvent(
                        timestampMs = System.currentTimeMillis(),
                        entryType = TelemetryEntryType.ASK_AI,
                        durationMs = 0L,
                        model = repository.getConfig().textModel,
                        scenarioPackId = repository.getActiveScenarioPackId(),
                        httpStatus = (e as? ApiCallException)?.httpCode,
                        success = false,
                        errorSummary = e.message ?: "截图提问失败"
                    )
                )
                showAskError(e.message ?: "截图提问失败，请稍后重试。")
            } finally {
                if (askJob == coroutineContext[Job]) setAskLoading(false)
            }
        }
        askJob = job
    }

    private fun sendAskAiQuestion(question: String, sourceTag: String) {
        val apiKey = repository.getApiKey()
        if (apiKey.isBlank()) {
            showAskError("尚未配置 API Key，请点右下角「设置 → 模型与语音」填写。")
            return
        }
        askJob?.cancel()
        askAiSession.addUserTurn(question, sourceTag = sourceTag)
        renderAskAiHistory()
        setAskLoading(true, "AI 正在思考回答…")

        val job = serviceScope.launch {
            val askStartMs = System.currentTimeMillis()
            try {
                val config = repository.getConfig()
                val messages = askAiSession.buildRequestMessages(repository.getSelfProfile(), config.replyLanguage)
                val answer = apiClient.chatCompletionMessages(config, apiKey, messages, 0.45, 760).trim()
                if (answer.isBlank()) throw IllegalStateException("AI 返回为空，请重试。")
                val askMetrics = apiClient.consumeLastCallMetrics()
                observability.record(
                    TelemetryEvent(
                        timestampMs = System.currentTimeMillis(),
                        entryType = TelemetryEntryType.ASK_AI,
                        durationMs = (System.currentTimeMillis() - askStartMs).coerceAtLeast(0L),
                        model = askMetrics?.modelUsed?.ifBlank { config.textModel } ?: config.textModel,
                        usedFallbackModel = askMetrics?.usedFallback ?: false,
                        scenarioPackId = repository.getActiveScenarioPackId(),
                        targetLanguage = config.replyLanguage.name,
                        promptTokens = askMetrics?.promptTokens ?: 0,
                        completionTokens = askMetrics?.completionTokens ?: 0,
                        httpStatus = askMetrics?.httpStatus ?: 200,
                        success = true
                    )
                )
                askAiSession.addAssistantTurn(answer)
                renderAskAiHistory()
                tvAskHeaderStatus.text = apiClient.consumeLastFailoverNotice()
                    ?: "多轮对话（${askAiSession.turnCount()} 轮）"
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                observability.record(
                    TelemetryEvent(
                        timestampMs = System.currentTimeMillis(),
                        entryType = TelemetryEntryType.ASK_AI,
                        durationMs = (System.currentTimeMillis() - askStartMs).coerceAtLeast(0L),
                        model = repository.getConfig().textModel,
                        scenarioPackId = repository.getActiveScenarioPackId(),
                        httpStatus = (e as? ApiCallException)?.httpCode,
                        success = false,
                        errorSummary = e.message ?: "问AI失败"
                    )
                )
                showAskError(e.message ?: "请求失败，请检查网络或配置。")
            } finally {
                if (askJob == coroutineContext[Job]) setAskLoading(false)
            }
        }
        askJob = job
    }

    private fun renderAskAiHistory() {
        val turns = askAiSession.history()
        askAiMessagesContainer.removeAllViews()
        if (turns.isEmpty()) {
            askEmptyCard.visibility = View.VISIBLE
            tvAskPlaceholder.visibility = View.VISIBLE
            return
        }
        askEmptyCard.visibility = View.GONE
        tvAskPlaceholder.visibility = View.GONE
        val dp = themedContext.resources.displayMetrics.density
        val inflater = LayoutInflater.from(themedContext)
        val colorOnPrimaryContainer = ThemeAndLocaleHelper.resolveColor(
            themedContext, com.google.android.material.R.attr.colorOnPrimaryContainer
        )

        for (turn in turns) {
            if (turn.role == AskAiSession.ROLE_USER) {
                val preview = if (turn.content.length > 140) turn.content.take(140) + "…" else turn.content
                val bubble = TextView(themedContext).apply {
                    text = if (turn.sourceTag.isNotBlank()) "【${turn.sourceTag}】$preview" else preview
                    textSize = 11.5f
                    setTextColor(colorOnPrimaryContainer)
                    setBackgroundResource(R.drawable.bg_chip_recommended)
                    setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        gravity = Gravity.END
                        bottomMargin = (5 * dp).toInt()
                        marginStart = (28 * dp).toInt()
                    }
                }
                askAiMessagesContainer.addView(bubble)
            } else {
                val card = inflater.inflate(R.layout.item_ask_ai_turn, askAiMessagesContainer, false)
                card.findViewById<TextView>(R.id.tvAskAnswerText).text = turn.content
                card.findViewById<TextView>(R.id.btnAskAppend).setOnClickListener {
                    insertTextIntoInput(turn.content, replaceDraft = false)
                    tvAskHeaderStatus.text = "已追加填入（未发送）"
                }
                card.findViewById<TextView>(R.id.btnAskReplace).setOnClickListener {
                    insertTextIntoInput(turn.content, replaceDraft = true)
                    tvAskHeaderStatus.text = "已替换输入框（未发送）"
                }
                card.findViewById<TextView>(R.id.btnAskCopy).setOnClickListener {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("ask_ai_answer", turn.content))
                    tvAskHeaderStatus.text = "已复制到剪贴板"
                }
                askAiMessagesContainer.addView(card)
            }
        }
        askAiScrollView.post { askAiScrollView.fullScroll(View.FOCUS_DOWN) }
    }

    private fun setAskLoading(loading: Boolean, statusText: String = "") {
        askLoadingContainer.visibility = if (loading) View.VISIBLE else View.GONE
        if (statusText.isNotEmpty()) tvAskLoadingStatus.text = statusText
        btnAskFromInput.isEnabled = !loading
        btnAskVoice.isEnabled = !loading
        btnAskClipboard.isEnabled = !loading
        btnAskScreenshot.isEnabled = !loading
    }

    private fun showAskError(msg: String) {
        tvAskHeaderStatus.text = "提示"
        if (askAiSession.history().isEmpty()) {
            askEmptyCard.visibility = View.VISIBLE
            tvAskPlaceholder.visibility = View.VISIBLE
            tvAskPlaceholder.text = msg
        } else {
            val dp = themedContext.resources.displayMetrics.density
            val errView = TextView(themedContext).apply {
                text = "⚠️ $msg"
                textSize = 11.5f
                setTextColor(ContextCompat.getColor(themedContext, R.color.risk_high_text))
                setBackgroundResource(R.drawable.bg_badge_risk_high)
                setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (6 * dp).toInt() }
            }
            askAiMessagesContainer.addView(errView)
            askAiScrollView.post { askAiScrollView.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun showAskStaleScreenshotPrompt(title: String, body: String, forceCloudVl: Boolean) {
        tvAskHeaderStatus.text = title.take(26)
        tvAskPlaceholder.visibility = View.GONE
        val dp = themedContext.resources.displayMetrics.density
        val card = LinearLayout(themedContext).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card)
            setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (6 * dp).toInt() }
        }
        val titleView = TextView(themedContext).apply {
            text = title
            textSize = 11.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_badge_risk_mid)
            setTextColor(ContextCompat.getColor(themedContext, R.color.risk_mid_text))
            setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
        }
        val bodyView = TextView(themedContext).apply {
            text = body
            textSize = 11f
            setTextColor(
                ThemeAndLocaleHelper.resolveColor(
                    themedContext,
                    com.google.android.material.R.attr.colorOnSurfaceVariant
                )
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (5 * dp).toInt() }
        }
        val btnForce = TextView(themedContext).apply {
            text = themedContext.getString(R.string.ime_stale_btn_force_read)
            textSize = 11f
            gravity = Gravity.CENTER
            setTypeface(null, android.graphics.Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_pill_action)
            setTextColor(
                ThemeAndLocaleHelper.resolveColor(
                    themedContext,
                    com.google.android.material.R.attr.colorOnSurface
                )
            )
            setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.END
                topMargin = (6 * dp).toInt()
            }
            setOnClickListener {
                askAiMessagesContainer.removeView(card)
                handleAskFromScreenshot(forceCloudVl = forceCloudVl, allowStaleOverride = true)
            }
        }
        card.addView(titleView)
        card.addView(bodyView)
        card.addView(btnForce)
        askAiMessagesContainer.addView(card)
        askAiScrollView.post { askAiScrollView.fullScroll(View.FOCUS_DOWN) }
    }

    // =========================================================================
    // MODE A: REPLY & CROSS-LINGUAL PIPELINE
    // =========================================================================

    private fun performPrivacyClear() {
        hideQuickTypoFix()
        targetLangMenuOverlay.visibility = View.GONE
        contextPickerOverlay.visibility = View.GONE
        langSwitchCoordinator.invalidate()
        activeJob?.cancel()
        InMemoryScreenshotCache.clear()
        stopVoiceListening()
        clipboardBuffer.clear()
        refineSession.clear()
        lastMode = null
        lastContextText = ""
        lastJudge = null
        lastMirrorTelemetry = null
        lastCandidates = emptyList()
        lastVisionTranscript = null
        lastProcessedScreenshotKey = null
        lastScreenshotDetectedContactName = null
        unmatchedDetectedContactName = null
        approvedStaleScreenshotKey = null
        selectedToneName = null
        lastUndoRestoreText = null
        hasActiveCrossTalkAlert = false
        hasAppAutoSwitchedScenario = false
        lastResultSupportsVlFallback = false
        btnQuickCreatePersona.visibility = View.GONE
        cancelPendingRewrite()
        setLoading(false)
        staleScreenshotCard.visibility = View.GONE
        judgeCard.visibility = View.GONE
        tvJudgeOriginalGist.visibility = View.GONE
        tvCautionBanner.visibility = View.GONE
        tvNoReplyHint.visibility = View.GONE
        pendingFactSelections.clear()
        factConfirmCard.visibility = View.GONE
        candidatesContainer.removeAllViews()
        errorStateCard.visibility = View.GONE
        errorRecoveryRow.removeAllViews()
        tvPlaceholder.visibility = View.GONE
        applyReplyPanelState(ReplyPanelState.IDLE)
        setReplyStatusBanner("已一键隐私清屏")
        updateIdleAppendBadge()
        renderToneChips()
        renderQuickRefineChips()
        syncDashboardDeclutterState()
    }

    private fun handleReadClipboard() {
        lastResultSupportsVlFallback = false
        hasActiveCrossTalkAlert = false
        val (rawText, isSensitive) = readClipboardTextSafe()
        if (isSensitive) {
            showMessage("隐私保护：剪贴板内容被系统标记为敏感信息（如密码/验证码），已拦截上传至云端。")
            return
        }

        if (rawText.isEmpty() && clipboardBuffer.count() == 0) {
            showMessage("剪贴板为空，请先复制对方消息后再点「读剪贴板」。")
            return
        }
        if (rawText.isNotEmpty()) clipboardBuffer.append(rawText)
        updateIdleAppendBadge()

        val combinedContext = clipboardBuffer.formatForPrompt()
        val preview = clipboardBuffer.latest().orEmpty().replace("\n", " ").take(20)
        tvContextBanner.text = "剪贴板(${clipboardBuffer.count()}条)：$preview"
        applyReplyPanelState(ReplyPanelState.RESULT)
        runPipelineTask(
            mode = AssistMode.CLIPBOARD_REPLY,
            contextText = combinedContext,
            preferredTone = null,
            avoidReplies = emptyList(),
            loadingLabel = "阶段 1/2：正在研判局势与风险…"
        )
    }

    private fun handleSmartDraftOrKeyword() {
        lastResultSupportsVlFallback = false
        hasActiveCrossTalkAlert = false
        if (isSensitivePasswordInputField()) {
            showMessage("隐私保护：当前为密码输入框，已禁止读取或发送至云端。")
            return
        }
        val text = readCurrentInputFieldText().trim()
        if (text.isEmpty()) {
            showMessage("输入框为空，请先输入草稿或关键词再点「体检草稿」。")
            return
        }
        val isShortKeyword = text.length <= 14 && !text.contains("。") && !text.contains("？")
        val mode = if (isShortKeyword) AssistMode.KEYWORD_EXPAND else AssistMode.DRAFT_CHECK
        tvContextBanner.text = "${mode.label}：${text.replace("\n", " ").take(18)}"
        applyReplyPanelState(ReplyPanelState.RESULT)
        runPipelineTask(
            mode = mode,
            contextText = text,
            preferredTone = selectedToneName,
            avoidReplies = emptyList(),
            loadingLabel = if (isShortKeyword) "阶段 1/2：正在研判分寸并扩写…" else "阶段 1/2：正在体检草稿雷区…"
        )
    }

    private fun handleIcebreaker() {
        lastResultSupportsVlFallback = false
        hasActiveCrossTalkAlert = false
        val persona = repository.getActivePersona()
        val pack = repository.getActiveScenarioPack()
        val recentHint = clipboardBuffer.latest()?.let { "最近聊过：$it" }
            ?: "暂无最近消息，请结合「${pack.name}」场景与对象档案自然破冰。"
        tvContextBanner.text = "破冰：${pack.icon} ${persona.name}"
        applyReplyPanelState(ReplyPanelState.RESULT)
        runPipelineTask(
            mode = AssistMode.ICEBREAKER,
            contextText = recentHint,
            preferredTone = selectedToneName,
            avoidReplies = emptyList(),
            loadingLabel = "阶段 1/2：正在研判低压力切入点…"
        )
    }

    private suspend fun captureOneTapInMemoryScreenshot(): CachedFrame<Bitmap> {
        requestHideSelf(0)
        delay(340L)
        val result = try {
            ScreenCaptureAccessibilityService.captureScreenBitmap()
        } finally {
            requestShowSelf(0)
        }
        val bitmap = result.getOrElse { err ->
            val localized = formatAccessibilityCaptureError(err)
            if (err is AccessibilityCaptureException &&
                (err.reason == CaptureFailureReason.SERVICE_NOT_RUNNING ||
                    err.reason == CaptureFailureReason.NO_ACCESSIBILITY_ACCESS)
            ) {
                refreshHeaderAndChips()
            }
            throw IllegalStateException(localized)
        }
        return InMemoryScreenshotCache.put(bitmap, System.currentTimeMillis())
    }

    private fun formatAccessibilityCaptureError(err: Throwable): String {
        val a11yErr = err as? AccessibilityCaptureException ?: return err.message
            ?: themedContext.getString(R.string.a11y_capture_err_generic)
        return when (a11yErr.reason) {
            CaptureFailureReason.INTERVAL_TOO_SHORT -> themedContext.getString(R.string.a11y_capture_err_interval)
            CaptureFailureReason.SERVICE_NOT_RUNNING,
            CaptureFailureReason.NO_ACCESSIBILITY_ACCESS -> themedContext.getString(R.string.a11y_capture_err_no_access)
            CaptureFailureReason.SECURE_WINDOW -> themedContext.getString(R.string.a11y_capture_err_secure)
            CaptureFailureReason.INVALID_DISPLAY -> themedContext.getString(R.string.a11y_capture_err_display)
            CaptureFailureReason.TIMEOUT -> themedContext.getString(R.string.a11y_capture_err_timeout)
            CaptureFailureReason.UNSUPPORTED_OS -> themedContext.getString(R.string.a11y_toast_unsupported)
            CaptureFailureReason.ALREADY_IN_FLIGHT -> a11yErr.message
            CaptureFailureReason.BUFFER_ERROR,
            CaptureFailureReason.UNKNOWN -> themedContext.getString(R.string.a11y_capture_err_generic)
        }
    }

    private fun showQuickCreatePersonaPrompt(detectedName: String?) {
        val clean = detectedName?.trim().orEmpty()
        if (clean.isEmpty()) {
            btnQuickCreatePersona.visibility = View.GONE
            return
        }
        val baseLabel = themedContext.getString(R.string.ime_btn_quick_add_persona)
        btnQuickCreatePersona.text = if (clean.length <= 4) "$baseLabel·$clean" else baseLabel
        btnQuickCreatePersona.visibility = View.VISIBLE
    }

    private fun handleReadScreenshot(
        forceCloudVl: Boolean = false,
        reuseInMemoryIfAvailable: Boolean = false,
        allowStaleOverride: Boolean = false
    ) {
        val apiKey = repository.getApiKey()
        if (apiKey.isBlank()) {
            showMessage("请先点右下角「设置 → 模型与语音」配置 API Key。")
            return
        }

        activeJob?.cancel()
        val requestToken = langSwitchCoordinator.beginScreenshotRequest(forceCloudVl = forceCloudVl)
        applyReplyPanelState(ReplyPanelState.RESULT)
        hasActiveCrossTalkAlert = false
        panelScrollView.scrollTo(0, 0)
        staleScreenshotCard.visibility = View.GONE
        tvPlaceholder.visibility = View.GONE
        unmatchedDetectedContactName = null
        btnQuickCreatePersona.visibility = View.GONE

        val initialConfig = repository.getConfig()
        val useOfflineOcr = !forceCloudVl && initialConfig.screenshotEngineMode == ScreenshotEngineMode.OFFLINE_OCR_FIRST
        val cachedInMemory = if (reuseInMemoryIfAvailable) InMemoryScreenshotCache.borrowSnapshot() else null
        val useOneTapCapture = cachedInMemory == null && ScreenshotRouteResolver.resolve(
            accessibilityServiceRunning = ScreenCaptureAccessibilityService.isEnabled(),
            sdkInt = Build.VERSION.SDK_INT,
            preference = initialConfig.oneTapCapturePreference
        ) == ScreenshotCaptureRoute.ONE_TAP_ACCESSIBILITY

        setLoading(
            true,
            when {
                cachedInMemory != null -> "正在复用内存截图调用云端 VL…"
                useOneTapCapture -> "正在自动收起键盘并内存截屏…"
                useOfflineOcr -> "端侧离线 OCR 极速识图中…"
                else -> "正在读取最新截图并调用云端 VL…"
            }
        )

        val job = serviceScope.launch {
            try {
                val bitmap: Bitmap
                val ownedLocally: Boolean
                val displayName: String
                val capturedAtMs: Long
                val sourceIsInMemory: Boolean

                when {
                    cachedInMemory != null -> {
                        bitmap = cachedInMemory.value
                        ownedLocally = true
                        displayName = "内存截屏"
                        capturedAtMs = cachedInMemory.capturedAtMs
                        sourceIsInMemory = true
                    }
                    useOneTapCapture -> {
                        val frame = captureOneTapInMemoryScreenshot()
                        val safeSnapshot = InMemoryScreenshotCache.borrowSnapshot()
                            ?: throw IllegalStateException("内存截屏缓存已失效，请重新点「读截图」。")
                        bitmap = safeSnapshot.value
                        ownedLocally = true
                        displayName = "一键内存截屏"
                        capturedAtMs = frame.capturedAtMs
                        sourceIsInMemory = true
                        applyReplyPanelState(ReplyPanelState.RESULT)
                        setLoading(true, if (useOfflineOcr) "内存截屏完成，端侧离线 OCR 识图中…" else "内存截屏完成，云端 VL 解析中…")
                    }
                    else -> {
                        val meta = withContext(Dispatchers.IO) {
                            ScreenshotReader.selectLatestScreenshotMeta(
                                context = applicationContext,
                                previousScreenshotKey = if (forceCloudVl || allowStaleOverride) null else lastProcessedScreenshotKey
                            )
                        }
                        val freshness = ScreenshotSelector.assessFreshness(meta.capturedAtMs)
                        val overrideEffective = allowStaleOverride ||
                            (approvedStaleScreenshotKey != null && approvedStaleScreenshotKey == meta.uniqueKey)
                        if (freshness.shouldBlockByDefault && !overrideEffective) {
                            // Hard block BEFORE bitmap decode, OCR, contact auto-switch, or LLM calls
                            pendingStaleForceCloudVl = forceCloudVl
                            lastResultSupportsVlFallback = false
                            judgeCard.visibility = View.GONE
                            factConfirmCard.visibility = View.GONE
                            tvPlaceholder.visibility = View.GONE
                            candidatesContainer.removeAllViews()
                            tvStaleCardTitle.text = freshness.blockTitle ?: "检测到旧截图（${freshness.ageShortLabel}）"
                            tvStaleCardBody.text = freshness.blockBody
                                ?: "已默认暂停读取，防止旧图串台和浪费 Token。请重新截屏或点「仍要读取旧图」。"
                            staleScreenshotCard.visibility = View.VISIBLE
                            tvContextBanner.text = "已暂停读取旧截图（${freshness.ageShortLabel}）"
                            syncDashboardDeclutterState()
                            return@launch
                        }
                        if (freshness.shouldBlockByDefault && allowStaleOverride) {
                            approvedStaleScreenshotKey = meta.uniqueKey
                        }
                        val loaded = withContext(Dispatchers.IO) {
                            ScreenshotReader.decodeScreenshotBitmap(
                                context = applicationContext,
                                meta = meta,
                                maxDimension = 1440
                            )
                        }
                        lastProcessedScreenshotKey = loaded.uniqueKey
                        bitmap = loaded.bitmap
                        ownedLocally = true
                        displayName = loaded.displayName
                        capturedAtMs = loaded.capturedAtMs
                        sourceIsInMemory = false
                    }
                }

                val freshness = if (sourceIsInMemory) null else ScreenshotSelector.assessFreshness(capturedAtMs)
                val ageShort = if (sourceIsInMemory) "内存截屏" else freshness?.ageShortLabel ?: "刚截屏"
                val mildNotice = freshness?.mildNotice
                val isUserConfirmedOld = !sourceIsInMemory && freshness?.tier == ScreenshotFreshnessTier.BLOCKED_STALE
                candidatesContainer.removeAllViews()

                val pack = repository.getActiveScenarioPack()
                val selfProfile = repository.getSelfProfile()
                val jevKey = repository.getJevApiKey()
                val response: PipelineResponse
                val finalBannerText: String

                try {
                    if (useOfflineOcr) {
                        val ocr = OfflineScreenshotOcrEngine.recognize(bitmap)
                        val parsed = ChatScreenshotLayoutParser.parse(ocr.lines)
                        observability.record(
                            TelemetryEvent(
                                timestampMs = System.currentTimeMillis(),
                                entryType = TelemetryEntryType.OCR,
                                durationMs = ocr.elapsedMs,
                                stageTimingsMs = mapOf("ocr" to ocr.elapsedMs),
                                model = "mlkit-chinese-ocr",
                                scenarioPackId = pack.id,
                                targetLanguage = repository.getConfig().replyLanguage.name,
                                success = true
                            )
                        )
                        observability.recordDebugTrace(
                            label = "OFFLINE_OCR",
                            sanitizedOcrStructure = "route=${if (sourceIsInMemory) "ONE_TAP_RAM" else "GALLERY"}, lines=${ocr.lines.size}, msgs=${parsed.messages.size}, chars=${parsed.totalCharCount}, group=${parsed.isGroupChat}, hasHeader=${!parsed.detectedContactName.isNullOrBlank()}"
                        )

                        val bindingResolution = ContactPersonaMatcher.resolveOcrContactBinding(
                            detectedContactName = parsed.detectedContactName,
                            currentPersona = repository.getActivePersona(),
                            personas = repository.getPersonas()
                        )
                        val contactStatus = when (bindingResolution.action) {
                            OcrContactBindingAction.SWITCH_TO_MATCHED,
                            OcrContactBindingAction.KEEP_MATCHED -> {
                                repository.setActivePersonaId(bindingResolution.targetPersona.id)
                                val switchReason = crossTalkGuard.onPersonaActivated(
                                    bindingResolution.targetPersona.id,
                                    fromOcrAutoSwitch = true
                                )
                                if (switchReason != CrossTalkResetReason.NONE) {
                                    resetContextForCrossTalk(
                                        switchReason,
                                        cancelActiveJob = false,
                                        clearInMemoryScreenshot = false
                                    )
                                }
                                lastScreenshotDetectedContactName = bindingResolution.detectedName
                                unmatchedDetectedContactName = null
                                hasActiveCrossTalkAlert = false
                                btnQuickCreatePersona.visibility = View.GONE
                                refreshHeaderAndChips()
                                "已识别对象：${bindingResolution.targetPersona.name}"
                            }
                            OcrContactBindingAction.UNBIND_TO_GENERIC -> {
                                repository.setActivePersonaId(PersonaProfile.GENERIC_ID)
                                val unbindReason = crossTalkGuard.onOcrUnmatchedContactObserved(
                                    bindingResolution.detectedName.orEmpty()
                                )
                                if (unbindReason != CrossTalkResetReason.NONE) {
                                    resetContextForCrossTalk(
                                        unbindReason,
                                        cancelActiveJob = false,
                                        clearInMemoryScreenshot = false
                                    )
                                }
                                lastScreenshotDetectedContactName = bindingResolution.detectedName
                                unmatchedDetectedContactName = bindingResolution.detectedName
                                hasActiveCrossTalkAlert = true
                                showQuickCreatePersonaPrompt(bindingResolution.detectedName)
                                refreshHeaderAndChips()
                                "换人防串台：识别到「${bindingResolution.detectedName}」，已自动解绑为通用"
                            }
                            OcrContactBindingAction.KEEP_GENERIC_UNMATCHED -> {
                                val unbindReason = crossTalkGuard.onOcrUnmatchedContactObserved(
                                    bindingResolution.detectedName.orEmpty()
                                )
                                if (unbindReason != CrossTalkResetReason.NONE) {
                                    resetContextForCrossTalk(
                                        unbindReason,
                                        cancelActiveJob = false,
                                        clearInMemoryScreenshot = false
                                    )
                                }
                                lastScreenshotDetectedContactName = bindingResolution.detectedName
                                unmatchedDetectedContactName = bindingResolution.detectedName
                                showQuickCreatePersonaPrompt(bindingResolution.detectedName)
                                refreshHeaderAndChips()
                                "识别到「${bindingResolution.detectedName}」（未建档 · 通用）"
                            }
                            OcrContactBindingAction.NO_CONTACT_DETECTED -> {
                                lastScreenshotDetectedContactName = null
                                if (sourceIsInMemory) "一键内存截屏" else displayName
                            }
                        }

                        if (parsed.looksLikeImageHeavy) {
                            lastResultSupportsVlFallback = true
                            btnFallbackToVl.text = themedContext.getString(R.string.ime_btn_vl_fallback)
                            tvContextBanner.text = when {
                                mildNotice != null -> "$contactStatus · $mildNotice"
                                isUserConfirmedOld -> "已确认读旧图($ageShort) · $contactStatus"
                                else -> "$contactStatus · 离线 OCR ${ocr.elapsedMs}ms"
                            }
                            syncDashboardDeclutterState()
                            showMessage("离线 OCR 仅识别到 ${parsed.totalCharCount} 字，疑似纯图片/表情包，请点下方「改用 VL 看画面」。")
                            return@launch
                        }

                        lastResultSupportsVlFallback = true
                        btnFallbackToVl.text = if (parsed.hasRecentImageOrUncertainMedia) {
                            "含图片/背景 · VL 精读"
                        } else {
                            themedContext.getString(R.string.ime_btn_use_vl)
                        }
                        syncDashboardDeclutterState()
                        val elapsedLabel = if (ocr.elapsedMs >= 1000L) String.format("%.1fs", ocr.elapsedMs / 1000f) else "${ocr.elapsedMs}ms"
                        finalBannerText = when {
                            mildNotice != null -> "$contactStatus · $mildNotice"
                            isUserConfirmedOld -> "已确认读旧图($ageShort) · $contactStatus"
                            else -> "$contactStatus · 离线 OCR $elapsedLabel · $ageShort"
                        }
                        tvContextBanner.text = finalBannerText
                        setLoading(true, "离线 OCR $elapsedLabel，阶段 1/2 研判中…")

                        response = pipeline.execute(
                            mode = AssistMode.SCREENSHOT_REPLY,
                            contextText = parsed.formattedTranscript,
                            persona = repository.getActivePersona(),
                            tones = pack.tones,
                            config = repository.getConfig(),
                            apiKey = apiKey,
                            jevApiKey = jevKey,
                            preferredToneName = null,
                            forceRefreshJudge = true,
                            visionTranscript = parsed.formattedTranscript,
                            selfProfile = selfProfile,
                            scenarioPack = pack,
                            onJudgeReady = { judge ->
                                if (!langSwitchCoordinator.isCurrent(requestToken)) return@execute
                                renderJudgeOnly(judge)
                                setLoading(true, "研判已出，阶段 2/2 起草候选中…")
                            }
                        )
                    } else {
                        lastResultSupportsVlFallback = false
                        syncDashboardDeclutterState()
                        val vlTag = if (cachedInMemory != null) "云端 VL（复用内存截屏）" else "云端 VL · $ageShort"
                        finalBannerText = when {
                            mildNotice != null -> "$vlTag · $mildNotice"
                            isUserConfirmedOld -> "已确认读旧图($ageShort) · 云端 VL"
                            else -> vlTag
                        }
                        tvContextBanner.text = finalBannerText
                        setLoading(true, "云端 Qwen3-VL 视觉解析中…")
                        val base64 = withContext(Dispatchers.IO) { ScreenshotReader.encodeBitmapToBase64Jpeg(bitmap) }
                        response = pipeline.executeFromScreenshot(
                            base64Jpeg = base64,
                            persona = repository.getActivePersona(),
                            tones = pack.tones,
                            config = repository.getConfig(),
                            apiKey = apiKey,
                            jevApiKey = jevKey,
                            preferredToneName = null,
                            selfProfile = selfProfile,
                            scenarioPack = pack,
                            forceRefreshJudge = true,
                            onJudgeReady = { judge ->
                                if (!langSwitchCoordinator.isCurrent(requestToken)) return@executeFromScreenshot
                                renderJudgeOnly(judge)
                                setLoading(true, "研判已出，阶段 2/2 起草候选中…")
                            }
                        )
                    }
                } finally {
                    if (ownedLocally && !bitmap.isRecycled) bitmap.recycle()
                }

                if (!langSwitchCoordinator.isCurrent(requestToken)) return@launch
                hideQuickTypoFix()
                refineSession.clear()
                lastMode = response.mode
                lastContextText = response.visionTranscript ?: ""
                lastVisionTranscript = response.visionTranscript
                renderResponse(response)
                tvContextBanner.text = when {
                    response.fallbackUsedNotice != null -> response.fallbackUsedNotice
                    else -> finalBannerText
                }
                panelScrollView.scrollTo(0, 0)
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                if (langSwitchCoordinator.isCurrent(requestToken)) {
                    showMessage(e.message ?: "截图研判失败，请稍后重试。")
                }
            } finally {
                langSwitchCoordinator.finishRequest(requestToken)
                if (activeJob == coroutineContext[Job]) setLoading(false)
            }
        }
        activeJob = job
    }

    private fun handleRefreshBatch() {
        val lastRefineTurn = refineSession.lastTurn()
        if (refineSession.isActive() && lastRefineTurn != null && lastCandidates.isNotEmpty()) {
            val base = refineSession.currentTarget(lastCandidates, readCurrentInputFieldText())
            executeRefineTask(
                baseReply = base,
                instruction = lastRefineTurn.instruction,
                label = "微调换一批（保留既有要求）…",
                splitIntoTwo = lastRefineTurn.splitIntoTwo,
                avoidReplies = lastCandidates.map { it.text },
                recordAsNewTurn = false
            )
            return
        }
        val mode = lastMode
        if (mode == null || lastContextText.isBlank()) {
            showMessage("请先在待机页选择读截图、读剪贴板、体检草稿或破冰。")
            return
        }
        runPipelineTask(
            mode = mode,
            contextText = lastContextText,
            preferredTone = selectedToneName,
            avoidReplies = lastCandidates.map { it.text },
            loadingLabel = "复用研判结果，正在换一批候选…",
            visionTranscript = lastVisionTranscript
        )
    }

    private fun handleToneSelected(toneName: String) {
        selectedToneName = toneName
        renderToneChips()
        val mode = lastMode
        if (mode != null && lastContextText.isNotBlank()) {
            runPipelineTask(
                mode = mode,
                contextText = lastContextText,
                preferredTone = toneName,
                avoidReplies = emptyList(),
                loadingLabel = "按「$toneName」重跑起草层…",
                visionTranscript = lastVisionTranscript
            )
        }
    }

    private fun handleQuickRefine(action: QuickRefineAction) {
        val baseReply = refineSession.currentTarget(lastCandidates, readCurrentInputFieldText())
        if (baseReply.isBlank()) {
            showMessage("请先生成候选或在输入框写一句内容，再点「${action.label}」。")
            return
        }
        executeRefineTask(
            baseReply = baseReply,
            instruction = action.instruction,
            label = "按「${action.label}」微调中…",
            splitIntoTwo = action.splitIntoTwo
        )
    }

    private fun startPlainTextRewrite(candidateText: String) {
        hideQuickTypoFix()
        refineSession.selectTarget(candidateText)
        pendingRewriteBase = candidateText
        clearCurrentInputField()
        rewriteStepBanner.visibility = View.VISIBLE
        val nextRound = refineSession.roundCount() + 1
        tvRewriteTarget.text = "第 ${nextRound} 轮微调 · 待改：${candidateText.take(18)}… 输入要求后点右侧"
        tvContextBanner.text = "已锁定微调目标，请打字或语音提要求"
        if (lastCandidates.isNotEmpty()) {
            renderCandidates(lastCandidates, selectedToneName ?: "")
        }
        syncDashboardDeclutterState()
    }

    private fun cancelPendingRewrite() {
        pendingRewriteBase = null
        rewriteStepBanner.visibility = View.GONE
        syncDashboardDeclutterState()
    }

    private fun handleApplyPlainTextRewrite() {
        val base = pendingRewriteBase ?: refineSession.currentTarget(lastCandidates)
        if (base.isBlank()) return
        val requirement = readCurrentInputFieldText().trim()
        if (requirement.isEmpty()) {
            showMessage("请先在输入框打一句白话要求。")
            return
        }
        clearCurrentInputField()
        // Keep pendingRewriteBase & rewriteStepBanner alive during request so multi-turn rewrite
        // continues seamlessly on success and remains retryable on failure!
        tvRewriteTarget.text = "正在按「${requirement.take(16)}」生成新一轮微调…"
        executeRefineTask(
            baseReply = base,
            instruction = requirement,
            label = "按要求改写中…",
            splitIntoTwo = requirement.contains("两句") || requirement.contains("拆成"),
            fromPlainTextRewrite = true
        )
    }

    private fun handleUndoRefine() {
        val prev = refineSession.undo() ?: return
        lastCandidates = prev.candidates
        selectedToneName = prev.activeTone
        renderCandidates(prev.candidates, prev.activeTone)
        renderToneChips()
        renderQuickRefineChips()
        if (rewriteStepBanner.visibility == View.VISIBLE) {
            val restoredBase = prev.targetBaseReply ?: prev.candidates.firstOrNull()?.text
            pendingRewriteBase = restoredBase
            tvRewriteTarget.text = if (restoredBase != null) {
                "已回退 · 待改：${restoredBase.take(18)}… 可继续提要求"
            } else {
                "已回退上一版"
            }
        }
        tvContextBanner.text = if (refineSession.roundCount() > 0) {
            "已回退至第 ${refineSession.roundCount()} 轮微调"
        } else {
            "已回退至微调前版本"
        }
    }

    // =========================================================================
    // UNIFIED CLOUD ASR + PRESS-TO-TALK (Direct vs Polish)
    // =========================================================================

    private fun toggleVoiceCapture(target: VoiceTarget) {
        if (isRecordingCloudVoice) {
            finishCloudVoiceRecording(cancelled = false)
            return
        }
        if (isListeningVoice) {
            stopVoiceListening()
            setStatusBannerForActiveMode("已停止语音输入")
            return
        }
        if (!hasRecordAudioPermission()) {
            val msg = "尚未授予麦克风权限，请点右下角「设置 → 首页」授予麦克风权限。"
            if (target == VoiceTarget.ASK_AI) showAskError(msg) else showMessage(msg)
            return
        }
        val baseReplyForRefine = if (target == VoiceTarget.REFINE_REPLY) {
            refineSession.currentTarget(lastCandidates, readCurrentInputFieldText())
        } else {
            ""
        }
        when (repository.getConfig().voiceEngineType) {
            VoiceEngineType.LOCAL_SHERPA_SENSEVOICE -> {
                val localModel = repository.getConfig().localAsrModelType
                if (!LocalAsrModelManager.isModelReady(applicationContext, localModel)) {
                    val msg = missingLocalModelMessage(localModel)
                    showVoiceWarning(msg, badge = "缺少模型")
                    if (target == VoiceTarget.ASK_AI) showAskError(msg)
                    return
                }
                startCloudVoiceRecording(target, baseReplyForRefine)
            }
            VoiceEngineType.SYSTEM_ON_DEVICE -> {
                startNativeSpeechRecognizer(target, baseReplyForRefine)
            }
            VoiceEngineType.CLOUD_ASR -> {
                if (repository.getApiKey().isNotBlank()) {
                    startCloudVoiceRecording(target, baseReplyForRefine)
                } else {
                    startNativeSpeechRecognizer(target, baseReplyForRefine)
                }
            }
        }
    }

    private fun setupHoldToTalkListener() {
        val density = themedContext.resources.displayMetrics.density
        val listener = View.OnTouchListener { view, event ->
            val cancelThresholdPx = (if (view.id == R.id.btnHeroHoldToTalk) 96f else 72f) * density
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Prevent double-tap from aborting an in-flight voice transcription
                    if (isTranscribingVoice) {
                        setStatusBannerForActiveMode(themedContext.getString(R.string.ime_voice_transcribing))
                        return@OnTouchListener true
                    }
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    view.isPressed = true
                    if (!hasRecordAudioPermission()) {
                        val msg = "尚未授予麦克风权限，请点右下角「设置 → 首页」授予麦克风权限。"
                        showVoiceWarning(msg, badge = "缺少权限")
                        if (currentMode == KeyboardMode.ASK_AI) showAskError(msg)
                        return@OnTouchListener true
                    }
                    holdToTalkDownY = event.y
                    holdToTalkStartMs = System.currentTimeMillis()
                    lastVoiceElapsedMs = 0L
                    holdToTalkCancelling = false
                    clearTransientVoiceFeedback()
                    ImeHaptics.voicePress(view)
                    val target = when {
                        currentMode == KeyboardMode.ASK_AI -> VoiceTarget.ASK_AI
                        voiceInputMode == VoiceInputMode.POLISH -> VoiceTarget.POLISH_VOICE
                        else -> VoiceTarget.DIRECT_DICTATION
                    }
                    when (repository.getConfig().voiceEngineType) {
                        VoiceEngineType.LOCAL_SHERPA_SENSEVOICE -> {
                            val localModel = repository.getConfig().localAsrModelType
                            if (!LocalAsrModelManager.isModelReady(applicationContext, localModel)) {
                                holdToTalkActive = false
                                val msg = missingLocalModelMessage(localModel)
                                showVoiceWarning(msg, badge = "缺少模型")
                                return@OnTouchListener true
                            }
                            holdToTalkActive = true
                            startCloudVoiceRecording(target, "")
                        }
                        VoiceEngineType.SYSTEM_ON_DEVICE -> {
                            holdToTalkActive = false
                            startNativeSpeechRecognizer(target, "")
                        }
                        VoiceEngineType.CLOUD_ASR -> {
                            if (repository.getApiKey().isNotBlank()) {
                                holdToTalkActive = true
                                startCloudVoiceRecording(target, "")
                            } else {
                                holdToTalkActive = false
                                startNativeSpeechRecognizer(target, "")
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (holdToTalkActive && isRecordingCloudVoice) {
                        val isCancelling = (holdToTalkDownY - event.y) > cancelThresholdPx
                        if (isCancelling != holdToTalkCancelling) {
                            holdToTalkCancelling = isCancelling
                            if (isCancelling) {
                                ImeHaptics.voiceCancelThreshold(view)
                            } else {
                                ImeHaptics.subtleTick(view)
                            }
                            updateHoldToTalkVisual(elapsedMs = lastVoiceElapsedMs, level01 = 0f, dbfs = -60)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    if (holdToTalkActive && isRecordingCloudVoice) {
                        val heldMs = (System.currentTimeMillis() - holdToTalkStartMs).coerceAtLeast(0L)
                        // Treat unexpected OS ACTION_CANCEL after valid speech duration as a normal release
                        // unless the user actively slid upward into the cancel zone.
                        val shouldCancel = holdToTalkCancelling ||
                            (event.actionMasked == MotionEvent.ACTION_CANCEL && heldMs < PcmWavVoiceRecorder.MIN_DURATION_MS)
                        holdToTalkActive = false
                        holdToTalkCancelling = false
                        finishCloudVoiceRecording(cancelled = shouldCancel)
                    }
                    true
                }
                else -> false
            }
        }
        btnHoldToTalk.setOnTouchListener(listener)
        btnHeroHoldToTalk.setOnTouchListener(listener)
    }

    private fun missingLocalModelMessage(modelType: LocalAsrModelType): String {
        return when (modelType) {
            LocalAsrModelType.SENSEVOICE_MULTI -> themedContext.getString(R.string.ime_voice_local_model_missing)
            LocalAsrModelType.WENETSPEECH_WU -> themedContext.getString(R.string.ime_voice_local_wu_model_missing)
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun startCloudVoiceRecording(target: VoiceTarget, baseReplyForRefine: String) {
        hideQuickTypoFix()
        voiceTarget = target
        pendingVoiceRefineBase = baseReplyForRefine
        voiceTranscribeJob?.cancel()
        voiceStartJob?.cancel()
        isTranscribingVoice = false

        val token = voiceSessionSeq.incrementAndGet()
        isRecordingCloudVoice = true
        when (target) {
            VoiceTarget.DIRECT_DICTATION, VoiceTarget.POLISH_VOICE -> {
                updateHoldToTalkVisual(0L, 0f, -60)
            }
            VoiceTarget.ASK_AI -> {
                btnAskVoice.text = "● 正在听"
                tvAskHeaderStatus.text = "正在听…松手或再点自动发问"
                if (holdToTalkActive) {
                    val onPrimary = ThemeAndLocaleHelper.resolveColor(
                        themedContext,
                        com.google.android.material.R.attr.colorOnPrimary
                    )
                    btnHoldToTalk.setBackgroundResource(R.drawable.bg_pill_primary)
                    btnHoldToTalk.setTextColor(onPrimary)
                    btnHoldToTalk.text = "正在听 · 上滑取消"
                }
            }
            VoiceTarget.REFINE_REPLY -> {
                tvContextBanner.text = "正在听…再点「语音改」完成"
                renderQuickRefineChips()
            }
        }

        // Start AudioRecord + AudioFocus off Main Thread so ACTION_DOWN never drops frames
        voiceStartJob = serviceScope.launch {
            val startResult = withContext(Dispatchers.IO) {
                voiceRecorder.start(
                    onFocusLost = {
                        rootView?.post {
                            if (voiceSessionSeq.get() == token && isRecordingCloudVoice) {
                                isRecordingCloudVoice = false
                                holdToTalkActive = false
                                holdToTalkCancelling = false
                                showVoiceWarning("音频焦点被其他应用打断，已自动停止录音", badge = "已中断")
                            }
                        }
                    }
                ) { elapsedMs, level01, dbfs ->
                    rootView?.post {
                        if (voiceSessionSeq.get() != token || !isRecordingCloudVoice) return@post
                        lastVoiceElapsedMs = elapsedMs
                        val secStr = String.format("%.1fs", elapsedMs / 1000f)
                        when (voiceTarget) {
                            VoiceTarget.DIRECT_DICTATION, VoiceTarget.POLISH_VOICE -> {
                                updateHoldToTalkVisual(elapsedMs, level01, dbfs)
                            }
                            VoiceTarget.ASK_AI -> {
                                btnAskVoice.text = "● $secStr"
                                tvAskHeaderStatus.text = "正在听 · $secStr · 松手发问"
                                if (holdToTalkActive) {
                                    btnHoldToTalk.text = if (holdToTalkCancelling) {
                                        "松手取消发问"
                                    } else {
                                        "正在听 · $secStr · 上滑取消"
                                    }
                                }
                            }
                            VoiceTarget.REFINE_REPLY -> tvContextBanner.text = "正在听 · $secStr（再点完成）"
                        }
                    }
                }
            }

            if (voiceSessionSeq.get() != token) {
                if (startResult.isSuccess) {
                    voiceRecorder.cancelAsync()
                }
                return@launch
            }
            if (startResult.isFailure) {
                holdToTalkActive = false
                isRecordingCloudVoice = false
                val errMsg = startResult.exceptionOrNull()?.message ?: "启动录音失败，请重试。"
                showVoiceWarning(errMsg, badge = "录音失败")
                if (target == VoiceTarget.ASK_AI) showAskError(errMsg)
            }
        }
    }

    private fun finishCloudVoiceRecording(cancelled: Boolean) {
        if (cancelled) {
            voiceSessionSeq.incrementAndGet()
        }
        isRecordingCloudVoice = false
        val target = voiceTarget
        val refineBase = pendingVoiceRefineBase
        val startPending = voiceStartJob
        btnAskVoice.text = themedContext.getString(R.string.ime_ask_voice)
        renderQuickRefineChips()

        if (cancelled) {
            voiceStopJob?.cancel()
            voiceStopJob = serviceScope.launch(Dispatchers.IO) {
                runCatching { startPending?.join() }
                voiceRecorder.cancel()
            }
            resetHoldToTalkVisual()
            if (currentMode == KeyboardMode.REPLY && replyPanelState == ReplyPanelState.IDLE) {
                setReplyStatusBanner("")
            } else {
                setStatusBannerForActiveMode("已取消语音输入")
            }
            return
        }

        // Wait for async start if still completing, then run stop + VAD + WAV encode off Main Thread
        voiceStopJob?.cancel()
        voiceStopJob = serviceScope.launch {
            val recorded = withContext(Dispatchers.IO) {
                runCatching { startPending?.join() }
                voiceRecorder.stopAndEncodeWav()
            }
            handleCompletedVoiceRecording(recorded, target, refineBase)
        }
    }

    private fun handleCompletedVoiceRecording(
        recorded: VoiceRecordingResult,
        target: VoiceTarget,
        refineBase: String
    ) {
        when (recorded) {
            is VoiceRecordingResult.TooShort -> {
                val msg = themedContext.getString(R.string.ime_voice_too_short)
                showVoiceWarning(msg, badge = "时间太短")
            }
            is VoiceRecordingResult.SilentAudio -> {
                // Local VAD silence guard: zero cloud cost + unmistakable diagnostic feedback on Hero Panel & top bar
                val detailMsg = themedContext.getString(
                    R.string.ime_voice_silent_blocked_detail,
                    recorded.energy.peakAmplitude
                )
                showVoiceWarning(detailMsg, badge = "声音太小")
            }
            is VoiceRecordingResult.Error -> {
                showVoiceWarning(recorded.message, badge = "录音失败")
            }
            is VoiceRecordingResult.Success -> {
                val activeConfig = repository.getConfig()
                val activeEngine = activeConfig.voiceEngineType
                val activeLocalModel = activeConfig.localAsrModelType
                val useLocalSherpa = activeEngine == VoiceEngineType.LOCAL_SHERPA_SENSEVOICE
                val transcribingLabel = if (useLocalSherpa) {
                    if (LocalSenseVoiceRecognizer.isLoadedFor(activeLocalModel)) {
                        themedContext.getString(R.string.ime_voice_local_decoding)
                    } else {
                        themedContext.getString(R.string.ime_voice_local_loading_model)
                    }
                } else {
                    themedContext.getString(R.string.ime_voice_transcribing)
                }
                val uiBanner = VoiceStatusFormatter.transcribing(recorded.durationMs, transcribingLabel)
                isTranscribingVoice = true

                if (target == VoiceTarget.DIRECT_DICTATION || target == VoiceTarget.POLISH_VOICE) {
                    val colorPrimary = ThemeAndLocaleHelper.resolveColor(
                        themedContext,
                        com.google.android.material.R.attr.colorPrimary
                    )
                    btnHoldToTalk.setBackgroundResource(R.drawable.bg_pill_action)
                    btnHoldToTalk.setTextColor(colorPrimary)
                    btnHoldToTalk.text = uiBanner.topBanner

                    idleVoiceHeroCard.setBackgroundResource(R.drawable.bg_card)
                    ivHeroMic.visibility = View.GONE
                    pbHeroVoiceLoading.visibility = View.VISIBLE
                    tvHeroVoiceTitle.setTextColor(colorPrimary)
                    tvHeroVoiceTitle.text = uiBanner.title
                    tvHeroVoiceSub.setTextColor(colorPrimary)
                    tvHeroVoiceSub.text = if (useLocalSherpa) {
                        when (activeLocalModel) {
                            LocalAsrModelType.SENSEVOICE_MULTI -> "本地 SenseVoice 离线推理（0 Token）…"
                            LocalAsrModelType.WENETSPEECH_WU -> "本地 WenetSpeech-Wu 沪语离线推理（0 Token）…"
                        }
                    } else {
                        uiBanner.subtitle
                    }
                    tvHeroVoiceBadge.setTextColor(colorPrimary)
                    tvHeroVoiceBadge.text = if (useLocalSherpa) {
                        when (activeLocalModel) {
                            LocalAsrModelType.SENSEVOICE_MULTI -> "离线 ASR"
                            LocalAsrModelType.WENETSPEECH_WU -> "离线沪语"
                        }
                    } else {
                        uiBanner.badge
                    }
                }
                setStatusBannerForActiveMode(uiBanner.topBanner)
                if (currentMode == KeyboardMode.ASK_AI) {
                    setAskLoading(true, uiBanner.topBanner)
                } else {
                    setLoading(true, uiBanner.topBanner)
                }

                voiceTranscribeJob?.cancel()
                voiceTranscribeJob = serviceScope.launch {
                    var keptCustomFeedback = false
                    val asrStartMs = System.currentTimeMillis()
                    try {
                        val config = repository.getConfig()
                        val asrModelName = if (useLocalSherpa) {
                            "local:${config.localAsrModelType.name}"
                        } else {
                            config.asrModel.ifBlank { com.cuekey.keyboard.model.AiConfig.DEFAULT_ASR_MODEL }
                        }
                        val transcribeResult: Result<String> = if (useLocalSherpa) {
                            LocalSenseVoiceRecognizer.transcribePcm16(
                                context = applicationContext,
                                pcmBytes = recorded.pcmBytes,
                                cleanFillers = config.voiceAutoCleanFillers,
                                modelType = config.localAsrModelType,
                                onLoadingModel = {
                                    rootView?.post {
                                        val loadLabel = themedContext.getString(R.string.ime_voice_local_loading_model)
                                        tvHeroVoiceTitle.text = loadLabel
                                        setStatusBannerForActiveMode(loadLabel)
                                        if (currentMode == KeyboardMode.ASK_AI) {
                                            setAskLoading(true, loadLabel)
                                        } else {
                                            setLoading(true, loadLabel)
                                        }
                                    }
                                }
                            ).map { it.text }
                        } else {
                            apiClient.transcribeAudio(recorded.wavBytes, config, repository.getApiKey())
                        }
                        val asrElapsedMs = (System.currentTimeMillis() - asrStartMs).coerceAtLeast(0L)

                        transcribeResult
                            .onSuccess { text ->
                                observability.record(
                                    TelemetryEvent(
                                        timestampMs = System.currentTimeMillis(),
                                        entryType = TelemetryEntryType.VOICE,
                                        durationMs = asrElapsedMs,
                                        model = asrModelName,
                                        scenarioPackId = repository.getActiveScenarioPackId(),
                                        targetLanguage = config.replyLanguage.name,
                                        httpStatus = if (useLocalSherpa) null else 200,
                                        success = true
                                    )
                                )
                                isTranscribingVoice = false
                                if (currentMode == KeyboardMode.ASK_AI) setAskLoading(false) else setLoading(false)
                                keptCustomFeedback = onVoiceTranscribed(text, target, refineBase)
                            }
                            .onFailure { err ->
                                observability.record(
                                    TelemetryEvent(
                                        timestampMs = System.currentTimeMillis(),
                                        entryType = TelemetryEntryType.VOICE,
                                        durationMs = asrElapsedMs,
                                        model = asrModelName,
                                        scenarioPackId = repository.getActiveScenarioPackId(),
                                        httpStatus = (err as? ApiCallException)?.httpCode,
                                        success = false,
                                        errorSummary = err.message ?: "语音转写失败"
                                    )
                                )
                                isTranscribingVoice = false
                                if (currentMode == KeyboardMode.ASK_AI) setAskLoading(false) else setLoading(false)
                                val msg = err.message ?: "语音转写失败，请重试。"
                                showVoiceWarning(msg, badge = "转写失败")
                                keptCustomFeedback = true
                                if (target == VoiceTarget.ASK_AI) showAskError(msg)
                            }
                    } catch (_: CancellationException) {
                        isTranscribingVoice = false
                        if (currentMode == KeyboardMode.ASK_AI) setAskLoading(false) else setLoading(false)
                    } finally {
                        isTranscribingVoice = false
                        if (!keptCustomFeedback) {
                            resetHoldToTalkVisual()
                        }
                    }
                }
            }
        }
    }

    /**
     * Returns true if a visible status/warning banner was intentionally left on the Hero Voice Panel.
     */
    private fun onVoiceTranscribed(spoken: String, target: VoiceTarget, baseReplyForRefine: String): Boolean {
        val rawClean = spoken.trim()
        if (rawClean.isEmpty()) {
            showVoiceWarning(themedContext.getString(R.string.ime_voice_empty_result), badge = "未识别")
            return true
        }
        // Layer-1 (< 1 ms) deterministic hotword & misrecognition replacement across all 3 voice engines
        val clean = VoiceHotwordReplacer.applyLocalReplacements(
            rawClean,
            repository.getConfig().voiceHotwordsAndReplacements
        )
        when (target) {
            VoiceTarget.DIRECT_DICTATION -> {
                lastUndoRestoreText = null
                val inserted = insertTextIntoInput(clean, replaceDraft = false)
                val msg = if (inserted) {
                    "已上屏（可撤销）：${clean.take(22)}"
                } else {
                    "未检测到焦点输入框，已复制到剪贴板：${clean.take(18)}"
                }
                showVoiceDoneFeedback(msg, badge = if (inserted) "已上屏" else "已复制")
                // Layer-2 temporary "纠错字" light pill shown right next to status banner after direct dictation
                if (inserted && currentMode == KeyboardMode.REPLY && !numericPadAutoActive) {
                    btnQuickTypoFix.visibility = View.VISIBLE
                }
                return true
            }
            VoiceTarget.POLISH_VOICE -> {
                hideQuickTypoFix()
                applyKeyboardMode(KeyboardMode.REPLY)
                applyReplyPanelState(ReplyPanelState.RESULT)
                handleVoicePolishIntoTargetLanguage(clean)
                return false
            }
            VoiceTarget.ASK_AI -> {
                hideQuickTypoFix()
                sendAskAiQuestion(question = clean, sourceTag = "语音问")
                return false
            }
            VoiceTarget.REFINE_REPLY -> {
                hideQuickTypoFix()
                if (baseReplyForRefine.isNotBlank()) {
                    tvContextBanner.text = "语音要求：$clean"
                    executeRefineTask(
                        baseReply = baseReplyForRefine,
                        instruction = clean,
                        label = "按语音要求改写中…",
                        splitIntoTwo = clean.contains("两句") || clean.contains("拆"),
                        fromPlainTextRewrite = rewriteStepBanner.visibility == View.VISIBLE
                    )
                } else {
                    applyReplyPanelState(ReplyPanelState.RESULT)
                    runPipelineTask(
                        mode = AssistMode.KEYWORD_EXPAND,
                        contextText = clean,
                        preferredTone = selectedToneName,
                        avoidReplies = emptyList(),
                        loadingLabel = "正在把语音整理为候选…"
                    )
                }
                return false
            }
        }
    }

    /**
     * Layer-2 one-tap typo-fix for direct voice dictation:
     * Reads current host input box, runs fast model (zero Judge stage) to strictly fix obvious typos
     * and punctuation without rewriting tone/structure, replaces in-place, and keeps Undo able to restore original.
     */
    private fun handleQuickVoiceTypoFix() {
        val apiKey = repository.getApiKey()
        if (apiKey.isBlank()) {
            showMessage("尚未配置 API Key，请先在「设置 → 模型与语音」配置密钥。")
            return
        }
        val original = readCurrentInputFieldText().trim()
        if (original.isEmpty()) {
            hideQuickTypoFix()
            setStatusBannerForActiveMode("输入框为空，无需纠错")
            return
        }
        hideQuickTypoFix()
        activeJob?.cancel()
        setLoading(true, themedContext.getString(R.string.ime_typo_fixing))

        activeJob = serviceScope.launch {
            try {
                val fixed = pipeline.executeVoiceTypoFix(
                    rawText = original,
                    config = repository.getConfig(),
                    apiKey = apiKey,
                    scenarioPackId = repository.getActiveScenarioPackId()
                )
                if (fixed != original) {
                    val replaced = insertTextIntoInput(fixed, replaceDraft = true)
                    if (replaced) {
                        lastUndoRestoreText = original
                        setStatusBannerForActiveMode(themedContext.getString(R.string.ime_typo_fixed_done))
                    }
                } else {
                    setStatusBannerForActiveMode(themedContext.getString(R.string.ime_typo_no_change))
                }
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                setStatusBannerForActiveMode(e.message?.take(28) ?: "纠错字失败")
            } finally {
                if (activeJob == coroutineContext[Job]) setLoading(false)
            }
        }
    }

    private fun handleVoicePolishIntoTargetLanguage(spokenNativeThought: String) {
        lastResultSupportsVlFallback = false
        hasActiveCrossTalkAlert = false
        val apiKey = repository.getApiKey()
        if (apiKey.isBlank()) {
            showMessage("尚未配置 API Key，请先在「设置 → 模型与语音」配置密钥。")
            return
        }
        activeJob?.cancel()
        val requestToken = langSwitchCoordinator.beginVoicePolishRequest(spokenNativeThought)
        applyReplyPanelState(ReplyPanelState.RESULT)
        tvContextBanner.text = "语音润色：${spokenNativeThought.take(20)}"
        setLoading(true, "正在将母语想法润色成目标语言…")

        activeJob = serviceScope.launch {
            try {
                val config = repository.getConfig()
                val pack = repository.getActiveScenarioPack()
                val response = pipeline.executeVoicePolish(
                    spokenNativeThought = spokenNativeThought,
                    chatContext = lastContextText,
                    existingJudge = lastJudge,
                    persona = repository.getActivePersona(),
                    tones = pack.tones,
                    activeToneName = selectedToneName,
                    config = config,
                    apiKey = apiKey,
                    selfProfile = repository.getSelfProfile(),
                    scenarioPack = pack
                )
                if (!langSwitchCoordinator.isCurrent(requestToken)) return@launch
                refineSession.clear()
                lastMode = response.mode
                if (lastContextText.isBlank()) {
                    lastContextText = spokenNativeThought
                }
                renderResponse(response)
                panelScrollView.scrollTo(0, 0)
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                if (langSwitchCoordinator.isCurrent(requestToken)) {
                    showMessage(e.message ?: "语音润色失败，请重试。")
                }
            } finally {
                langSwitchCoordinator.finishRequest(requestToken)
                if (activeJob == coroutineContext[Job]) setLoading(false)
            }
        }
    }

    private fun updateHoldToTalkVisual(elapsedMs: Long?, level01: Float, dbfs: Int) {
        voiceFeedbackResetJob?.cancel()
        val ms = elapsedMs ?: lastVoiceElapsedMs
        pbHeroVoiceLoading.visibility = View.GONE
        ivHeroMic.visibility = View.VISIBLE
        heroVoiceWaveform.visibility = View.VISIBLE
        if (holdToTalkCancelling) {
            val cancelColor = ContextCompat.getColor(themedContext, R.color.risk_high_text)
            val banner = VoiceStatusFormatter.cancelling(ms, themedContext.getString(R.string.ime_hold_release_cancel))
            btnHoldToTalk.setBackgroundResource(R.drawable.bg_badge_risk_high)
            btnHoldToTalk.setTextColor(cancelColor)
            btnHoldToTalk.text = banner.title

            idleVoiceHeroCard.setBackgroundResource(R.drawable.bg_voice_hero_cancel)
            ivHeroMic.setColorFilter(cancelColor)
            heroVoiceWaveform.setBarColor(cancelColor)
            heroVoiceWaveform.setCancelling()
            tvHeroVoiceTitle.setTextColor(cancelColor)
            tvHeroVoiceTitle.text = banner.title
            tvHeroVoiceSub.setTextColor(cancelColor)
            tvHeroVoiceSub.text = banner.subtitle
            tvHeroVoiceBadge.setTextColor(cancelColor)
            tvHeroVoiceBadge.text = banner.badge
            if (currentMode == KeyboardMode.REPLY && replyPanelState == ReplyPanelState.IDLE) {
                setReplyStatusBanner("")
            } else {
                setStatusBannerForActiveMode(banner.topBanner)
            }
        } else {
            val onPrimary = ThemeAndLocaleHelper.resolveColor(
                themedContext,
                com.google.android.material.R.attr.colorOnPrimary
            )
            val banner = VoiceStatusFormatter.recording(ms, level01, dbfs)
            btnHoldToTalk.setBackgroundResource(R.drawable.bg_pill_primary)
            btnHoldToTalk.setTextColor(onPrimary)
            btnHoldToTalk.text = banner.topBanner

            idleVoiceHeroCard.setBackgroundResource(R.drawable.bg_voice_hero_recording)
            ivHeroMic.setColorFilter(onPrimary)
            heroVoiceWaveform.setBarColor(onPrimary)
            heroVoiceWaveform.setRecordingLevel(level01)
            tvHeroVoiceTitle.setTextColor(onPrimary)
            tvHeroVoiceTitle.text = banner.title
            tvHeroVoiceSub.setTextColor(onPrimary)
            tvHeroVoiceSub.text = banner.subtitle
            tvHeroVoiceBadge.setTextColor(onPrimary)
            tvHeroVoiceBadge.text = banner.badge
            // In Reply Idle mode, keep ALL recording feedback inside Hero Voice Card (zero top-bar layout shift!)
            if (currentMode == KeyboardMode.REPLY && replyPanelState == ReplyPanelState.IDLE) {
                setReplyStatusBanner("")
            } else {
                setStatusBannerForActiveMode(banner.topBanner)
            }
        }
    }

    private fun idleVoiceTitleText(): String {
        return if (voiceInputMode == VoiceInputMode.POLISH) {
            themedContext.getString(R.string.ime_hold_to_talk_polish)
        } else {
            themedContext.getString(R.string.ime_hold_to_talk_direct)
        }
    }

    private fun clearTransientVoiceFeedback() {
        voiceFeedbackResetJob?.cancel()
        voiceFeedbackResetJob = null
        if (rootView != null && !isRecordingCloudVoice && !isListeningVoice && !isTranscribingVoice) {
            resetHoldToTalkVisual()
        }
    }

    private fun scheduleVoiceVisualAutoReset(delayMs: Long) {
        voiceFeedbackResetJob?.cancel()
        voiceFeedbackResetJob = serviceScope.launch {
            delay(delayMs)
            if (!isRecordingCloudVoice && !isListeningVoice && !isTranscribingVoice && rootView != null) {
                resetHoldToTalkVisual()
                if (replyPanelState == ReplyPanelState.IDLE && currentMode == KeyboardMode.REPLY) {
                    setReplyStatusBanner("")
                }
            }
        }
    }

    private fun showVoiceWarning(reason: String, badge: String = "未识别") {
        val warnText = ContextCompat.getColor(themedContext, R.color.risk_mid_text)
        val banner = VoiceStatusFormatter.warningFeedback(idleVoiceTitleText(), reason, badge)

        pbHeroVoiceLoading.visibility = View.GONE
        ivHeroMic.visibility = View.VISIBLE
        heroVoiceWaveform.visibility = View.VISIBLE
        idleVoiceHeroCard.setBackgroundResource(R.drawable.bg_voice_hero_warn)
        ivHeroMic.setColorFilter(warnText)
        heroVoiceWaveform.setBarColor(warnText)
        heroVoiceWaveform.setIdle()
        tvHeroVoiceTitle.setTextColor(warnText)
        tvHeroVoiceTitle.text = reason.take(26)
        tvHeroVoiceSub.setTextColor(warnText)
        tvHeroVoiceSub.text = "长按说话（至少 0.4 秒）· 松手即刻上屏"
        tvHeroVoiceBadge.setTextColor(warnText)
        tvHeroVoiceBadge.text = banner.badge

        btnHoldToTalk.setBackgroundResource(R.drawable.bg_badge_risk_mid)
        btnHoldToTalk.setTextColor(warnText)
        btnHoldToTalk.text = reason.take(24)
        // In Reply Idle mode, render the warning exclusively inside the Hero Voice Panel
        // AND explicitly clear tvContextBanner so zero stale "正在听" banner can ever linger!
        if (currentMode == KeyboardMode.ASK_AI || replyPanelState != ReplyPanelState.IDLE) {
            setStatusBannerForActiveMode(banner.topBanner)
        } else {
            setReplyStatusBanner("")
        }
        scheduleVoiceVisualAutoReset(3200L)
    }

    private fun showVoiceDoneFeedback(detail: String, badge: String = "已上屏") {
        val onPrimaryContainer = ThemeAndLocaleHelper.resolveColor(
            themedContext,
            com.google.android.material.R.attr.colorOnPrimaryContainer
        )
        val banner = VoiceStatusFormatter.doneFeedback(idleVoiceTitleText(), detail, badge)

        pbHeroVoiceLoading.visibility = View.GONE
        ivHeroMic.visibility = View.VISIBLE
        heroVoiceWaveform.visibility = View.VISIBLE
        idleVoiceHeroCard.setBackgroundResource(R.drawable.bg_voice_hero_idle)
        ivHeroMic.setColorFilter(onPrimaryContainer)
        heroVoiceWaveform.setBarColor(onPrimaryContainer)
        heroVoiceWaveform.setIdle()
        tvHeroVoiceTitle.setTextColor(onPrimaryContainer)
        tvHeroVoiceTitle.text = banner.title
        tvHeroVoiceSub.setTextColor(onPrimaryContainer)
        tvHeroVoiceSub.text = banner.subtitle
        tvHeroVoiceBadge.setTextColor(onPrimaryContainer)
        tvHeroVoiceBadge.text = banner.badge

        btnHoldToTalk.setBackgroundResource(R.drawable.bg_chip_recommended)
        btnHoldToTalk.setTextColor(onPrimaryContainer)
        btnHoldToTalk.text = idleVoiceTitleText()
        setStatusBannerForActiveMode(banner.topBanner)
        scheduleVoiceVisualAutoReset(1800L)
    }

    private fun resetHoldToTalkVisual() {
        val onPrimaryContainer = ThemeAndLocaleHelper.resolveColor(
            themedContext,
            com.google.android.material.R.attr.colorOnPrimaryContainer
        )
        val titleText = idleVoiceTitleText()
        val subText = if (voiceInputMode == VoiceInputMode.POLISH) {
            themedContext.getString(R.string.ime_voice_hero_sub_polish)
        } else {
            themedContext.getString(R.string.ime_voice_hero_sub_direct)
        }

        pbHeroVoiceLoading.visibility = View.GONE
        ivHeroMic.visibility = View.VISIBLE
        heroVoiceWaveform.visibility = View.VISIBLE
        btnHoldToTalk.setBackgroundResource(R.drawable.bg_chip_recommended)
        btnHoldToTalk.setTextColor(onPrimaryContainer)
        btnHoldToTalk.text = if (currentMode == KeyboardMode.ASK_AI) "按住说话 · 直接问 AI" else titleText

        idleVoiceHeroCard.setBackgroundResource(R.drawable.bg_voice_hero_idle)
        ivHeroMic.setColorFilter(onPrimaryContainer)
        heroVoiceWaveform.setBarColor(onPrimaryContainer)
        heroVoiceWaveform.setIdle()
        tvHeroVoiceTitle.setTextColor(onPrimaryContainer)
        tvHeroVoiceTitle.text = titleText
        tvHeroVoiceSub.setTextColor(onPrimaryContainer)
        tvHeroVoiceSub.text = subText
        tvHeroVoiceBadge.setTextColor(onPrimaryContainer)
        tvHeroVoiceBadge.text = when (repository.getConfig().voiceEngineType) {
            VoiceEngineType.LOCAL_SHERPA_SENSEVOICE -> "本地离线 · 静音保护"
            VoiceEngineType.SYSTEM_ON_DEVICE -> "系统离线 · 静音保护"
            VoiceEngineType.CLOUD_ASR -> "静音跳过 · 云端识别"
        }
    }

    private fun setStatusBannerForActiveMode(msg: String) {
        if (currentMode == KeyboardMode.ASK_AI) {
            tvAskHeaderStatus.text = msg
        } else {
            setReplyStatusBanner(msg)
        }
    }

    private fun startNativeSpeechRecognizer(target: VoiceTarget, baseReplyForRefine: String) {
        val (created, supportStatus) = SystemVoiceAvailability.createRecognizer(this)
        if (created == null || supportStatus == SystemVoiceSupportStatus.UNAVAILABLE) {
            val msg = themedContext.getString(R.string.voice_system_unavailable)
            showVoiceWarning(msg, badge = "不支持")
            if (target == VoiceTarget.ASK_AI) showAskError(msg)
            return
        }
        voiceTarget = target
        try {
            try {
                speechRecognizer?.destroy()
            } catch (_: Exception) {
            }
            speechRecognizer = created
            val modeLabel = if (supportStatus == SystemVoiceSupportStatus.ON_DEVICE_AVAILABLE) {
                "系统端侧离线聆听中…"
            } else {
                "系统语音聆听中…"
            }
            speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListeningVoice = true
                    btnHoldToTalk.text = modeLabel
                    tvHeroVoiceTitle.text = modeLabel
                    tvHeroVoiceSub.text = "说完自动识别（0 Token）"
                    setStatusBannerForActiveMode(modeLabel)
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    isListeningVoice = false
                    resetHoldToTalkVisual()
                    renderQuickRefineChips()
                }
                override fun onError(error: Int) {
                    isListeningVoice = false
                    renderQuickRefineChips()
                    showVoiceWarning("系统语音未识别到清晰说话声（code=$error），请重试", badge = "未识别")
                }
                override fun onResults(results: Bundle?) {
                    isListeningVoice = false
                    renderQuickRefineChips()
                    val rawSpoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                    val spoken = if (repository.getConfig().voiceAutoCleanFillers) {
                        com.cuekey.keyboard.voice.VoiceFillerCleaner.clean(rawSpoken)
                    } else {
                        rawSpoken
                    }
                    if (spoken.isNotEmpty()) {
                        val kept = onVoiceTranscribed(spoken, voiceTarget, baseReplyForRefine)
                        if (!kept) resetHoldToTalkVisual()
                    } else {
                        showVoiceWarning(themedContext.getString(R.string.ime_voice_empty_result), badge = "未识别")
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val langTag = when (repository.getConfig().appLanguage) {
                com.cuekey.keyboard.model.AppLanguage.EN -> "en-US"
                com.cuekey.keyboard.model.AppLanguage.ZH_HK -> "yue-Hant-HK"
                else -> "zh-CN"
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            isListeningVoice = false
            showVoiceWarning("系统语音启动失败，请改用「本地 SenseVoice」或「云端 ASR」", badge = "启动失败")
        }
    }

    private fun stopVoiceListening() {
        isListeningVoice = false
        if (isRecordingCloudVoice) {
            isRecordingCloudVoice = false
            holdToTalkActive = false
            holdToTalkCancelling = false
            voiceRecorder.cancelAsync()
        }
        try {
            speechRecognizer?.stopListening()
        } catch (_: Exception) {
        }
        if (rootView != null) resetHoldToTalkVisual()
    }

    // =========================================================================
    // PIPELINE EXECUTION & RENDERING
    // =========================================================================

    private fun executeRefineTask(
        baseReply: String,
        instruction: String,
        label: String,
        splitIntoTwo: Boolean,
        avoidReplies: List<String> = emptyList(),
        recordAsNewTurn: Boolean = true,
        fromPlainTextRewrite: Boolean = false
    ) {
        val apiKey = repository.getApiKey()
        if (apiKey.isBlank()) {
            showMessage("请先在「设置 → 模型与语音」配置 API Key。")
            return
        }
        hideQuickTypoFix()
        val pack = repository.getActiveScenarioPack()
        val judge = lastJudge ?: JudgeResult(
            intent = pack.judgeSchema.intents.firstOrNull() ?: "自然沟通",
            confidence = 0.75f,
            subtext = "基于当前基准内容定向微调",
            risk = 2,
            riskReason = "保持原意与边界",
            pacing = pack.judgeSchema.pacingOptions.firstOrNull() ?: "平缓接话",
            recommendedTones = pack.tones.take(1).map { it.name },
            riskLabel = pack.judgeSchema.riskLabel,
            fromCache = true
        )

        val previousCandidates = lastCandidates.toList()
        val previousTone = selectedToneName ?: pack.tones.firstOrNull()?.name.orEmpty()
        val priorHistory = refineSession.previousInstructions()

        activeJob?.cancel()
        val requestToken = langSwitchCoordinator.beginGeneralRequest()
        lastMirrorTelemetry = if (repository.getActiveScenarioPackId() != com.cuekey.keyboard.model.BuiltInScenarioPacks.ID_AI_PROMPT) {
            com.cuekey.keyboard.core.ConversationMirrorAnalyzer.analyze(lastContextText)
        } else {
            null
        }
        applyReplyPanelState(ReplyPanelState.RESULT)
        setLoading(true, label)

        activeJob = serviceScope.launch {
            try {
                val response = pipeline.executeRefine(
                    baseReply = baseReply,
                    refineInstruction = instruction,
                    contextText = lastContextText,
                    existingJudge = judge,
                    persona = repository.getActivePersona(),
                    tones = pack.tones,
                    activeToneName = selectedToneName,
                    config = repository.getConfig(),
                    apiKey = apiKey,
                    selfProfile = repository.getSelfProfile(),
                    scenarioPack = pack,
                    splitIntoTwo = splitIntoTwo,
                    refineHistory = priorHistory,
                    avoidReplies = avoidReplies
                )
                if (!langSwitchCoordinator.isCurrent(requestToken)) return@launch
                refineSession.recordCompletedRefine(
                    previousCandidates = previousCandidates,
                    previousTone = previousTone,
                    turn = RefineTurn(instruction = instruction, baseReply = baseReply, splitIntoTwo = splitIntoTwo),
                    newCandidates = response.candidates,
                    recordAsNewTurn = recordAsNewTurn
                )
                renderResponse(response)
                renderQuickRefineChips()
                val round = refineSession.roundCount().coerceAtLeast(1)
                if (fromPlainTextRewrite || rewriteStepBanner.visibility == View.VISIBLE) {
                    val nextBase = response.candidates.firstOrNull()?.text ?: baseReply
                    pendingRewriteBase = nextBase
                    rewriteStepBanner.visibility = View.VISIBLE
                    tvRewriteTarget.text = "第 ${round} 轮微调已出 · 可继续输入/语音改，或点取消退出"
                }
                if (response.fallbackUsedNotice.isNullOrBlank()) {
                    tvContextBanner.text = "第 ${round} 轮微调完成（可继续改或点↩上一版）"
                }
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                if (langSwitchCoordinator.isCurrent(requestToken)) {
                    if (fromPlainTextRewrite && pendingRewriteBase != null) {
                        tvRewriteTarget.text = "改写失败，可重试 · 待改：${pendingRewriteBase!!.take(16)}…"
                    }
                    showMessage(e.message ?: "微调失败，请重试。")
                }
            } finally {
                langSwitchCoordinator.finishRequest(requestToken)
                if (activeJob == coroutineContext[Job]) setLoading(false)
            }
        }
    }

    private fun runPipelineTask(
        mode: AssistMode,
        contextText: String,
        preferredTone: String?,
        avoidReplies: List<String>,
        loadingLabel: String,
        visionTranscript: String? = null
    ) {
        val apiKey = repository.getApiKey()
        if (apiKey.isBlank()) {
            showMessage("尚未配置 API Key，请点右下角「设置 → 模型与语音」完成配置。")
            return
        }
        hideQuickTypoFix()
        if (mode != AssistMode.SCREENSHOT_REPLY) {
            lastScreenshotDetectedContactName = null
        }
        staleScreenshotCard.visibility = View.GONE
        activeJob?.cancel()
        val requestToken = langSwitchCoordinator.beginGeneralRequest()
        lastMirrorTelemetry = if (repository.getActiveScenarioPackId() != com.cuekey.keyboard.model.BuiltInScenarioPacks.ID_AI_PROMPT) {
            com.cuekey.keyboard.core.ConversationMirrorAnalyzer.analyze(contextText)
        } else {
            null
        }
        applyReplyPanelState(ReplyPanelState.RESULT)
        setLoading(true, loadingLabel)

        activeJob = serviceScope.launch {
            try {
                val config = repository.getConfig()
                val pack = repository.getActiveScenarioPack()
                val response = pipeline.execute(
                    mode = mode,
                    contextText = contextText,
                    persona = repository.getActivePersona(),
                    tones = pack.tones,
                    config = config,
                    apiKey = apiKey,
                    jevApiKey = repository.getJevApiKey(),
                    preferredToneName = preferredTone,
                    avoidReplies = avoidReplies,
                    visionTranscript = visionTranscript,
                    selfProfile = repository.getSelfProfile(),
                    scenarioPack = pack,
                    onJudgeReady = { judge ->
                        if (!langSwitchCoordinator.isCurrent(requestToken)) return@execute
                        renderJudgeOnly(judge)
                        setLoading(true, "阶段 2/2：研判已就绪，正在起草候选…")
                    }
                )
                if (!langSwitchCoordinator.isCurrent(requestToken)) return@launch
                refineSession.clear()
                cancelPendingRewrite()
                lastMode = mode
                if (mode != AssistMode.KEYWORD_EXPAND || lastContextText.isBlank()) {
                    lastContextText = contextText
                }
                lastVisionTranscript = visionTranscript
                renderResponse(response)
                renderQuickRefineChips()
                panelScrollView.scrollTo(0, 0)
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                if (langSwitchCoordinator.isCurrent(requestToken)) {
                    showMessage(e.message ?: "生成失败，请检查网络或配置。")
                }
            } finally {
                langSwitchCoordinator.finishRequest(requestToken)
                if (activeJob == coroutineContext[Job]) setLoading(false)
            }
        }
    }

    private fun renderJudgeOnly(judge: JudgeResult) {
        lastJudge = judge
        errorStateCard.visibility = View.GONE
        tvPlaceholder.visibility = View.GONE
        judgeCard.visibility = View.VISIBLE
        judgeDetailsContainer.visibility = if (coEditExpanded) View.GONE else View.VISIBLE
        tactRiskGauge.setRisk(judge.risk, animate = true)

        val showMirror = lastMirrorTelemetry != null
        if (showMirror) {
            tvMirrorBadge.visibility = View.VISIBLE
            tvMirrorBadge.text = lastMirrorTelemetry!!.compactBadge
        } else {
            tvMirrorBadge.visibility = View.GONE
        }
        val showCoolDown = judge.risk >= 6 || !judge.optionalNoReplyHint.isNullOrBlank()
        btnCoolDownHold.visibility = if (showCoolDown) View.VISIBLE else View.GONE
        judgeRestraintRow.visibility = if (showMirror || showCoolDown) View.VISIBLE else View.GONE

        tvJudgeIntent.text = judge.intent
        tvJudgeRisk.text = "${judge.riskLabel} ${judge.risk}/9"
        when {
            judge.risk >= 7 -> {
                tvJudgeRisk.setBackgroundResource(R.drawable.bg_badge_risk_high)
                tvJudgeRisk.setTextColor(ContextCompat.getColor(themedContext, R.color.risk_high_text))
            }
            judge.risk >= 4 -> {
                tvJudgeRisk.setBackgroundResource(R.drawable.bg_badge_risk_mid)
                tvJudgeRisk.setTextColor(ContextCompat.getColor(themedContext, R.color.risk_mid_text))
            }
            else -> {
                tvJudgeRisk.setBackgroundResource(R.drawable.bg_badge_risk_low)
                tvJudgeRisk.setTextColor(ContextCompat.getColor(themedContext, R.color.risk_low_text))
            }
        }

        tvJudgePacing.text = judge.pacing
        val trackShort = if (judge.track.contains("Jev")) "Jev" else "LLM"
        tvJudgeMeta.text = if (judge.fromCache) "$trackShort · 缓存" else trackShort

        val showOriginalGist = com.cuekey.keyboard.core.CrossLingualResolver.shouldDisplayOriginalGist(
            detectedOtherLanguage = judge.detectedOtherLanguage,
            originalGistInUiLang = judge.originalGistInUiLang,
            uiLanguage = repository.getConfig().appLanguage
        )
        if (showOriginalGist) {
            tvJudgeOriginalGist.visibility = View.VISIBLE
            tvJudgeOriginalGist.text = themedContext.getString(R.string.ime_gist_prefix) + judge.originalGistInUiLang
        } else {
            tvJudgeOriginalGist.visibility = View.GONE
        }

        tvJudgeSubtext.text = themedContext.getString(R.string.ime_subtext_prefix) + judge.subtext
        tvJudgeRiskReason.text = themedContext.getString(R.string.ime_risk_reason_prefix) + judge.riskReason

        if (!judge.cautionBanner.isNullOrBlank()) {
            tvCautionBanner.visibility = View.VISIBLE
            tvCautionBanner.text = "⚠️ ${judge.cautionBanner}"
        } else {
            tvCautionBanner.visibility = View.GONE
        }

        if (!judge.optionalNoReplyHint.isNullOrBlank()) {
            tvNoReplyHint.visibility = View.VISIBLE
            tvNoReplyHint.text = "💡 ${judge.optionalNoReplyHint}"
        } else {
            tvNoReplyHint.visibility = View.GONE
        }

        renderExtractedFactsCard(judge.extractedFacts)
        renderToneChips()
    }

    private fun renderExtractedFactsCard(facts: List<String>) {
        pendingFactSelections.clear()
        factConfirmBody.visibility = View.GONE
        btnToggleFactPreview.text = "查看确认 ▾"
        if (isIncognitoInputField()) {
            factConfirmCard.visibility = View.GONE
            return
        }
        val persona = repository.getActivePersona()
        if (facts.isEmpty() || !ContactPersonaMatcher.canWriteFactsToPersona(persona, lastScreenshotDetectedContactName)) {
            factConfirmCard.visibility = View.GONE
            return
        }
        val filtered = facts.filter { fact -> !persona.preferencesAndTaboos.contains(fact) }
        if (filtered.isEmpty()) {
            factConfirmCard.visibility = View.GONE
            return
        }
        for (f in filtered) pendingFactSelections[f] = true
        val firstSnippet = filtered.first().take(12)
        tvFactSummaryTitle.text = if (filtered.size == 1) {
            "发现对象新信息：「$firstSnippet」"
        } else {
            "发现 ${filtered.size} 条对象新信息（「$firstSnippet」等）"
        }
        factConfirmCard.visibility = View.VISIBLE
        renderFactChips()
    }

    private fun renderFactChips() {
        factChipsContainer.removeAllViews()
        val dp = themedContext.resources.displayMetrics.density
        val colorOnPrimaryContainer = ThemeAndLocaleHelper.resolveColor(
            themedContext, com.google.android.material.R.attr.colorOnPrimaryContainer
        )
        val colorVariant = ThemeAndLocaleHelper.resolveColor(
            themedContext, com.google.android.material.R.attr.colorOnSurfaceVariant
        )
        for ((fact, checked) in pendingFactSelections) {
            val chip = TextView(themedContext).apply {
                text = if (checked) "☑ $fact" else "☐ $fact"
                textSize = 11f
                setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
                setBackgroundResource(if (checked) R.drawable.bg_chip_recommended else R.drawable.bg_chip_default)
                setTextColor(if (checked) colorOnPrimaryContainer else colorVariant)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (5 * dp).toInt() }
                setOnClickListener {
                    pendingFactSelections[fact] = !(pendingFactSelections[fact] ?: false)
                    renderFactChips()
                }
            }
            factChipsContainer.addView(chip)
        }
    }

    private fun handleConfirmFacts() {
        val confirmed = pendingFactSelections.filterValues { it }.keys.toList()
        if (confirmed.isEmpty()) {
            factConfirmCard.visibility = View.GONE
            return
        }
        val activePersona = repository.getActivePersona()
        if (!ContactPersonaMatcher.canWriteFactsToPersona(activePersona, lastScreenshotDetectedContactName)) {
            pendingFactSelections.clear()
            factConfirmCard.visibility = View.GONE
            tvContextBanner.text = "当前为通用模式或聊天对象不一致，已阻止写入旧档案"
            return
        }
        val merged = FactMemoryMerger.mergeConfirmedFacts(activePersona, confirmed)
        repository.updatePersona(merged)
        pendingFactSelections.clear()
        factConfirmCard.visibility = View.GONE
        tvContextBanner.text = "已确认写入「${merged.name}」档案（${confirmed.size}条）"
    }

    private fun handleAppendClipboardOnly() {
        val (rawText, isSensitive) = readClipboardTextSafe()
        if (isSensitive) {
            setReplyStatusBanner("隐私保护：敏感剪贴板内容（密码/验证码）已拦截")
            return
        }
        if (rawText.isEmpty()) {
            setReplyStatusBanner("剪贴板为空，无法追加")
            return
        }
        val added = clipboardBuffer.append(rawText)
        setReplyStatusBanner(
            if (added) {
                "已拼接第 ${clipboardBuffer.count()} 条消息，点「读剪贴板」统一研判"
            } else {
                "该条已在缓存中（共 ${clipboardBuffer.count()} 条）"
            }
        )
    }

    private fun renderResponse(response: PipelineResponse) {
        selectedToneName = response.activeTone
        lastCandidates = response.candidates
        lastMirrorTelemetry = response.mirrorTelemetry
        clearTransientVoiceFeedback()
        ImeHaptics.subtleTick(rootView)
        renderJudgeOnly(response.judge)
        renderCandidates(response.candidates, response.activeTone)
        syncDashboardDeclutterState()
        if (!response.fallbackUsedNotice.isNullOrBlank()) {
            setReplyStatusBanner(response.fallbackUsedNotice)
        }
    }

    private fun refreshHeaderAndChips() {
        val pack = repository.getActiveScenarioPack()
        val persona = repository.getActivePersona()
        val config = repository.getConfig()

        // Merged [场景 · 对象] single pill with crisp vector drawableEnd chevron
        btnContextPicker.text = "${pack.icon} ${pack.name.take(4)} · ${persona.name}"
        btnTargetLang.text = when (config.replyLanguage) {
            ReplyLanguage.AUTO -> themedContext.getString(R.string.ime_target_lang_auto)
            ReplyLanguage.ZH -> themedContext.getString(R.string.ime_target_lang_zh)
            ReplyLanguage.ZH_HK -> themedContext.getString(R.string.ime_target_lang_hk)
            ReplyLanguage.ZH_SH -> themedContext.getString(R.string.ime_target_lang_sh)
            ReplyLanguage.EN -> themedContext.getString(R.string.ime_target_lang_en)
        }

        val oneTapReady = ScreenshotRouteResolver.resolve(
            accessibilityServiceRunning = ScreenCaptureAccessibilityService.isEnabled(),
            sdkInt = Build.VERSION.SDK_INT,
            preference = config.oneTapCapturePreference
        ) == ScreenshotCaptureRoute.ONE_TAP_ACCESSIBILITY
        tvIdleScreenshotTitle.text = if (oneTapReady) {
            themedContext.getString(R.string.ime_idle_onetap_title)
        } else {
            themedContext.getString(R.string.ime_idle_screenshot_title)
        }
        tvIdleScreenshotSub.text = if (oneTapReady) {
            themedContext.getString(R.string.ime_idle_onetap_sub)
        } else {
            themedContext.getString(R.string.ime_idle_screenshot_sub)
        }
        btnAskScreenshot.text = if (oneTapReady) {
            themedContext.getString(R.string.ime_ask_onetap_screenshot)
        } else {
            themedContext.getString(R.string.ime_ask_screenshot)
        }

        updateIdleAppendBadge()
        renderToneChips()
        renderQuickRefineChips()
        renderQuickFollowUps()
        syncDashboardDeclutterState()
    }

    private fun updateIdleAppendBadge() {
        val count = clipboardBuffer.count()
        btnIdleAppendClip.text = if (count > 0) {
            themedContext.getString(R.string.ime_btn_append_clip_count, count)
        } else {
            themedContext.getString(R.string.ime_btn_append_clip)
        }
        syncDashboardDeclutterState()
    }

    private fun renderToneChips() {
        toneChipsContainer.removeAllViews()
        val tones = repository.getActiveScenarioPack().tones
        val recommended = lastJudge?.recommendedTones.orEmpty().toSet()
        val dp = themedContext.resources.displayMetrics.density
        val colorOnPrimary = ThemeAndLocaleHelper.resolveColor(themedContext, com.google.android.material.R.attr.colorOnPrimary)
        val colorOnPrimaryContainer = ThemeAndLocaleHelper.resolveColor(themedContext, com.google.android.material.R.attr.colorOnPrimaryContainer)
        val colorOnSurface = ThemeAndLocaleHelper.resolveColor(themedContext, com.google.android.material.R.attr.colorOnSurface)

        for (tone in tones) {
            val isSelected = tone.name == selectedToneName
            val isRecommended = tone.name in recommended
            val chip = TextView(themedContext).apply {
                text = if (isRecommended && !isSelected) "${tone.name} · 推荐" else tone.name
                textSize = 11.5f
                setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
                when {
                    isSelected -> {
                        setBackgroundResource(R.drawable.bg_chip_selected)
                        setTextColor(colorOnPrimary)
                        setTypeface(null, android.graphics.Typeface.BOLD)
                    }
                    isRecommended -> {
                        setBackgroundResource(R.drawable.bg_chip_default)
                        setTextColor(colorOnPrimaryContainer)
                    }
                    else -> {
                        setBackgroundResource(R.drawable.bg_chip_default)
                        setTextColor(colorOnSurface)
                    }
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (5 * dp).toInt() }
                setOnClickListener { handleToneSelected(tone.name) }
            }
            toneChipsContainer.addView(chip)
        }
    }

    private fun renderQuickRefineChips() {
        quickRefineContainer.removeAllViews()
        val pack = repository.getActiveScenarioPack()
        val dp = themedContext.resources.displayMetrics.density
        val colorPrimary = ThemeAndLocaleHelper.resolveColor(themedContext, com.google.android.material.R.attr.colorPrimary)
        val colorOnPrimaryContainer = ThemeAndLocaleHelper.resolveColor(themedContext, com.google.android.material.R.attr.colorOnPrimaryContainer)
        val colorOnSurface = ThemeAndLocaleHelper.resolveColor(themedContext, com.google.android.material.R.attr.colorOnSurface)
        val colorVariant = ThemeAndLocaleHelper.resolveColor(themedContext, com.google.android.material.R.attr.colorOnSurfaceVariant)

        // Instant 0-latency local rollback button when refine history has prior snapshots
        if (refineSession.canUndo()) {
            val undoPill = TextView(themedContext).apply {
                text = themedContext.getString(R.string.ime_btn_refine_undo)
                textSize = 11f
                setPadding((9 * dp).toInt(), (3 * dp).toInt(), (9 * dp).toInt(), (3 * dp).toInt())
                setBackgroundResource(R.drawable.bg_chip_recommended)
                setTextColor(colorOnPrimaryContainer)
                setTypeface(null, android.graphics.Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (5 * dp).toInt() }
                setOnClickListener { handleUndoRefine() }
            }
            quickRefineContainer.addView(undoPill)
        }

        // Refresh batch inside co-edit drawer (cleanly hidden in Idle state!)
        val refreshPill = TextView(themedContext).apply {
            text = themedContext.getString(R.string.ime_btn_refresh)
            textSize = 11f
            setPadding((9 * dp).toInt(), (3 * dp).toInt(), (9 * dp).toInt(), (3 * dp).toInt())
            setBackgroundResource(R.drawable.bg_pill_action)
            setTextColor(colorPrimary)
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (5 * dp).toInt() }
            setOnClickListener { handleRefreshBatch() }
        }
        quickRefineContainer.addView(refreshPill)

        val voiceBtn = TextView(themedContext).apply {
            val listeningRefine = (isListeningVoice || isRecordingCloudVoice) && voiceTarget == VoiceTarget.REFINE_REPLY
            text = if (listeningRefine) "● 完成语音" else "语音改"
            textSize = 11f
            setPadding((9 * dp).toInt(), (3 * dp).toInt(), (9 * dp).toInt(), (3 * dp).toInt())
            if (listeningRefine) {
                setBackgroundResource(R.drawable.bg_badge_risk_high)
                setTextColor(ContextCompat.getColor(themedContext, R.color.risk_high_text))
            } else {
                setBackgroundResource(R.drawable.bg_pill_action)
                setTextColor(colorPrimary)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (5 * dp).toInt() }
            setOnClickListener { toggleVoiceCapture(VoiceTarget.REFINE_REPLY) }
        }
        quickRefineContainer.addView(voiceBtn)

        val appendBtn = TextView(themedContext).apply {
            val count = clipboardBuffer.count()
            text = if (count > 0) "+追加($count)" else "+追加剪贴板"
            textSize = 11f
            setPadding((9 * dp).toInt(), (3 * dp).toInt(), (9 * dp).toInt(), (3 * dp).toInt())
            setBackgroundResource(R.drawable.bg_pill_action)
            setTextColor(colorOnSurface)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (5 * dp).toInt() }
            setOnClickListener {
                handleAppendClipboardOnly()
                updateIdleAppendBadge()
                renderQuickRefineChips()
            }
        }
        quickRefineContainer.addView(appendBtn)

        for (action in pack.quickRefines) {
            val pill = TextView(themedContext).apply {
                text = action.label
                textSize = 11f
                setPadding((9 * dp).toInt(), (3 * dp).toInt(), (9 * dp).toInt(), (3 * dp).toInt())
                setBackgroundResource(R.drawable.bg_pill_action)
                setTextColor(colorVariant)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (5 * dp).toInt() }
                setOnClickListener { handleQuickRefine(action) }
            }
            quickRefineContainer.addView(pill)
        }
    }

    private fun renderQuickFollowUps() {
        val followUps = repository.getActiveScenarioPack().quickFollowUps
        val populate: (HorizontalScrollView, LinearLayout) -> Unit = { scroll, container ->
            container.removeAllViews()
            if (followUps.isEmpty()) {
                scroll.visibility = View.GONE
            } else {
                scroll.visibility = View.VISIBLE
                val dp = themedContext.resources.displayMetrics.density
                val colorOnPrimaryContainer = ThemeAndLocaleHelper.resolveColor(
                    themedContext, com.google.android.material.R.attr.colorOnPrimaryContainer
                )
                for (followUp in followUps) {
                    val chip = TextView(themedContext).apply {
                        text = followUp
                        textSize = 11f
                        setPadding((9 * dp).toInt(), (3 * dp).toInt(), (9 * dp).toInt(), (3 * dp).toInt())
                        setBackgroundResource(R.drawable.bg_chip_recommended)
                        setTextColor(colorOnPrimaryContainer)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { marginEnd = (5 * dp).toInt() }
                        setOnClickListener {
                            insertTextIntoInput(followUp, replaceDraft = false)
                            tvContextBanner.text = "已一键上屏追问（未发送）"
                        }
                    }
                    container.addView(chip)
                }
            }
        }
        populate(idleFollowUpsScroll, idleFollowUpsContainer)
        populate(quickFollowUpsScroll, quickFollowUpsContainer)
    }

    private fun renderCandidates(candidates: List<ReplyCandidate>, activeTone: String) {
        candidatesContainer.removeAllViews()
        val inflater = LayoutInflater.from(themedContext)
        for (candidate in candidates) {
            val itemView = inflater.inflate(R.layout.item_candidate_reply, candidatesContainer, false)
            val tvMeta = itemView.findViewById<TextView>(R.id.tvCandidateMeta)
            val tvText = itemView.findViewById<TextView>(R.id.tvCandidateText)
            val tvBackTrans = itemView.findViewById<TextView>(R.id.tvCandidateBackTranslation)
            val btnRewrite = itemView.findViewById<TextView>(R.id.btnRewriteThis)
            val segmentsRow = itemView.findViewById<LinearLayout>(R.id.segmentsRow)
            val btnSeg1 = itemView.findViewById<TextView>(R.id.btnSegment1)
            val btnSeg2 = itemView.findViewById<TextView>(R.id.btnSegment2)

            val angleText = candidate.angle.ifBlank { activeTone }
            tvMeta.text = angleText
            tvText.text = if (candidate.segments.size >= 2) {
                "① ${candidate.segments[0]}\n② ${candidate.segments[1]}"
            } else {
                candidate.text
            }

            if (candidate.backTranslation.isNotBlank()) {
                tvBackTrans.visibility = View.VISIBLE
                tvBackTrans.text = candidate.backTranslation
            } else {
                tvBackTrans.visibility = View.GONE
            }

            val showRewrite = DashboardDeclutterPolicy.resolve(buildDashboardVisibilityInput()).showCandidateRewriteAction
            btnRewrite.visibility = if (showRewrite) View.VISIBLE else View.GONE
            btnRewrite.setOnClickListener { startPlainTextRewrite(candidate.text) }

            if (candidate.segments.size >= 2) {
                segmentsRow.visibility = View.VISIBLE
                btnSeg1.text = "① ${candidate.segments[0].take(10)}"
                btnSeg2.text = "② ${candidate.segments[1].take(10)}"
                btnSeg1.setOnClickListener { insertTextIntoInput(candidate.segments[0], replaceDraft = false) }
                btnSeg2.setOnClickListener { insertTextIntoInput(candidate.segments[1], replaceDraft = false) }
            } else {
                segmentsRow.visibility = View.GONE
            }

            // CRITICAL INVARIANT: Clicking card commits ONLY target-language `candidate.text`, NEVER `backTranslation`!
            ImeHaptics.attachPressScale(itemView, pressedScale = 0.985f)
            itemView.setOnClickListener {
                ImeHaptics.confirm(it)
                val replace = lastMode == AssistMode.DRAFT_CHECK
                insertTextIntoInput(
                    com.cuekey.keyboard.core.CrossLingualResolver.commitPayloadFor(candidate),
                    replaceDraft = replace
                )
            }
            candidatesContainer.addView(itemView)
        }
    }

    private fun insertTextIntoInput(text: String, replaceDraft: Boolean): Boolean {
        val ic = currentInputConnection
        if (ic == null) {
            // Never silently lose transcribed text if the host app dropped InputConnection;
            // mark as sensitive on Android 13+ so OS clipboard preview respects privacy.
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = ClipData.newPlainText("cuekey_draft", text)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                clip.description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
            cm?.setPrimaryClip(clip)
            setStatusBannerForActiveMode("输入框未聚焦，已复制到剪贴板")
            return false
        }
        if (replaceDraft) clearCurrentInputField()
        // Strictly commitText only; NEVER auto-send
        ic.commitText(text, 1)
        lastCommittedText = text
        lastUndoRestoreText = null
        setStatusBannerForActiveMode("已上屏（未发送，可点撤销）")
        return true
    }

    private fun undoLastCommit() {
        val ic = currentInputConnection ?: return
        val restoreOriginal = lastUndoRestoreText
        if (!restoreOriginal.isNullOrEmpty()) {
            clearCurrentInputField()
            ic.commitText(restoreOriginal, 1)
            lastCommittedText = restoreOriginal
            lastUndoRestoreText = null
            setStatusBannerForActiveMode(themedContext.getString(R.string.ime_typo_undone))
            return
        }
        if (lastCommittedText.isEmpty()) {
            setStatusBannerForActiveMode("暂无可撤销的上屏内容")
            return
        }
        val before = ic.getTextBeforeCursor(lastCommittedText.length, 0)?.toString().orEmpty()
        if (before == lastCommittedText) {
            ic.deleteSurroundingText(lastCommittedText.length, 0)
        } else {
            ic.deleteSurroundingText(minOf(before.length, lastCommittedText.length), 0)
        }
        lastCommittedText = ""
        hideQuickTypoFix()
        setStatusBannerForActiveMode("已撤销上次上屏")
    }

    private fun readCurrentInputFieldText(): String {
        // Unified zero-bypass guard: NEVER read text from password input fields into cloud/disk paths
        if (isSensitivePasswordInputField()) return ""
        val ic = currentInputConnection ?: return ""
        val before = ic.getTextBeforeCursor(500, 0)?.toString().orEmpty()
        val after = ic.getTextAfterCursor(500, 0)?.toString().orEmpty()
        return before + after
    }

    private fun clearCurrentInputField() {
        val ic = currentInputConnection ?: return
        val beforeLen = ic.getTextBeforeCursor(1000, 0)?.length ?: 0
        val afterLen = ic.getTextAfterCursor(1000, 0)?.length ?: 0
        if (beforeLen > 0 || afterLen > 0) {
            ic.deleteSurroundingText(beforeLen, afterLen)
        }
    }

    private fun switchToSystemKeyboard() {
        val switched = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                switchToPreviousInputMethod()
            } catch (_: Exception) {
                false
            }
        } else {
            false
        }
        if (!switched) {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showInputMethodPicker()
        }
    }

    private fun setLoading(loading: Boolean, statusText: String = "") {
        loadingContainer.visibility = if (loading) View.VISIBLE else View.GONE
        if (statusText.isNotEmpty()) tvLoadingStatus.text = statusText
        cardIdleScreenshot.isEnabled = !loading
        btnToolsClipboard.isEnabled = !loading
        btnToolsDraft.isEnabled = !loading
        btnToolsIcebreaker.isEnabled = !loading
        btnFallbackToVl.isEnabled = !loading
    }

    private fun showMessage(msg: String) {
        applyReplyPanelState(ReplyPanelState.RESULT)
        clearTransientVoiceFeedback()
        staleScreenshotCard.visibility = View.GONE
        judgeCard.visibility = View.GONE
        factConfirmCard.visibility = View.GONE
        candidatesContainer.removeAllViews()
        errorStateCard.visibility = View.VISIBLE
        tvPlaceholder.visibility = View.VISIBLE
        tvPlaceholder.text = msg
        // Never duplicate the exact same error sentence in both banner and card
        setReplyStatusBanner("提示")
        syncDashboardDeclutterState()
        renderErrorRecoveryActions(msg)
    }

    private fun renderErrorRecoveryActions(msg: String) {
        errorRecoveryRow.removeAllViews()
        val dp = themedContext.resources.displayMetrics.density
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        when {
            msg.contains("API Key") || msg.contains("密钥") -> {
                actions.add(themedContext.getString(R.string.ime_error_action_settings) to {
                    startActivity(Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        putExtra("tab", "models")
                    })
                })
            }
            lastResultSupportsVlFallback && (msg.contains("VL") || msg.contains("纯图片")) -> {
                actions.add(themedContext.getString(R.string.ime_btn_vl_fallback) to {
                    val staleApproved = approvedStaleScreenshotKey != null &&
                        approvedStaleScreenshotKey == lastProcessedScreenshotKey
                    handleReadScreenshot(
                        forceCloudVl = true,
                        reuseInMemoryIfAvailable = true,
                        allowStaleOverride = staleApproved
                    )
                })
                actions.add(themedContext.getString(R.string.ime_error_action_back) to {
                    applyReplyPanelState(ReplyPanelState.IDLE)
                })
            }
            msg.contains("输入框为空") -> {
                actions.add(themedContext.getString(R.string.ime_error_action_clipboard) to { handleReadClipboard() })
                actions.add(themedContext.getString(R.string.ime_error_action_icebreaker) to { handleIcebreaker() })
            }
            msg.contains("剪贴板为空") -> {
                actions.add(themedContext.getString(R.string.ime_idle_screenshot_title) to {
                    handleReadScreenshot(forceCloudVl = false, reuseInMemoryIfAvailable = false)
                })
                actions.add(themedContext.getString(R.string.ime_error_action_icebreaker) to { handleIcebreaker() })
            }
            else -> {
                actions.add(themedContext.getString(R.string.ime_error_action_back) to {
                    applyReplyPanelState(ReplyPanelState.IDLE)
                })
            }
        }
        if (actions.isEmpty()) {
            errorRecoveryRow.visibility = View.GONE
            return
        }
        val colorOnPrimaryContainer = ThemeAndLocaleHelper.resolveColor(
            themedContext, com.google.android.material.R.attr.colorOnPrimaryContainer
        )
        val colorOnSurface = ThemeAndLocaleHelper.resolveColor(
            themedContext, com.google.android.material.R.attr.colorOnSurface
        )
        errorRecoveryRow.visibility = View.VISIBLE
        actions.forEachIndexed { idx, (label, onClick) ->
            val pill = TextView(themedContext).apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
                if (idx == 0) {
                    setBackgroundResource(R.drawable.bg_chip_recommended)
                    setTextColor(colorOnPrimaryContainer)
                    setTypeface(null, android.graphics.Typeface.BOLD)
                } else {
                    setBackgroundResource(R.drawable.bg_keycap_subtle)
                    setTextColor(colorOnSurface)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (6 * dp).toInt() }
                setOnClickListener {
                    ImeHaptics.keyTap(it)
                    onClick()
                }
            }
            errorRecoveryRow.addView(pill)
        }
    }
}
