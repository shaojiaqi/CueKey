package com.cuekey.keyboard.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.cuekey.keyboard.BuildConfig
import com.cuekey.keyboard.R
import com.cuekey.keyboard.capture.ScreenCaptureAccessibilityService
import com.cuekey.keyboard.core.AiApiClient
import com.cuekey.keyboard.core.KeyboardHeightCalculator
import com.cuekey.keyboard.core.ScenarioPackCodec
import com.cuekey.keyboard.databinding.ActivityMainBinding
import com.cuekey.keyboard.media.MediaPermissionState
import com.cuekey.keyboard.media.ScreenshotReader
import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.ReplyLanguage
import com.cuekey.keyboard.model.ScreenshotEngineMode
import com.cuekey.keyboard.model.SelfProfile
import com.cuekey.keyboard.model.ToneStyle
import com.cuekey.keyboard.storage.SecurePrefsRepository
import kotlinx.coroutines.launch
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: SecurePrefsRepository
    private val apiClient = AiApiClient()
    private var selectedReplyLanguage: ReplyLanguage = ReplyLanguage.AUTO
    private var selectedScreenshotEngine: ScreenshotEngineMode = ScreenshotEngineMode.OFFLINE_OCR_FIRST
    private var updatingHeightSeekBar = false

    private val mediaPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        refreshGuideStatus()
        val msg = when (ScreenshotReader.getPermissionState(this)) {
            MediaPermissionState.FULL -> "已获得全部相册读取权限，可使用「读最新截图」"
            MediaPermissionState.PARTIAL -> "检测到仅授予「部分照片」权限，新截屏将不可见！请在权限设置中改为「全部允许」"
            MediaPermissionState.NONE -> "未授予相册权限，截图识图暂不可用"
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshGuideStatus()
        val msg = if (granted) "已获得麦克风权限，可在键盘使用「语音改」" else "未授予麦克风权限，仍可使用文字「提要求改」"
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private val exportPackFileLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val packJson = ScenarioPackCodec.exportToJson(repository.getActiveScenarioPack())
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(packJson.toByteArray(Charsets.UTF_8))
            }
            Toast.makeText(this, "场景包 JSON 已导出到文件", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "导出失败：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private val importPackFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val raw = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
            importScenarioPackFromRawJson(raw)
        } catch (e: Exception) {
            Toast.makeText(this, "读取文件失败：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private val exportBackupFileLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val backupJson = repository.exportLocalBackupJson()
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(backupJson.toByteArray(Charsets.UTF_8))
            }
            binding.tvBackupStatus.text = "已导出无密钥本地备份到文件"
            Toast.makeText(this, "本地备份已导出（已剥离 API Key）", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "导出备份失败：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private val restoreBackupFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val raw = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
            restoreBackupFromRawJson(raw)
        } catch (e: Exception) {
            Toast.makeText(this, "读取备份失败：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val dp = resources.displayMetrics.density
        val baseTopPad = (14 * dp).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.appHeader.setPadding(
                binding.appHeader.paddingLeft,
                sysBars.top + baseTopPad,
                binding.appHeader.paddingRight,
                binding.appHeader.paddingBottom
            )
            binding.bottomNav.setPadding(0, 0, 0, sysBars.bottom)
            insets
        }

        repository = SecurePrefsRepository(applicationContext)

        setupNavigation()
        setupGuideTab()
        setupModelTab()
        setupPersonasTab()
        setupTonesTab()
        setupSandboxTab()

        // Support deep-link tab selection via intent extra (e.g. sandbox, self_profile)
        val initialTab = intent?.getStringExtra("tab")
        when (initialTab) {
            "models" -> binding.bottomNav.selectedItemId = R.id.nav_models
            "self_profile" -> {
                binding.bottomNav.selectedItemId = R.id.nav_personas
                showProfileSubTab(showSelf = true)
            }
            "personas" -> {
                binding.bottomNav.selectedItemId = R.id.nav_personas
                showProfileSubTab(showSelf = false)
                intent?.getStringExtra("prefill_persona_name")?.takeIf { it.isNotBlank() }?.let { prefill ->
                    binding.root.post { showPersonaDialog(null, prefillName = prefill) }
                }
            }
            "tones" -> binding.bottomNav.selectedItemId = R.id.nav_tones
            "sandbox" -> binding.bottomNav.selectedItemId = R.id.nav_sandbox
            else -> binding.bottomNav.selectedItemId = R.id.nav_guide
        }
        if (BuildConfig.DEBUG) {
            intent?.getStringExtra("sandbox_text")?.let { text ->
                binding.etSandboxInput.setText(text)
                binding.etSandboxInput.setSelection(text.length)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshGuideStatus()
        loadKeyboardHeightControls()
        loadModelForm()
        loadSelfProfileForm()
        renderPersonasList()
        renderTonesList()
    }

    private fun setupNavigation() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            binding.pageGuide.visibility = if (item.itemId == R.id.nav_guide) View.VISIBLE else View.GONE
            binding.pageModels.visibility = if (item.itemId == R.id.nav_models) View.VISIBLE else View.GONE
            binding.pagePersonas.visibility = if (item.itemId == R.id.nav_personas) View.VISIBLE else View.GONE
            binding.pageTones.visibility = if (item.itemId == R.id.nav_tones) View.VISIBLE else View.GONE
            binding.pageSandbox.visibility = if (item.itemId == R.id.nav_sandbox) View.VISIBLE else View.GONE
            if (item.itemId == R.id.nav_guide) refreshGuideStatus()
            if (item.itemId == R.id.nav_models) loadModelForm()
            true
        }
    }

    private fun setupGuideTab() {
        binding.btnEnableIme.setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        binding.btnSwitchIme.setOnClickListener {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }
        binding.btnRequestMediaPerm.setOnClickListener {
            when (ScreenshotReader.getPermissionState(this)) {
                MediaPermissionState.PARTIAL -> {
                    Toast.makeText(
                        this,
                        "当前为「部分照片」授权，请在系统权限页选择「全部允许」以读取新截屏",
                        Toast.LENGTH_LONG
                    ).show()
                    val intent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null)
                    )
                    startActivity(intent)
                }
                else -> mediaPermissionLauncher.launch(ScreenshotReader.requiredPermission())
            }
        }
        binding.btnRequestMicPerm.setOnClickListener {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
        binding.btnOpenAccessibilitySettings.setOnClickListener {
            Toast.makeText(
                this,
                "请在无障碍列表中找到「CueKey 分寸键盘 · 一键内存截屏」开启",
                Toast.LENGTH_LONG
            ).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        binding.btnGoSandbox.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_sandbox
            binding.etSandboxInput.requestFocus()
        }
        setupKeyboardHeightControls()
        binding.btnExportFullBackup.setOnClickListener { showExportBackupDialog() }
        binding.btnRestoreFullBackup.setOnClickListener { showRestoreBackupDialog() }
    }

    private fun setupKeyboardHeightControls() {
        binding.btnHeightCompact.setOnClickListener {
            applyAndSaveKeyboardHeight(AiConfig.COMPACT_KEYBOARD_HEIGHT_PERCENT)
        }
        binding.btnHeightStandard.setOnClickListener {
            applyAndSaveKeyboardHeight(AiConfig.DEFAULT_KEYBOARD_HEIGHT_PERCENT)
        }
        binding.btnHeightSpacious.setOnClickListener {
            applyAndSaveKeyboardHeight(AiConfig.SPACIOUS_KEYBOARD_HEIGHT_PERCENT)
        }
        binding.seekBarKeyboardHeight.max =
            AiConfig.MAX_KEYBOARD_HEIGHT_PERCENT - AiConfig.MIN_KEYBOARD_HEIGHT_PERCENT
        binding.seekBarKeyboardHeight.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (updatingHeightSeekBar || !fromUser) return
                val percent = AiConfig.MIN_KEYBOARD_HEIGHT_PERCENT + progress
                applyAndSaveKeyboardHeight(percent)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        loadKeyboardHeightControls()
    }

    private fun loadKeyboardHeightControls() {
        val percent = repository.getConfig().normalizedKeyboardHeightPercent()
        renderKeyboardHeightUi(percent)
    }

    private fun applyAndSaveKeyboardHeight(percent: Int) {
        val saved = repository.setKeyboardHeightPercent(percent).normalizedKeyboardHeightPercent()
        renderKeyboardHeightUi(saved)
    }

    private fun renderKeyboardHeightUi(percent: Int) {
        val clamped = AiConfig.clampKeyboardHeightPercent(percent)
        val label = KeyboardHeightCalculator.presetLabel(clamped)
        binding.tvKeyboardHeightValue.text = "$clamped% · $label"

        updatingHeightSeekBar = true
        binding.seekBarKeyboardHeight.progress = clamped - AiConfig.MIN_KEYBOARD_HEIGHT_PERCENT
        updatingHeightSeekBar = false

        val presets = listOf(
            AiConfig.COMPACT_KEYBOARD_HEIGHT_PERCENT to binding.btnHeightCompact,
            AiConfig.DEFAULT_KEYBOARD_HEIGHT_PERCENT to binding.btnHeightStandard,
            AiConfig.SPACIOUS_KEYBOARD_HEIGHT_PERCENT to binding.btnHeightSpacious
        )
        for ((presetPercent, view) in presets) {
            if (clamped == presetPercent) {
                view.setBackgroundResource(R.drawable.bg_chip_selected)
                view.setTextColor(ContextCompat.getColor(this, R.color.text_on_dark))
            } else {
                view.setBackgroundResource(R.drawable.bg_chip_default)
                view.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            }
        }
    }

    private fun showExportBackupDialog() {
        AlertDialog.Builder(this)
            .setTitle("导出全部本地数据（不含 API Key）")
            .setItems(arrayOf("复制备份 JSON 到剪贴板", "保存为 .json 文件")) { _, which ->
                if (which == 0) {
                    val backupJson = repository.exportLocalBackupJson()
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("cuekey_backup", backupJson))
                    binding.tvBackupStatus.text = "已复制全部配置与档案备份到剪贴板（不含 API Key）"
                    Toast.makeText(this, "已复制无密钥备份到剪贴板", Toast.LENGTH_SHORT).show()
                } else {
                    exportBackupFileLauncher.launch("cuekey-backup.json")
                }
            }
            .show()
    }

    private fun showRestoreBackupDialog() {
        AlertDialog.Builder(this)
            .setTitle("恢复本地数据备份")
            .setItems(arrayOf("从剪贴板恢复 JSON", "从 .json 文件恢复")) { _, which ->
                if (which == 0) {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val raw = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
                    restoreBackupFromRawJson(raw)
                } else {
                    restoreBackupFileLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                }
            }
            .show()
    }

    private fun restoreBackupFromRawJson(rawJson: String) {
        repository.restoreLocalBackupJson(rawJson)
            .onSuccess { bundle ->
                refreshGuideStatus()
                loadKeyboardHeightControls()
                loadModelForm()
                loadSelfProfileForm()
                renderPersonasList()
                renderTonesList()
                binding.tvBackupStatus.text =
                    "恢复成功：${bundle.scenarioPacks.size} 个场景包、${bundle.personas.size} 个对象档案（原有 API Key 未受影响）"
                Toast.makeText(this, "本地数据备份恢复成功", Toast.LENGTH_SHORT).show()
            }
            .onFailure { err ->
                Toast.makeText(this, err.message ?: "恢复失败", Toast.LENGTH_LONG).show()
            }
    }

    private fun refreshGuideStatus() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val imeEnabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val currentDefaultIme = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
        val imeSelected = currentDefaultIme.startsWith("$packageName/")
        val hasKey = repository.hasApiKey()
        val mediaState = ScreenshotReader.getPermissionState(this)

        setStatusText(
            binding.tvStatusImeEnabled,
            "• 系统输入法：${if (imeEnabled) "已启用" else "未启用（点击下方第 1 步开启）"}",
            imeEnabled
        )
        setStatusText(
            binding.tvStatusImeSelected,
            "• 当前默认键盘：${if (imeSelected) "已切换为 CueKey 分寸键盘" else "未切换（点击下方第 2 步切换）"}",
            imeSelected
        )
        setStatusText(
            binding.tvStatusApiKey,
            "• API Key：${if (hasKey) "已通过 Android Keystore 加密保存" else "未配置（请到「模型」页填写）"}",
            hasKey
        )
        val mediaStatusText = when (mediaState) {
            MediaPermissionState.FULL -> "• 相册读取权限：已全部允许（可自动读取每次新截屏）"
            MediaPermissionState.PARTIAL -> "• 相册读取权限：仅允许部分照片（新截屏无法被看到！请点下方第 3 步改为「全部允许」）"
            MediaPermissionState.NONE -> "• 相册读取权限：未授权（点击第 3 步并选择「全部允许」）"
        }
        setStatusText(
            binding.tvStatusMediaPerm,
            mediaStatusText,
            mediaState == MediaPermissionState.FULL
        )
        val selfProfile = repository.getSelfProfile()
        val selfDesc = buildString {
            append(if (selfProfile.strictNoFabrication) "防捏造硬约束已开启" else "防捏造硬约束已关闭")
            append(if (selfProfile.hasFacts()) " · 已填写个人事实" else " · 暂未填写事实（可正常使用）")
        }
        setStatusText(
            binding.tvStatusSelfProfile,
            "• 我的档案：$selfDesc",
            selfProfile.strictNoFabrication
        )
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        setStatusText(
            binding.tvStatusMicPerm,
            "• 麦克风权限：${if (hasMic) "已授权（可使用语音提要求）" else "未授权（按需授予）"}",
            hasMic
        )
        val hasAccessibilityCapture = ScreenCaptureAccessibilityService.isEnabledInSystemSettings(this)
        setStatusText(
            binding.tvStatusAccessibility,
            "• 一键截屏无障碍服务：${if (hasAccessibilityCapture) "已开启（点「一键截屏」自动收键盘→内存截屏→弹回研判）" else "未开启（可选，开启后免手动截屏、不写相册）"}",
            hasAccessibilityCapture
        )
    }

    private fun setStatusText(view: TextView, text: String, ok: Boolean) {
        view.text = text
        val colorRes = if (ok) R.color.status_ok else R.color.status_warn
        view.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    private fun setupModelTab() {
        binding.btnPresetSiliconFlow.setOnClickListener {
            binding.etBaseUrl.setText(AiConfig.DEFAULT_SILICONFLOW_BASE_URL)
            binding.etTextModel.setText(AiConfig.DEFAULT_TEXT_MODEL)
            binding.etFallbackTextModel.setText(AiConfig.DEFAULT_FALLBACK_TEXT_MODEL)
            binding.etVisionModel.setText(AiConfig.DEFAULT_VISION_MODEL)
            binding.etAsrModel.setText(AiConfig.DEFAULT_ASR_MODEL)
            updateAsrPresetButtons(AiConfig.DEFAULT_ASR_MODEL)
            binding.switchDisableThinking.isChecked = true
            Toast.makeText(this, "已填入硅基流动主备模型与语音识别预设", Toast.LENGTH_SHORT).show()
        }

        binding.btnPresetCustomOpenAi.setOnClickListener {
            binding.etBaseUrl.setText("https://api.openai.com/v1")
            binding.etTextModel.setText("gpt-4o-mini")
            binding.etVisionModel.setText("gpt-4o-mini")
            binding.switchDisableThinking.isChecked = false
            Toast.makeText(this, "已切换 OpenAI 兼容模板", Toast.LENGTH_SHORT).show()
        }

        binding.btnLangAuto.setOnClickListener { updateReplyLanguageButtons(ReplyLanguage.AUTO) }
        binding.btnLangZh.setOnClickListener { updateReplyLanguageButtons(ReplyLanguage.ZH) }
        binding.btnLangEn.setOnClickListener { updateReplyLanguageButtons(ReplyLanguage.EN) }
        binding.btnEngineOfflineOcr.setOnClickListener {
            updateScreenshotEngineButtons(ScreenshotEngineMode.OFFLINE_OCR_FIRST)
        }
        binding.btnEngineCloudVl.setOnClickListener {
            updateScreenshotEngineButtons(ScreenshotEngineMode.ALWAYS_CLOUD_VL)
        }
        binding.btnAsrSenseVoice.setOnClickListener {
            binding.etAsrModel.setText(AiConfig.DEFAULT_ASR_MODEL)
            updateAsrPresetButtons(AiConfig.DEFAULT_ASR_MODEL)
        }
        binding.btnAsrQwen3.setOnClickListener {
            binding.etAsrModel.setText(AiConfig.ALT_ASR_MODEL_QWEN3)
            updateAsrPresetButtons(AiConfig.ALT_ASR_MODEL_QWEN3)
        }

        binding.btnSaveModelConfig.setOnClickListener {
            saveModelForm()
            Toast.makeText(this, "模型与加密密钥配置已保存", Toast.LENGTH_SHORT).show()
        }

        binding.btnTestConnection.setOnClickListener {
            val (config, apiKey) = saveModelForm()
            if (apiKey.isBlank()) {
                binding.tvConnectionResult.text = "请先填写 API Key 再测试连接。"
                binding.tvConnectionResult.setTextColor(ContextCompat.getColor(this, R.color.status_err))
                return@setOnClickListener
            }
            binding.btnTestConnection.isEnabled = false
            binding.tvConnectionResult.text = "正在测试连接 ${config.textModel} …"
            binding.tvConnectionResult.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))

            lifecycleScope.launch {
                val result = apiClient.testConnection(config, apiKey)
                binding.btnTestConnection.isEnabled = true
                binding.tvConnectionResult.text = result.message
                val color = if (result.success) R.color.status_ok else R.color.status_err
                binding.tvConnectionResult.setTextColor(ContextCompat.getColor(this@MainActivity, color))
            }
        }
    }

    private fun loadModelForm() {
        val config = repository.getConfig()
        binding.etBaseUrl.setText(config.baseUrl)
        binding.etTextModel.setText(config.textModel)
        binding.etFallbackTextModel.setText(config.fallbackTextModel)
        binding.etVisionModel.setText(config.visionModel)
        val asr = config.asrModel.ifBlank { AiConfig.DEFAULT_ASR_MODEL }
        binding.etAsrModel.setText(asr)
        updateAsrPresetButtons(asr)
        binding.switchVoiceCleanFillers.isChecked = config.voiceAutoCleanFillers
        binding.switchDisableThinking.isChecked = config.disableThinking
        updateReplyLanguageButtons(config.replyLanguage)
        updateScreenshotEngineButtons(config.screenshotEngineMode)

        // Security: never populate plaintext secret back into EditText
        binding.etApiKey.setText("")
        val hasKey = repository.hasApiKey()
        binding.etApiKey.hint = if (hasKey) "已加密保存（留空保持不变）" else "请输入硅基流动或兼容 API Key"
        binding.tvKeyStatusHint.text = if (hasKey) {
            "密钥状态：已使用 EncryptedSharedPreferences 安全保存"
        } else {
            "密钥状态：未配置"
        }

        binding.switchEnableJev.isChecked = config.enableJevTrackB
        binding.etJevBaseUrl.setText(config.jevBaseUrl)
        binding.etJevModel.setText(config.jevModel)
        binding.etJevApiKey.setText("")
        val hasJevKey = repository.getJevApiKey().isNotBlank()
        binding.etJevApiKey.hint = if (hasJevKey) "Jev Key 已加密保存（留空不变）" else "Jev API Key（可选）"
    }

    private fun saveModelForm(): Pair<AiConfig, String> {
        val existingHeight = repository.getConfig().normalizedKeyboardHeightPercent()
        val config = AiConfig(
            baseUrl = binding.etBaseUrl.text.toString().trim()
                .ifEmpty { AiConfig.DEFAULT_SILICONFLOW_BASE_URL },
            textModel = binding.etTextModel.text.toString().trim()
                .ifEmpty { AiConfig.DEFAULT_TEXT_MODEL },
            fallbackTextModel = binding.etFallbackTextModel.text.toString().trim(),
            visionModel = binding.etVisionModel.text.toString().trim()
                .ifEmpty { AiConfig.DEFAULT_VISION_MODEL },
            asrModel = binding.etAsrModel.text.toString().trim()
                .ifEmpty { AiConfig.DEFAULT_ASR_MODEL },
            voiceAutoCleanFillers = binding.switchVoiceCleanFillers.isChecked,
            disableThinking = binding.switchDisableThinking.isChecked,
            enableJevTrackB = binding.switchEnableJev.isChecked,
            jevBaseUrl = binding.etJevBaseUrl.text.toString().trim(),
            jevModel = binding.etJevModel.text.toString().trim().ifEmpty { "systemone" },
            replyLanguage = selectedReplyLanguage,
            screenshotEngineMode = selectedScreenshotEngine,
            keyboardHeightPercent = existingHeight
        )
        repository.saveConfig(config)

        val newKey = binding.etApiKey.text.toString().trim()
        if (newKey.isNotEmpty()) {
            repository.setApiKey(newKey)
            binding.etApiKey.setText("")
        }

        val newJevKey = binding.etJevApiKey.text.toString().trim()
        if (newJevKey.isNotEmpty()) {
            repository.setJevApiKey(newJevKey)
            binding.etJevApiKey.setText("")
        }

        refreshGuideStatus()
        val hasKey = repository.hasApiKey()
        binding.tvKeyStatusHint.text = if (hasKey) {
            "密钥状态：已使用 EncryptedSharedPreferences 安全保存"
        } else {
            "密钥状态：未配置"
        }
        return config to repository.getApiKey()
    }

    private fun setupPersonasTab() {
        binding.btnSubTabSelfProfile.setOnClickListener {
            showProfileSubTab(showSelf = true)
        }
        binding.btnSubTabPersonas.setOnClickListener {
            showProfileSubTab(showSelf = false)
        }
        binding.btnSaveSelfProfile.setOnClickListener {
            saveSelfProfileForm()
            Toast.makeText(this, "我的档案已加密保存并实时生效", Toast.LENGTH_SHORT).show()
        }
        binding.btnClearSelfProfile.setOnClickListener {
            binding.etSelfFacts.setText("")
            binding.etSelfStyleTaboos.setText("")
            saveSelfProfileForm()
            Toast.makeText(this, "已清空个人事实内容", Toast.LENGTH_SHORT).show()
        }
        binding.switchStrictNoFabrication.setOnCheckedChangeListener { _, _ ->
            saveSelfProfileForm()
        }
        binding.btnAddPersona.setOnClickListener {
            showPersonaDialog(null)
        }
        showProfileSubTab(showSelf = true)
    }

    private fun showProfileSubTab(showSelf: Boolean) {
        binding.selfProfileSection.visibility = if (showSelf) View.VISIBLE else View.GONE
        binding.targetPersonasSection.visibility = if (showSelf) View.GONE else View.VISIBLE

        if (showSelf) {
            binding.btnSubTabSelfProfile.setBackgroundResource(R.drawable.bg_chip_selected)
            binding.btnSubTabSelfProfile.setTextColor(ContextCompat.getColor(this, R.color.text_on_dark))
            binding.btnSubTabPersonas.setBackgroundResource(R.drawable.bg_chip_default)
            binding.btnSubTabPersonas.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        } else {
            binding.btnSubTabSelfProfile.setBackgroundResource(R.drawable.bg_chip_default)
            binding.btnSubTabSelfProfile.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            binding.btnSubTabPersonas.setBackgroundResource(R.drawable.bg_chip_selected)
            binding.btnSubTabPersonas.setTextColor(ContextCompat.getColor(this, R.color.text_on_dark))
        }
    }

    private fun loadSelfProfileForm() {
        val profile = repository.getSelfProfile()
        binding.etSelfFacts.setText(profile.facts)
        binding.etSelfStyleTaboos.setText(profile.styleAndTaboos)
        binding.switchStrictNoFabrication.setOnCheckedChangeListener(null)
        binding.switchStrictNoFabrication.isChecked = profile.strictNoFabrication
        binding.switchStrictNoFabrication.setOnCheckedChangeListener { _, _ ->
            saveSelfProfileForm()
        }
        updateSelfProfileStatus(profile)
    }

    private fun saveSelfProfileForm() {
        val profile = SelfProfile(
            facts = binding.etSelfFacts.text.toString().trim(),
            styleAndTaboos = binding.etSelfStyleTaboos.text.toString().trim(),
            strictNoFabrication = binding.switchStrictNoFabrication.isChecked
        )
        repository.saveSelfProfile(profile)
        updateSelfProfileStatus(profile)
        refreshGuideStatus()
    }

    private fun updateSelfProfileStatus(profile: SelfProfile) {
        val guardText = if (profile.strictNoFabrication) "防捏造硬约束已开启" else "防捏造硬约束已关闭"
        val factsText = if (profile.hasFacts()) "已记录个人事实" else "个人事实留空"
        binding.tvSelfProfileStatus.text = "已本地加密保存并实时生效 · $guardText · $factsText"
        val color = if (profile.strictNoFabrication) R.color.status_ok else R.color.status_warn
        binding.tvSelfProfileStatus.setTextColor(ContextCompat.getColor(this, color))
    }

    private fun renderPersonasList() {
        val container = binding.personasListContainer
        container.removeAllViews()
        val personas = repository.getPersonas()
        val activeId = repository.getActivePersonaId()
        val dp = resources.displayMetrics.density

        for (persona in personas) {
            val isActive = persona.id == activeId
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_card)
                setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (10 * dp).toInt() }
            }

            val title = TextView(this).apply {
                text = if (isActive) "${persona.name}  [当前使用]" else persona.name
                textSize = 15f
                setTextColor(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (isActive) R.color.accent_primary else R.color.text_primary
                    )
                )
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val details = TextView(this).apply {
                text = "关系阶段：${persona.relationshipStage}\n偏好/雷区：${persona.preferencesAndTaboos}\n我的定位：${persona.myPositioning}"
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                setPadding(0, (6 * dp).toInt(), 0, (8 * dp).toInt())
            }

            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val btnUse = makeActionLink(if (isActive) "已选中" else "设为当前") {
                repository.setActivePersonaId(persona.id)
                renderPersonasList()
            }
            val btnEdit = makeActionLink("编辑") {
                showPersonaDialog(persona)
            }
            val btnDelete = makeActionLink("删除") {
                if (personas.size <= 1) {
                    Toast.makeText(this, "至少保留一个对象档案", Toast.LENGTH_SHORT).show()
                } else {
                    repository.savePersonas(personas.filterNot { it.id == persona.id })
                    renderPersonasList()
                }
            }
            actions.addView(btnUse)
            actions.addView(btnEdit)
            actions.addView(btnDelete)

            card.addView(title)
            card.addView(details)
            card.addView(actions)
            container.addView(card)
        }
    }

    private fun showPersonaDialog(existing: PersonaProfile?, prefillName: String? = null) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_persona_edit, null)
        val etName = dialogView.findViewById<EditText>(R.id.etPersonaName)
        val etStage = dialogView.findViewById<EditText>(R.id.etPersonaStage)
        val etTaboos = dialogView.findViewById<EditText>(R.id.etPersonaTaboos)
        val etPos = dialogView.findViewById<EditText>(R.id.etPersonaPositioning)

        if (existing != null) {
            etName.setText(existing.name)
            etStage.setText(existing.relationshipStage)
            etTaboos.setText(existing.preferencesAndTaboos)
            etPos.setText(existing.myPositioning)
        } else if (!prefillName.isNullOrBlank()) {
            etName.setText(prefillName)
        }

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "新增对象档案" else "编辑对象档案")
            .setView(dialogView)
            .setPositiveButton("保存") { _, _ ->
                val name = etName.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(this, "请填写昵称", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val updated = PersonaProfile(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    name = name,
                    relationshipStage = etStage.text.toString().trim().ifEmpty { "普通朋友" },
                    preferencesAndTaboos = etTaboos.text.toString().trim().ifEmpty { "无特殊雷区" },
                    myPositioning = etPos.text.toString().trim().ifEmpty { "真诚自然" }
                )
                val list = repository.getPersonas().toMutableList()
                val idx = list.indexOfFirst { it.id == updated.id }
                if (idx >= 0) list[idx] = updated else list.add(updated)
                repository.savePersonas(list)
                repository.setActivePersonaId(updated.id)
                renderPersonasList()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun updateAsrPresetButtons(model: String) {
        val clean = model.trim()
        val pairs = listOf(
            AiConfig.DEFAULT_ASR_MODEL to binding.btnAsrSenseVoice,
            AiConfig.ALT_ASR_MODEL_QWEN3 to binding.btnAsrQwen3
        )
        for ((presetModel, view) in pairs) {
            if (clean.equals(presetModel, ignoreCase = true)) {
                view.setBackgroundResource(R.drawable.bg_chip_selected)
                view.setTextColor(ContextCompat.getColor(this, R.color.text_on_dark))
            } else {
                view.setBackgroundResource(R.drawable.bg_chip_default)
                view.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            }
        }
    }

    private fun updateScreenshotEngineButtons(mode: ScreenshotEngineMode) {
        selectedScreenshotEngine = mode
        val pairs = listOf(
            ScreenshotEngineMode.OFFLINE_OCR_FIRST to binding.btnEngineOfflineOcr,
            ScreenshotEngineMode.ALWAYS_CLOUD_VL to binding.btnEngineCloudVl
        )
        for ((item, view) in pairs) {
            if (item == mode) {
                view.setBackgroundResource(R.drawable.bg_chip_selected)
                view.setTextColor(ContextCompat.getColor(this, R.color.text_on_dark))
            } else {
                view.setBackgroundResource(R.drawable.bg_chip_default)
                view.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            }
        }
    }

    private fun updateReplyLanguageButtons(lang: ReplyLanguage) {
        selectedReplyLanguage = lang
        val pairs = listOf(
            ReplyLanguage.AUTO to binding.btnLangAuto,
            ReplyLanguage.ZH to binding.btnLangZh,
            ReplyLanguage.EN to binding.btnLangEn
        )
        for ((item, view) in pairs) {
            if (item == lang) {
                view.setBackgroundResource(R.drawable.bg_chip_selected)
                view.setTextColor(ContextCompat.getColor(this, R.color.text_on_dark))
            } else {
                view.setBackgroundResource(R.drawable.bg_chip_default)
                view.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            }
        }
    }

    private fun setupTonesTab() {
        binding.btnResetTones.setOnClickListener {
            repository.resetTonesToDefaults()
            renderTonesList()
            Toast.makeText(this, "已恢复当前场景包默认策略", Toast.LENGTH_SHORT).show()
        }
        binding.btnClonePack.setOnClickListener { showClonePackDialog() }
        binding.btnEditPackFaq.setOnClickListener { showEditPackFaqDialog() }
        binding.btnExportPackJson.setOnClickListener { showExportPackDialog() }
        binding.btnImportPackJson.setOnClickListener { showImportPackDialog() }
    }

    private fun showClonePackDialog() {
        val active = repository.getActiveScenarioPack()
        val input = EditText(this).apply {
            setText("${active.name}（自定义）")
            setPadding(48, 32, 48, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("复制为自定义场景包")
            .setView(input)
            .setPositiveButton("创建") { _, _ ->
                val cloned = ScenarioPackCodec.cloneAsCustom(active, input.text.toString())
                repository.updateScenarioPack(cloned)
                repository.setActiveScenarioPackId(cloned.id)
                renderTonesList()
                Toast.makeText(this, "已创建「${cloned.name}」", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showEditPackFaqDialog() {
        val active = repository.getActiveScenarioPack()
        val input = EditText(this).apply {
            hint = "每行一条本地专业知识/FAQ 片段，研判与起草时按关键词自动匹配注入"
            setText(active.knowledgeSnippets.joinToString("\n"))
            minLines = 5
            setPadding(48, 32, 48, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("编辑「${active.name}」本地 FAQ 片段")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val snippets = input.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
                repository.updateScenarioPack(active.copy(knowledgeSnippets = snippets))
                renderTonesList()
                Toast.makeText(this, "已保存 ${snippets.size} 条 FAQ 知识片段", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showExportPackDialog() {
        val active = repository.getActiveScenarioPack()
        AlertDialog.Builder(this)
            .setTitle("导出场景包「${active.name}」")
            .setItems(arrayOf("复制 JSON 到剪贴板", "保存为 .json 文件")) { _, which ->
                if (which == 0) {
                    val json = ScenarioPackCodec.exportToJson(active)
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("scenario_pack_json", json))
                    Toast.makeText(this, "已复制场景包 JSON 到剪贴板", Toast.LENGTH_SHORT).show()
                } else {
                    exportPackFileLauncher.launch("scenario_${active.id}.json")
                }
            }
            .show()
    }

    private fun showImportPackDialog() {
        AlertDialog.Builder(this)
            .setTitle("导入 ScenarioPack JSON")
            .setItems(arrayOf("从剪贴板导入 JSON", "从本地 .json 文件导入")) { _, which ->
                if (which == 0) {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val raw = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
                    importScenarioPackFromRawJson(raw)
                } else {
                    importPackFileLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                }
            }
            .show()
    }

    private fun importScenarioPackFromRawJson(rawJson: String) {
        val existingIds = repository.getScenarioPacks().map { it.id }.toSet()
        val result = ScenarioPackCodec.importFromJson(rawJson, existingIds)
        result.onSuccess { imported ->
            repository.updateScenarioPack(imported)
            repository.setActiveScenarioPackId(imported.id)
            renderTonesList()
            Toast.makeText(this, "成功导入场景包：${imported.shortTitle()}", Toast.LENGTH_SHORT).show()
        }.onFailure { err ->
            Toast.makeText(this, err.message ?: "导入失败", Toast.LENGTH_LONG).show()
        }
    }

    private fun renderTonesList() {
        val dp = resources.displayMetrics.density
        val packs = repository.getScenarioPacks()
        val activePack = repository.getActiveScenarioPack()

        // ScenarioPack selector bar
        val selector = binding.scenarioPackSelectorContainer
        selector.removeAllViews()
        for (pack in packs) {
            val isActive = pack.id == activePack.id
            val chip = TextView(this).apply {
                text = pack.shortTitle()
                textSize = 13f
                setPadding((12 * dp).toInt(), (7 * dp).toInt(), (12 * dp).toInt(), (7 * dp).toInt())
                if (isActive) {
                    setBackgroundResource(R.drawable.bg_chip_selected)
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_on_dark))
                } else {
                    setBackgroundResource(R.drawable.bg_chip_default)
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (8 * dp).toInt() }
                setOnClickListener {
                    repository.setActiveScenarioPackId(pack.id)
                    renderTonesList()
                }
            }
            selector.addView(chip)
        }

        binding.tvPackSummaryTitle.text = activePack.shortTitle()
        val guardText = if (activePack.guardrails.isNotEmpty()) {
            "\n红线：" + activePack.guardrails.joinToString("；")
        } else {
            ""
        }
        val refinesText = "\n微调：" + activePack.quickRefines.joinToString(" / ") { it.label }
        val faqText = if (activePack.knowledgeSnippets.isNotEmpty()) {
            "\n本地知识库：${activePack.knowledgeSnippets.size} 条 FAQ 片段"
        } else {
            ""
        }
        binding.tvPackSummaryMeta.text =
            "${activePack.description}\n研判风险维度：${activePack.judgeSchema.riskLabel}$refinesText$faqText$guardText"

        val container = binding.tonesListContainer
        container.removeAllViews()
        val tones = activePack.tones

        for (tone in tones) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_card)
                setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * dp).toInt() }
                setOnClickListener { showToneDialog(tone) }
            }

            val title = TextView(this).apply {
                text = "${tone.name}  (点击编辑)"
                textSize = 14.5f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val desc = TextView(this).apply {
                text = tone.guidance
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                setPadding(0, (5 * dp).toInt(), 0, 0)
            }
            card.addView(title)
            card.addView(desc)
            container.addView(card)
        }
    }

    private fun showToneDialog(tone: ToneStyle) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_tone_edit, null)
        val etName = dialogView.findViewById<EditText>(R.id.etToneName)
        val etGuidance = dialogView.findViewById<EditText>(R.id.etToneGuidance)
        etName.setText(tone.name)
        etGuidance.setText(tone.guidance)

        AlertDialog.Builder(this)
            .setTitle("编辑策略风格")
            .setView(dialogView)
            .setPositiveButton("保存") { _, _ ->
                val newName = etName.text.toString().trim().ifEmpty { tone.name }
                val newGuidance = etGuidance.text.toString().trim().ifEmpty { tone.guidance }
                val updated = repository.getTones().map {
                    if (it.id == tone.id) it.copy(name = newName, guidance = newGuidance) else it
                }
                repository.saveTones(updated)
                renderTonesList()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun setupSandboxTab() {
        binding.btnCopySample1.setOnClickListener {
            val sample = "算了，你最近好像也挺忙的，这周本来还想问你要不要去看那家新开的展"
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("chat_msg", sample))
            binding.tvSandboxHint.text = "已复制示例消息到剪贴板，请点击输入框后在键盘点「读剪贴板」。"
            Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
        }

        binding.btnFillBadDraft.setOnClickListener {
            binding.etSandboxInput.setText("你别多想了，我就是工作太忙没看手机，你想看展自己先去吧，我下周有空再说")
            binding.etSandboxInput.setSelection(binding.etSandboxInput.text.length)
            binding.etSandboxInput.requestFocus()
            binding.tvSandboxHint.text = "已填入直白草稿，请在键盘点击「体检草稿」查看雷区提示与润色建议。"
        }
    }

    private fun makeActionLink(label: String, onClick: () -> Unit): TextView {
        val dp = resources.displayMetrics.density
        return TextView(this).apply {
            text = label
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_primary))
            setBackgroundResource(R.drawable.bg_pill_action)
            setPadding((12 * dp).toInt(), (5 * dp).toInt(), (12 * dp).toInt(), (5 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (8 * dp).toInt() }
            setOnClickListener { onClick() }
        }
    }
}
