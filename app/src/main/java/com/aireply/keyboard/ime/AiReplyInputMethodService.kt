package com.aireply.keyboard.ime

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.aireply.keyboard.R
import com.aireply.keyboard.core.AiApiClient
import com.aireply.keyboard.core.ClipboardContextBuffer
import com.aireply.keyboard.core.JudgeCache
import com.aireply.keyboard.core.JudgeDraftPipeline
import com.aireply.keyboard.media.ScreenshotReader
import com.aireply.keyboard.model.AssistMode
import com.aireply.keyboard.model.JudgeResult
import com.aireply.keyboard.model.PipelineResponse
import com.aireply.keyboard.model.ReplyCandidate
import com.aireply.keyboard.model.ToneStyle
import com.aireply.keyboard.storage.SecurePrefsRepository
import com.aireply.keyboard.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dedicated AI Judge-First Reply Keyboard (InputMethodService).
 * - Zero Accessibility permission, zero Screen Capture permission, zero per-app adaptation.
 * - Never auto-sends: tapping any candidate strictly inserts via InputConnection.commitText.
 */
class AiReplyInputMethodService : InputMethodService() {

    private lateinit var repository: SecurePrefsRepository
    private val judgeCache = JudgeCache()
    private val pipeline by lazy { JudgeDraftPipeline(AiApiClient(), judgeCache) }
    private val clipboardBuffer = ClipboardContextBuffer(maxTurns = 5)

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeJob: Job? = null

    // View refs
    private var rootView: View? = null
    private lateinit var btnPersona: TextView
    private lateinit var tvContextBanner: TextView
    private lateinit var btnClearHistory: TextView
    private lateinit var btnSwitchKeyboard: TextView
    private lateinit var btnReadClipboard: TextView
    private lateinit var btnReadScreenshot: TextView
    private lateinit var btnCheckDraft: TextView
    private lateinit var btnIcebreaker: TextView
    private lateinit var toneChipsContainer: LinearLayout
    private lateinit var loadingContainer: LinearLayout
    private lateinit var tvLoadingStatus: TextView
    private lateinit var tvPlaceholder: TextView
    private lateinit var judgeCard: LinearLayout
    private lateinit var tvJudgeIntent: TextView
    private lateinit var tvJudgeRisk: TextView
    private lateinit var tvJudgePacing: TextView
    private lateinit var tvJudgeMeta: TextView
    private lateinit var tvJudgeSubtext: TextView
    private lateinit var tvJudgeRiskReason: TextView
    private lateinit var candidatesContainer: LinearLayout
    private lateinit var btnRefreshBatch: TextView
    private lateinit var btnClearInput: TextView
    private lateinit var btnBackspace: TextView
    private lateinit var btnOpenSettings: TextView

    // Session state for refresh ("换一批") & tone switching
    private var lastMode: AssistMode? = null
    private var lastContextText: String = ""
    private var lastJudge: JudgeResult? = null
    private var selectedToneName: String? = null
    private var lastCandidates: List<ReplyCandidate> = emptyList()
    private var lastVisionTranscript: String? = null

    override fun onCreate() {
        super.onCreate()
        repository = SecurePrefsRepository(applicationContext)
    }

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.ime_keyboard_view, null)
        rootView = view
        bindViews(view)
        setupClickListeners()
        refreshPersonaLabel()
        renderToneChips()
        updateHistoryBadge()
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (rootView != null) {
            refreshPersonaLabel()
            renderToneChips()
        }
    }

    /**
     * Always show the AI assistant panel even if a physical/Bluetooth keyboard is attached,
     * and never enter fullscreen extract mode so the chat conversation stays visible above.
     */
    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return true
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onDestroy() {
        activeJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun bindViews(view: View) {
        btnPersona = view.findViewById(R.id.btnPersona)
        tvContextBanner = view.findViewById(R.id.tvContextBanner)
        btnClearHistory = view.findViewById(R.id.btnClearHistory)
        btnSwitchKeyboard = view.findViewById(R.id.btnSwitchKeyboard)
        btnReadClipboard = view.findViewById(R.id.btnReadClipboard)
        btnReadScreenshot = view.findViewById(R.id.btnReadScreenshot)
        btnCheckDraft = view.findViewById(R.id.btnCheckDraft)
        btnIcebreaker = view.findViewById(R.id.btnIcebreaker)
        toneChipsContainer = view.findViewById(R.id.toneChipsContainer)
        loadingContainer = view.findViewById(R.id.loadingContainer)
        tvLoadingStatus = view.findViewById(R.id.tvLoadingStatus)
        tvPlaceholder = view.findViewById(R.id.tvPlaceholder)
        judgeCard = view.findViewById(R.id.judgeCard)
        tvJudgeIntent = view.findViewById(R.id.tvJudgeIntent)
        tvJudgeRisk = view.findViewById(R.id.tvJudgeRisk)
        tvJudgePacing = view.findViewById(R.id.tvJudgePacing)
        tvJudgeMeta = view.findViewById(R.id.tvJudgeMeta)
        tvJudgeSubtext = view.findViewById(R.id.tvJudgeSubtext)
        tvJudgeRiskReason = view.findViewById(R.id.tvJudgeRiskReason)
        candidatesContainer = view.findViewById(R.id.candidatesContainer)
        btnRefreshBatch = view.findViewById(R.id.btnRefreshBatch)
        btnClearInput = view.findViewById(R.id.btnClearInput)
        btnBackspace = view.findViewById(R.id.btnBackspace)
        btnOpenSettings = view.findViewById(R.id.btnOpenSettings)
    }

    private fun setupClickListeners() {
        btnPersona.setOnClickListener {
            val next = repository.cycleNextPersona()
            refreshPersonaLabel()
            tvContextBanner.text = "已切换档案：${next.name}（${next.relationshipStage}）"
        }

        btnClearHistory.setOnClickListener {
            clipboardBuffer.clear()
            updateHistoryBadge()
            tvContextBanner.text = "已清空多轮剪贴板记录"
        }

        btnSwitchKeyboard.setOnClickListener {
            switchToSystemKeyboard()
        }

        btnReadClipboard.setOnClickListener {
            handleReadClipboard()
        }

        btnReadScreenshot.setOnClickListener {
            handleReadScreenshot()
        }

        btnCheckDraft.setOnClickListener {
            handleCheckDraft()
        }

        btnIcebreaker.setOnClickListener {
            handleIcebreaker()
        }

        btnRefreshBatch.setOnClickListener {
            handleRefreshBatch()
        }

        btnClearInput.setOnClickListener {
            clearCurrentInputField()
            tvContextBanner.text = "已清空当前输入框"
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

        btnOpenSettings.setOnClickListener {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        }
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
            showMessage("剪贴板为空，请先长按复制对方消息后再点「读剪贴板」。")
            return
        }

        if (rawText.isNotEmpty()) {
            clipboardBuffer.append(rawText)
            updateHistoryBadge()
        }

        val combinedContext = clipboardBuffer.formatForPrompt()
        val count = clipboardBuffer.count()
        val preview = clipboardBuffer.latest().orEmpty().replace("\n", " ").take(24)
        tvContextBanner.text = "剪贴板(${count}条)：$preview"

        runPipelineTask(
            mode = AssistMode.CLIPBOARD_REPLY,
            contextText = combinedContext,
            preferredTone = null,
            avoidReplies = emptyList(),
            loadingLabel = "阶段 1/2：先研判对方意图、风险与节奏…"
        )
    }

    private fun handleCheckDraft() {
        val draft = readCurrentInputFieldText().trim()
        if (draft.isEmpty()) {
            showMessage("当前输入框为空，请先输入草稿再点「体检草稿」。")
            return
        }
        tvContextBanner.text = "草稿体检：${draft.replace("\n", " ").take(24)}"
        runPipelineTask(
            mode = AssistMode.DRAFT_CHECK,
            contextText = draft,
            preferredTone = null,
            avoidReplies = emptyList(),
            loadingLabel = "阶段 1/2：正在体检草稿雷区与语气风险…"
        )
    }

    private fun handleIcebreaker() {
        val persona = repository.getActivePersona()
        val recentHint = clipboardBuffer.latest()?.let { "最近聊过：$it" }
            ?: "暂无最近消息，请结合对象档案自然破冰。"
        tvContextBanner.text = "破冰续聊：${persona.name}"
        runPipelineTask(
            mode = AssistMode.ICEBREAKER,
            contextText = recentHint,
            preferredTone = selectedToneName,
            avoidReplies = emptyList(),
            loadingLabel = "阶段 1/2：正在结合档案研判低压力切入点…"
        )
    }

    private fun handleReadScreenshot() {
        val apiKey = repository.getApiKey()
        if (apiKey.isBlank()) {
            showMessage("请先点右下角「设置」配置硅基流动 API Key。")
            return
        }

        activeJob?.cancel()
        setLoading(true, "正在读取相册最新截图并用视觉模型解析…")

        activeJob = serviceScope.launch {
            try {
                val screenshot = withContext(Dispatchers.IO) {
                    ScreenshotReader.readLatestScreenshot(applicationContext)
                }
                tvContextBanner.text = "截图识图：${screenshot.displayName}"
                setLoading(true, "视觉模型解析聊天记录中（Qwen3-VL）…")

                val config = repository.getConfig()
                val persona = repository.getActivePersona()
                val selfProfile = repository.getSelfProfile()
                val tones = repository.getTones()
                val jevKey = repository.getJevApiKey()

                val response = pipeline.executeFromScreenshot(
                    base64Jpeg = screenshot.base64Jpeg,
                    persona = persona,
                    tones = tones,
                    config = config,
                    apiKey = apiKey,
                    jevApiKey = jevKey,
                    preferredToneName = null,
                    selfProfile = selfProfile
                )

                lastMode = response.mode
                lastContextText = response.visionTranscript ?: ""
                lastVisionTranscript = response.visionTranscript
                renderResponse(response)
            } catch (e: Exception) {
                showMessage(e.message ?: "截图研判失败，请稍后重试。")
            } finally {
                setLoading(false)
            }
        }
    }

    private fun handleRefreshBatch() {
        val mode = lastMode
        if (mode == null || lastContextText.isBlank()) {
            showMessage("请先点击「读剪贴板」「读最新截图」「体检草稿」或「破冰续聊」。")
            return
        }
        val avoid = lastCandidates.map { it.text }
        runPipelineTask(
            mode = mode,
            contextText = lastContextText,
            preferredTone = selectedToneName,
            avoidReplies = avoid,
            loadingLabel = "复用研判结果，正在换一批自然候选…",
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
                loadingLabel = "按「$toneName」重跑起草层（复用研判缓存）…",
                visionTranscript = lastVisionTranscript
            )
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
                val persona = repository.getActivePersona()
                val selfProfile = repository.getSelfProfile()
                val tones = repository.getTones()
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
                    selfProfile = selfProfile
                )

                lastMode = mode
                lastContextText = contextText
                lastVisionTranscript = visionTranscript
                renderResponse(response)
            } catch (e: Exception) {
                showMessage(e.message ?: "生成失败，请检查网络或模型配置。")
            } finally {
                setLoading(false)
            }
        }
    }

    private fun renderResponse(response: PipelineResponse) {
        lastJudge = response.judge
        selectedToneName = response.activeTone
        lastCandidates = response.candidates

        tvPlaceholder.visibility = View.GONE
        judgeCard.visibility = View.VISIBLE

        val judge = response.judge
        tvJudgeIntent.text = "${judge.intent} · ${(judge.confidence * 100).toInt()}%"
        tvJudgeRisk.text = "风险 ${judge.risk}/9 · ${judge.riskLevelLabel}"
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

        renderToneChips()
        renderCandidates(response.candidates, response.activeTone)
    }

    private fun renderToneChips() {
        toneChipsContainer.removeAllViews()
        val tones = repository.getTones()
        val recommended = lastJudge?.recommendedTones.orEmpty().toSet()
        val dp = resources.displayMetrics.density

        for (tone in tones) {
            val isSelected = tone.name == selectedToneName
            val isRecommended = tone.name in recommended

            val chip = TextView(this).apply {
                text = if (isRecommended) "★ ${tone.name}" else tone.name
                textSize = 12f
                setPadding((11 * dp).toInt(), (5 * dp).toInt(), (11 * dp).toInt(), (5 * dp).toInt())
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
                ).apply {
                    marginEnd = (6 * dp).toInt()
                }
                setOnClickListener {
                    handleToneSelected(tone.name)
                }
            }
            toneChipsContainer.addView(chip)
        }
    }

    private fun renderCandidates(candidates: List<ReplyCandidate>, activeTone: String) {
        candidatesContainer.removeAllViews()
        val inflater = LayoutInflater.from(this)
        for (candidate in candidates) {
            val itemView = inflater.inflate(R.layout.item_candidate_reply, candidatesContainer, false)
            val tvMeta = itemView.findViewById<TextView>(R.id.tvCandidateMeta)
            val tvText = itemView.findViewById<TextView>(R.id.tvCandidateText)

            val angleText = candidate.angle.ifBlank { activeTone }
            tvMeta.text = "$angleText · 适配 ${candidate.fitScore}%"
            tvText.text = candidate.text

            itemView.setOnClickListener {
                insertCandidateIntoInput(candidate.text)
            }
            candidatesContainer.addView(itemView)
        }
    }

    private fun insertCandidateIntoInput(text: String) {
        val ic = currentInputConnection ?: return
        // In Draft Check mode, replace the raw draft cleanly with the polished text
        if (lastMode == AssistMode.DRAFT_CHECK) {
            clearCurrentInputField()
        }
        // Strictly commitText only; NEVER auto-send (never dispatch KEYCODE_ENTER / performEditorAction)
        ic.commitText(text, 1)
        tvContextBanner.text = "已填入输入框（未发送）"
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

    private fun refreshPersonaLabel() {
        val active = repository.getActivePersona()
        btnPersona.text = "对象: ${active.name} ▾"
    }

    private fun updateHistoryBadge() {
        btnClearHistory.visibility = if (clipboardBuffer.count() > 0) View.VISIBLE else View.GONE
    }

    private fun setLoading(loading: Boolean, statusText: String = "") {
        loadingContainer.visibility = if (loading) View.VISIBLE else View.GONE
        if (statusText.isNotEmpty()) {
            tvLoadingStatus.text = statusText
        }
        btnReadClipboard.isEnabled = !loading
        btnReadScreenshot.isEnabled = !loading
        btnCheckDraft.isEnabled = !loading
        btnIcebreaker.isEnabled = !loading
        btnRefreshBatch.isEnabled = !loading
    }

    private fun showMessage(msg: String) {
        tvPlaceholder.visibility = View.VISIBLE
        tvPlaceholder.text = msg
        tvContextBanner.text = msg.take(28)
    }
}
