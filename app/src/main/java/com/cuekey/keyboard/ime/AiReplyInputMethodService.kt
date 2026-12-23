package com.cuekey.keyboard.ime

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.cuekey.keyboard.R
import com.cuekey.keyboard.capture.InMemoryScreenshotCache
import com.cuekey.keyboard.capture.ScreenCaptureAccessibilityService
import com.cuekey.keyboard.capture.ScreenshotCaptureRoute
import com.cuekey.keyboard.capture.ScreenshotRouteResolver
import com.cuekey.keyboard.core.AiApiClient
import com.cuekey.keyboard.core.AskAiSession
import com.cuekey.keyboard.core.ClipboardContextBuffer
import com.cuekey.keyboard.core.ContactPersonaMatcher
import com.cuekey.keyboard.core.CrossTalkResetReason
import com.cuekey.keyboard.core.CrossTalkSessionGuard
import com.cuekey.keyboard.core.FactMemoryMerger
import com.cuekey.keyboard.core.JudgeCache
import com.cuekey.keyboard.core.JudgeDraftPipeline
import com.cuekey.keyboard.core.KeyboardHeightCalculator
import com.cuekey.keyboard.core.PromptBuilder
import com.cuekey.keyboard.media.ChatScreenshotLayoutParser
import com.cuekey.keyboard.media.OfflineScreenshotOcrEngine
import com.cuekey.keyboard.media.ScreenshotReader
import com.cuekey.keyboard.media.ScreenshotSelector
import com.cuekey.keyboard.model.AssistMode
import com.cuekey.keyboard.model.JudgeResult
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.PipelineResponse
import com.cuekey.keyboard.model.QuickRefineAction
import com.cuekey.keyboard.model.ReplyCandidate
import com.cuekey.keyboard.model.ScreenshotEngineMode
import com.cuekey.keyboard.storage.SecurePrefsRepository
import com.cuekey.keyboard.ui.MainActivity
import com.cuekey.keyboard.voice.PcmWavVoiceRecorder
import com.cuekey.keyboard.voice.VoiceRecordingResult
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
 * Dual-mode ScenarioPack AI Keyboard (InputMethodService):
 * - Mode A ("回消息"): Judge-First ScenarioPack pipeline (including ai_prompt Prompt Helper + quick follow-ups).
 * - Mode B ("问 AI"): In-keyboard multi-turn Anywhere AI Chat (input box / voice / clipboard / screenshot)
 *   with Append, Replace, and Copy actions — never sends answers to the chat partner.
 */
class AiReplyInputMethodService : InputMethodService() {

    private enum class KeyboardMode { REPLY, ASK_AI }
    private enum class VoiceTarget { DIRECT_DICTATION, REFINE_REPLY, ASK_AI }

    private lateinit var repository: SecurePrefsRepository
    private val apiClient = AiApiClient()
    private val judgeCache = JudgeCache()
    private val pipeline by lazy { JudgeDraftPipeline(apiClient, judgeCache) }
    private val clipboardBuffer = ClipboardContextBuffer(maxTurns = 5)
    private val crossTalkGuard = CrossTalkSessionGuard()
    private val askAiSession = AskAiSession(maxHistoryMessages = 10)
    private val configPrefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        rootView?.post { applyKeyboardHeight() }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeJob: Job? = null
    private var askJob: Job? = null
    private var voiceTranscribeJob: Job? = null
    private val voiceRecorder = PcmWavVoiceRecorder()
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListeningVoice = false
    private var isRecordingCloudVoice = false
    private var holdToTalkActive = false
    private var holdToTalkCancelling = false
    private var holdToTalkDownY = 0f
    private var pendingVoiceRefineBase = ""
    private var voiceTarget = VoiceTarget.REFINE_REPLY
    private var currentMode = KeyboardMode.REPLY

    // Shared header & mode views
    private var rootView: View? = null
    private lateinit var btnModeReply: TextView
    private lateinit var btnModeAskAi: TextView
    private lateinit var btnHideForScreenshot: TextView
    private lateinit var replyHeaderControls: LinearLayout
    private lateinit var askHeaderControls: LinearLayout
    private lateinit var replyModeContainer: LinearLayout
    private lateinit var askAiModeContainer: LinearLayout

    // Reply mode views
    private lateinit var btnScenarioPack: TextView
    private lateinit var btnPersona: TextView
    private lateinit var tvContextBanner: TextView
    private lateinit var btnQuickCreatePersona: TextView
    private lateinit var btnFallbackToVl: TextView
    private lateinit var btnPrivacyClear: TextView
    private lateinit var btnReadClipboard: TextView
    private lateinit var btnReadScreenshot: TextView
    private lateinit var btnCheckDraft: TextView
    private lateinit var btnKeywordExpand: TextView
    private lateinit var btnIcebreaker: TextView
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
    private lateinit var tvPlaceholder: TextView
    private lateinit var judgeCard: LinearLayout
    private lateinit var tvJudgeIntent: TextView
    private lateinit var tvJudgeRisk: TextView
    private lateinit var tvJudgePacing: TextView
    private lateinit var tvJudgeMeta: TextView
    private lateinit var tvCautionBanner: TextView
    private lateinit var tvJudgeSubtext: TextView
    private lateinit var tvJudgeRiskReason: TextView
    private lateinit var factConfirmCard: LinearLayout
    private lateinit var factChipsContainer: LinearLayout
    private lateinit var btnConfirmFacts: TextView
    private lateinit var btnDismissFacts: TextView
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
    private lateinit var tvAskPlaceholder: TextView
    private lateinit var askAiMessagesContainer: LinearLayout

    // Bottom bar
    private lateinit var btnRefreshBatch: TextView
    private lateinit var btnHoldToTalk: TextView
    private lateinit var btnUndoCommit: TextView
    private lateinit var btnBackspace: TextView
    private lateinit var btnClearInput: TextView
    private lateinit var btnSwitchKeyboard: TextView
    private lateinit var btnOpenSettings: TextView

    // Session state
    private var lastMode: AssistMode? = null
    private var lastContextText: String = ""
    private var lastJudge: JudgeResult? = null
    private var selectedToneName: String? = null
    private var lastCandidates: List<ReplyCandidate> = emptyList()
    private var lastVisionTranscript: String? = null
    private var lastProcessedScreenshotKey: String? = null
    private var lastAskScreenshotKey: String? = null
    private var unmatchedDetectedContactName: String? = null
    private var lastCommittedText: String = ""
    private var pendingRewriteBase: String? = null
    private var currentHostPackage: String = ""
    private var lastAutoSwitchedHostPackage: String = ""
    private val pendingFactSelections = LinkedHashMap<String, Boolean>()

    override fun onCreate() {
        super.onCreate()
        repository = SecurePrefsRepository(applicationContext)
        crossTalkGuard.syncInitialPersona(repository.getActivePersonaId())
        repository.registerConfigChangeListener(configPrefListener)
    }

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.ime_keyboard_view, null)
        rootView = view
        bindViews(view)
        setupClickListeners()
        applyKeyboardHeight()
        applyKeyboardMode(currentMode)
        refreshHeaderAndChips()
        renderAskAiHistory()
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val pkg = info?.packageName.orEmpty()
        currentHostPackage = pkg
        var bannerMessage: String? = null

        val hostResetReason = crossTalkGuard.onHostPackageObserved(pkg)
        if (hostResetReason == CrossTalkResetReason.HOST_APP_CHANGED) {
            val hadQueue = clipboardBuffer.count() > 0 || lastJudge != null || lastContextText.isNotEmpty()
            resetContextForCrossTalk(hostResetReason, cancelActiveJob = true)
            if (hadQueue) {
                bannerMessage = "防串台：切换应用已自动清空上轮队列与上下文"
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
                bannerMessage = "防串台：已按当前应用切换为 ${resolved.shortTitle()}"
            }
        }
        if (rootView != null) {
            applyKeyboardHeight()
            refreshHeaderAndChips()
            if (!bannerMessage.isNullOrBlank()) {
                tvContextBanner.text = bannerMessage
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyKeyboardHeight()
    }

    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return true
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onDestroy() {
        repository.unregisterConfigChangeListener(configPrefListener)
        InMemoryScreenshotCache.clear()
        voiceRecorder.cancel()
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
            activeJob?.cancel()
            activeJob = null
        }
        if (clearInMemoryScreenshot) {
            InMemoryScreenshotCache.clear()
        }
        clipboardBuffer.clear()
        lastMode = null
        lastContextText = ""
        lastJudge = null
        lastCandidates = emptyList()
        lastVisionTranscript = null
        selectedToneName = null
        pendingFactSelections.clear()
        unmatchedDetectedContactName = null

        if (rootView != null) {
            if (cancelActiveJob) {
                setLoading(false)
            }
            btnQuickCreatePersona.visibility = View.GONE
            btnFallbackToVl.visibility = View.GONE
            cancelPendingRewrite()
            judgeCard.visibility = View.GONE
            tvCautionBanner.visibility = View.GONE
            factConfirmCard.visibility = View.GONE
            candidatesContainer.removeAllViews()
            tvPlaceholder.visibility = View.VISIBLE
            renderToneChips()
            renderQuickRefineChips()
        }
    }

    private fun bindViews(view: View) {
        btnModeReply = view.findViewById(R.id.btnModeReply)
        btnModeAskAi = view.findViewById(R.id.btnModeAskAi)
        btnHideForScreenshot = view.findViewById(R.id.btnHideForScreenshot)
        replyHeaderControls = view.findViewById(R.id.replyHeaderControls)
        askHeaderControls = view.findViewById(R.id.askHeaderControls)
        replyModeContainer = view.findViewById(R.id.replyModeContainer)
        askAiModeContainer = view.findViewById(R.id.askAiModeContainer)

        btnScenarioPack = view.findViewById(R.id.btnScenarioPack)
        btnPersona = view.findViewById(R.id.btnPersona)
        tvContextBanner = view.findViewById(R.id.tvContextBanner)
        btnQuickCreatePersona = view.findViewById(R.id.btnQuickCreatePersona)
        btnFallbackToVl = view.findViewById(R.id.btnFallbackToVl)
        btnPrivacyClear = view.findViewById(R.id.btnPrivacyClear)
        btnReadClipboard = view.findViewById(R.id.btnReadClipboard)
        btnReadScreenshot = view.findViewById(R.id.btnReadScreenshot)
        btnCheckDraft = view.findViewById(R.id.btnCheckDraft)
        btnKeywordExpand = view.findViewById(R.id.btnKeywordExpand)
        btnIcebreaker = view.findViewById(R.id.btnIcebreaker)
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
        tvPlaceholder = view.findViewById(R.id.tvPlaceholder)
        judgeCard = view.findViewById(R.id.judgeCard)
        tvJudgeIntent = view.findViewById(R.id.tvJudgeIntent)
        tvJudgeRisk = view.findViewById(R.id.tvJudgeRisk)
        tvJudgePacing = view.findViewById(R.id.tvJudgePacing)
        tvJudgeMeta = view.findViewById(R.id.tvJudgeMeta)
        tvCautionBanner = view.findViewById(R.id.tvCautionBanner)
        tvJudgeSubtext = view.findViewById(R.id.tvJudgeSubtext)
        tvJudgeRiskReason = view.findViewById(R.id.tvJudgeRiskReason)
        factConfirmCard = view.findViewById(R.id.factConfirmCard)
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
        tvAskPlaceholder = view.findViewById(R.id.tvAskPlaceholder)
        askAiMessagesContainer = view.findViewById(R.id.askAiMessagesContainer)

        btnRefreshBatch = view.findViewById(R.id.btnRefreshBatch)
        btnHoldToTalk = view.findViewById(R.id.btnHoldToTalk)
        btnUndoCommit = view.findViewById(R.id.btnUndoCommit)
        btnBackspace = view.findViewById(R.id.btnBackspace)
        btnClearInput = view.findViewById(R.id.btnClearInput)
        btnSwitchKeyboard = view.findViewById(R.id.btnSwitchKeyboard)
        btnOpenSettings = view.findViewById(R.id.btnOpenSettings)
    }

    private fun setupClickListeners() {
        btnModeReply.setOnClickListener { applyKeyboardMode(KeyboardMode.REPLY) }
        btnModeAskAi.setOnClickListener { applyKeyboardMode(KeyboardMode.ASK_AI) }
        btnHideForScreenshot.setOnClickListener {
            requestHideSelf(0)
            Toast.makeText(applicationContext, "已收起，截屏后点输入框读截图", Toast.LENGTH_SHORT).show()
        }

        // Reply mode listeners
        btnScenarioPack.setOnClickListener {
            val nextPack = repository.cycleNextScenarioPack()
            if (currentHostPackage.isNotEmpty()) {
                repository.bindPackageToScenario(currentHostPackage, nextPack.id)
            }
            selectedToneName = null
            lastJudge = null
            refreshHeaderAndChips()
            tvContextBanner.text = "已切换场景包：${nextPack.shortTitle()}"
        }

        btnPersona.setOnClickListener {
            val hadPrevious = clipboardBuffer.count() > 0 || lastJudge != null || lastContextText.isNotEmpty()
            val next = repository.cycleNextPersona()
            val reason = crossTalkGuard.onPersonaActivated(next.id, fromOcrAutoSwitch = false)
            if (reason != CrossTalkResetReason.NONE) {
                resetContextForCrossTalk(reason, cancelActiveJob = true)
            }
            refreshHeaderAndChips()
            tvContextBanner.text = if (hadPrevious) {
                "已切换对象：${next.name}（已自动清空上轮队列）"
            } else {
                "已切换对象：${next.name}"
            }
        }

        btnPersona.setOnLongClickListener {
            val hadPrevious = clipboardBuffer.count() > 0 || lastJudge != null || lastContextText.isNotEmpty()
            repository.setActivePersonaId(PersonaProfile.GENERIC_ID)
            val reason = crossTalkGuard.onPersonaActivated(PersonaProfile.GENERIC_ID, fromOcrAutoSwitch = false)
            if (reason != CrossTalkResetReason.NONE) {
                resetContextForCrossTalk(reason, cancelActiveJob = true)
            }
            refreshHeaderAndChips()
            tvContextBanner.text = if (hadPrevious) {
                "防串台：已切回「通用」并清空上轮队列"
            } else {
                "防串台：已切回「通用（不绑对象）」"
            }
            true
        }

        btnConfirmFacts.setOnClickListener { handleConfirmFacts() }
        btnDismissFacts.setOnClickListener {
            pendingFactSelections.clear()
            factConfirmCard.visibility = View.GONE
        }

        btnPrivacyClear.setOnClickListener { performPrivacyClear() }
        btnReadClipboard.setOnClickListener { handleReadClipboard() }
        btnReadScreenshot.setOnClickListener {
            handleReadScreenshot(forceCloudVl = false, reuseInMemoryIfAvailable = false)
        }
        btnReadScreenshot.setOnLongClickListener {
            handleReadScreenshot(forceCloudVl = true, reuseInMemoryIfAvailable = false)
            true
        }
        btnFallbackToVl.setOnClickListener {
            handleReadScreenshot(forceCloudVl = true, reuseInMemoryIfAvailable = true)
        }
        btnQuickCreatePersona.setOnClickListener {
            val name = unmatchedDetectedContactName.orEmpty()
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra("tab", "personas")
                if (name.isNotBlank()) putExtra("prefill_persona_name", name)
            }
            startActivity(intent)
        }
        btnCheckDraft.setOnClickListener { handleCheckDraft() }
        btnKeywordExpand.setOnClickListener { handleKeywordExpand() }
        btnIcebreaker.setOnClickListener { handleIcebreaker() }
        btnApplyRewrite.setOnClickListener { handleApplyPlainTextRewrite() }
        btnCancelRewrite.setOnClickListener { cancelPendingRewrite() }

        btnStopRequest.setOnClickListener {
            activeJob?.cancel()
            activeJob = null
            setLoading(false)
            tvContextBanner.text = "已停止当前生成"
        }

        // Ask AI mode listeners
        btnAskNewChat.setOnClickListener { handleAskNewChat() }
        btnAskFromInput.setOnClickListener { handleAskFromInput() }
        btnAskVoice.setOnClickListener { toggleVoiceCapture(VoiceTarget.ASK_AI) }
        btnAskClipboard.setOnClickListener { handleAskFromClipboard() }
        btnAskScreenshot.setOnClickListener { handleAskFromScreenshot(forceCloudVl = false) }
        btnAskScreenshot.setOnLongClickListener {
            handleAskFromScreenshot(forceCloudVl = true)
            true
        }
        btnAskStop.setOnClickListener {
            askJob?.cancel()
            askJob = null
            setAskLoading(false)
            tvAskHeaderStatus.text = "已停止当前回答"
        }

        // Shared bottom micro-edit bar + press-to-talk
        setupHoldToTalkListener()

        btnRefreshBatch.setOnClickListener {
            if (currentMode == KeyboardMode.REPLY) {
                handleRefreshBatch()
            } else {
                handleAskRegenerateLast()
            }
        }

        btnUndoCommit.setOnClickListener { undoLastCommit() }

        btnClearInput.setOnClickListener {
            clearCurrentInputField()
            lastCommittedText = ""
            if (currentMode == KeyboardMode.REPLY) {
                tvContextBanner.text = "已清空输入框"
            } else {
                tvAskHeaderStatus.text = "已清空宿主输入框"
            }
        }

        btnBackspace.setOnClickListener {
            val ic = currentInputConnection ?: return@setOnClickListener
            val selected = ic.getSelectedText(0)
            if (!selected.isNullOrEmpty()) {
                ic.commitText("", 1)
            } else {
                ic.deleteSurroundingText(1, 0)
            }
        }

        btnSwitchKeyboard.setOnClickListener { switchToSystemKeyboard() }

        btnOpenSettings.setOnClickListener {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        }
    }

    private fun applyKeyboardMode(mode: KeyboardMode) {
        currentMode = mode
        val isReply = mode == KeyboardMode.REPLY
        replyHeaderControls.visibility = if (isReply) View.VISIBLE else View.GONE
        askHeaderControls.visibility = if (isReply) View.GONE else View.VISIBLE
        replyModeContainer.visibility = if (isReply) View.VISIBLE else View.GONE
        askAiModeContainer.visibility = if (isReply) View.GONE else View.VISIBLE

        if (isReply) {
            btnModeReply.setBackgroundResource(R.drawable.bg_chip_selected)
            btnModeReply.setTextColor(ContextCompat.getColor(this, R.color.text_on_dark))
            btnModeAskAi.background = null
            btnModeAskAi.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            btnRefreshBatch.text = "换一批"
        } else {
            btnModeAskAi.setBackgroundResource(R.drawable.bg_chip_selected)
            btnModeAskAi.setTextColor(ContextCompat.getColor(this, R.color.text_on_dark))
            btnModeReply.background = null
            btnModeReply.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            btnRefreshBatch.text = "重答上问"
            renderAskAiHistory()
        }
    }

    // =========================================================================
    // FORM B: IN-KEYBOARD ASK AI MULTI-TURN CHAT
    // =========================================================================

    private fun handleAskNewChat() {
        askJob?.cancel()
        askJob = null
        askAiSession.clear()
        lastAskScreenshotKey = null
        setAskLoading(false)
        renderAskAiHistory()
        tvAskHeaderStatus.text = "已开启新对话（回答绝不发给对方）"
    }

    private fun handleAskFromInput() {
        val question = readCurrentInputFieldText().trim()
        if (question.isEmpty()) {
            showAskError("宿主输入框为空，请先打一段问题（或用「语音问」「读剪贴板问」「读截图问」）。")
            return
        }
        sendAskAiQuestion(question = question, sourceTag = "输入框问")
    }

    private fun handleAskFromClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = clipboard?.primaryClip
        val text = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        } else {
            ""
        }
        if (text.isEmpty()) {
            showAskError("剪贴板为空，请先复制需要分析的文字或报错后再点「读剪贴板问」。")
            return
        }
        sendAskAiQuestion(
            question = "请分析或直接解答下面这段内容：\n$text",
            sourceTag = "剪贴板问"
        )
    }

    private fun handleAskFromScreenshot(forceCloudVl: Boolean = false) {
        val apiKey = repository.getApiKey()
        if (apiKey.isBlank()) {
            showAskError("请先点右下角「设置」→「模型」配置硅基流动 API Key。")
            return
        }

        val previousJob = askJob
        previousJob?.cancel()
        val config = repository.getConfig()
        val preferOfflineOcr = !forceCloudVl && config.screenshotEngineMode == ScreenshotEngineMode.OFFLINE_OCR_FIRST
        val useOneTapCapture = ScreenshotRouteResolver.resolve(
            accessibilityServiceRunning = ScreenCaptureAccessibilityService.isEnabled(),
            sdkInt = Build.VERSION.SDK_INT
        ) == ScreenshotCaptureRoute.ONE_TAP_ACCESSIBILITY

        setAskLoading(
            true,
            when {
                useOneTapCapture -> "正在自动收起键盘并内存截屏…"
                preferOfflineOcr -> "正在读取最新截图并执行端侧离线 OCR…"
                else -> "正在读取最新截图并调用云端 VL 解析…"
            }
        )

        val job = serviceScope.launch {
            try {
                val bitmap: Bitmap
                val ownedLocally: Boolean
                val capturedAtMs: Long
                val sourceIsInMemory: Boolean

                if (useOneTapCapture) {
                    val frame = captureOneTapInMemoryScreenshot()
                    bitmap = frame.value
                    capturedAtMs = frame.capturedAtMs
                    ownedLocally = false
                    sourceIsInMemory = true
                    setAskLoading(
                        true,
                        if (preferOfflineOcr) "内存截屏完成，正在端侧离线 OCR…" else "内存截屏完成，云端 VL 解析中…"
                    )
                } else {
                    val loaded = withContext(Dispatchers.IO) {
                        ScreenshotReader.readLatestScreenshotBitmap(
                            context = applicationContext,
                            maxDimension = 1440,
                            previousScreenshotKey = if (forceCloudVl) null else lastAskScreenshotKey
                        )
                    }
                    lastAskScreenshotKey = loaded.uniqueKey
                    bitmap = loaded.bitmap
                    capturedAtMs = loaded.capturedAtMs
                    ownedLocally = true
                    sourceIsInMemory = false
                }

                val ageShort = if (sourceIsInMemory) {
                    "内存截屏"
                } else {
                    ScreenshotSelector.formatScreenshotAgeShort(capturedAtMs)
                }
                val staleWarning = if (sourceIsInMemory) {
                    null
                } else {
                    ScreenshotSelector.buildStaleScreenshotWarning(capturedAtMs)
                }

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
                            engineBadge = if (sourceIsInMemory) {
                                "一键截屏 ${ocr.elapsedMs}ms"
                            } else {
                                "离线 OCR ${ocr.elapsedMs}ms · $ageShort"
                            }
                            tvAskHeaderStatus.text = if (staleWarning != null) {
                                "⚠️ $staleWarning"
                            } else {
                                "$engineBadge · 零视觉 Token"
                            }
                        } else {
                            // Automatic VL fallback for pure images / charts / memes
                            setAskLoading(true, "文字较少，自动切换 Qwen3-VL 看画面…")
                            val base64 = withContext(Dispatchers.IO) {
                                ScreenshotReader.encodeBitmapToBase64Jpeg(bitmap)
                            }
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
                        setAskLoading(true, "Qwen3-VL 解析截图中（$ageShort）…")
                        val base64 = withContext(Dispatchers.IO) {
                            ScreenshotReader.encodeBitmapToBase64Jpeg(bitmap)
                        }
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
                    if (ownedLocally && !bitmap.isRecycled) {
                        bitmap.recycle()
                    }
                }

                if (extracted.isBlank()) {
                    throw IllegalStateException("未能从截图中识别出有效内容。")
                }

                val extraInputQuestion = readCurrentInputFieldText().trim()
                val userPrompt = if (extraInputQuestion.isNotEmpty()) {
                    "结合下面截图内容回答我的问题：$extraInputQuestion\n\n【截图提取内容】\n$extracted"
                } else {
                    "请帮我解读下面这张截图的核心内容（若是报错给定位与修复建议，若是英文给简明翻译与要点）：\n\n$extracted"
                }

                askAiSession.addUserTurn(userPrompt, sourceTag = "截图问 · $engineBadge")
                renderAskAiHistory()
                setAskLoading(true, "$engineBadge 解析完成，AI 正在生成解答…")

                val selfProfile = repository.getSelfProfile()
                val messages = askAiSession.buildRequestMessages(selfProfile, config.replyLanguage)
                val answer = apiClient.chatCompletionMessages(
                    config = config,
                    apiKey = apiKey,
                    messages = messages,
                    temperature = 0.4,
                    maxTokens = 760
                ).trim()

                askAiSession.addAssistantTurn(answer)
                renderAskAiHistory()
                val failover = apiClient.consumeLastFailoverNotice()
                tvAskHeaderStatus.text = when {
                    staleWarning != null -> "⚠️ $staleWarning"
                    failover != null -> failover
                    else -> "$engineBadge · 多轮对话（${askAiSession.turnCount()} 轮）"
                }
            } catch (_: CancellationException) {
                // Stopped by user
            } catch (e: Exception) {
                showAskError(e.message ?: "截图提问失败，请稍后重试。")
            } finally {
                if (askJob == coroutineContext[Job]) {
                    setAskLoading(false)
                }
            }
        }
        askJob = job
    }

    private fun handleAskRegenerateLast() {
        val lastUser = askAiSession.history().lastOrNull { it.role == AskAiSession.ROLE_USER }
        if (lastUser == null) {
            showAskError("暂无历史提问，请先使用上方任意方式向 AI 发问。")
            return
        }
        sendAskAiQuestion(
            question = "请换一个更清晰简洁的角度重新回答上一个问题。",
            sourceTag = "重答"
        )
    }

    private fun sendAskAiQuestion(question: String, sourceTag: String) {
        val apiKey = repository.getApiKey()
        if (apiKey.isBlank()) {
            showAskError("尚未配置 API Key，请点右下角「设置」→「模型」填写。")
            return
        }

        val previousJob = askJob
        previousJob?.cancel()
        askAiSession.addUserTurn(question, sourceTag = sourceTag)
        renderAskAiHistory()
        setAskLoading(true, "AI 正在思考回答…")

        val job = serviceScope.launch {
            try {
                val config = repository.getConfig()
                val selfProfile = repository.getSelfProfile()
                val messages = askAiSession.buildRequestMessages(selfProfile, config.replyLanguage)
                val answer = apiClient.chatCompletionMessages(
                    config = config,
                    apiKey = apiKey,
                    messages = messages,
                    temperature = 0.45,
                    maxTokens = 760
                ).trim()

                if (answer.isBlank()) {
                    throw IllegalStateException("AI 返回为空，请重试。")
                }

                askAiSession.addAssistantTurn(answer)
                renderAskAiHistory()
                val failover = apiClient.consumeLastFailoverNotice()
                tvAskHeaderStatus.text = failover ?: "多轮对话（${askAiSession.turnCount()} 轮）· 可继续追问"
            } catch (_: CancellationException) {
                // Stopped by user
            } catch (e: Exception) {
                showAskError(e.message ?: "请求失败，请检查网络或模型配置。")
            } finally {
                if (askJob == coroutineContext[Job]) {
                    setAskLoading(false)
                }
            }
        }
        askJob = job
    }

    private fun renderAskAiHistory() {
        val turns = askAiSession.history()
        askAiMessagesContainer.removeAllViews()
        if (turns.isEmpty()) {
            tvAskPlaceholder.visibility = View.VISIBLE
            return
        }
        tvAskPlaceholder.visibility = View.GONE
        val dp = resources.displayMetrics.density
        val inflater = LayoutInflater.from(this)

        for (turn in turns) {
            if (turn.role == AskAiSession.ROLE_USER) {
                val preview = if (turn.content.length > 140) turn.content.take(140) + "…" else turn.content
                val bubble = TextView(this).apply {
                    text = if (turn.sourceTag.isNotBlank()) "【${turn.sourceTag}】$preview" else preview
                    textSize = 11.5f
                    setTextColor(ContextCompat.getColor(this@AiReplyInputMethodService, R.color.accent_primary_dark))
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
                val tvAnswer = card.findViewById<TextView>(R.id.tvAskAnswerText)
                val btnAppend = card.findViewById<TextView>(R.id.btnAskAppend)
                val btnReplace = card.findViewById<TextView>(R.id.btnAskReplace)
                val btnCopy = card.findViewById<TextView>(R.id.btnAskCopy)

                tvAnswer.text = turn.content
                btnAppend.setOnClickListener {
                    insertTextIntoInput(turn.content, replaceDraft = false)
                    tvAskHeaderStatus.text = "已追加填入宿主输入框（未发送）"
                }
                btnReplace.setOnClickListener {
                    insertTextIntoInput(turn.content, replaceDraft = true)
                    tvAskHeaderStatus.text = "已替换宿主输入框内容（未发送）"
                }
                btnCopy.setOnClickListener {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("ask_ai_answer", turn.content))
                    tvAskHeaderStatus.text = "已复制 AI 回答到剪贴板"
                }
                askAiMessagesContainer.addView(card)
            }
        }

        askAiScrollView.post {
            askAiScrollView.fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun setAskLoading(loading: Boolean, statusText: String = "") {
        askLoadingContainer.visibility = if (loading) View.VISIBLE else View.GONE
        if (statusText.isNotEmpty()) {
            tvAskLoadingStatus.text = statusText
        }
        btnAskFromInput.isEnabled = !loading
        btnAskVoice.isEnabled = !loading
        btnAskClipboard.isEnabled = !loading
        btnAskScreenshot.isEnabled = !loading
    }

    private fun showAskError(msg: String) {
        tvAskHeaderStatus.text = msg.take(28)
        if (askAiSession.history().isEmpty()) {
            tvAskPlaceholder.visibility = View.VISIBLE
            tvAskPlaceholder.text = msg
        } else {
            val dp = resources.displayMetrics.density
            val errView = TextView(this).apply {
                text = "⚠️ $msg"
                textSize = 11.5f
                setTextColor(ContextCompat.getColor(this@AiReplyInputMethodService, R.color.risk_high_text))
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

    // =========================================================================
    // FORM A: REPLY & AI PROMPT HELPER MODE
    // =========================================================================

    private fun performPrivacyClear() {
        activeJob?.cancel()
        InMemoryScreenshotCache.clear()
        stopVoiceListening()
        clipboardBuffer.clear()
        lastMode = null
        lastContextText = ""
        lastJudge = null
        lastCandidates = emptyList()
        lastVisionTranscript = null
        lastProcessedScreenshotKey = null
        unmatchedDetectedContactName = null
        selectedToneName = null
        btnQuickCreatePersona.visibility = View.GONE
        btnFallbackToVl.visibility = View.GONE
        cancelPendingRewrite()
        setLoading(false)
        judgeCard.visibility = View.GONE
        tvCautionBanner.visibility = View.GONE
        pendingFactSelections.clear()
        factConfirmCard.visibility = View.GONE
        candidatesContainer.removeAllViews()
        tvPlaceholder.visibility = View.VISIBLE
        tvPlaceholder.text = "已一键隐私清屏（上下文、研判与候选已清空）。"
        tvContextBanner.text = "已清屏"
        renderToneChips()
    }

    private fun handleReadClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = clipboard?.primaryClip
        val rawText = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        } else {
            ""
        }

        if (rawText.isEmpty() && clipboardBuffer.count() == 0) {
            showMessage("剪贴板为空，请先复制对方消息后再点「读剪贴板」。")
            return
        }

        if (rawText.isNotEmpty()) {
            clipboardBuffer.append(rawText)
        }

        val combinedContext = clipboardBuffer.formatForPrompt()
        val count = clipboardBuffer.count()
        val preview = clipboardBuffer.latest().orEmpty().replace("\n", " ").take(20)
        tvContextBanner.text = "剪贴板(${count}条)：$preview"

        runPipelineTask(
            mode = AssistMode.CLIPBOARD_REPLY,
            contextText = combinedContext,
            preferredTone = null,
            avoidReplies = emptyList(),
            loadingLabel = "阶段 1/2：正在研判局势与风险…"
        )
    }

    private fun handleCheckDraft() {
        val draft = readCurrentInputFieldText().trim()
        if (draft.isEmpty()) {
            showMessage("输入框为空，请先输入草稿再点「体检草稿」。")
            return
        }
        tvContextBanner.text = "体检草稿：${draft.replace("\n", " ").take(18)}"
        runPipelineTask(
            mode = AssistMode.DRAFT_CHECK,
            contextText = draft,
            preferredTone = null,
            avoidReplies = emptyList(),
            loadingLabel = "阶段 1/2：正在体检草稿雷区与清晰度…"
        )
    }

    private fun handleKeywordExpand() {
        val keywords = readCurrentInputFieldText().trim()
        if (keywords.isEmpty()) {
            showMessage("请在输入框先打几句口语或关键词，再点「帮我写」。")
            return
        }
        tvContextBanner.text = "帮我写：${keywords.replace("\n", " ").take(18)}"
        runPipelineTask(
            mode = AssistMode.KEYWORD_EXPAND,
            contextText = keywords,
            preferredTone = selectedToneName,
            avoidReplies = emptyList(),
            loadingLabel = "阶段 1/2：先研判分寸与缺口，再整理扩写…"
        )
    }

    private fun handleIcebreaker() {
        val persona = repository.getActivePersona()
        val pack = repository.getActiveScenarioPack()
        val recentHint = clipboardBuffer.latest()?.let { "最近聊过：$it" }
            ?: "暂无最近消息，请结合「${pack.name}」场景与对象档案自然破冰。"
        tvContextBanner.text = "破冰：${pack.icon} ${persona.name}"
        runPipelineTask(
            mode = AssistMode.ICEBREAKER,
            contextText = recentHint,
            preferredTone = selectedToneName,
            avoidReplies = emptyList(),
            loadingLabel = "阶段 1/2：正在研判低压力切入点…"
        )
    }

    private suspend fun captureOneTapInMemoryScreenshot(): com.cuekey.keyboard.capture.CachedFrame<Bitmap> {
        requestHideSelf(0)
        delay(340L)
        val result = try {
            ScreenCaptureAccessibilityService.captureScreenBitmap()
        } finally {
            requestShowSelf(0)
        }
        val bitmap = result.getOrElse { err ->
            throw IllegalStateException(err.message ?: "一键内存截屏失败，请稍后重试。")
        }
        return InMemoryScreenshotCache.put(bitmap, System.currentTimeMillis())
    }

    private fun handleReadScreenshot(
        forceCloudVl: Boolean = false,
        reuseInMemoryIfAvailable: Boolean = false
    ) {
        val apiKey = repository.getApiKey()
        if (apiKey.isBlank()) {
            showMessage("请先点右下角「设置」配置硅基流动 API Key。")
            return
        }

        val previousJob = activeJob
        previousJob?.cancel()
        panelScrollView.scrollTo(0, 0)
        unmatchedDetectedContactName = null
        btnQuickCreatePersona.visibility = View.GONE

        val config = repository.getConfig()
        val useOfflineOcr = !forceCloudVl && config.screenshotEngineMode == ScreenshotEngineMode.OFFLINE_OCR_FIRST
        val cachedInMemory = if (reuseInMemoryIfAvailable) InMemoryScreenshotCache.peek() else null
        val useOneTapCapture = cachedInMemory == null && ScreenshotRouteResolver.resolve(
            accessibilityServiceRunning = ScreenCaptureAccessibilityService.isEnabled(),
            sdkInt = Build.VERSION.SDK_INT
        ) == ScreenshotCaptureRoute.ONE_TAP_ACCESSIBILITY

        setLoading(
            true,
            when {
                cachedInMemory != null -> "正在复用内存截图调用云端 Qwen3-VL…"
                useOneTapCapture -> "正在自动收起键盘并内存截屏…"
                useOfflineOcr -> "端侧离线 OCR 极速识图中（不出设备）…"
                else -> "正在读取最新截图并调用云端 VL…"
            }
        )

        val job = serviceScope.launch {
            try {
                val bitmap: Bitmap
                val ownedLocally: Boolean
                val displayName: String
                val capturedAtMs: Long
                val isSameAsPrevious: Boolean
                val sourceIsInMemory: Boolean

                when {
                    cachedInMemory != null -> {
                        bitmap = cachedInMemory.value
                        ownedLocally = false
                        displayName = "内存截屏"
                        capturedAtMs = cachedInMemory.capturedAtMs
                        isSameAsPrevious = false
                        sourceIsInMemory = true
                    }
                    useOneTapCapture -> {
                        val frame = captureOneTapInMemoryScreenshot()
                        bitmap = frame.value
                        ownedLocally = false
                        displayName = "一键内存截屏"
                        capturedAtMs = frame.capturedAtMs
                        isSameAsPrevious = false
                        sourceIsInMemory = true
                        setLoading(
                            true,
                            if (useOfflineOcr) "内存截屏完成，端侧离线 OCR 识图中…" else "内存截屏完成，云端 VL 解析中…"
                        )
                    }
                    else -> {
                        val loaded = withContext(Dispatchers.IO) {
                            ScreenshotReader.readLatestScreenshotBitmap(
                                context = applicationContext,
                                maxDimension = 1440,
                                previousScreenshotKey = if (forceCloudVl) null else lastProcessedScreenshotKey
                            )
                        }
                        lastProcessedScreenshotKey = loaded.uniqueKey
                        bitmap = loaded.bitmap
                        ownedLocally = true
                        displayName = loaded.displayName
                        capturedAtMs = loaded.capturedAtMs
                        isSameAsPrevious = loaded.isSameAsPrevious
                        sourceIsInMemory = false
                    }
                }

                val ageShort = if (sourceIsInMemory) {
                    "内存截屏"
                } else {
                    ScreenshotSelector.formatScreenshotAgeShort(capturedAtMs)
                }
                val staleWarning = if (sourceIsInMemory) {
                    null
                } else {
                    ScreenshotSelector.buildStaleScreenshotWarning(capturedAtMs)
                }
                val prefix = when {
                    sourceIsInMemory -> "一键截屏"
                    isSameAsPrevious -> "重读截图"
                    else -> "新截图"
                }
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

                        // Auto-match top-bar contact name to local PersonaProfile
                        val match = ContactPersonaMatcher.match(parsed.detectedContactName, repository.getPersonas())
                        val contactStatus = when {
                            match.matchedPersona != null -> {
                                repository.setActivePersonaId(match.matchedPersona.id)
                                val switchReason = crossTalkGuard.onPersonaActivated(
                                    newPersonaId = match.matchedPersona.id,
                                    fromOcrAutoSwitch = true
                                )
                                if (switchReason != CrossTalkResetReason.NONE) {
                                    resetContextForCrossTalk(
                                        reason = switchReason,
                                        cancelActiveJob = false,
                                        clearInMemoryScreenshot = false
                                    )
                                }
                                refreshHeaderAndChips()
                                "已自动识别对象：${match.matchedPersona.name}"
                            }
                            !match.detectedName.isNullOrBlank() -> {
                                unmatchedDetectedContactName = match.detectedName
                                btnQuickCreatePersona.text = "+建档"
                                btnQuickCreatePersona.visibility = View.VISIBLE
                                "识别到对象：${match.detectedName}（未建档）"
                            }
                            else -> if (sourceIsInMemory) "一键内存截屏" else "$prefix：$displayName"
                        }

                        if (parsed.looksLikeImageHeavy) {
                            btnFallbackToVl.text = "改用 VL 看画面"
                            btnFallbackToVl.visibility = View.VISIBLE
                            val elapsedSec = String.format("%.2fs", ocr.elapsedMs / 1000f)
                            tvContextBanner.text = if (staleWarning != null) {
                                "⚠️ $staleWarning"
                            } else {
                                "$contactStatus · 离线 OCR $elapsedSec · $ageShort"
                            }
                            val staleNote = if (staleWarning != null) "\n⚠️ $staleWarning" else ""
                            showMessage(
                                "端侧离线 OCR 仅识别到 ${parsed.totalCharCount} 字（耗时 ${ocr.elapsedMs}ms · $ageShort），疑似纯图片、表情包或摄影照。$staleNote\n" +
                                    "请点击上方「改用 VL 看画面」（或长按「${btnReadScreenshot.text}」）调用云端视觉模型解析画面。"
                            )
                            return@launch
                        }

                        // Show subtle on-demand VL switch button in case user wants visual context too
                        btnFallbackToVl.text = "用 VL 看图"
                        btnFallbackToVl.visibility = View.VISIBLE
                        val elapsedLabel = if (ocr.elapsedMs >= 1000L) {
                            String.format("%.1fs", ocr.elapsedMs / 1000f)
                        } else {
                            "${ocr.elapsedMs}ms"
                        }
                        finalBannerText = if (staleWarning != null) {
                            "⚠️ $staleWarning"
                        } else {
                            "$contactStatus · 离线 OCR $elapsedLabel · $ageShort"
                        }
                        tvContextBanner.text = finalBannerText
                        setLoading(true, "离线 OCR $elapsedLabel（$ageShort），阶段 1/2 研判中…")

                        val activePersona = repository.getActivePersona()
                        response = pipeline.execute(
                            mode = AssistMode.SCREENSHOT_REPLY,
                            contextText = parsed.formattedTranscript,
                            persona = activePersona,
                            tones = pack.tones,
                            config = config,
                            apiKey = apiKey,
                            jevApiKey = jevKey,
                            preferredToneName = null,
                            forceRefreshJudge = true,
                            visionTranscript = parsed.formattedTranscript,
                            selfProfile = selfProfile,
                            scenarioPack = pack,
                            onJudgeReady = { judge ->
                                renderJudgeOnly(judge)
                                setLoading(true, "研判已出，阶段 2/2 起草候选中…")
                            }
                        )
                    } else {
                        btnFallbackToVl.visibility = View.GONE
                        val vlTag = if (cachedInMemory != null) "云端 VL（复用内存截屏）" else "云端 VL · $ageShort"
                        tvContextBanner.text = if (staleWarning != null) "⚠️ $staleWarning" else vlTag
                        setLoading(true, "云端 Qwen3-VL 视觉解析中（$ageShort）…")
                        val base64 = withContext(Dispatchers.IO) {
                            ScreenshotReader.encodeBitmapToBase64Jpeg(bitmap)
                        }
                        val activePersona = repository.getActivePersona()
                        response = pipeline.executeFromScreenshot(
                            base64Jpeg = base64,
                            persona = activePersona,
                            tones = pack.tones,
                            config = config,
                            apiKey = apiKey,
                            jevApiKey = jevKey,
                            preferredToneName = null,
                            selfProfile = selfProfile,
                            scenarioPack = pack,
                            forceRefreshJudge = true,
                            onJudgeReady = { judge ->
                                renderJudgeOnly(judge)
                                setLoading(true, "研判已出，阶段 2/2 正在起草候选…")
                            }
                        )
                        finalBannerText = if (staleWarning != null) {
                            "⚠️ $staleWarning"
                        } else if (cachedInMemory != null) {
                            "云端 VL（复用内存截屏）"
                        } else {
                            "云端 VL · $ageShort · $displayName"
                        }
                    }
                } finally {
                    if (ownedLocally && !bitmap.isRecycled) {
                        bitmap.recycle()
                    }
                }

                lastMode = response.mode
                lastContextText = response.visionTranscript ?: ""
                lastVisionTranscript = response.visionTranscript
                renderResponse(response)
                tvContextBanner.text = when {
                    staleWarning != null -> "⚠️ $staleWarning"
                    response.fallbackUsedNotice != null -> response.fallbackUsedNotice
                    else -> finalBannerText
                }
                if (staleWarning != null && tvCautionBanner.visibility != View.VISIBLE) {
                    tvCautionBanner.visibility = View.VISIBLE
                    tvCautionBanner.text = "⚠️ $staleWarning"
                }
                panelScrollView.scrollTo(0, 0)
            } catch (_: CancellationException) {
                // User stopped generation
            } catch (e: Exception) {
                showMessage(e.message ?: "截图研判失败，请稍后重试。")
            } finally {
                if (activeJob == coroutineContext[Job]) {
                    setLoading(false)
                }
            }
        }
        activeJob = job
    }

    private fun handleRefreshBatch() {
        val mode = lastMode
        if (mode == null || lastContextText.isBlank()) {
            showMessage("请先点击「读剪贴板」「读截图」「体检草稿」「帮我写」或「破冰」。")
            return
        }
        val avoid = lastCandidates.map { it.text }
        runPipelineTask(
            mode = mode,
            contextText = lastContextText,
            preferredTone = selectedToneName,
            avoidReplies = avoid,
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
                loadingLabel = "按「$toneName」重跑起草层（复用研判）…",
                visionTranscript = lastVisionTranscript
            )
        }
    }

    private fun handleQuickRefine(action: QuickRefineAction) {
        val baseReply = lastCandidates.firstOrNull()?.text
            ?: readCurrentInputFieldText().trim()
        if (baseReply.isBlank()) {
            showMessage("请先生成候选或在输入框写一句内容，再点「${action.label}」。")
            return
        }
        executeRefineTask(
            baseReply = baseReply,
            instruction = action.instruction,
            label = "按「${action.label}」微调中（复用研判）…",
            splitIntoTwo = action.splitIntoTwo
        )
    }

    private fun startPlainTextRewrite(candidateText: String) {
        pendingRewriteBase = candidateText
        clearCurrentInputField()
        rewriteStepBanner.visibility = View.VISIBLE
        tvRewriteTarget.text = "待改原句：${candidateText.take(24)}… 请切键盘打要求后点右侧"
        tvContextBanner.text = "已清空输入框，请打白话要求"
    }

    private fun cancelPendingRewrite() {
        pendingRewriteBase = null
        rewriteStepBanner.visibility = View.GONE
    }

    private fun handleApplyPlainTextRewrite() {
        val base = pendingRewriteBase ?: return
        val requirement = readCurrentInputFieldText().trim()
        if (requirement.isEmpty()) {
            showMessage("请先在输入框打一句白话要求，再点「按要求改写」。")
            return
        }
        clearCurrentInputField()
        cancelPendingRewrite()
        executeRefineTask(
            baseReply = base,
            instruction = requirement,
            label = "按白话要求改写中（复用研判）…",
            splitIntoTwo = requirement.contains("两句") || requirement.contains("拆成")
        )
    }

    private fun toggleVoiceCapture(target: VoiceTarget) {
        if (isRecordingCloudVoice) {
            finishCloudVoiceRecording(cancelled = false)
            return
        }
        if (isListeningVoice) {
            stopVoiceListening()
            if (target == VoiceTarget.ASK_AI) {
                tvAskHeaderStatus.text = "已停止语音输入"
            } else {
                tvContextBanner.text = "已停止语音输入"
            }
            return
        }
        if (!hasRecordAudioPermission()) {
            val msg = "尚未授予麦克风权限，请点右下角「设置」→「引导」授予麦克风权限。"
            if (target == VoiceTarget.ASK_AI) showAskError(msg) else showMessage(msg)
            return
        }

        val baseReplyForRefine = if (target == VoiceTarget.REFINE_REPLY) {
            lastCandidates.firstOrNull()?.text ?: readCurrentInputFieldText().trim()
        } else {
            ""
        }

        val apiKey = repository.getApiKey()
        if (apiKey.isNotBlank()) {
            // Primary path: cross-ROM SiliconFlow / OpenAI-compatible Cloud ASR (no Google Voice Services needed)
            startCloudVoiceRecording(target, baseReplyForRefine)
            return
        }

        // Offline / no-API-key fallback: Android native SpeechRecognizer
        startNativeSpeechRecognizer(target, baseReplyForRefine)
    }

    private fun setupHoldToTalkListener() {
        val cancelThresholdPx = 64f * resources.displayMetrics.density
        btnHoldToTalk.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.isPressed = true
                    if (!hasRecordAudioPermission()) {
                        val msg = "尚未授予麦克风权限，请点右下角「设置」→「引导」授予麦克风权限。"
                        if (currentMode == KeyboardMode.ASK_AI) showAskError(msg) else showMessage(msg)
                        return@setOnTouchListener true
                    }
                    holdToTalkDownY = event.y
                    holdToTalkCancelling = false
                    val apiKey = repository.getApiKey()
                    if (apiKey.isNotBlank()) {
                        holdToTalkActive = true
                        startCloudVoiceRecording(VoiceTarget.DIRECT_DICTATION, "")
                    } else {
                        holdToTalkActive = false
                        startNativeSpeechRecognizer(VoiceTarget.DIRECT_DICTATION, "")
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (holdToTalkActive && isRecordingCloudVoice) {
                        val isCancelling = (holdToTalkDownY - event.y) > cancelThresholdPx
                        if (isCancelling != holdToTalkCancelling) {
                            holdToTalkCancelling = isCancelling
                            updateHoldToTalkVisual(elapsedMs = null)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    if (holdToTalkActive && isRecordingCloudVoice) {
                        val shouldCancel = holdToTalkCancelling || event.actionMasked == MotionEvent.ACTION_CANCEL
                        holdToTalkActive = false
                        holdToTalkCancelling = false
                        finishCloudVoiceRecording(cancelled = shouldCancel)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun startCloudVoiceRecording(target: VoiceTarget, baseReplyForRefine: String) {
        voiceTarget = target
        pendingVoiceRefineBase = baseReplyForRefine
        voiceTranscribeJob?.cancel()

        val startResult = voiceRecorder.start { elapsedMs ->
            rootView?.post {
                if (!isRecordingCloudVoice) return@post
                val secStr = String.format("%.1fs", elapsedMs / 1000f)
                when (voiceTarget) {
                    VoiceTarget.DIRECT_DICTATION -> updateHoldToTalkVisual(elapsedMs)
                    VoiceTarget.ASK_AI -> {
                        btnAskVoice.text = "● 完成 $secStr"
                        tvAskHeaderStatus.text = "🎤 正在听 · $secStr（再点停止并提问）"
                    }
                    VoiceTarget.REFINE_REPLY -> {
                        tvContextBanner.text = "🎤 正在听 · $secStr（再点「语音改」完成）"
                    }
                }
            }
        }

        if (startResult.isFailure) {
            holdToTalkActive = false
            isRecordingCloudVoice = false
            resetHoldToTalkVisual()
            val errMsg = startResult.exceptionOrNull()?.message ?: "启动录音失败，请重试。"
            if (target == VoiceTarget.ASK_AI) showAskError(errMsg) else showMessage(errMsg)
            return
        }

        isRecordingCloudVoice = true
        when (target) {
            VoiceTarget.DIRECT_DICTATION -> {
                updateHoldToTalkVisual(elapsedMs = 0L)
                setStatusBannerForActiveMode("🎤 正在听 · 0.0s（上滑取消）")
            }
            VoiceTarget.ASK_AI -> {
                btnAskVoice.text = "● 完成"
                tvAskHeaderStatus.text = "🎤 正在听…说完再点「语音问」自动发问"
            }
            VoiceTarget.REFINE_REPLY -> {
                tvContextBanner.text = "🎤 正在听…说完再点「语音改」自动整理"
                renderQuickRefineChips()
            }
        }
    }

    private fun finishCloudVoiceRecording(cancelled: Boolean) {
        isRecordingCloudVoice = false
        val target = voiceTarget
        val refineBase = pendingVoiceRefineBase
        btnAskVoice.text = "🎤 语音问"
        renderQuickRefineChips()

        if (cancelled) {
            voiceRecorder.cancel()
            resetHoldToTalkVisual()
            setStatusBannerForActiveMode("已取消语音输入")
            return
        }

        val recorded = voiceRecorder.stopAndEncodeWav()
        when (recorded) {
            is VoiceRecordingResult.TooShort -> {
                resetHoldToTalkVisual()
                setStatusBannerForActiveMode("说话时间太短，请按住说话（至少 0.4 秒）")
                return
            }
            is VoiceRecordingResult.Error -> {
                resetHoldToTalkVisual()
                setStatusBannerForActiveMode(recorded.message)
                return
            }
            is VoiceRecordingResult.Success -> {
                if (target == VoiceTarget.DIRECT_DICTATION) {
                    btnHoldToTalk.setBackgroundResource(R.drawable.bg_pill_action)
                    btnHoldToTalk.setTextColor(ContextCompat.getColor(this, R.color.accent_primary))
                    btnHoldToTalk.text = "正在转写语音…"
                }
                setStatusBannerForActiveMode("正在云端语音转写…")

                voiceTranscribeJob?.cancel()
                voiceTranscribeJob = serviceScope.launch {
                    try {
                        val config = repository.getConfig()
                        val apiKey = repository.getApiKey()
                        val result = apiClient.transcribeAudio(recorded.wavBytes, config, apiKey)
                        result.onSuccess { text ->
                            onVoiceTranscribed(text, target, refineBase)
                        }.onFailure { err ->
                            val msg = err.message ?: "语音转写失败，请重试。"
                            if (target == VoiceTarget.ASK_AI) showAskError(msg) else setStatusBannerForActiveMode(msg)
                        }
                    } finally {
                        resetHoldToTalkVisual()
                    }
                }
            }
        }
    }

    private fun onVoiceTranscribed(
        spoken: String,
        target: VoiceTarget,
        baseReplyForRefine: String
    ) {
        val clean = spoken.trim()
        if (clean.isEmpty()) return
        when (target) {
            VoiceTarget.DIRECT_DICTATION -> {
                insertTextIntoInput(clean, replaceDraft = false)
                setStatusBannerForActiveMode("语音已上屏（可点撤销）：${clean.take(18)}")
            }
            VoiceTarget.ASK_AI -> {
                sendAskAiQuestion(question = clean, sourceTag = "语音问")
            }
            VoiceTarget.REFINE_REPLY -> {
                if (baseReplyForRefine.isNotBlank()) {
                    tvContextBanner.text = "语音要求：$clean"
                    executeRefineTask(
                        baseReply = baseReplyForRefine,
                        instruction = clean,
                        label = "按语音要求「${clean.take(12)}」改写中…",
                        splitIntoTwo = clean.contains("两句") || clean.contains("拆")
                    )
                } else {
                    tvContextBanner.text = "语音口语：$clean"
                    runPipelineTask(
                        mode = AssistMode.KEYWORD_EXPAND,
                        contextText = clean,
                        preferredTone = selectedToneName,
                        avoidReplies = emptyList(),
                        loadingLabel = "阶段 1/2：正在把语音口语整理为结构化候选…"
                    )
                }
            }
        }
    }

    private fun updateHoldToTalkVisual(elapsedMs: Long?) {
        if (holdToTalkCancelling) {
            btnHoldToTalk.setBackgroundResource(R.drawable.bg_badge_risk_high)
            btnHoldToTalk.setTextColor(ContextCompat.getColor(this, R.color.risk_high_text))
            btnHoldToTalk.text = "松手取消录音"
            setStatusBannerForActiveMode("松手即可取消本次录音")
        } else {
            btnHoldToTalk.setBackgroundResource(R.drawable.bg_pill_primary)
            btnHoldToTalk.setTextColor(ContextCompat.getColor(this, R.color.text_on_dark))
            val secLabel = if (elapsedMs != null) String.format("%.1fs", elapsedMs / 1000f) else "…"
            btnHoldToTalk.text = "正在听 · $secLabel（上滑取消）"
        }
    }

    private fun resetHoldToTalkVisual() {
        btnHoldToTalk.setBackgroundResource(R.drawable.bg_chip_recommended)
        btnHoldToTalk.setTextColor(ContextCompat.getColor(this, R.color.accent_primary_dark))
        btnHoldToTalk.text = "🎤 按住说话（纯语音直出）"
    }

    private fun setStatusBannerForActiveMode(msg: String) {
        if (currentMode == KeyboardMode.ASK_AI) {
            tvAskHeaderStatus.text = msg
        } else {
            tvContextBanner.text = msg
        }
    }

    private fun startNativeSpeechRecognizer(target: VoiceTarget, baseReplyForRefine: String) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            val msg = "未配置云端 API Key 且当前设备无系统语音服务，请先到「设置」→「模型」配置密钥。"
            if (target == VoiceTarget.ASK_AI) showAskError(msg) else showMessage(msg)
            return
        }

        voiceTarget = target
        try {
            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
            }
            speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListeningVoice = true
                    when (voiceTarget) {
                        VoiceTarget.DIRECT_DICTATION -> {
                            btnHoldToTalk.setBackgroundResource(R.drawable.bg_pill_primary)
                            btnHoldToTalk.setTextColor(ContextCompat.getColor(this@AiReplyInputMethodService, R.color.text_on_dark))
                            btnHoldToTalk.text = "离线语音聆听中…"
                        }
                        VoiceTarget.ASK_AI -> {
                            tvAskHeaderStatus.text = "🎤 正在聆听你的问题…说完自动发问"
                            btnAskVoice.text = "● 聆听中"
                        }
                        VoiceTarget.REFINE_REPLY -> {
                            tvContextBanner.text = "🎤 正在聆听要求…说完自动整理"
                            renderQuickRefineChips()
                        }
                    }
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    isListeningVoice = false
                    btnAskVoice.text = "🎤 语音问"
                    resetHoldToTalkVisual()
                    renderQuickRefineChips()
                }
                override fun onError(error: Int) {
                    isListeningVoice = false
                    btnAskVoice.text = "🎤 语音问"
                    resetHoldToTalkVisual()
                    renderQuickRefineChips()
                    setStatusBannerForActiveMode("未识别到清晰语音，请重试")
                }
                override fun onResults(results: Bundle?) {
                    isListeningVoice = false
                    btnAskVoice.text = "🎤 语音问"
                    resetHoldToTalkVisual()
                    renderQuickRefineChips()
                    val spoken = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (spoken.isNotEmpty()) {
                        onVoiceTranscribed(spoken, voiceTarget, baseReplyForRefine)
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            isListeningVoice = false
            btnAskVoice.text = "🎤 语音问"
            resetHoldToTalkVisual()
            renderQuickRefineChips()
            val msg = "离线语音识别启动失败，请配置云端密钥或改用文字输入。"
            if (target == VoiceTarget.ASK_AI) showAskError(msg) else showMessage(msg)
        }
    }

    private fun stopVoiceListening() {
        isListeningVoice = false
        if (isRecordingCloudVoice) {
            isRecordingCloudVoice = false
            holdToTalkActive = false
            holdToTalkCancelling = false
            voiceRecorder.cancel()
        }
        try {
            speechRecognizer?.stopListening()
        } catch (_: Exception) {
        }
        if (rootView != null) {
            resetHoldToTalkVisual()
        }
    }

    private fun executeRefineTask(
        baseReply: String,
        instruction: String,
        label: String,
        splitIntoTwo: Boolean
    ) {
        val apiKey = repository.getApiKey()
        if (apiKey.isBlank()) {
            showMessage("请先在「设置」→「模型」配置 API Key。")
            return
        }
        val pack = repository.getActiveScenarioPack()
        val judge = lastJudge ?: JudgeResult(
            intent = pack.judgeSchema.intents.firstOrNull() ?: "自然沟通",
            confidence = 0.75f,
            subtext = "基于当前基准内容执行定向微调",
            risk = 2,
            riskReason = "保持原意与边界、不编造未写明事实",
            pacing = pack.judgeSchema.pacingOptions.firstOrNull() ?: "平缓接话",
            recommendedTones = pack.tones.take(1).map { it.name },
            riskLabel = pack.judgeSchema.riskLabel,
            fromCache = true
        )

        activeJob?.cancel()
        setLoading(true, label)

        activeJob = serviceScope.launch {
            try {
                val config = repository.getConfig()
                val persona = repository.getActivePersona()
                val selfProfile = repository.getSelfProfile()

                val response = pipeline.executeRefine(
                    baseReply = baseReply,
                    refineInstruction = instruction,
                    contextText = lastContextText,
                    existingJudge = judge,
                    persona = persona,
                    tones = pack.tones,
                    activeToneName = selectedToneName,
                    config = config,
                    apiKey = apiKey,
                    selfProfile = selfProfile,
                    scenarioPack = pack,
                    splitIntoTwo = splitIntoTwo
                )
                renderResponse(response)
            } catch (_: CancellationException) {
                // User cancelled
            } catch (e: Exception) {
                showMessage(e.message ?: "微调失败，请重试。")
            } finally {
                if (activeJob == coroutineContext[Job]) {
                    setLoading(false)
                }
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
            showMessage("尚未配置 API Key，请点击右下角「设置」→「模型」完成配置。")
            return
        }

        activeJob?.cancel()
        setLoading(true, loadingLabel)

        activeJob = serviceScope.launch {
            try {
                val config = repository.getConfig()
                val pack = repository.getActiveScenarioPack()
                val persona = repository.getActivePersona()
                val selfProfile = repository.getSelfProfile()
                val tones = pack.tones
                val jevKey = repository.getJevApiKey()

                val response = pipeline.execute(
                    mode = mode,
                    contextText = contextText,
                    persona = persona,
                    tones = tones,
                    config = config,
                    apiKey = apiKey,
                    jevApiKey = jevKey,
                    preferredToneName = preferredTone,
                    avoidReplies = avoidReplies,
                    visionTranscript = visionTranscript,
                    selfProfile = selfProfile,
                    scenarioPack = pack,
                    onJudgeReady = { judge ->
                        renderJudgeOnly(judge)
                        setLoading(true, "阶段 2/2：研判已就绪，正在起草候选…")
                    }
                )

                lastMode = mode
                lastContextText = contextText
                lastVisionTranscript = visionTranscript
                renderResponse(response)
                panelScrollView.scrollTo(0, 0)
            } catch (_: CancellationException) {
                // User stopped
            } catch (e: Exception) {
                showMessage(e.message ?: "生成失败，请检查网络或模型配置。")
            } finally {
                if (activeJob == coroutineContext[Job]) {
                    setLoading(false)
                }
            }
        }
    }

    private fun renderJudgeOnly(judge: JudgeResult) {
        lastJudge = judge
        tvPlaceholder.visibility = View.GONE
        judgeCard.visibility = View.VISIBLE

        tvJudgeIntent.text = "${judge.intent} · ${(judge.confidence * 100).toInt()}%"
        tvJudgeRisk.text = "${judge.riskLabel} ${judge.risk}/9"
        when {
            judge.risk >= 7 -> {
                tvJudgeRisk.setBackgroundResource(R.drawable.bg_badge_risk_high)
                tvJudgeRisk.setTextColor(ContextCompat.getColor(this, R.color.risk_high_text))
            }
            judge.risk >= 4 -> {
                tvJudgeRisk.setBackgroundResource(R.drawable.bg_badge_risk_mid)
                tvJudgeRisk.setTextColor(ContextCompat.getColor(this, R.color.risk_mid_text))
            }
            else -> {
                tvJudgeRisk.setBackgroundResource(R.drawable.bg_badge_risk_low)
                tvJudgeRisk.setTextColor(ContextCompat.getColor(this, R.color.risk_low_text))
            }
        }

        tvJudgePacing.text = judge.pacing
        val trackShort = if (judge.track.contains("Jev")) "Jev" else "LLM"
        tvJudgeMeta.text = if (judge.fromCache) "$trackShort · 复用研判" else trackShort
        tvJudgeSubtext.text = "潜台词：${judge.subtext}"
        tvJudgeRiskReason.text = "雷区：${judge.riskReason}"

        if (!judge.cautionBanner.isNullOrBlank()) {
            tvCautionBanner.visibility = View.VISIBLE
            tvCautionBanner.text = "⚠️ ${judge.cautionBanner}"
        } else {
            tvCautionBanner.visibility = View.GONE
        }

        renderExtractedFactsCard(judge.extractedFacts)
        renderToneChips()
    }

    private fun renderExtractedFactsCard(facts: List<String>) {
        pendingFactSelections.clear()
        val persona = repository.getActivePersona()
        if (facts.isEmpty() || persona.isGeneric) {
            factConfirmCard.visibility = View.GONE
            return
        }
        val filtered = facts.filter { fact -> !persona.preferencesAndTaboos.contains(fact) }
        if (filtered.isEmpty()) {
            factConfirmCard.visibility = View.GONE
            return
        }
        for (f in filtered) {
            pendingFactSelections[f] = true
        }
        factConfirmCard.visibility = View.VISIBLE
        renderFactChips()
    }

    private fun renderFactChips() {
        factChipsContainer.removeAllViews()
        val dp = resources.displayMetrics.density
        for ((fact, checked) in pendingFactSelections) {
            val chip = TextView(this).apply {
                text = if (checked) "☑ $fact" else "☐ $fact"
                textSize = 11f
                setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
                if (checked) {
                    setBackgroundResource(R.drawable.bg_chip_recommended)
                    setTextColor(ContextCompat.getColor(this@AiReplyInputMethodService, R.color.accent_primary_dark))
                } else {
                    setBackgroundResource(R.drawable.bg_chip_default)
                    setTextColor(ContextCompat.getColor(this@AiReplyInputMethodService, R.color.text_secondary))
                }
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
        if (activePersona.isGeneric) {
            tvContextBanner.text = "当前为通用对象，请先切换具体档案再写入"
            return
        }
        val merged = FactMemoryMerger.mergeConfirmedFacts(activePersona, confirmed)
        repository.updatePersona(merged)
        pendingFactSelections.clear()
        factConfirmCard.visibility = View.GONE
        tvContextBanner.text = "已确认写入「${merged.name}」档案（${confirmed.size}条）"
    }

    private fun handleAppendClipboardOnly() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = clipboard?.primaryClip
        val rawText = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        } else {
            ""
        }
        if (rawText.isEmpty()) {
            tvContextBanner.text = "剪贴板为空，无法追加"
            return
        }
        val added = clipboardBuffer.append(rawText)
        val count = clipboardBuffer.count()
        tvContextBanner.text = if (added) {
            "已拼接第 ${count} 条剪贴板，点「读剪贴板」统一研判"
        } else {
            "该条已在缓存中（共 ${count} 条）"
        }
    }

    private fun renderResponse(response: PipelineResponse) {
        selectedToneName = response.activeTone
        lastCandidates = response.candidates
        renderJudgeOnly(response.judge)
        renderCandidates(response.candidates, response.activeTone)
        if (!response.fallbackUsedNotice.isNullOrBlank()) {
            tvContextBanner.text = response.fallbackUsedNotice
        }
    }

    private fun refreshHeaderAndChips() {
        val pack = repository.getActiveScenarioPack()
        val persona = repository.getActivePersona()
        btnScenarioPack.text = "${pack.icon} ${pack.name.take(4)} ▾"
        btnPersona.text = "${persona.name} ▾"
        val oneTapReady = ScreenshotRouteResolver.resolve(
            accessibilityServiceRunning = ScreenCaptureAccessibilityService.isEnabled(),
            sdkInt = Build.VERSION.SDK_INT
        ) == ScreenshotCaptureRoute.ONE_TAP_ACCESSIBILITY
        btnReadScreenshot.text = if (oneTapReady) "一键截屏" else "读截图"
        btnAskScreenshot.text = if (oneTapReady) "一键截屏问" else "读截图问"
        renderToneChips()
        renderQuickRefineChips()
        renderQuickFollowUps()
    }

    private fun renderToneChips() {
        toneChipsContainer.removeAllViews()
        val tones = repository.getActiveScenarioPack().tones
        val recommended = lastJudge?.recommendedTones.orEmpty().toSet()
        val dp = resources.displayMetrics.density

        for (tone in tones) {
            val isSelected = tone.name == selectedToneName
            val isRecommended = tone.name in recommended

            val chip = TextView(this).apply {
                text = if (isRecommended) "★ ${tone.name}" else tone.name
                textSize = 11.5f
                setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
                when {
                    isSelected -> {
                        setBackgroundResource(R.drawable.bg_chip_selected)
                        setTextColor(ContextCompat.getColor(this@AiReplyInputMethodService, R.color.text_on_dark))
                    }
                    isRecommended -> {
                        setBackgroundResource(R.drawable.bg_chip_recommended)
                        setTextColor(ContextCompat.getColor(this@AiReplyInputMethodService, R.color.accent_primary_dark))
                    }
                    else -> {
                        setBackgroundResource(R.drawable.bg_chip_default)
                        setTextColor(ContextCompat.getColor(this@AiReplyInputMethodService, R.color.text_primary))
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
        val dp = resources.displayMetrics.density

        val appendBtn = TextView(this).apply {
            val count = clipboardBuffer.count()
            text = if (count > 0) "+追加($count)" else "+追加剪贴板"
            textSize = 11f
            setPadding((9 * dp).toInt(), (3 * dp).toInt(), (9 * dp).toInt(), (3 * dp).toInt())
            setBackgroundResource(R.drawable.bg_pill_action)
            setTextColor(ContextCompat.getColor(this@AiReplyInputMethodService, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (5 * dp).toInt() }
            setOnClickListener {
                handleAppendClipboardOnly()
                renderQuickRefineChips()
            }
        }
        quickRefineContainer.addView(appendBtn)

        val voiceBtn = TextView(this).apply {
            val listeningRefine = (isListeningVoice || isRecordingCloudVoice) && voiceTarget == VoiceTarget.REFINE_REPLY
            text = if (listeningRefine) "● 完成语音" else "🎤 语音改"
            textSize = 11f
            setPadding((9 * dp).toInt(), (3 * dp).toInt(), (9 * dp).toInt(), (3 * dp).toInt())
            if (listeningRefine) {
                setBackgroundResource(R.drawable.bg_badge_risk_high)
                setTextColor(ContextCompat.getColor(this@AiReplyInputMethodService, R.color.risk_high_text))
            } else {
                setBackgroundResource(R.drawable.bg_pill_action)
                setTextColor(ContextCompat.getColor(this@AiReplyInputMethodService, R.color.accent_primary_dark))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (5 * dp).toInt() }
            setOnClickListener { toggleVoiceCapture(VoiceTarget.REFINE_REPLY) }
        }
        quickRefineContainer.addView(voiceBtn)

        for (action in pack.quickRefines) {
            val pill = TextView(this).apply {
                text = action.label
                textSize = 11f
                setPadding((9 * dp).toInt(), (3 * dp).toInt(), (9 * dp).toInt(), (3 * dp).toInt())
                setBackgroundResource(R.drawable.bg_pill_action)
                setTextColor(ContextCompat.getColor(this@AiReplyInputMethodService, R.color.text_secondary))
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
        quickFollowUpsContainer.removeAllViews()
        if (followUps.isEmpty()) {
            quickFollowUpsScroll.visibility = View.GONE
            return
        }
        quickFollowUpsScroll.visibility = View.VISIBLE
        val dp = resources.displayMetrics.density

        val label = TextView(this).apply {
            text = "快捷追问:"
            textSize = 10.5f
            setTextColor(ContextCompat.getColor(this@AiReplyInputMethodService, R.color.text_muted))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (5 * dp).toInt() }
        }
        quickFollowUpsContainer.addView(label)

        for (followUp in followUps) {
            val chip = TextView(this).apply {
                text = followUp
                textSize = 11f
                setPadding((9 * dp).toInt(), (3 * dp).toInt(), (9 * dp).toInt(), (3 * dp).toInt())
                setBackgroundResource(R.drawable.bg_chip_recommended)
                setTextColor(ContextCompat.getColor(this@AiReplyInputMethodService, R.color.accent_primary_dark))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (5 * dp).toInt() }
                setOnClickListener {
                    insertTextIntoInput(followUp, replaceDraft = false)
                    tvContextBanner.text = "已一键上屏追问（未发送）"
                }
            }
            quickFollowUpsContainer.addView(chip)
        }
    }

    private fun renderCandidates(candidates: List<ReplyCandidate>, activeTone: String) {
        candidatesContainer.removeAllViews()
        val inflater = LayoutInflater.from(this)
        for (candidate in candidates) {
            val itemView = inflater.inflate(R.layout.item_candidate_reply, candidatesContainer, false)
            val tvMeta = itemView.findViewById<TextView>(R.id.tvCandidateMeta)
            val tvText = itemView.findViewById<TextView>(R.id.tvCandidateText)
            val btnRewrite = itemView.findViewById<TextView>(R.id.btnRewriteThis)
            val segmentsRow = itemView.findViewById<LinearLayout>(R.id.segmentsRow)
            val btnSeg1 = itemView.findViewById<TextView>(R.id.btnSegment1)
            val btnSeg2 = itemView.findViewById<TextView>(R.id.btnSegment2)

            val angleText = candidate.angle.ifBlank { activeTone }
            tvMeta.text = "$angleText · 适配 ${candidate.fitScore}%"
            tvText.text = if (candidate.segments.size >= 2) {
                "① ${candidate.segments[0]}\n② ${candidate.segments[1]}"
            } else {
                candidate.text
            }

            btnRewrite.setOnClickListener {
                startPlainTextRewrite(candidate.text)
            }

            if (candidate.segments.size >= 2) {
                segmentsRow.visibility = View.VISIBLE
                btnSeg1.text = "第1句：${candidate.segments[0].take(10)}"
                btnSeg2.text = "第2句：${candidate.segments[1].take(10)}"
                btnSeg1.setOnClickListener { insertTextIntoInput(candidate.segments[0], replaceDraft = false) }
                btnSeg2.setOnClickListener { insertTextIntoInput(candidate.segments[1], replaceDraft = false) }
            } else {
                segmentsRow.visibility = View.GONE
            }

            itemView.setOnClickListener {
                val replace = lastMode == AssistMode.DRAFT_CHECK || lastMode == AssistMode.KEYWORD_EXPAND
                insertTextIntoInput(candidate.text, replaceDraft = replace)
            }
            candidatesContainer.addView(itemView)
        }
    }

    private fun insertTextIntoInput(text: String, replaceDraft: Boolean) {
        val ic = currentInputConnection ?: return
        if (replaceDraft) {
            clearCurrentInputField()
        }
        // Strictly commitText only; NEVER auto-send
        ic.commitText(text, 1)
        lastCommittedText = text
        tvContextBanner.text = "已上屏（未发送，可点撤销）"
    }

    private fun undoLastCommit() {
        val ic = currentInputConnection ?: return
        if (lastCommittedText.isEmpty()) {
            tvContextBanner.text = "暂无可撤销的上屏内容"
            return
        }
        val before = ic.getTextBeforeCursor(lastCommittedText.length, 0)?.toString().orEmpty()
        if (before == lastCommittedText) {
            ic.deleteSurroundingText(lastCommittedText.length, 0)
            lastCommittedText = ""
            tvContextBanner.text = "已撤销上次上屏"
        } else {
            ic.deleteSurroundingText(minOf(before.length, lastCommittedText.length), 0)
            lastCommittedText = ""
            tvContextBanner.text = "已尝试撤销上次上屏"
        }
    }

    private fun readCurrentInputFieldText(): String {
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
        if (statusText.isNotEmpty()) {
            tvLoadingStatus.text = statusText
        }
        btnReadClipboard.isEnabled = !loading
        btnReadScreenshot.isEnabled = !loading
        btnCheckDraft.isEnabled = !loading
        btnKeywordExpand.isEnabled = !loading
        btnIcebreaker.isEnabled = !loading
        btnRefreshBatch.isEnabled = !loading
    }

    private fun showMessage(msg: String) {
        tvPlaceholder.visibility = View.VISIBLE
        tvPlaceholder.text = msg
        tvContextBanner.text = msg.take(24)
    }
}
