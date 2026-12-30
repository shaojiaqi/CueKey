package com.cuekey.keyboard.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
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
import com.cuekey.keyboard.capture.AccessibilityCapturePolicy
import com.cuekey.keyboard.capture.AccessibilityCaptureStatus
import com.cuekey.keyboard.capture.ScreenCaptureAccessibilityService
import com.cuekey.keyboard.core.AiApiClient
import com.cuekey.keyboard.core.KeyboardHeightCalculator
import com.cuekey.keyboard.core.ObservabilityHub
import com.cuekey.keyboard.core.ObservabilityStore
import com.cuekey.keyboard.core.ScenarioPackCodec
import com.cuekey.keyboard.core.TelemetryEntryType
import com.cuekey.keyboard.core.TelemetryEvent
import com.cuekey.keyboard.databinding.ActivityMainBinding
import com.cuekey.keyboard.databinding.TabAppearanceBinding
import com.cuekey.keyboard.databinding.TabModelsBinding
import com.cuekey.keyboard.databinding.TabProfilesBinding
import com.cuekey.keyboard.media.MediaPermissionState
import com.cuekey.keyboard.media.ScreenshotReader
import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.AppLanguage
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.ColorPalette
import com.cuekey.keyboard.model.LocalAsrModelType
import com.cuekey.keyboard.model.OneTapCapturePreference
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.ReplyLanguage
import com.cuekey.keyboard.model.ScreenshotEngineMode
import com.cuekey.keyboard.model.SelfProfile
import com.cuekey.keyboard.model.ThemeMode
import com.cuekey.keyboard.model.ToneStyle
import com.cuekey.keyboard.model.VoiceEngineType
import com.cuekey.keyboard.storage.SecurePrefsRepository
import com.cuekey.keyboard.update.ApkUpdateDownloader
import com.cuekey.keyboard.update.GitHubReleaseUpdater
import com.cuekey.keyboard.update.ReleaseInfo
import com.cuekey.keyboard.update.UpdateCheckResult
import com.cuekey.keyboard.update.UpdateThrottle
import com.cuekey.keyboard.voice.LocalAsrModelManager
import com.cuekey.keyboard.voice.LocalModelDownloadUiBanner
import com.cuekey.keyboard.voice.LocalModelDownloadUiFormatter
import com.cuekey.keyboard.voice.LocalSenseVoiceRecognizer
import com.cuekey.keyboard.voice.ModelDownloadPhase
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.cuekey.keyboard.voice.PcmWavVoiceRecorder
import com.cuekey.keyboard.voice.SystemVoiceAvailability
import com.cuekey.keyboard.voice.SystemVoiceSupportStatus
import com.cuekey.keyboard.voice.VoiceRecordingResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private enum class ProfileSubTab { SELF, PERSONAS, PACKS }

    private lateinit var binding: ActivityMainBinding
    private var profilesBinding: TabProfilesBinding? = null
    private var modelsBinding: TabModelsBinding? = null
    private var appearanceBinding: TabAppearanceBinding? = null
    private var currentNavId: Int = R.id.nav_home
    private var showAllSetupSteps: Boolean = false
    private var advancedModelsExpanded: Boolean = false

    private lateinit var repository: SecurePrefsRepository
    private lateinit var observability: ObservabilityStore
    private val apiClient = AiApiClient()
    private val releaseUpdater = GitHubReleaseUpdater()
    private var selectedReplyLanguage: ReplyLanguage = ReplyLanguage.AUTO
    private var selectedScreenshotEngine: ScreenshotEngineMode = ScreenshotEngineMode.OFFLINE_OCR_FIRST
    private var selectedVoiceEngine: VoiceEngineType = VoiceEngineType.CLOUD_ASR
    private var selectedLocalAsrModel: LocalAsrModelType = LocalAsrModelType.SENSEVOICE_MULTI
    private var updatingHeightSeekBar = false
    private var currentProfileSubTab = ProfileSubTab.SELF
    private var discoveredUpdateRelease: ReleaseInfo? = null
    private var pendingInstallApkFile: File? = null
    private var activeDownloadJob: Job? = null
    private var localAsrDownloadJob: Job? = null
    private var downloadingLocalModelType: LocalAsrModelType? = null
    private val lastLocalModelErrors = mutableMapOf<LocalAsrModelType, String>()
    private var localVoiceTestJob: Job? = null
    private var pendingAccessibilitySetupReturn = false
    private var updatingAccessibilitySwitch = false

    private val unknownSourcesPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val apk = pendingInstallApkFile
        if (apk != null && apk.exists()) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()) {
                pendingInstallApkFile = null
                launchApkInstaller(apk)
            } else {
                Toast.makeText(this, getString(R.string.update_install_perm_needed), Toast.LENGTH_LONG).show()
            }
        }
    }

    private val mediaPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        refreshHomeStatus()
        val msg = when (ScreenshotReader.getPermissionState(this)) {
            MediaPermissionState.FULL -> "已获得全部相册读取权限，可使用「读截图」"
            MediaPermissionState.PARTIAL -> "检测到仅授予「部分照片」权限，新截屏将不可见！请在权限设置中改为「全部允许」"
            MediaPermissionState.NONE -> "未授予相册权限，相册读图暂不可用"
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshHomeStatus()
        val msg = if (granted) "已获得麦克风权限，可使用「按住说话 / 语音润色」" else "未授予麦克风权限"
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
            appearanceBinding?.tvBackupStatus?.text = "已导出无密钥本地备份到文件"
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
        repository = SecurePrefsRepository.getInstance(applicationContext)
        observability = ObservabilityHub.get(applicationContext)
        val initialConfig = repository.getConfig()
        ThemeAndLocaleHelper.applyActivityTheme(this, initialConfig)
        ThemeAndLocaleHelper.applyAppLanguage(initialConfig.appLanguage)

        super.onCreate(savedInstanceState)
        // Re-apply Material You overlay after AppCompat night-mode initialization so Dark Mode
        // never loses DynamicColors and always matches CueKey IME's exact palette.
        ThemeAndLocaleHelper.applyDynamicColorsOverlay(this, initialConfig)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val dp = resources.displayMetrics.density
        val baseTopPad = (14 * dp).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            binding.appHeader.setPadding(
                binding.appHeader.paddingLeft,
                sysBars.top + baseTopPad,
                binding.appHeader.paddingRight,
                binding.appHeader.paddingBottom
            )
            // Hide bottomNav while soft keyboard is open so the Live Sandbox has full breathing room
            binding.bottomNav.visibility = if (imeVisible) View.GONE else View.VISIBLE
            binding.bottomNav.setPadding(0, 0, 0, sysBars.bottom)
            insets
        }

        // Pre-warm Android Keystore + EncryptedSharedPreferences off Main Thread so cold start never stalls
        repository.warmupSecretsAsync {
            runOnUiThread {
                if (!isDestroyed && !isFinishing) {
                    refreshActiveTab()
                }
            }
        }

        setupNavigation()
        setupHomeTab()
        binding.homeUpdateBanner.setOnClickListener {
            discoveredUpdateRelease?.let { showUpdateAvailableDialog(it) }
        }

        // Clean stale cached update APKs and defer silent release check past cold-start first frame
        lifecycleScope.launch(Dispatchers.IO) {
            ApkUpdateDownloader.cleanupCachedApks(applicationContext)
        }
        binding.root.postDelayed({
            if (!isDestroyed && !isFinishing) {
                maybeRunSilentUpdateCheck()
            }
        }, 1500L)

        val initialTab = intent?.getStringExtra("tab")
        when (initialTab) {
            "models" -> binding.bottomNav.selectedItemId = R.id.nav_models
            "self_profile" -> {
                binding.bottomNav.selectedItemId = R.id.nav_profiles
                showProfileSubTab(ProfileSubTab.SELF)
            }
            "personas" -> {
                binding.bottomNav.selectedItemId = R.id.nav_profiles
                showProfileSubTab(ProfileSubTab.PERSONAS)
                intent?.getStringExtra("prefill_persona_name")?.takeIf { it.isNotBlank() }?.let { prefill ->
                    binding.root.post { showPersonaDialog(null, prefillName = prefill) }
                }
            }
            "tones", "packs" -> {
                binding.bottomNav.selectedItemId = R.id.nav_profiles
                showProfileSubTab(ProfileSubTab.PACKS)
            }
            "appearance", "system" -> binding.bottomNav.selectedItemId = R.id.nav_appearance
            "sandbox", "home", "guide" -> binding.bottomNav.selectedItemId = R.id.nav_home
            else -> binding.bottomNav.selectedItemId = R.id.nav_home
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
        handleAccessibilityReturnIfNeeded()
        refreshActiveTab()
    }

    private fun refreshActiveTab() {
        when (currentNavId) {
            R.id.nav_home -> refreshHomeStatus()
            R.id.nav_profiles -> {
                if (profilesBinding != null) {
                    loadSelfProfileForm()
                    renderPersonasList()
                    renderTonesList()
                }
            }
            R.id.nav_models -> if (modelsBinding != null) loadModelForm()
            R.id.nav_appearance -> if (appearanceBinding != null) loadAppearanceControls()
        }
    }

    private fun ensureProfilesTab(): TabProfilesBinding {
        profilesBinding?.let { return it }
        val inflated = binding.stubProfiles.inflate()
        return TabProfilesBinding.bind(inflated).also {
            profilesBinding = it
            setupProfilesTab(it)
            loadSelfProfileForm()
            renderPersonasList()
            renderTonesList()
        }
    }

    private fun ensureModelsTab(): TabModelsBinding {
        modelsBinding?.let { return it }
        val inflated = binding.stubModels.inflate()
        return TabModelsBinding.bind(inflated).also {
            modelsBinding = it
            setupModelTab(it)
            loadModelForm()
        }
    }

    private fun ensureAppearanceTab(): TabAppearanceBinding {
        appearanceBinding?.let { return it }
        val inflated = binding.stubAppearance.inflate()
        return TabAppearanceBinding.bind(inflated).also {
            appearanceBinding = it
            setupAppearanceTab(it)
        }
    }

    override fun onStop() {
        super.onStop()
        lifecycleScope.launch(Dispatchers.IO) {
            LocalSenseVoiceRecognizer.release()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && ::observability.isInitialized) {
            observability.onAppBackgrounded()
        }
    }

    private fun setupNavigation() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            currentNavId = item.itemId
            binding.pageHome.visibility = if (item.itemId == R.id.nav_home) View.VISIBLE else View.GONE
            profilesBinding?.root?.visibility = if (item.itemId == R.id.nav_profiles) View.VISIBLE else View.GONE
            modelsBinding?.root?.visibility = if (item.itemId == R.id.nav_models) View.VISIBLE else View.GONE
            appearanceBinding?.root?.visibility = if (item.itemId == R.id.nav_appearance) View.VISIBLE else View.GONE
            when (item.itemId) {
                R.id.nav_home -> refreshHomeStatus()
                R.id.nav_profiles -> {
                    val pb = ensureProfilesTab()
                    pb.root.visibility = View.VISIBLE
                    loadSelfProfileForm()
                    renderPersonasList()
                    renderTonesList()
                }
                R.id.nav_models -> {
                    val mb = ensureModelsTab()
                    mb.root.visibility = View.VISIBLE
                    loadModelForm()
                }
                R.id.nav_appearance -> {
                    val ab = ensureAppearanceTab()
                    ab.root.visibility = View.VISIBLE
                    loadAppearanceControls()
                }
            }
            true
        }
    }

    // =========================================================================
    // TAB 1: HOME (Status + Quick Setup + Embedded Sandbox)
    // =========================================================================

    private fun setupHomeTab() {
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
                    startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", packageName, null)
                        )
                    )
                }
                else -> mediaPermissionLauncher.launch(ScreenshotReader.requiredPermission())
            }
        }
        binding.btnRequestMicPerm.setOnClickListener {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
        binding.btnOpenAccessibilitySettings.setOnClickListener {
            handleAccessibilityEnableEntry()
        }
        binding.btnGoConfigureApiKey.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_models
        }
        binding.btnToggleAllSetupSteps.setOnClickListener {
            showAllSetupSteps = !showAllSetupSteps
            refreshHomeStatus()
        }
        // Make every readiness status row clickable so users can jump straight to fix in 1 tap
        binding.tvStatusImeEnabled.setOnClickListener { binding.btnEnableIme.performClick() }
        binding.tvStatusImeSelected.setOnClickListener { binding.btnSwitchIme.performClick() }
        binding.tvStatusApiKey.setOnClickListener { binding.bottomNav.selectedItemId = R.id.nav_models }
        binding.tvStatusMediaPerm.setOnClickListener { binding.btnRequestMediaPerm.performClick() }
        binding.tvStatusSelfProfile.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_profiles
            showProfileSubTab(ProfileSubTab.SELF)
        }
        binding.tvStatusMicPerm.setOnClickListener { binding.btnRequestMicPerm.performClick() }
        binding.tvStatusAccessibility.setOnClickListener { handleAccessibilityEnableEntry() }
        binding.btnCopySample1.setOnClickListener {
            val sample = "算了，你最近好像也挺忙的，这周本来还想问你要不要去看那家新开的展"
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("chat_msg", sample))
            Toast.makeText(this, "已复制示例消息到剪贴板", Toast.LENGTH_SHORT).show()
        }
        binding.btnFillBadDraft.setOnClickListener {
            binding.etSandboxInput.setText("你别多想了，我就是工作太忙没看手机，你想看展自己先去吧，我下周有空再说")
            binding.etSandboxInput.setSelection(binding.etSandboxInput.text.length)
            binding.etSandboxInput.requestFocus()
        }
    }

    private fun refreshHomeStatus() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val imeEnabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val currentDefaultIme = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
        val imeSelected = currentDefaultIme.startsWith("$packageName/")
        val secretsReady = repository.isSecretsReady()
        val hasKey = if (secretsReady) repository.hasApiKey() else false
        val mediaState = ScreenshotReader.getPermissionState(this)

        setStatusText(
            binding.tvStatusImeEnabled,
            "• 系统输入法：${if (imeEnabled) "已启用" else "未启用"}",
            imeEnabled
        )
        setStatusText(
            binding.tvStatusImeSelected,
            "• 当前默认键盘：${if (imeSelected) "CueKey 分寸键盘" else "未切换"}",
            imeSelected
        )
        val keyStatusLabel = when {
            !secretsReady -> "• AI 密钥：安全检查中…"
            hasKey && repository.isHardwareEncrypted -> "• AI 密钥：已通过系统安全芯片加密保存"
            hasKey -> "• AI 密钥：已保存（未启用硬件加密）"
            else -> "• AI 密钥：未配置（点下方前往填写）"
        }
        setStatusText(binding.tvStatusApiKey, keyStatusLabel, hasKey || !secretsReady)

        val mediaStatusText = when (mediaState) {
            MediaPermissionState.FULL -> "• 相册读取权限：已全部允许"
            MediaPermissionState.PARTIAL -> "• 相册读取权限：仅部分照片（建议改为全部允许）"
            MediaPermissionState.NONE -> "• 相册读取权限：未授权"
        }
        setStatusText(binding.tvStatusMediaPerm, mediaStatusText, mediaState == MediaPermissionState.FULL)

        val selfProfile = if (secretsReady) repository.getSelfProfile() else SelfProfile()
        val selfDesc = if (selfProfile.strictNoFabrication) {
            "防捏造硬约束已开启" + if (selfProfile.hasFacts()) " · 已填个人事实" else ""
        } else {
            "防捏造硬约束已关闭"
        }
        setStatusText(binding.tvStatusSelfProfile, "• 我的档案：$selfDesc", selfProfile.strictNoFabrication)

        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        setStatusText(
            binding.tvStatusMicPerm,
            "• 麦克风权限：${if (hasMic) "已授权（支持按住说话/语音润色）" else "未授权"}",
            hasMic
        )

        val a11yStatus = ScreenCaptureAccessibilityService.resolveStatus(
            this,
            repository.getConfig().oneTapCapturePreference
        )
        val a11yStatusText = when (a11yStatus) {
            AccessibilityCaptureStatus.ACTIVE -> getString(R.string.a11y_home_status_active)
            AccessibilityCaptureStatus.PAUSED_IN_APP -> getString(R.string.a11y_home_status_paused)
            AccessibilityCaptureStatus.SERVICE_DISCONNECTED -> getString(R.string.a11y_home_status_disconnected)
            AccessibilityCaptureStatus.DISABLED -> getString(R.string.a11y_home_status_disabled)
            AccessibilityCaptureStatus.UNSUPPORTED_OS -> getString(R.string.a11y_home_status_unsupported)
        }
        setStatusText(
            binding.tvStatusAccessibility,
            a11yStatusText,
            a11yStatus == AccessibilityCaptureStatus.ACTIVE
        )

        // Dynamic progress badge (core 6/6 denominator — optional Accessibility never causes anxiety!)
        val coreChecks = listOf(
            imeEnabled,
            imeSelected,
            hasKey,
            mediaState == MediaPermissionState.FULL,
            selfProfile.strictNoFabrication,
            hasMic
        )
        val coreReadyCount = coreChecks.count { it }
        val coreAllReady = imeEnabled && imeSelected && (!secretsReady || hasKey) &&
            mediaState == MediaPermissionState.FULL && hasMic
        binding.tvReadinessSummaryBadge.text = if (coreReadyCount == coreChecks.size) {
            "✓ 核心已就绪"
        } else {
            "核心就绪 $coreReadyCount/${coreChecks.size}"
        }

        binding.btnEnableIme.visibility = if (showAllSetupSteps || !imeEnabled) View.VISIBLE else View.GONE
        binding.btnSwitchIme.visibility = if (showAllSetupSteps || !imeSelected) View.VISIBLE else View.GONE
        binding.btnGoConfigureApiKey.visibility = if (secretsReady && (showAllSetupSteps || !hasKey)) View.VISIBLE else View.GONE
        binding.btnRequestMediaPerm.visibility = if (showAllSetupSteps || mediaState != MediaPermissionState.FULL) View.VISIBLE else View.GONE
        binding.btnRequestMicPerm.visibility = if (showAllSetupSteps || !hasMic) View.VISIBLE else View.GONE
        val showA11yBtn = showAllSetupSteps || (a11yStatus != AccessibilityCaptureStatus.ACTIVE && a11yStatus != AccessibilityCaptureStatus.UNSUPPORTED_OS && !coreAllReady)
        binding.btnOpenAccessibilitySettings.visibility = if (showA11yBtn) View.VISIBLE else View.GONE
        binding.tvAccessibilitySetupNote.visibility = if (showA11yBtn) View.VISIBLE else View.GONE

        binding.tvQuickSetupAllDone.visibility = if (coreAllReady && !showAllSetupSteps) View.VISIBLE else View.GONE
        binding.btnToggleAllSetupSteps.text = if (showAllSetupSteps) "收起已完成 ▴" else "查看全部 ▾"
    }

    private fun setStatusText(view: TextView, text: String, ok: Boolean) {
        view.text = text
        val colorRes = if (ok) R.color.status_ok else R.color.status_warn
        view.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    // =========================================================================
    // TAB 2: PROFILES & SCENARIO PACKS (Lazily inflated via ViewStub)
    // =========================================================================

    private fun setupProfilesTab(pb: TabProfilesBinding) {
        pb.btnSubTabSelfProfile.setOnClickListener { showProfileSubTab(ProfileSubTab.SELF) }
        pb.btnSubTabPersonas.setOnClickListener { showProfileSubTab(ProfileSubTab.PERSONAS) }
        pb.btnSubTabPacks.setOnClickListener { showProfileSubTab(ProfileSubTab.PACKS) }

        pb.btnSaveSelfProfile.setOnClickListener {
            saveSelfProfileForm()
            Toast.makeText(this, "我的档案已加密保存并实时生效", Toast.LENGTH_SHORT).show()
        }
        pb.btnClearSelfProfile.setOnClickListener {
            pb.etSelfFacts.setText("")
            pb.etSelfStyleTaboos.setText("")
            saveSelfProfileForm()
            Toast.makeText(this, "已清空个人事实内容", Toast.LENGTH_SHORT).show()
        }
        pb.switchStrictNoFabrication.setOnCheckedChangeListener { _, _ -> saveSelfProfileForm() }
        pb.btnAddPersona.setOnClickListener { showPersonaDialog(null) }

        pb.btnResetTones.setOnClickListener {
            repository.resetTonesToDefaults()
            renderTonesList()
            Toast.makeText(this, "已恢复当前场景包默认策略", Toast.LENGTH_SHORT).show()
        }
        pb.btnClonePack.setOnClickListener { showClonePackDialog() }
        pb.btnEditPackFaq.setOnClickListener { showEditPackFaqDialog() }
        pb.btnExportPackJson.setOnClickListener { showExportPackDialog() }
        pb.btnImportPackJson.setOnClickListener { showImportPackDialog() }

        showProfileSubTab(currentProfileSubTab)
    }

    private fun showProfileSubTab(tab: ProfileSubTab) {
        currentProfileSubTab = tab
        val pb = profilesBinding ?: return
        pb.selfProfileSection.visibility = if (tab == ProfileSubTab.SELF) View.VISIBLE else View.GONE
        pb.targetPersonasSection.visibility = if (tab == ProfileSubTab.PERSONAS) View.VISIBLE else View.GONE
        pb.scenarioPacksSection.visibility = if (tab == ProfileSubTab.PACKS) View.VISIBLE else View.GONE

        stylePillGroup(
            listOf(
                (tab == ProfileSubTab.SELF) to pb.btnSubTabSelfProfile,
                (tab == ProfileSubTab.PERSONAS) to pb.btnSubTabPersonas,
                (tab == ProfileSubTab.PACKS) to pb.btnSubTabPacks
            )
        )
    }

    private fun loadSelfProfileForm() {
        val pb = profilesBinding ?: return
        val profile = repository.getSelfProfile()
        pb.etSelfFacts.setText(profile.facts)
        pb.etSelfStyleTaboos.setText(profile.styleAndTaboos)
        pb.switchStrictNoFabrication.setOnCheckedChangeListener(null)
        pb.switchStrictNoFabrication.isChecked = profile.strictNoFabrication
        pb.switchStrictNoFabrication.setOnCheckedChangeListener { _, _ -> saveSelfProfileForm() }
        updateSelfProfileStatus(profile)
    }

    private fun saveSelfProfileForm() {
        val pb = profilesBinding ?: return
        val profile = SelfProfile(
            facts = pb.etSelfFacts.text.toString().trim(),
            styleAndTaboos = pb.etSelfStyleTaboos.text.toString().trim(),
            strictNoFabrication = pb.switchStrictNoFabrication.isChecked
        )
        repository.saveSelfProfile(profile)
        updateSelfProfileStatus(profile)
        refreshHomeStatus()
    }

    private fun updateSelfProfileStatus(profile: SelfProfile) {
        val pb = profilesBinding ?: return
        val guardText = if (profile.strictNoFabrication) "防捏造硬约束已开启" else "防捏造硬约束已关闭"
        val factsText = if (profile.hasFacts()) "已记录个人事实" else "个人事实留空"
        pb.tvSelfProfileStatus.text = "已本地加密保存并实时生效 · $guardText · $factsText"
        val color = if (profile.strictNoFabrication) R.color.status_ok else R.color.status_warn
        pb.tvSelfProfileStatus.setTextColor(ContextCompat.getColor(this, color))
    }

    private fun renderPersonasList() {
        val container = profilesBinding?.personasListContainer ?: return
        container.removeAllViews()
        val personas = repository.getPersonas()
        val activeId = repository.getActivePersonaId()
        val dp = resources.displayMetrics.density
        val colorPrimary = ThemeAndLocaleHelper.resolveColor(this, com.google.android.material.R.attr.colorPrimary)
        val colorOnSurface = ThemeAndLocaleHelper.resolveColor(this, com.google.android.material.R.attr.colorOnSurface)
        val colorVariant = ThemeAndLocaleHelper.resolveColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant)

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
                setTextColor(if (isActive) colorPrimary else colorOnSurface)
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val details = TextView(this).apply {
                text = "关系阶段：${persona.relationshipStage}\n偏好/雷区：${persona.preferencesAndTaboos}\n我的定位：${persona.myPositioning}"
                textSize = 12.5f
                setTextColor(colorVariant)
                setPadding(0, (6 * dp).toInt(), 0, (8 * dp).toInt())
            }

            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(makeActionLink(if (isActive) "已选中" else "设为当前") {
                repository.setActivePersonaId(persona.id)
                renderPersonasList()
            })
            actions.addView(makeActionLink("编辑") { showPersonaDialog(persona) })
            actions.addView(makeActionLink("删除") {
                if (personas.size <= 1) {
                    Toast.makeText(this, "至少保留一个对象档案", Toast.LENGTH_SHORT).show()
                } else {
                    repository.savePersonas(personas.filterNot { it.id == persona.id })
                    renderPersonasList()
                }
            })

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
                    myPositioning = etPos.text.toString().trim().ifEmpty { "真诚自然" },
                    scenarioId = existing?.scenarioId ?: BuiltInScenarioPacks.ID_FRIENDS,
                    extraFields = existing?.extraFields ?: emptyMap()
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
            hint = "每行一条本地专业知识/FAQ 片段"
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
                Toast.makeText(this, "已保存 ${snippets.size} 条 FAQ 片段", Toast.LENGTH_SHORT).show()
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
            .setTitle(getString(R.string.pack_import_dialog_title))
            .setItems(
                arrayOf(
                    getString(R.string.pack_import_option_paste),
                    getString(R.string.pack_import_option_clipboard),
                    getString(R.string.pack_import_option_file)
                )
            ) { _, which ->
                when (which) {
                    0 -> showPastePackJsonDialog()
                    1 -> {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val raw = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
                        importScenarioPackFromRawJson(raw)
                    }
                    else -> importPackFileLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                }
            }
            .show()
    }

    private fun showPastePackJsonDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.pack_import_paste_hint)
            minLines = 7
            maxLines = 14
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            setPadding(44, 28, 44, 20)
            textSize = 12.5f
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.pack_import_option_paste))
            .setView(input)
            .setPositiveButton(getString(R.string.pack_import_btn_confirm)) { _, _ ->
                importScenarioPackFromRawJson(input.text.toString())
            }
            .setNeutralButton(getString(R.string.pack_import_btn_from_clipboard)) { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val raw = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
                importScenarioPackFromRawJson(raw)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun importScenarioPackFromRawJson(rawJson: String) {
        val existingIds = repository.getScenarioPacks().map { it.id }.toSet()
        ScenarioPackCodec.importFromJson(rawJson, existingIds)
            .onSuccess { imported ->
                repository.updateScenarioPack(imported)
                repository.setActiveScenarioPackId(imported.id)
                renderTonesList()
                Toast.makeText(this, "成功导入场景包：${imported.shortTitle()}", Toast.LENGTH_SHORT).show()
            }
            .onFailure { err ->
                Toast.makeText(this, err.message ?: "导入失败", Toast.LENGTH_LONG).show()
            }
    }

    private fun renderTonesList() {
        val pb = profilesBinding ?: return
        val dp = resources.displayMetrics.density
        val packs = repository.getScenarioPacks()
        val activePack = repository.getActiveScenarioPack()
        val colorOnPrimary = ThemeAndLocaleHelper.resolveColor(this, com.google.android.material.R.attr.colorOnPrimary)
        val colorOnSurface = ThemeAndLocaleHelper.resolveColor(this, com.google.android.material.R.attr.colorOnSurface)
        val colorVariant = ThemeAndLocaleHelper.resolveColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant)

        val selector = pb.scenarioPackSelectorContainer
        selector.removeAllViews()
        for (pack in packs) {
            val isActive = pack.id == activePack.id
            val chip = TextView(this).apply {
                text = pack.shortTitle()
                textSize = 13f
                setPadding((12 * dp).toInt(), (7 * dp).toInt(), (12 * dp).toInt(), (7 * dp).toInt())
                if (isActive) {
                    setBackgroundResource(R.drawable.bg_chip_selected)
                    setTextColor(colorOnPrimary)
                } else {
                    setBackgroundResource(R.drawable.bg_chip_default)
                    setTextColor(colorOnSurface)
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

        pb.tvPackSummaryTitle.text = activePack.shortTitle()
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
        pb.tvPackSummaryMeta.text =
            "${activePack.description}\n研判风险维度：${activePack.judgeSchema.riskLabel}$refinesText$faqText$guardText"

        val container = pb.tonesListContainer
        container.removeAllViews()
        for (tone in activePack.tones) {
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
                setTextColor(colorOnSurface)
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val desc = TextView(this).apply {
                text = tone.guidance
                textSize = 12.5f
                setTextColor(colorVariant)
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

    // =========================================================================
    // TAB 3: MODELS & VOICE (Lazily inflated via ViewStub)
    // =========================================================================

    private fun setupModelTab(mb: TabModelsBinding) {
        mb.btnPresetSiliconFlow.setOnClickListener {
            mb.etBaseUrl.setText(AiConfig.DEFAULT_SILICONFLOW_BASE_URL)
            mb.etTextModel.setText(AiConfig.DEFAULT_TEXT_MODEL)
            mb.etFallbackTextModel.setText(AiConfig.DEFAULT_FALLBACK_TEXT_MODEL)
            mb.etVisionModel.setText(AiConfig.DEFAULT_VISION_MODEL)
            mb.etAsrModel.setText(AiConfig.DEFAULT_ASR_MODEL)
            updateAsrPresetButtons(AiConfig.DEFAULT_ASR_MODEL)
            mb.switchDisableThinking.isChecked = true
            Toast.makeText(this, "已填入硅基流动主备模型与语音识别预设", Toast.LENGTH_SHORT).show()
        }

        mb.btnPresetCustomOpenAi.setOnClickListener {
            mb.etBaseUrl.setText("https://api.openai.com/v1")
            mb.etTextModel.setText("gpt-4o-mini")
            mb.etVisionModel.setText("gpt-4o-mini")
            mb.switchDisableThinking.isChecked = false
            Toast.makeText(this, "已切换 OpenAI 兼容模板", Toast.LENGTH_SHORT).show()
        }

        mb.btnToggleAdvancedModels.setOnClickListener {
            advancedModelsExpanded = !advancedModelsExpanded
            mb.advancedModelsContainer.visibility = if (advancedModelsExpanded) View.VISIBLE else View.GONE
            mb.btnToggleAdvancedModels.text = if (advancedModelsExpanded) {
                "收起高级模型与兼容参数 ▴"
            } else {
                "高级模型与兼容参数（备用模型 / 识图 / 极速模式）▾"
            }
        }

        mb.btnLangAuto.setOnClickListener { updateReplyLanguageButtons(ReplyLanguage.AUTO) }
        mb.btnLangZh.setOnClickListener { updateReplyLanguageButtons(ReplyLanguage.ZH) }
        mb.btnLangHk.setOnClickListener { updateReplyLanguageButtons(ReplyLanguage.ZH_HK) }
        mb.btnLangSh.setOnClickListener { updateReplyLanguageButtons(ReplyLanguage.ZH_SH) }
        mb.btnLangEn.setOnClickListener { updateReplyLanguageButtons(ReplyLanguage.EN) }
        mb.btnEngineOfflineOcr.setOnClickListener {
            updateScreenshotEngineButtons(ScreenshotEngineMode.OFFLINE_OCR_FIRST)
        }
        mb.btnEngineCloudVl.setOnClickListener {
            updateScreenshotEngineButtons(ScreenshotEngineMode.ALWAYS_CLOUD_VL)
        }
        mb.btnVoiceEngineCloud.setOnClickListener {
            selectAndSaveVoiceEngine(VoiceEngineType.CLOUD_ASR)
        }
        mb.btnVoiceEngineSystem.setOnClickListener {
            selectAndSaveVoiceEngine(VoiceEngineType.SYSTEM_ON_DEVICE)
        }
        mb.btnVoiceEngineLocal.setOnClickListener {
            selectAndSaveVoiceEngine(VoiceEngineType.LOCAL_SHERPA_SENSEVOICE)
        }
        mb.btnLocalModelSenseVoice.setOnClickListener {
            selectAndSaveLocalAsrModel(LocalAsrModelType.SENSEVOICE_MULTI)
        }
        mb.btnLocalModelWenetWu.setOnClickListener {
            selectAndSaveLocalAsrModel(LocalAsrModelType.WENETSPEECH_WU)
        }
        mb.btnDownloadLocalModel.setOnClickListener { startLocalAsrModelDownload(selectedLocalAsrModel) }
        mb.btnCancelLocalModelDownload.setOnClickListener {
            val activeType = downloadingLocalModelType
            downloadingLocalModelType = null
            if (activeType != null) lastLocalModelErrors.remove(activeType)
            localAsrDownloadJob?.cancel()
            localAsrDownloadJob = null
            refreshLocalSherpaModelUi()
            Toast.makeText(this, "已取消下载离线模型", Toast.LENGTH_SHORT).show()
        }
        mb.btnDeleteLocalModel.setOnClickListener { confirmDeleteLocalAsrModel(selectedLocalAsrModel) }
        mb.btnTestLocalVoice.setOnClickListener { runLocalAsrQuickTest(selectedLocalAsrModel) }
        mb.btnAsrSenseVoice.setOnClickListener {
            mb.etAsrModel.setText(AiConfig.DEFAULT_ASR_MODEL)
            updateAsrPresetButtons(AiConfig.DEFAULT_ASR_MODEL)
        }
        mb.btnAsrQwen3.setOnClickListener {
            mb.etAsrModel.setText(AiConfig.ALT_ASR_MODEL_QWEN3)
            updateAsrPresetButtons(AiConfig.ALT_ASR_MODEL_QWEN3)
        }

        mb.btnSaveModelConfig.setOnClickListener {
            saveModelForm()
            Toast.makeText(this, "模型与加密密钥配置已保存", Toast.LENGTH_SHORT).show()
        }

        mb.btnTestConnection.setOnClickListener {
            val (config, apiKey) = saveModelForm()
            mb.tvConnectionResult.visibility = View.VISIBLE
            if (apiKey.isBlank()) {
                mb.tvConnectionResult.text = "请先填写 API 密钥再测试连接。"
                mb.tvConnectionResult.setTextColor(ContextCompat.getColor(this, R.color.status_err))
                return@setOnClickListener
            }
            mb.btnTestConnection.isEnabled = false
            mb.tvConnectionResult.text = "正在测试连接 ${config.textModel} …"

            lifecycleScope.launch {
                val result = apiClient.testConnection(config, apiKey)
                modelsBinding?.let { m ->
                    m.btnTestConnection.isEnabled = true
                    m.tvConnectionResult.visibility = View.VISIBLE
                    m.tvConnectionResult.text = result.message
                    val color = if (result.success) R.color.status_ok else R.color.status_err
                    m.tvConnectionResult.setTextColor(ContextCompat.getColor(this@MainActivity, color))
                }
            }
        }
    }

    private fun loadModelForm() {
        val mb = modelsBinding ?: return
        val config = repository.getConfig()
        mb.etBaseUrl.setText(config.baseUrl)
        mb.etTextModel.setText(config.textModel)
        mb.etFallbackTextModel.setText(config.fallbackTextModel)
        mb.etVisionModel.setText(config.visionModel)
        val asr = config.asrModel.ifBlank { AiConfig.DEFAULT_ASR_MODEL }
        mb.etAsrModel.setText(asr)
        updateAsrPresetButtons(asr)
        mb.switchVoiceCleanFillers.isChecked = config.voiceAutoCleanFillers
        mb.etVoiceHotwords.setText(config.voiceHotwordsAndReplacements)
        mb.switchDisableThinking.isChecked = config.disableThinking
        selectedLocalAsrModel = config.localAsrModelType
        updateReplyLanguageButtons(config.replyLanguage)
        updateScreenshotEngineButtons(config.screenshotEngineMode)
        updateVoiceEngineUi(config.voiceEngineType)

        mb.etApiKey.setText("")
        val hasKey = repository.hasApiKey()
        mb.etApiKey.hint = if (hasKey) "已安全保存（留空保持不变）" else "请输入硅基流动或兼容 API 密钥"
        mb.tvKeyStatusHint.text = when {
            hasKey && repository.isHardwareEncrypted -> "密钥状态：已通过系统安全芯片加密保存"
            hasKey -> "密钥状态：已保存（当前设备未启用硬件加密）"
            else -> "密钥状态：未配置"
        }

        mb.switchEnableJev.isChecked = config.enableJevTrackB
        mb.etJevBaseUrl.setText(config.jevBaseUrl)
        mb.etJevModel.setText(config.jevModel)
        mb.etJevApiKey.setText("")
        val hasJevKey = repository.getJevApiKey().isNotBlank()
        mb.etJevApiKey.hint = if (hasJevKey) "Jev 密钥已加密保存（留空不变）" else "Jev API 密钥（可选）"
    }

    private fun saveModelForm(): Pair<AiConfig, String> {
        val mb = modelsBinding ?: return repository.getConfig() to repository.getApiKey()
        val existing = repository.getConfig()
        val config = existing.copy(
            baseUrl = mb.etBaseUrl.text.toString().trim()
                .ifEmpty { AiConfig.DEFAULT_SILICONFLOW_BASE_URL },
            textModel = mb.etTextModel.text.toString().trim()
                .ifEmpty { AiConfig.DEFAULT_TEXT_MODEL },
            fallbackTextModel = mb.etFallbackTextModel.text.toString().trim(),
            visionModel = mb.etVisionModel.text.toString().trim()
                .ifEmpty { AiConfig.DEFAULT_VISION_MODEL },
            asrModel = mb.etAsrModel.text.toString().trim()
                .ifEmpty { AiConfig.DEFAULT_ASR_MODEL },
            voiceAutoCleanFillers = mb.switchVoiceCleanFillers.isChecked,
            voiceHotwordsAndReplacements = mb.etVoiceHotwords.text.toString().trim(),
            disableThinking = mb.switchDisableThinking.isChecked,
            enableJevTrackB = mb.switchEnableJev.isChecked,
            jevBaseUrl = mb.etJevBaseUrl.text.toString().trim(),
            jevModel = mb.etJevModel.text.toString().trim().ifEmpty { "systemone" },
            replyLanguage = selectedReplyLanguage,
            screenshotEngineMode = selectedScreenshotEngine,
            voiceEngineType = selectedVoiceEngine,
            localAsrModelType = selectedLocalAsrModel
        )
        repository.saveConfig(config)

        val newKey = mb.etApiKey.text.toString().trim()
        if (newKey.isNotEmpty()) {
            repository.setApiKey(newKey)
            mb.etApiKey.setText("")
        }
        val newJevKey = mb.etJevApiKey.text.toString().trim()
        if (newJevKey.isNotEmpty()) {
            repository.setJevApiKey(newJevKey)
            mb.etJevApiKey.setText("")
        }

        refreshHomeStatus()
        val hasKey = repository.hasApiKey()
        mb.tvKeyStatusHint.text = when {
            hasKey && repository.isHardwareEncrypted -> "密钥状态：已通过系统安全芯片加密保存"
            hasKey -> "密钥状态：已保存（当前设备未启用硬件加密）"
            else -> "密钥状态：未配置"
        }
        return config to repository.getApiKey()
    }

    private fun updateAsrPresetButtons(model: String) {
        val mb = modelsBinding ?: return
        val clean = model.trim()
        stylePillGroup(
            listOf(
                clean.equals(AiConfig.DEFAULT_ASR_MODEL, ignoreCase = true) to mb.btnAsrSenseVoice,
                clean.equals(AiConfig.ALT_ASR_MODEL_QWEN3, ignoreCase = true) to mb.btnAsrQwen3
            )
        )
    }

    private fun updateScreenshotEngineButtons(mode: ScreenshotEngineMode) {
        selectedScreenshotEngine = mode
        val mb = modelsBinding ?: return
        stylePillGroup(
            listOf(
                (mode == ScreenshotEngineMode.OFFLINE_OCR_FIRST) to mb.btnEngineOfflineOcr,
                (mode == ScreenshotEngineMode.ALWAYS_CLOUD_VL) to mb.btnEngineCloudVl
            )
        )
    }

    private fun selectAndSaveVoiceEngine(engine: VoiceEngineType) {
        selectedVoiceEngine = engine
        val current = repository.getConfig()
        if (current.voiceEngineType != engine) {
            repository.saveConfig(current.copy(voiceEngineType = engine))
        }
        updateVoiceEngineUi(engine)
    }

    private fun updateVoiceEngineUi(engine: VoiceEngineType) {
        selectedVoiceEngine = engine
        val mb = modelsBinding ?: return
        stylePillGroup(
            listOf(
                (engine == VoiceEngineType.CLOUD_ASR) to mb.btnVoiceEngineCloud,
                (engine == VoiceEngineType.SYSTEM_ON_DEVICE) to mb.btnVoiceEngineSystem,
                (engine == VoiceEngineType.LOCAL_SHERPA_SENSEVOICE) to mb.btnVoiceEngineLocal
            )
        )
        mb.voiceCloudPanel.visibility = if (engine == VoiceEngineType.CLOUD_ASR) View.VISIBLE else View.GONE
        mb.voiceSystemPanel.visibility = if (engine == VoiceEngineType.SYSTEM_ON_DEVICE) View.VISIBLE else View.GONE
        mb.voiceLocalSherpaPanel.visibility = if (engine == VoiceEngineType.LOCAL_SHERPA_SENSEVOICE) View.VISIBLE else View.GONE

        if (engine == VoiceEngineType.SYSTEM_ON_DEVICE) {
            val status = SystemVoiceAvailability.probe(this)
            val modelLabel = Build.MODEL.orEmpty().ifBlank { "当前设备" }
            when (status) {
                SystemVoiceSupportStatus.ON_DEVICE_AVAILABLE -> {
                    mb.tvSystemVoiceStatus.text = "$modelLabel：${getString(R.string.voice_system_on_device_ok)}"
                    mb.tvSystemVoiceStatus.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
                }
                SystemVoiceSupportStatus.SYSTEM_SERVICE_ONLY -> {
                    mb.tvSystemVoiceStatus.text = "$modelLabel：${getString(R.string.voice_system_service_only)}"
                    mb.tvSystemVoiceStatus.setTextColor(ContextCompat.getColor(this, R.color.risk_mid_text))
                }
                SystemVoiceSupportStatus.UNAVAILABLE -> {
                    mb.tvSystemVoiceStatus.text = getString(R.string.voice_system_unavailable)
                    mb.tvSystemVoiceStatus.setTextColor(ContextCompat.getColor(this, R.color.status_err))
                }
            }
        }
        if (engine == VoiceEngineType.LOCAL_SHERPA_SENSEVOICE) {
            refreshLocalSherpaModelUi()
        }
    }

    private fun selectAndSaveLocalAsrModel(modelType: LocalAsrModelType) {
        selectedLocalAsrModel = modelType
        val current = repository.getConfig()
        if (current.localAsrModelType != modelType) {
            repository.saveConfig(current.copy(localAsrModelType = modelType))
        }
        modelsBinding?.tvLocalVoiceTestResult?.visibility = View.GONE
        refreshLocalSherpaModelUi()
    }

    private fun localModelDisplayName(modelType: LocalAsrModelType): String = when (modelType) {
        LocalAsrModelType.SENSEVOICE_MULTI -> getString(R.string.voice_local_model_sensevoice)
        LocalAsrModelType.WENETSPEECH_WU -> getString(R.string.voice_local_model_wenet_wu)
    }

    private fun refreshLocalSherpaModelUi() {
        val mb = modelsBinding ?: return
        val modelType = selectedLocalAsrModel
        val svReady = LocalAsrModelManager.isModelReady(applicationContext, LocalAsrModelType.SENSEVOICE_MULTI)
        val wuReady = LocalAsrModelManager.isModelReady(applicationContext, LocalAsrModelType.WENETSPEECH_WU)
        mb.btnLocalModelSenseVoice.text =
            (if (svReady) "✓ " else "") + getString(R.string.voice_local_model_sensevoice)
        mb.btnLocalModelWenetWu.text =
            (if (wuReady) "✓ " else "") + getString(R.string.voice_local_model_wenet_wu)
        stylePillGroup(
            listOf(
                (modelType == LocalAsrModelType.SENSEVOICE_MULTI) to mb.btnLocalModelSenseVoice,
                (modelType == LocalAsrModelType.WENETSPEECH_WU) to mb.btnLocalModelWenetWu
            )
        )

        val activeDownload = downloadingLocalModelType
        val isDownloadingThis = activeDownload == modelType
        val ready = LocalAsrModelManager.isModelReady(applicationContext, modelType)

        if (isDownloadingThis) {
            mb.pbLocalModelDownload.visibility = View.VISIBLE
            mb.tvLocalModelProgress.visibility = View.VISIBLE
            mb.btnDownloadLocalModel.isEnabled = false
            mb.btnDownloadLocalModel.text = getString(R.string.voice_local_btn_downloading)
            mb.btnDownloadLocalModel.visibility = View.VISIBLE
            mb.btnCancelLocalModelDownload.visibility = View.VISIBLE
            mb.localModelReadyActions.visibility = View.GONE
            return
        }

        mb.pbLocalModelDownload.visibility = View.GONE
        mb.tvLocalModelProgress.visibility = View.GONE
        mb.btnCancelLocalModelDownload.visibility = View.GONE
        mb.btnDownloadLocalModel.isEnabled = activeDownload == null
        mb.btnDownloadLocalModel.text = getString(R.string.voice_local_btn_download)

        if (ready) {
            val sizeStr = LocalAsrModelManager.formattedInstalledSize(applicationContext, modelType)
            mb.tvLocalModelStatus.text = when (modelType) {
                LocalAsrModelType.SENSEVOICE_MULTI -> getString(R.string.voice_local_ready, sizeStr)
                LocalAsrModelType.WENETSPEECH_WU -> getString(R.string.voice_local_wu_ready, sizeStr)
            }
            mb.tvLocalModelStatus.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
            mb.btnDownloadLocalModel.visibility = View.GONE
            mb.localModelReadyActions.visibility = View.VISIBLE
        } else {
            val err = lastLocalModelErrors[modelType]
            if (!err.isNullOrBlank()) {
                mb.tvLocalModelStatus.text = err
                mb.tvLocalModelStatus.setTextColor(ContextCompat.getColor(this, R.color.status_err))
            } else {
                mb.tvLocalModelStatus.text = when (modelType) {
                    LocalAsrModelType.SENSEVOICE_MULTI -> getString(R.string.voice_local_not_downloaded)
                    LocalAsrModelType.WENETSPEECH_WU -> getString(R.string.voice_local_wu_not_downloaded)
                }
                mb.tvLocalModelStatus.setTextColor(
                    ThemeAndLocaleHelper.resolveColor(this, com.google.android.material.R.attr.colorOnSurface)
                )
            }
            mb.btnDownloadLocalModel.visibility = View.VISIBLE
            mb.localModelReadyActions.visibility = View.GONE
        }
    }

    private fun startLocalAsrModelDownload(modelType: LocalAsrModelType) {
        val mb = modelsBinding ?: return
        if (downloadingLocalModelType != null || localAsrDownloadJob?.isActive == true) {
            Toast.makeText(this, getString(R.string.voice_local_btn_downloading), Toast.LENGTH_SHORT).show()
            return
        }
        val mirrorPrefix = repository.getConfig().updateMirrorPrefix

        downloadingLocalModelType = modelType
        lastLocalModelErrors.remove(modelType)
        val connectingBanner = LocalModelDownloadUiFormatter.connecting(getString(R.string.voice_local_connecting))
        mb.tvLocalVoiceTestResult.visibility = View.GONE
        mb.pbLocalModelDownload.visibility = View.VISIBLE
        mb.pbLocalModelDownload.isIndeterminate = true
        mb.tvLocalModelProgress.visibility = View.VISIBLE
        mb.tvLocalModelProgress.text = connectingBanner.statusText
        mb.btnDownloadLocalModel.isEnabled = false
        mb.btnDownloadLocalModel.text = getString(R.string.voice_local_btn_downloading)
        mb.btnDownloadLocalModel.visibility = View.VISIBLE
        mb.btnCancelLocalModelDownload.visibility = View.VISIBLE
        mb.localModelReadyActions.visibility = View.GONE

        localAsrDownloadJob = lifecycleScope.launch {
            try {
                val res = LocalAsrModelManager.downloadAndInstallModel(
                    context = applicationContext,
                    mirrorPrefix = mirrorPrefix,
                    modelType = modelType
                ) { phase, downloaded, total, percent ->
                    runOnUiThread {
                        val m = modelsBinding ?: return@runOnUiThread
                        if (downloadingLocalModelType != modelType || selectedLocalAsrModel != modelType) {
                            return@runOnUiThread
                        }
                        m.pbLocalModelDownload.visibility = View.VISIBLE
                        m.tvLocalModelProgress.visibility = View.VISIBLE
                        m.btnCancelLocalModelDownload.visibility = View.VISIBLE
                        val banner = when (phase) {
                            ModelDownloadPhase.DOWNLOADING ->
                                LocalModelDownloadUiFormatter.downloading(downloaded, total, percent)
                            ModelDownloadPhase.EXTRACTING ->
                                LocalModelDownloadUiFormatter.extracting(getString(R.string.voice_local_extracting))
                            ModelDownloadPhase.READY ->
                                LocalModelDownloadUiBanner(false, 100, "已完成")
                        }
                        if (banner.isIndeterminate) {
                            if (!m.pbLocalModelDownload.isIndeterminate) {
                                m.pbLocalModelDownload.visibility = View.INVISIBLE
                                m.pbLocalModelDownload.isIndeterminate = true
                                m.pbLocalModelDownload.visibility = View.VISIBLE
                            }
                        } else {
                            m.pbLocalModelDownload.setProgressCompat(banner.progressPercent, true)
                        }
                        m.tvLocalModelProgress.text = banner.statusText
                    }
                }
                res.onSuccess {
                    lastLocalModelErrors.remove(modelType)
                    Toast.makeText(
                        this@MainActivity,
                        "${localModelDisplayName(modelType)} 已就绪！",
                        Toast.LENGTH_SHORT
                    ).show()
                }.onFailure { err ->
                    val errMsg = err.message ?: LocalModelDownloadUiFormatter.failureGuidance("未知错误")
                    lastLocalModelErrors[modelType] = errMsg
                    if (selectedLocalAsrModel == modelType) {
                        modelsBinding?.let { m ->
                            m.tvLocalVoiceTestResult.visibility = View.VISIBLE
                            m.tvLocalVoiceTestResult.text = errMsg
                            m.tvLocalVoiceTestResult.setTextColor(
                                ContextCompat.getColor(this@MainActivity, R.color.status_err)
                            )
                        }
                    }
                    Toast.makeText(this@MainActivity, errMsg, Toast.LENGTH_LONG).show()
                }
            } catch (_: CancellationException) {
                lastLocalModelErrors.remove(modelType)
            } finally {
                downloadingLocalModelType = null
                localAsrDownloadJob = null
                refreshLocalSherpaModelUi()
            }
        }
    }

    private fun confirmDeleteLocalAsrModel(modelType: LocalAsrModelType) {
        val modelLabel = localModelDisplayName(modelType)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.voice_local_btn_delete))
            .setMessage("删除「$modelLabel」后可释放约 ${LocalAsrModelManager.formattedInstalledSize(applicationContext, modelType)} 空间，后续可随时重新下载。")
            .setPositiveButton(getString(R.string.voice_local_btn_delete)) { _, _ ->
                LocalAsrModelManager.deleteModel(applicationContext, modelType)
                modelsBinding?.tvLocalVoiceTestResult?.visibility = View.GONE
                refreshLocalSherpaModelUi()
                val toastMsg = when (modelType) {
                    LocalAsrModelType.SENSEVOICE_MULTI -> getString(R.string.voice_local_deleted)
                    LocalAsrModelType.WENETSPEECH_WU -> getString(R.string.voice_local_wu_deleted)
                }
                Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun runLocalAsrQuickTest(modelType: LocalAsrModelType) {
        val mb = modelsBinding ?: return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (localVoiceTestJob?.isActive == true) return
        mb.btnTestLocalVoice.isEnabled = false
        mb.tvLocalVoiceTestResult.visibility = View.VISIBLE
        mb.tvLocalVoiceTestResult.setTextColor(
            ThemeAndLocaleHelper.resolveColor(this, com.google.android.material.R.attr.colorPrimary)
        )
        mb.tvLocalVoiceTestResult.text = when (modelType) {
            LocalAsrModelType.SENSEVOICE_MULTI -> "请对着麦克风说一句话（录音 3 秒测试离线推理）…"
            LocalAsrModelType.WENETSPEECH_WU -> "请对着麦克风说一句上海话/吴语（录音 3 秒测试离线推理）…"
        }

        localVoiceTestJob = lifecycleScope.launch {
            val recorder = PcmWavVoiceRecorder(applicationContext)
            try {
                val started = withContext(Dispatchers.IO) { recorder.start() }
                if (started.isFailure) {
                    modelsBinding?.tvLocalVoiceTestResult?.text = started.exceptionOrNull()?.message ?: "无法启动麦克风"
                    return@launch
                }
                kotlinx.coroutines.delay(3000L)
                val rec = withContext(Dispatchers.IO) { recorder.stopAndEncodeWav() }
                when (rec) {
                    is VoiceRecordingResult.SilentAudio -> {
                        modelsBinding?.tvLocalVoiceTestResult?.text =
                            "未检测到清晰说话声（peak=${rec.energy.peakAmplitude}），请贴近麦克风重试"
                    }
                    is VoiceRecordingResult.TooShort -> {
                        modelsBinding?.tvLocalVoiceTestResult?.text = "录音过短，请重试"
                    }
                    is VoiceRecordingResult.Error -> {
                        modelsBinding?.tvLocalVoiceTestResult?.text = rec.message
                    }
                    is VoiceRecordingResult.Success -> {
                        modelsBinding?.tvLocalVoiceTestResult?.text = getString(R.string.ime_voice_local_decoding)
                        val asrRes = LocalSenseVoiceRecognizer.transcribePcm16(
                            context = applicationContext,
                            pcmBytes = rec.pcmBytes,
                            cleanFillers = repository.getConfig().voiceAutoCleanFillers,
                            modelType = modelType,
                            onLoadingModel = {
                                runOnUiThread {
                                    modelsBinding?.tvLocalVoiceTestResult?.text =
                                        getString(R.string.ime_voice_local_loading_model)
                                }
                            }
                        )
                        asrRes.onSuccess { out ->
                            val tag = if (out.coldLoaded) "冷加载+解码" else "热推理"
                            modelsBinding?.let { m ->
                                m.tvLocalVoiceTestResult.setTextColor(
                                    ContextCompat.getColor(this@MainActivity, R.color.status_ok)
                                )
                                m.tvLocalVoiceTestResult.text =
                                    "离线识别成功（$tag ${out.elapsedMs}ms · 0 Token）：${out.text}"
                            }
                        }.onFailure { err ->
                            modelsBinding?.let { m ->
                                m.tvLocalVoiceTestResult.setTextColor(
                                    ContextCompat.getColor(this@MainActivity, R.color.status_err)
                                )
                                m.tvLocalVoiceTestResult.text = err.message ?: "本地推理失败"
                            }
                        }
                    }
                }
            } finally {
                recorder.cancelAsync()
                lifecycleScope.launch(Dispatchers.IO) {
                    LocalSenseVoiceRecognizer.release()
                }
                modelsBinding?.btnTestLocalVoice?.isEnabled = true
                localVoiceTestJob = null
            }
        }
    }

    private fun updateReplyLanguageButtons(lang: ReplyLanguage) {
        selectedReplyLanguage = lang
        val mb = modelsBinding ?: return
        stylePillGroup(
            listOf(
                (lang == ReplyLanguage.AUTO) to mb.btnLangAuto,
                (lang == ReplyLanguage.ZH) to mb.btnLangZh,
                (lang == ReplyLanguage.ZH_HK) to mb.btnLangHk,
                (lang == ReplyLanguage.ZH_SH) to mb.btnLangSh,
                (lang == ReplyLanguage.EN) to mb.btnLangEn
            )
        )
    }

    // =========================================================================
    // TAB 4: APPEARANCE & SYSTEM (Lazily inflated via ViewStub)
    // =========================================================================

    private fun setupAppearanceTab(ab: TabAppearanceBinding) {
        ab.btnThemeSystem.setOnClickListener { updateThemeMode(ThemeMode.SYSTEM) }
        ab.btnThemeLight.setOnClickListener { updateThemeMode(ThemeMode.LIGHT) }
        ab.btnThemeDark.setOnClickListener { updateThemeMode(ThemeMode.DARK) }

        ab.btnPaletteDynamic.setOnClickListener { updateColorPalette(ColorPalette.DYNAMIC) }
        ab.btnPaletteSlate.setOnClickListener { updateColorPalette(ColorPalette.SLATE_BLUE) }
        ab.btnPaletteWarm.setOnClickListener { updateColorPalette(ColorPalette.WARM_PAPER) }

        ab.btnAppLangZhCn.setOnClickListener { updateAppLanguage(AppLanguage.ZH_CN) }
        ab.btnAppLangZhHk.setOnClickListener { updateAppLanguage(AppLanguage.ZH_HK) }
        ab.btnAppLangEn.setOnClickListener { updateAppLanguage(AppLanguage.EN) }

        ab.btnHeightCompact.setOnClickListener { applyAndSaveKeyboardHeight(AiConfig.COMPACT_KEYBOARD_HEIGHT_PERCENT) }
        ab.btnHeightStandard.setOnClickListener { applyAndSaveKeyboardHeight(AiConfig.DEFAULT_KEYBOARD_HEIGHT_PERCENT) }
        ab.btnHeightSpacious.setOnClickListener { applyAndSaveKeyboardHeight(AiConfig.SPACIOUS_KEYBOARD_HEIGHT_PERCENT) }
        ab.seekBarKeyboardHeight.max = AiConfig.MAX_KEYBOARD_HEIGHT_PERCENT - AiConfig.MIN_KEYBOARD_HEIGHT_PERCENT
        ab.seekBarKeyboardHeight.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (updatingHeightSeekBar || !fromUser) return
                applyAndSaveKeyboardHeight(AiConfig.MIN_KEYBOARD_HEIGHT_PERCENT + progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        ab.btnExportFullBackup.setOnClickListener { showExportBackupDialog() }
        ab.btnRestoreFullBackup.setOnClickListener { showRestoreBackupDialog() }

        ab.switchAccessibilityOneTap.setOnCheckedChangeListener { _, isChecked ->
            if (updatingAccessibilitySwitch) return@setOnCheckedChangeListener
            handleAccessibilitySwitchChanged(isChecked)
        }
        ab.btnOpenAppInfoForRestricted.setOnClickListener {
            openAppInfoForRestrictedSettings()
        }
        ab.btnOpenAccessibilityFromSettings.setOnClickListener {
            openSystemAccessibilitySettings()
        }

        ab.switchTempDebugMode.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                observability.enableTemporaryDebugMode()
                Toast.makeText(this, getString(R.string.diag_temp_debug_enabled), Toast.LENGTH_SHORT).show()
            } else {
                observability.disableTemporaryDebugMode()
            }
            refreshDiagnosticsCard()
        }
        ab.btnCopyDiagReport.setOnClickListener {
            val device = "${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
            val report = observability.buildSanitizedDiagnosticReport(
                appVersion = BuildConfig.VERSION_NAME,
                deviceSummary = device,
                activeScenarioPackId = repository.getActiveScenarioPackId(),
                config = repository.getConfig()
            )
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("cuekey_diagnostic_report", report))
            Toast.makeText(this, getString(R.string.diag_copied_toast), Toast.LENGTH_SHORT).show()
        }
        ab.btnClearDiagLogs.setOnClickListener {
            observability.clearEvents()
            refreshDiagnosticsCard()
            Toast.makeText(this, getString(R.string.diag_cleared_toast), Toast.LENGTH_SHORT).show()
        }

        ab.tvCurrentVersionBadge.text = "v${BuildConfig.VERSION_NAME}"
        ab.btnCheckAppUpdate.setOnClickListener {
            saveUpdateMirrorPrefixQuietly()
            checkUpdates(silent = false)
        }
        ab.btnSaveUpdateMirror.setOnClickListener {
            saveUpdateMirrorPrefixQuietly()
            Toast.makeText(this, getString(R.string.update_mirror_saved), Toast.LENGTH_SHORT).show()
        }
        ab.btnWeChatContactQr.setOnClickListener {
            showQrPreviewDialog(
                title = getString(R.string.support_dialog_contact_title),
                drawableResId = R.drawable.img_wechat_contact_qr
            )
        }
        ab.btnWeChatSponsorQr.setOnClickListener {
            showQrPreviewDialog(
                title = getString(R.string.support_dialog_sponsor_title),
                drawableResId = R.drawable.img_wechat_sponsor_qr
            )
        }
        loadAppearanceControls()
    }

    private fun showQrPreviewDialog(title: String, drawableResId: Int) {
        val dp = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (8 * dp).toInt())
        }
        val qrImage = ImageView(this).apply {
            setImageResource(drawableResId)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(
                (260 * dp).toInt(),
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val hintText = TextView(this).apply {
            text = getString(R.string.support_dialog_scan_hint)
            textSize = 12.5f
            gravity = android.view.Gravity.CENTER
            setTextColor(ThemeAndLocaleHelper.resolveColor(this@MainActivity, com.google.android.material.R.attr.colorOnSurfaceVariant))
            setPadding(0, (12 * dp).toInt(), 0, 0)
        }
        container.addView(qrImage)
        container.addView(hintText)

        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(container)
            .setPositiveButton(getString(R.string.support_btn_close), null)
            .show()
    }

    private fun saveUpdateMirrorPrefixQuietly() {
        val ab = appearanceBinding ?: return
        val prefix = ab.etUpdateMirrorPrefix.text?.toString()?.trim().orEmpty()
        val current = repository.getConfig()
        if (current.updateMirrorPrefix != prefix) {
            repository.saveConfig(current.copy(updateMirrorPrefix = prefix))
        }
    }

    private fun maybeRunSilentUpdateCheck() {
        val now = System.currentTimeMillis()
        if (!UpdateThrottle.shouldRunSilentCheck(repository.getLastSilentUpdateCheckMs(), now)) return
        repository.setLastSilentUpdateCheckMs(now)
        checkUpdates(silent = true)
    }

    private fun checkUpdates(silent: Boolean) {
        if (!silent) {
            appearanceBinding?.btnCheckAppUpdate?.isEnabled = false
            appearanceBinding?.tvUpdateStatus?.text = getString(R.string.update_checking)
        }
        val mirrorPrefix = repository.getConfig().updateMirrorPrefix
        val updateStartMs = System.currentTimeMillis()
        lifecycleScope.launch {
            val result = releaseUpdater.checkLatestRelease(
                currentVersion = BuildConfig.VERSION_NAME,
                mirrorPrefix = mirrorPrefix
            )
            val elapsedMs = (System.currentTimeMillis() - updateStartMs).coerceAtLeast(0L)
            observability.record(
                TelemetryEvent(
                    timestampMs = System.currentTimeMillis(),
                    entryType = TelemetryEntryType.UPDATE,
                    durationMs = elapsedMs,
                    model = "github-releases",
                    scenarioPackId = repository.getActiveScenarioPackId(),
                    httpStatus = if (result is UpdateCheckResult.Error) null else 200,
                    success = result !is UpdateCheckResult.Error,
                    errorSummary = (result as? UpdateCheckResult.Error)?.message.orEmpty()
                )
            )
            if (!silent) {
                appearanceBinding?.btnCheckAppUpdate?.isEnabled = true
            }
            when (result) {
                is UpdateCheckResult.UpdateAvailable -> {
                    discoveredUpdateRelease = result.release
                    binding.homeUpdateBanner.visibility = View.VISIBLE
                    binding.tvHomeUpdateBanner.text =
                        getString(R.string.update_available_banner, result.release.versionName)
                    appearanceBinding?.tvUpdateStatus?.text =
                        getString(R.string.update_available_banner, result.release.versionName)
                    if (!silent) {
                        showUpdateAvailableDialog(result.release)
                    }
                }
                is UpdateCheckResult.UpToDate -> {
                    discoveredUpdateRelease = null
                    binding.homeUpdateBanner.visibility = View.GONE
                    val msg = getString(R.string.update_up_to_date, result.currentVersion)
                    if (!silent) {
                        appearanceBinding?.tvUpdateStatus?.text = msg
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                    }
                }
                is UpdateCheckResult.Error -> {
                    if (!silent) {
                        appearanceBinding?.tvUpdateStatus?.text = result.message
                        Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun showUpdateAvailableDialog(release: ReleaseInfo) {
        val sizeText = ApkUpdateDownloader.formatBytes(release.apkSizeBytes)
        val notes = release.releaseNotes.ifBlank { release.apkName }.take(1200)
        val message = buildString {
            append("${release.apkName} ($sizeText)\n\n")
            append(notes)
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.update_available_title, release.versionName))
            .setMessage(message)
            .setPositiveButton(getString(R.string.update_btn_download_install)) { _, _ ->
                startApkDownloadAndInstall(release)
            }
            .setNeutralButton(getString(R.string.update_btn_open_browser)) { _, _ ->
                val url = release.htmlUrl.ifBlank { "https://github.com/shaojiaqi/CueKey/releases/latest" }
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            }
            .setNegativeButton(getString(R.string.update_btn_later), null)
            .show()
    }

    private fun startApkDownloadAndInstall(release: ReleaseInfo) {
        activeDownloadJob?.cancel()
        val dp = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * dp).toInt(), (16 * dp).toInt(), (22 * dp).toInt(), (8 * dp).toInt())
        }
        val progressBar = LinearProgressIndicator(this).apply {
            max = 100
            isIndeterminate = true
            trackThickness = (6 * dp).toInt()
            trackCornerRadius = (4 * dp).toInt()
        }
        val tvProgress = TextView(this).apply {
            text = getString(R.string.update_connecting)
            textSize = 13f
            setPadding(0, (12 * dp).toInt(), 0, 0)
        }
        container.addView(progressBar)
        container.addView(tvProgress)

        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.update_downloading_title, release.versionName))
            .setView(container)
            .setCancelable(false)
            .setNegativeButton(getString(R.string.update_btn_cancel_download)) { _, _ ->
                activeDownloadJob?.cancel()
                appearanceBinding?.tvUpdateStatus?.text = "已取消下载更新"
            }
            .create()
        dialog.show()

        activeDownloadJob = lifecycleScope.launch {
            try {
                val mirrorPrefix = repository.getConfig().updateMirrorPrefix
                val effectiveUrl = GitHubReleaseUpdater.applyMirrorPrefix(release.apkDownloadUrl, mirrorPrefix)
                val downloadResult = ApkUpdateDownloader.downloadApk(
                    context = applicationContext,
                    downloadUrl = effectiveUrl,
                    assetName = release.apkName,
                    expectedSizeBytes = release.apkSizeBytes
                ) { downloaded, total, percent ->
                    runOnUiThread {
                        if (total > 0L && percent in 0..100) {
                            progressBar.setProgressCompat(percent, true)
                            tvProgress.text =
                                "${ApkUpdateDownloader.formatBytes(downloaded)} / ${ApkUpdateDownloader.formatBytes(total)} ($percent%)"
                        } else {
                            if (!progressBar.isIndeterminate) {
                                progressBar.visibility = View.INVISIBLE
                                progressBar.isIndeterminate = true
                                progressBar.visibility = View.VISIBLE
                            }
                            tvProgress.text = "已下载 ${ApkUpdateDownloader.formatBytes(downloaded)}…"
                        }
                    }
                }
                dialog.dismiss()
                downloadResult
                    .onSuccess { apkFile ->
                        appearanceBinding?.tvUpdateStatus?.text = "安装包已就绪，正在唤起系统安装器…"
                        launchApkInstaller(apkFile)
                    }
                    .onFailure { err ->
                        val msg = err.message ?: "下载失败，请稍后重试"
                        appearanceBinding?.tvUpdateStatus?.text = msg
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                    }
            } catch (_: CancellationException) {
                if (dialog.isShowing) dialog.dismiss()
            }
        }
    }

    private fun launchApkInstaller(apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            pendingInstallApkFile = apkFile
            Toast.makeText(this, getString(R.string.update_install_perm_needed), Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:$packageName")
            )
            unknownSourcesPermissionLauncher.launch(intent)
            return
        }
        try {
            val installIntent = ApkUpdateDownloader.buildInstallIntent(this, apkFile)
            startActivity(installIntent)
        } catch (e: Exception) {
            val msg = "无法唤起系统安装器：${e.message ?: "未知错误"}"
            appearanceBinding?.tvUpdateStatus?.text = msg
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun updateThemeMode(mode: ThemeMode) {
        val current = repository.getConfig()
        if (current.themeMode == mode) return
        repository.saveConfig(current.copy(themeMode = mode))
        ThemeAndLocaleHelper.applyNightMode(mode)
        recreate()
    }

    private fun updateColorPalette(palette: ColorPalette) {
        val current = repository.getConfig()
        if (current.colorPalette == palette) return
        repository.saveConfig(current.copy(colorPalette = palette))
        recreate()
    }

    private fun updateAppLanguage(lang: AppLanguage) {
        val current = repository.getConfig()
        if (current.appLanguage == lang) return
        repository.saveConfig(current.copy(appLanguage = lang))
        ThemeAndLocaleHelper.applyAppLanguage(lang)
        recreate()
    }

    private fun loadAppearanceControls() {
        val ab = appearanceBinding ?: return
        val config = repository.getConfig()
        stylePillGroup(
            listOf(
                (config.themeMode == ThemeMode.SYSTEM) to ab.btnThemeSystem,
                (config.themeMode == ThemeMode.LIGHT) to ab.btnThemeLight,
                (config.themeMode == ThemeMode.DARK) to ab.btnThemeDark
            )
        )
        stylePillGroup(
            listOf(
                (config.colorPalette == ColorPalette.DYNAMIC) to ab.btnPaletteDynamic,
                (config.colorPalette == ColorPalette.SLATE_BLUE) to ab.btnPaletteSlate,
                (config.colorPalette == ColorPalette.WARM_PAPER) to ab.btnPaletteWarm
            )
        )
        stylePillGroup(
            listOf(
                (config.appLanguage == AppLanguage.ZH_CN) to ab.btnAppLangZhCn,
                (config.appLanguage == AppLanguage.ZH_HK) to ab.btnAppLangZhHk,
                (config.appLanguage == AppLanguage.EN) to ab.btnAppLangEn
            )
        )
        renderKeyboardHeightUi(config.normalizedKeyboardHeightPercent())
        refreshAccessibilityCaptureCard()
        ab.tvCurrentVersionBadge.text = "v${BuildConfig.VERSION_NAME}"
        if (ab.etUpdateMirrorPrefix.text?.toString().orEmpty() != config.updateMirrorPrefix) {
            ab.etUpdateMirrorPrefix.setText(config.updateMirrorPrefix)
        }
        refreshDiagnosticsCard()
    }

    private fun refreshDiagnosticsCard() {
        val ab = appearanceBinding ?: return
        val summary = observability.summarize()
        val debugActive = observability.isDebugModeActive()
        ab.switchTempDebugMode.setOnCheckedChangeListener(null)
        ab.switchTempDebugMode.isChecked = debugActive
        ab.switchTempDebugMode.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                observability.enableTemporaryDebugMode()
                Toast.makeText(this, getString(R.string.diag_temp_debug_enabled), Toast.LENGTH_SHORT).show()
            } else {
                observability.disableTemporaryDebugMode()
            }
            refreshDiagnosticsCard()
        }

        if (summary.totalEvents == 0) {
            ab.tvDiagSummary.text = getString(R.string.diag_empty_summary)
        } else {
            val totalTokens = summary.totalPromptTokens + summary.totalCompletionTokens
            val errPart = if (summary.recentErrors.isNotEmpty()) {
                "\n最近失败：${summary.recentErrors.last()}"
            } else {
                ""
            }
            ab.tvDiagSummary.text = getString(
                R.string.diag_summary_format,
                summary.totalEvents,
                summary.successCount,
                summary.failureCount,
                summary.avgDurationMs,
                totalTokens,
                summary.cacheHitCount,
                summary.fallbackCount
            ) + errPart
        }

        if (debugActive) {
            val remMin = ((observability.debugModeRemainingMs() + 59_999L) / 60_000L).coerceAtLeast(1L)
            ab.tvDiagPrivacyNote.text = getString(R.string.diag_privacy_note_debug_on, remMin)
        } else {
            ab.tvDiagPrivacyNote.text = getString(R.string.diag_privacy_note)
        }
    }

    private fun applyAndSaveKeyboardHeight(percent: Int) {
        val saved = repository.setKeyboardHeightPercent(percent).normalizedKeyboardHeightPercent()
        renderKeyboardHeightUi(saved)
    }

    private fun renderKeyboardHeightUi(percent: Int) {
        val ab = appearanceBinding ?: return
        val clamped = AiConfig.clampKeyboardHeightPercent(percent)
        val label = KeyboardHeightCalculator.presetLabel(clamped)
        ab.tvKeyboardHeightValue.text = "$clamped% · $label"

        updatingHeightSeekBar = true
        ab.seekBarKeyboardHeight.progress = clamped - AiConfig.MIN_KEYBOARD_HEIGHT_PERCENT
        updatingHeightSeekBar = false

        stylePillGroup(
            listOf(
                (clamped == AiConfig.COMPACT_KEYBOARD_HEIGHT_PERCENT) to ab.btnHeightCompact,
                (clamped == AiConfig.DEFAULT_KEYBOARD_HEIGHT_PERCENT) to ab.btnHeightStandard,
                (clamped == AiConfig.SPACIOUS_KEYBOARD_HEIGHT_PERCENT) to ab.btnHeightSpacious
            )
        )
    }

    private fun handleAccessibilityReturnIfNeeded() {
        if (!pendingAccessibilitySetupReturn) return
        val currentConfig = repository.getConfig()
        val osReady = ScreenCaptureAccessibilityService.isEnabled() ||
            ScreenCaptureAccessibilityService.isEnabledInSystemSettings(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && osReady) {
            if (currentConfig.oneTapCapturePreference != OneTapCapturePreference.FOLLOW_SYSTEM) {
                repository.saveConfig(
                    currentConfig.copy(oneTapCapturePreference = OneTapCapturePreference.FOLLOW_SYSTEM)
                )
            }
            pendingAccessibilitySetupReturn = false
            Toast.makeText(this, getString(R.string.a11y_toast_enabled_auto), Toast.LENGTH_LONG).show()
            if (!ScreenCaptureAccessibilityService.isEnabled()) {
                binding.root.postDelayed({
                    if (!isDestroyed && !isFinishing) {
                        refreshHomeStatus()
                        refreshAccessibilityCaptureCard()
                    }
                }, 450L)
            }
        }
    }

    private fun handleAccessibilityEnableEntry() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Toast.makeText(this, getString(R.string.a11y_toast_unsupported), Toast.LENGTH_LONG).show()
            return
        }
        val current = repository.getConfig()
        val status = ScreenCaptureAccessibilityService.resolveStatus(this, current.oneTapCapturePreference)
        if (status == AccessibilityCaptureStatus.PAUSED_IN_APP) {
            repository.saveConfig(current.copy(oneTapCapturePreference = OneTapCapturePreference.FOLLOW_SYSTEM))
            refreshHomeStatus()
            refreshAccessibilityCaptureCard()
            Toast.makeText(this, getString(R.string.a11y_toast_resumed), Toast.LENGTH_SHORT).show()
            return
        }
        showAccessibilityOneTapGuideDialog()
    }

    private fun handleAccessibilitySwitchChanged(isChecked: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Toast.makeText(this, getString(R.string.a11y_toast_unsupported), Toast.LENGTH_LONG).show()
            refreshAccessibilityCaptureCard()
            return
        }
        val current = repository.getConfig()
        val status = ScreenCaptureAccessibilityService.resolveStatus(this, current.oneTapCapturePreference)
        if (isChecked) {
            when (status) {
                AccessibilityCaptureStatus.ACTIVE -> Unit
                AccessibilityCaptureStatus.PAUSED_IN_APP -> {
                    repository.saveConfig(
                        current.copy(oneTapCapturePreference = OneTapCapturePreference.FOLLOW_SYSTEM)
                    )
                    refreshHomeStatus()
                    refreshAccessibilityCaptureCard()
                    Toast.makeText(this, getString(R.string.a11y_toast_resumed), Toast.LENGTH_SHORT).show()
                }
                AccessibilityCaptureStatus.DISABLED,
                AccessibilityCaptureStatus.SERVICE_DISCONNECTED,
                AccessibilityCaptureStatus.UNSUPPORTED_OS -> {
                    // Keep switch synced to real OS state until user actually enables the service
                    refreshAccessibilityCaptureCard()
                    showAccessibilityOneTapGuideDialog()
                }
            }
        } else {
            if (current.oneTapCapturePreference != OneTapCapturePreference.DISABLED_BY_USER) {
                repository.saveConfig(
                    current.copy(oneTapCapturePreference = OneTapCapturePreference.DISABLED_BY_USER)
                )
            }
            pendingAccessibilitySetupReturn = false
            refreshHomeStatus()
            refreshAccessibilityCaptureCard()
            Toast.makeText(this, getString(R.string.a11y_toast_paused), Toast.LENGTH_LONG).show()
        }
    }

    private fun showAccessibilityOneTapGuideDialog() {
        val showRestricted = AccessibilityCapturePolicy.shouldShowRestrictedSettingsGuide(
            sdkInt = Build.VERSION.SDK_INT,
            installerPackageName = ScreenCaptureAccessibilityService.getInstallerPackageName(this)
        )
        val body = getString(
            if (showRestricted) R.string.a11y_dialog_body_restricted else R.string.a11y_dialog_body_standard
        )
        val builder = AlertDialog.Builder(this)
            .setTitle(getString(R.string.a11y_dialog_title))
            .setMessage(body)
            .setPositiveButton(getString(R.string.a11y_dialog_btn_a11y)) { _, _ ->
                openSystemAccessibilitySettings()
            }
            .setNegativeButton(getString(R.string.a11y_dialog_btn_later), null)
        if (showRestricted) {
            builder.setNeutralButton(getString(R.string.a11y_dialog_btn_app_info)) { _, _ ->
                openAppInfoForRestrictedSettings()
            }
        }
        builder.show()
    }

    private fun openAppInfoForRestrictedSettings() {
        pendingAccessibilitySetupReturn = true
        val current = repository.getConfig()
        if (current.oneTapCapturePreference != OneTapCapturePreference.FOLLOW_SYSTEM) {
            repository.saveConfig(current.copy(oneTapCapturePreference = OneTapCapturePreference.FOLLOW_SYSTEM))
        }
        Toast.makeText(this, getString(R.string.a11y_toast_app_info_hint), Toast.LENGTH_LONG).show()
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
        )
    }

    private fun openSystemAccessibilitySettings() {
        pendingAccessibilitySetupReturn = true
        val current = repository.getConfig()
        if (current.oneTapCapturePreference != OneTapCapturePreference.FOLLOW_SYSTEM) {
            repository.saveConfig(current.copy(oneTapCapturePreference = OneTapCapturePreference.FOLLOW_SYSTEM))
        }
        Toast.makeText(this, getString(R.string.a11y_toast_a11y_hint), Toast.LENGTH_LONG).show()
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun refreshAccessibilityCaptureCard() {
        val ab = appearanceBinding ?: return
        val config = repository.getConfig()
        val status = ScreenCaptureAccessibilityService.resolveStatus(this, config.oneTapCapturePreference)
        val showRestricted = AccessibilityCapturePolicy.shouldShowRestrictedSettingsGuide(
            sdkInt = Build.VERSION.SDK_INT,
            installerPackageName = ScreenCaptureAccessibilityService.getInstallerPackageName(this)
        )

        updatingAccessibilitySwitch = true
        ab.switchAccessibilityOneTap.isEnabled = status != AccessibilityCaptureStatus.UNSUPPORTED_OS
        ab.switchAccessibilityOneTap.isChecked = status == AccessibilityCaptureStatus.ACTIVE
        updatingAccessibilitySwitch = false

        val badgeRes = when (status) {
            AccessibilityCaptureStatus.ACTIVE -> R.string.a11y_badge_active
            AccessibilityCaptureStatus.PAUSED_IN_APP -> R.string.a11y_badge_paused
            AccessibilityCaptureStatus.SERVICE_DISCONNECTED -> R.string.a11y_badge_disconnected
            AccessibilityCaptureStatus.DISABLED -> R.string.a11y_badge_disabled
            AccessibilityCaptureStatus.UNSUPPORTED_OS -> R.string.a11y_badge_unsupported
        }
        ab.tvAccessibilityBadge.text = getString(badgeRes)
        when (status) {
            AccessibilityCaptureStatus.ACTIVE -> {
                ab.tvAccessibilityBadge.setBackgroundResource(R.drawable.bg_chip_recommended)
                ab.tvAccessibilityBadge.setTextColor(
                    ThemeAndLocaleHelper.resolveColor(this, com.google.android.material.R.attr.colorOnPrimaryContainer)
                )
            }
            AccessibilityCaptureStatus.SERVICE_DISCONNECTED -> {
                ab.tvAccessibilityBadge.setBackgroundResource(R.drawable.bg_badge_risk_mid)
                ab.tvAccessibilityBadge.setTextColor(ContextCompat.getColor(this, R.color.risk_mid_text))
            }
            else -> {
                ab.tvAccessibilityBadge.setBackgroundResource(R.drawable.bg_badge_neutral)
                ab.tvAccessibilityBadge.setTextColor(
                    ThemeAndLocaleHelper.resolveColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant)
                )
            }
        }

        val supportedOs = status != AccessibilityCaptureStatus.UNSUPPORTED_OS
        ab.accessibilityRestrictedGuideBox.visibility =
            if (supportedOs && showRestricted && status != AccessibilityCaptureStatus.ACTIVE) {
                View.VISIBLE
            } else {
                View.GONE
            }
        ab.btnOpenAppInfoForRestricted.visibility =
            if (supportedOs && showRestricted) View.VISIBLE else View.GONE
        ab.btnOpenAccessibilityFromSettings.visibility =
            if (supportedOs) View.VISIBLE else View.GONE
        ab.btnOpenAccessibilityFromSettings.text = getString(
            if (showRestricted) R.string.a11y_btn_open_a11y_step2 else R.string.a11y_btn_open_a11y_direct
        )
    }

    private fun showExportBackupDialog() {
        AlertDialog.Builder(this)
            .setTitle("导出全部本地数据（不含 API Key）")
            .setItems(arrayOf("复制备份 JSON 到剪贴板", "保存为 .json 文件")) { _, which ->
                if (which == 0) {
                    val backupJson = repository.exportLocalBackupJson()
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("cuekey_backup", backupJson))
                    appearanceBinding?.tvBackupStatus?.text = "已复制全部配置与档案备份到剪贴板（不含 API Key）"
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
                ThemeAndLocaleHelper.applyNightMode(bundle.config.themeMode)
                ThemeAndLocaleHelper.applyAppLanguage(bundle.config.appLanguage)
                refreshHomeStatus()
                loadAppearanceControls()
                loadModelForm()
                loadSelfProfileForm()
                renderPersonasList()
                renderTonesList()
                appearanceBinding?.tvBackupStatus?.text =
                    "恢复成功：${bundle.scenarioPacks.size} 个场景包、${bundle.personas.size} 个对象档案（原有 API Key 未受影响）"
                Toast.makeText(this, "本地数据备份恢复成功", Toast.LENGTH_SHORT).show()
            }
            .onFailure { err ->
                Toast.makeText(this, err.message ?: "恢复失败", Toast.LENGTH_LONG).show()
            }
    }

    private fun stylePillGroup(items: List<Pair<Boolean, TextView>>) {
        val colorOnPrimary = ThemeAndLocaleHelper.resolveColor(this, com.google.android.material.R.attr.colorOnPrimary)
        val colorOnSurface = ThemeAndLocaleHelper.resolveColor(this, com.google.android.material.R.attr.colorOnSurface)
        for ((selected, view) in items) {
            if (selected) {
                view.setBackgroundResource(R.drawable.bg_chip_selected)
                view.setTextColor(colorOnPrimary)
            } else {
                view.setBackgroundResource(R.drawable.bg_chip_default)
                view.setTextColor(colorOnSurface)
            }
        }
    }

    private fun makeActionLink(label: String, onClick: () -> Unit): TextView {
        val dp = resources.displayMetrics.density
        val colorPrimary = ThemeAndLocaleHelper.resolveColor(this, com.google.android.material.R.attr.colorPrimary)
        return TextView(this).apply {
            text = label
            textSize = 12.5f
            setTextColor(colorPrimary)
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
