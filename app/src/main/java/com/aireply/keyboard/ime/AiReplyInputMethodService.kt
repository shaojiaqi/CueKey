package com.aireply.keyboard.ime

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.aireply.keyboard.R
import com.aireply.keyboard.core.AiApiClient
import com.aireply.keyboard.core.ClipboardContextBuffer
import com.aireply.keyboard.core.FactMemoryMerger
import com.aireply.keyboard.core.JudgeCache
import com.aireply.keyboard.core.JudgeDraftPipeline
import com.aireply.keyboard.media.ScreenshotReader
import com.aireply.keyboard.model.AssistMode
import com.aireply.keyboard.model.JudgeResult
import com.aireply.keyboard.model.PersonaProfile
import com.aireply.keyboard.model.PipelineResponse
import com.aireply.keyboard.model.QuickRefineAction
import com.aireply.keyboard.model.ReplyCandidate
import com.aireply.keyboard.storage.SecurePrefsRepository
import com.aireply.keyboard.ui.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dedicated ScenarioPack-driven AI Judge-First Reply Keyboard (InputMethodService).
 * - Zero Accessibility permission, zero Screen Capture permission, zero per-app injection.
 * - Staged rendering (Judge card appears immediately before Draft finishes) + cancellable job.
 * - Co-editing UX: keyword expansion, one-tap QuickRefines, voice requirement (SpeechRecognizer),
 *   plain-text step-by-step rewrite, 2-segment insertion, undo last commit, privacy screen clear.
 * - Never auto-sends: strictly uses InputConnection.commitText.
 */
class AiReplyInputMethodService : InputMethodService() {

    private lateinit var repository: SecurePrefsRepository
    private val judgeCache = JudgeCache()
    private val pipeline by lazy { JudgeDraftPipeline(AiApiClient(), judgeCache) }
    private val clipboardBuffer = ClipboardContextBuffer(maxTurns = 5)

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeJob: Job? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListeningVoice = false

    // View refs
    private var rootView: View? = null
    private lateinit var btnScenarioPack: TextView
    private lateinit var btnPersona: TextView
    private lateinit var tvContextBanner: TextView
    private lateinit var btnPrivacyClear: TextView
    private lateinit var btnReadClipboard: TextView
    private lateinit var btnReadScreenshot: TextView
    private lateinit var btnCheckDraft: TextView
    private lateinit var btnKeywordExpand: TextView
    private lateinit var btnIcebreaker: TextView
    private lateinit var toneChipsContainer: LinearLayout
    private lateinit var quickRefineContainer: LinearLayout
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
    private lateinit var btnRefreshBatch: TextView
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
    private var lastCommittedText: String = ""
    private var pendingRewriteBase: String? = null
    private var currentHostPackage: String = ""
    private var lastAutoSwitchedHostPackage: String = ""
    private val pendingFactSelections = LinkedHashMap<String, Boolean>()

    override fun onCreate() {
        super.onCreate()
        repository = SecurePrefsRepository(applicationContext)
    }

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.ime_keyboard_view, null)
        rootView = view
        bindViews(view)
        setupClickListeners()
        refreshHeaderAndChips()
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val pkg = info?.packageName.orEmpty()
        currentHostPackage = pkg
        if (pkg.isNotEmpty() && pkg != lastAutoSwitchedHostPackage) {
            lastAutoSwitchedHostPackage = pkg
            val resolved = repository.resolveScenarioPackForPackage(pkg)
            if (resolved != null && resolved.id != repository.getActiveScenarioPackId()) {
                repository.setActiveScenarioPackId(resolved.id)
                selectedToneName = null
                lastJudge = null
                if (rootView != null) {
                    tvContextBanner.text = "防串台：已按当前应用切换为 ${resolved.shortTitle()}"
                }
            }
        }
        if (rootView != null) {
            refreshHeaderAndChips()
        }
    }

    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return true
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onDestroy() {
        stopVoiceListening()
        speechRecognizer?.destroy()
        speechRecognizer = null
        activeJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun bindViews(view: View) {
        btnScenarioPack = view.findViewById(R.id.btnScenarioPack)
        btnPersona = view.findViewById(R.id.btnPersona)
        tvContextBanner = view.findViewById(R.id.tvContextBanner)
        btnPrivacyClear = view.findViewById(R.id.btnPrivacyClear)
        btnReadClipboard = view.findViewById(R.id.btnReadClipboard)
        btnReadScreenshot = view.findViewById(R.id.btnReadScreenshot)
        btnCheckDraft = view.findViewById(R.id.btnCheckDraft)
        btnKeywordExpand = view.findViewById(R.id.btnKeywordExpand)
        btnIcebreaker = view.findViewById(R.id.btnIcebreaker)
        toneChipsContainer = view.findViewById(R.id.toneChipsContainer)
        quickRefineContainer = view.findViewById(R.id.quickRefineContainer)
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
        btnRefreshBatch = view.findViewById(R.id.btnRefreshBatch)
        btnUndoCommit = view.findViewById(R.id.btnUndoCommit)
        btnBackspace = view.findViewById(R.id.btnBackspace)
        btnClearInput = view.findViewById(R.id.btnClearInput)
        btnSwitchKeyboard = view.findViewById(R.id.btnSwitchKeyboard)
        btnOpenSettings = view.findViewById(R.id.btnOpenSettings)
    }

    private fun setupClickListeners() {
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
            val next = repository.cycleNextPersona()
            refreshHeaderAndChips()
            tvContextBanner.text = "已切换对象：${next.name}"
        }

        btnPersona.setOnLongClickListener {
            repository.setActivePersonaId(PersonaProfile.GENERIC_ID)
            refreshHeaderAndChips()
            tvContextBanner.text = "防串台：已切回「通用（不绑对象）」"
            true
        }

        btnConfirmFacts.setOnClickListener {
            handleConfirmFacts()
        }

        btnDismissFacts.setOnClickListener {
            pendingFactSelections.clear()
            factConfirmCard.visibility = View.GONE
        }

        btnPrivacyClear.setOnClickListener {
            performPrivacyClear()
        }

        btnReadClipboard.setOnClickListener { handleReadClipboard() }
        btnReadScreenshot.setOnClickListener { handleReadScreenshot() }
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

        btnRefreshBatch.setOnClickListener { handleRefreshBatch() }

        btnUndoCommit.setOnClickListener {
            undoLastCommit()
        }

        btnClearInput.setOnClickListener {
            clearCurrentInputField()
            lastCommittedText = ""
            tvContextBanner.text = "已清空输入框"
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

    private fun performPrivacyClear() {
        activeJob?.cancel()
        stopVoiceListening()
        clipboardBuffer.clear()
        lastMode = null
        lastContextText = ""
        lastJudge = null
        lastCandidates = emptyList()
        lastVisionTranscript = null
        lastProcessedScreenshotKey = null
        selectedToneName = null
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
            loadingLabel = "阶段 1/2：正在体检草稿雷区与语气…"
        )
    }

    private fun handleKeywordExpand() {
        val keywords = readCurrentInputFieldText().trim()
        if (keywords.isEmpty()) {
            showMessage("请在输入框先打几个关键词（如「婉拒今晚，约周六」），再点「帮我写」。")
            return
        }
        tvContextBanner.text = "帮我写：${keywords.replace("\n", " ").take(18)}"
        runPipelineTask(
            mode = AssistMode.KEYWORD_EXPAND,
            contextText = keywords,
            preferredTone = selectedToneName,
            avoidReplies = emptyList(),
            loadingLabel = "阶段 1/2：先研判分寸，再把关键词扩写自然…"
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

    private fun handleReadScreenshot() {
        val apiKey = repository.getApiKey()
        if (apiKey.isBlank()) {
            showMessage("请先点右下角「设置」配置硅基流动 API Key。")
            return
        }

        val previousJob = activeJob
        previousJob?.cancel()
        panelScrollView.scrollTo(0, 0)
        setLoading(true, "正在读取相册最新截图…")

        val job = serviceScope.launch {
            try {
                val screenshot = withContext(Dispatchers.IO) {
                    ScreenshotReader.readLatestScreenshot(
                        context = applicationContext,
                        previousScreenshotKey = lastProcessedScreenshotKey
                    )
                }
                lastProcessedScreenshotKey = screenshot.uniqueKey
                val prefix = if (screenshot.isSameAsPrevious) "重读截图" else "新截图"
                tvContextBanner.text = "$prefix：${screenshot.displayName}"
                candidatesContainer.removeAllViews()
                setLoading(true, "视觉模型解析 $prefix（Qwen3-VL）…")

                val config = repository.getConfig()
                val pack = repository.getActiveScenarioPack()
                val persona = repository.getActivePersona()
                val selfProfile = repository.getSelfProfile()
                val tones = pack.tones
                val jevKey = repository.getJevApiKey()

                val response = pipeline.executeFromScreenshot(
                    base64Jpeg = screenshot.base64Jpeg,
                    persona = persona,
                    tones = tones,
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

                lastMode = response.mode
                lastContextText = response.visionTranscript ?: ""
                lastVisionTranscript = response.visionTranscript
                renderResponse(response)
                tvContextBanner.text = "$prefix：${screenshot.displayName}"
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
            showMessage("请先在输入框打一句白话要求（如「语气再柔和点，加上周末见」），再点「按要求改写」。")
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

    private fun toggleVoiceRefine() {
        if (isListeningVoice) {
            stopVoiceListening()
            tvContextBanner.text = "已停止语音输入"
            return
        }
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            showMessage("尚未授予麦克风权限，请点右下角「设置」→「引导」页授予麦克风权限后使用语音提要求。")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            showMessage("当前设备未启用系统语音识别服务，可使用候选旁的「提要求改」文字改写。")
            return
        }
        val baseReply = lastCandidates.firstOrNull()?.text
            ?: readCurrentInputFieldText().trim()
        if (baseReply.isBlank()) {
            showMessage("请先生成候选或在输入框写一句内容，再按「语音提要求」。")
            return
        }

        try {
            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
            }
            speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListeningVoice = true
                    tvContextBanner.text = "🎤 正在聆听要求…说完自动改写"
                    renderQuickRefineChips()
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    isListeningVoice = false
                    renderQuickRefineChips()
                }
                override fun onError(error: Int) {
                    isListeningVoice = false
                    renderQuickRefineChips()
                    tvContextBanner.text = "语音识别未识别到清晰内容，请重试"
                }
                override fun onResults(results: Bundle?) {
                    isListeningVoice = false
                    renderQuickRefineChips()
                    val spoken = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (spoken.isNotEmpty()) {
                        tvContextBanner.text = "语音要求：$spoken"
                        executeRefineTask(
                            baseReply = baseReply,
                            instruction = spoken,
                            label = "按语音要求「${spoken.take(12)}」改写中…",
                            splitIntoTwo = spoken.contains("两句") || spoken.contains("拆")
                        )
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
            renderQuickRefineChips()
            showMessage("语音识别启动失败，可使用「提要求改」文字微调。")
        }
    }

    private fun stopVoiceListening() {
        isListeningVoice = false
        try {
            speechRecognizer?.stopListening()
        } catch (_: Exception) {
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
            subtext = "基于当前基准回复执行定向微调",
            risk = 2,
            riskReason = "保持自然克制、不编造未写明事实",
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
        btnPersona.text = "${persona.name.take(6)} ▾"
        renderToneChips()
        renderQuickRefineChips()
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

        // Multi-clipboard append pill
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

        // Voice refine button
        val voiceBtn = TextView(this).apply {
            text = if (isListeningVoice) "● 聆听中" else "🎤 语音改"
            textSize = 11f
            setPadding((9 * dp).toInt(), (3 * dp).toInt(), (9 * dp).toInt(), (3 * dp).toInt())
            if (isListeningVoice) {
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
            setOnClickListener { toggleVoiceRefine() }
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
            // Fallback: delete last committed length if cursor moved slightly or trimmed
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
