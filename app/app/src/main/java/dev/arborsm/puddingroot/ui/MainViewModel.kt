package dev.arborsm.puddingroot.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.arborsm.puddingroot.adb.LocalAdb
import dev.arborsm.puddingroot.manager.ManagerRelease
import dev.arborsm.puddingroot.notify.LiveIsland
import dev.arborsm.puddingroot.pairing.PairingService
import dev.arborsm.puddingroot.pairing.PairingState
import dev.arborsm.puddingroot.pairing.PairingStatus
import dev.arborsm.puddingroot.root.OtaBlocker
import dev.arborsm.puddingroot.root.RootEngine
import dev.arborsm.puddingroot.update.AppUpdate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.pudding.ui.ThemeMode
import java.io.File
import java.io.IOException

sealed interface KsuUpdateState {
    data object Idle : KsuUpdateState
    data object Checking : KsuUpdateState
    data class UpToDate(val version: String, val manual: Boolean) : KsuUpdateState
    data class Available(val latestVersion: String, val hasLkmAsset: Boolean) : KsuUpdateState
    data class Error(val message: String) : KsuUpdateState
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    /** 主页核心按钮的状态机：当前该推进哪一步由这里决定。 */
    enum class Stage { RUNNING, WIRELESS_OFF, PAIRING, PAIR_REQUIRED, MANAGER_REQUIRED, READY, DONE }

    /** 应用自身更新检查状态。 */
    sealed interface UpdateState {
        data object Idle : UpdateState
        data object Checking : UpdateState
        data class UpToDate(val manual: Boolean) : UpdateState
        data class Available(val release: AppUpdate.Release, val dismissedBanner: Boolean = false) : UpdateState
        data class Downloading(val release: AppUpdate.Release, val phase: String, val progress: Float?) : UpdateState
        data class Error(val message: String) : UpdateState
    }

    /** 从成功日志里提取的验收摘要，用于在主页展示关键指标。 */
    data class VerificationSummary(
        val lkmVersion: String? = null,
        val selinux: String? = null,
        val crowned: Boolean = false,
    )

    data class UiState(
        val device: DeviceState = DeviceState(false, false, null, ""),
        /** 获取 root 的当前阶段，null 表示空闲。 */
        val phase: String? = null,
        /** 确定的进度（0..1），如管理器下载或资源部署；null 表示不确定进度。 */
        val progress: Float? = null,
        /** 获取 root 过程中的实时已耗时（秒）。 */
        val elapsedSeconds: Int = 0,
        val log: List<String> = emptyList(),
        val outcome: RootEngine.Outcome? = null,
        /** 配对服务实时状态。 */
        val pairingStatus: PairingStatus = PairingStatus.Idle,
        /** 是否曾经配对成功过（仅用于提示，实际能否连接以运行结果为准）。 */
        val everPaired: Boolean = false,
        /** 是否允许本应用发通知。配对要在通知里输入配对码，所以这是前提。 */
        val notificationsAllowed: Boolean = true,
        /** 多项关键系统权限的实时状态（通知 / 超级岛 / 后台弹出 / 安装未知应用）。 */
        val permissions: PermissionStatus = PermissionStatus(),
        /** 用户是否暂时收起了主页的权限引导提示条。 */
        val permissionsHintDismissed: Boolean = false,
        /** 下载/校验/拉起管理器安装器时的阶段，null 表示空闲。 */
        val managerPhase: String? = null,
        val message: String? = null,
        /** 用户偏好设置。 */
        val keepScreenOn: Boolean = true,
        val autoOpenManager: Boolean = false,
        val autoDisableWireless: Boolean = true,
        val liveIslandEnabled: Boolean = true,
        val autoCheckUpdates: Boolean = true,
        val themeMode: ThemeMode = ThemeMode.SYSTEM,
        /** 当前实际会加载的 KernelSU LKM 版本（内置基线或手机端最新更新）。 */
        val activeLkmVersion: String = "3.3.2",
        /** KernelSU 检查更新状态。 */
        val ksuUpdateState: KsuUpdateState = KsuUpdateState.Idle,
        /** HyperOS 系统更新弹窗屏蔽状态（实时读取自系统 PackageManager）。 */
        val otaBlocked: Boolean = false,
        val otaBusy: Boolean = false,
        /** 应用自更新状态。 */
        val updateState: UpdateState = UpdateState.Idle,
    ) {
        val pairing: Boolean get() = pairingStatus.active
        val running: Boolean get() = phase != null
        val busy: Boolean get() = running || managerPhase != null
        val needsReboot: Boolean
            get() = (outcome as? RootEngine.Outcome.ScriptFailed)
                ?.let { RootEngine.needsReboot(it.rc, log) } == true
        val verification: VerificationSummary?
            get() = if (outcome is RootEngine.Outcome.Success) parseVerification(log) else null
        val hasAvailableUpdate: Boolean
            get() = updateState is UpdateState.Available || ksuUpdateState is KsuUpdateState.Available
        val stage: Stage
            get() = when {
                busy -> Stage.RUNNING
                pairing -> Stage.PAIRING
                outcome is RootEngine.Outcome.Success -> Stage.DONE
                !device.wirelessDebuggingEnabled -> Stage.WIRELESS_OFF
                !everPaired -> Stage.PAIR_REQUIRED
                !device.managerInstalled -> Stage.MANAGER_REQUIRED
                else -> Stage.READY
            }
    }

    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val engine = RootEngine(app)
    private var probeJob: Job? = null
    private var lastProbeMs = 0L
    private val savedThisBoot = isSavedInCurrentKernelBoot()
    private val savedLog = if (savedThisBoot) {
        prefs.getString(KEY_LAST_LOG, null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()
    } else {
        emptyList()
    }

    private val wifiObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            refresh()
        }
    }

    private val _state = MutableStateFlow(
        UiState(
            log = savedLog,
            outcome = if (savedThisBoot) decodeOutcome(prefs.getString(KEY_LAST_OUTCOME, null), savedLog) else null,
            activeLkmVersion = ManagerRelease.activeLkmVersion(app),
            otaBlocked = OtaBlocker.isBlocked(app),
            keepScreenOn = prefs.getBoolean(KEY_PREF_KEEP_SCREEN_ON, true),
            autoOpenManager = prefs.getBoolean(KEY_PREF_AUTO_OPEN_MANAGER, false),
            autoDisableWireless = prefs.getBoolean(KEY_PREF_AUTO_DISABLE_WIRELESS, true),
            liveIslandEnabled = prefs.getBoolean(KEY_PREF_LIVE_ISLAND, true),
            autoCheckUpdates = prefs.getBoolean(KEY_PREF_AUTO_CHECK_UPDATES, true),
            permissionsHintDismissed = prefs.getBoolean(KEY_PERM_HINT_DISMISSED, false),
            themeMode = runCatching {
                ThemeMode.valueOf(prefs.getString(KEY_PREF_THEME_MODE, ThemeMode.SYSTEM.name) ?: ThemeMode.SYSTEM.name)
            }.getOrDefault(ThemeMode.SYSTEM),
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    init {
        refresh()
        runCatching {
            app.contentResolver.registerContentObserver(Status.ADB_WIFI_URI, false, wifiObserver)
        }
        viewModelScope.launch {
            PairingService.status.collect { status ->
                _state.update { current ->
                    when (status) {
                        is PairingStatus.Succeeded -> {
                            // 配对成功后立刻清掉旧的连接/未配对失败态，避免主页仍残留配对错误提示
                            val clearedOutcome = if (current.outcome is RootEngine.Outcome.ConnectionFailed) {
                                prefs.edit().remove(KEY_LAST_OUTCOME).apply()
                                null
                            } else {
                                current.outcome
                            }
                            current.copy(
                                pairingStatus = status,
                                everPaired = true,
                                outcome = clearedOutcome,
                                message = null,
                            )
                        }
                        is PairingStatus.Failed -> current.copy(
                            pairingStatus = status,
                            message = status.message,
                        )
                        else -> current.copy(pairingStatus = status)
                    }
                }
                if (status is PairingStatus.Succeeded || status is PairingStatus.Failed) {
                    refresh()
                }
            }
        }
        if (_state.value.autoCheckUpdates) {
            checkAppUpdate(manual = false)
            checkKsuUpdate(manual = false)
        }
    }

    override fun onCleared() {
        runCatching { getApplication<Application>().contentResolver.unregisterContentObserver(wifiObserver) }
        super.onCleared()
    }

    fun refresh() {
        val ctx = getApplication<Application>()
        val device = Status.read(ctx)
        val perms = Status.readPermissions(ctx)
        val paired = PairingState.isPaired(ctx)
        _state.update { current ->
            val staleUnpaired = paired &&
                current.outcome is RootEngine.Outcome.ConnectionFailed &&
                current.outcome.reason == RootEngine.Outcome.Reason.UNPAIRED
            if (staleUnpaired) {
                prefs.edit().remove(KEY_LAST_OUTCOME).apply()
            }
            current.copy(
                device = device,
                pairingStatus = PairingService.status.value,
                everPaired = paired,
                outcome = if (staleUnpaired) null else current.outcome,
                notificationsAllowed = perms.notificationsAllowed,
                permissions = perms,
                activeLkmVersion = ManagerRelease.activeLkmVersion(ctx),
                otaBlocked = OtaBlocker.isBlocked(ctx),
            )
        }
        if (device.wirelessDebuggingEnabled && paired && !_state.value.busy && !_state.value.pairing) {
            schedulePairingProbe()
        }
    }

    /**
     * 后台静默探测配对是否仍有效：若用户在系统设置中删除了已配对设备或撤销了调试授权，
     * 能及时发现并自动将界面从「已配对」回退到「待配对」。
     */
    private fun schedulePairingProbe() {
        val now = SystemClock.elapsedRealtime()
        if (probeJob?.isActive == true || now - lastProbeMs < PROBE_INTERVAL_MS) return
        lastProbeMs = now
        val ctx = getApplication<Application>()
        probeJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                LocalAdb(ctx).probePaired(timeoutMs = 2_500L)
            }
            if (result == LocalAdb.ProbeResult.UNPAIRED && !_state.value.busy && !_state.value.pairing) {
                PairingState.clear(ctx)
                _state.update { it.copy(everPaired = false) }
            }
        }
    }

    /** 主按钮：按当前步骤决定做什么，避免在缺条件时直接跑脚本。 */
    fun primary() {
        when (_state.value.stage) {
            Stage.WIRELESS_OFF -> openDeveloperOptions()
            Stage.PAIR_REQUIRED -> startPairing()
            Stage.MANAGER_REQUIRED -> installManager(forceUpdate = false)
            Stage.READY -> run()
            Stage.DONE -> openManager()
            Stage.PAIRING, Stage.RUNNING -> Unit
        }
    }

    /** 获取 root。只有配对、无线调试、管理器都就绪时才真正运行。 */
    fun run() {
        probeJob?.cancel()
        val ctx = getApplication<Application>()
        val current = _state.value
        if (current.busy) return
        if (current.stage != Stage.READY) {
            val why = when (current.stage) {
                Stage.DONE -> "本次开机已经获取 root，重启后可再次运行。"
                Stage.WIRELESS_OFF -> "先打开无线调试。"
                Stage.PAIR_REQUIRED -> "先完成配对。"
                Stage.PAIRING -> "配对还在进行。"
                Stage.MANAGER_REQUIRED -> "先安装 KernelSU 管理器。"
                Stage.RUNNING -> "正在处理中。"
                Stage.READY -> "条件已就绪。"
            }
            _state.update { it.copy(message = why) }
            return
        }
        _state.update {
            it.copy(
                phase = "正在发现无线调试端口",
                progress = null,
                elapsedSeconds = 0,
                log = emptyList(),
                outcome = null,
                message = null,
            )
        }
        viewModelScope.launch {
            val startMs = SystemClock.elapsedRealtime()
            val startWallMs = System.currentTimeMillis()
            val islandOn = _state.value.liveIslandEnabled && _state.value.notificationsAllowed
            if (islandOn) {
                LiveIsland.showRootProgress(
                    context = ctx,
                    chipText = "连接中",
                    title = "正在获取临时 Root",
                    detail = "正在发现本机无线调试端口",
                    showChronometer = true,
                    startWallTimeMs = startWallMs,
                )
            }
            val timerJob: Job = launch {
                while (true) {
                    delay(1_000)
                    val sec = ((SystemClock.elapsedRealtime() - startMs) / 1_000L).toInt()
                    _state.update { it.copy(elapsedSeconds = sec) }
                }
            }
            try {
                var lastIslandChip = "连接中"
                val outcome = engine.run(
                    disableWirelessOnSuccess = _state.value.autoDisableWireless,
                ) { step ->
                    when (step) {
                        is RootEngine.Step.Connecting -> {
                            val label = if (step.port != null) "连接无线调试（端口 ${step.port}）" else "正在发现无线调试端口"
                            _state.update { it.copy(phase = label, progress = null) }
                            if (islandOn && step.port != null) {
                                LiveIsland.showRootProgress(
                                    context = ctx,
                                    chipText = "已连接",
                                    title = "正在获取临时 Root",
                                    detail = label,
                                    showChronometer = true,
                                    startWallTimeMs = startWallMs,
                                )
                            }
                        }
                        is RootEngine.Step.Deploying -> {
                            val fraction = (step.index.toFloat() / step.total.coerceAtLeast(1)).coerceIn(0f, 1f)
                            val label = if (step.skipped) {
                                "检查资源 ${step.index}/${step.total}：${step.name}"
                            } else {
                                "传输资源 ${step.index}/${step.total}：${step.name}"
                            }
                            _state.update { it.copy(phase = label, progress = fraction) }
                            if (islandOn) {
                                LiveIsland.showRootProgress(
                                    context = ctx,
                                    chipText = "部署 ${step.index}/${step.total}",
                                    title = "正在部署设备资源",
                                    detail = label,
                                    progressPercent = (fraction * 100).toInt(),
                                )
                            }
                        }
                        is RootEngine.Step.Running -> _state.update {
                            val nextPhase = parseScriptPhase(step.line) ?: it.phase ?: "执行脚本"
                            if (islandOn) {
                                val chip = parseIslandChip(step.line)
                                if (chip != null && chip != lastIslandChip) {
                                    lastIslandChip = chip
                                    LiveIsland.showRootProgress(
                                        context = ctx,
                                        chipText = chip,
                                        title = "正在获取临时 Root",
                                        detail = nextPhase,
                                        showChronometer = true,
                                        startWallTimeMs = startWallMs,
                                    )
                                }
                            }
                            it.copy(
                                phase = nextPhase,
                                progress = null,
                                log = it.log + step.line,
                            )
                        }
                    }
                }
                if (islandOn) {
                    when (outcome) {
                        is RootEngine.Outcome.Success -> LiveIsland.showRootFinished(
                            context = ctx,
                            success = true,
                            title = "临时 Root 已生效",
                            detail = "KernelSU 与管理器均已就绪",
                        )
                        is RootEngine.Outcome.ScriptFailed -> LiveIsland.showRootFinished(
                            context = ctx,
                            success = false,
                            title = "获取 Root 未完成",
                            detail = outcome.hint,
                        )
                        is RootEngine.Outcome.ConnectionFailed -> LiveIsland.cancelRootProgress(ctx)
                    }
                }
                var hint: String? = null
                if (outcome is RootEngine.Outcome.ConnectionFailed && outcome.reason == RootEngine.Outcome.Reason.UNPAIRED) {
                    PairingState.clear(ctx)
                    hint = "配对已失效（撤销过调试授权会清掉配对），请重新配对。"
                }
                val kept = _state.value.log.takeLast(KEEP_LOG_LINES)
                _state.update {
                    it.copy(
                        phase = null,
                        progress = null,
                        outcome = outcome,
                        message = hint,
                        log = kept,
                    )
                }
                val token = Status.kernelBootToken()
                prefs.edit()
                    .putString(KEY_LAST_LOG, kept.joinToString("\n"))
                    .putString(KEY_LAST_OUTCOME, encodeOutcome(outcome))
                    .putString(KEY_LAST_BOOT_ID, token.bootId)
                    .putLong(KEY_LAST_BOOT_ELAPSED, token.elapsedMs)
                    .putLong(KEY_LAST_BOOT_EPOCH, token.bootEpochMs)
                    .apply()
                refresh()
                if (outcome is RootEngine.Outcome.Success && _state.value.autoOpenManager) {
                    openManager()
                }
            } finally {
                timerJob.cancel()
            }
        }
    }

    /** 检查 GitHub Releases 上的应用新版本；[manual]=false 时出错静默，不打扰离线启动。 */
    fun checkAppUpdate(manual: Boolean) {
        val cur = _state.value.updateState
        if (cur is UpdateState.Checking || cur is UpdateState.Downloading) return
        if (manual) {
            _state.update { it.copy(updateState = UpdateState.Checking) }
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { AppUpdate.checkLatest() }
            }
            result.onSuccess { check ->
                _state.update {
                    val next = when (check) {
                        is AppUpdate.CheckResult.UpdateAvailable -> UpdateState.Available(check.release)
                        is AppUpdate.CheckResult.UpToDate -> UpdateState.UpToDate(manual = manual)
                    }
                    it.copy(updateState = next)
                }
            }.onFailure { e ->
                Log.w(TAG, "update check failed", e)
                if (manual) {
                    _state.update {
                        it.copy(updateState = UpdateState.Error("检查更新失败：${e.message ?: e.javaClass.simpleName}"))
                    }
                }
            }
        }
    }

    /** 下载并拉起系统安装器安装应用新版本。 */
    fun downloadAndInstallAppUpdate() {
        val available = _state.value.updateState as? UpdateState.Available ?: return
        val release = available.release
        val ctx = getApplication<Application>()
        _state.update {
            it.copy(updateState = UpdateState.Downloading(release, "准备下载 v${release.version}", 0f))
        }
        viewModelScope.launch {
            val error = runCatching {
                val apk = withContext(Dispatchers.IO) {
                    AppUpdate.download(ctx, release) { phase, progress ->
                        _state.update {
                            it.copy(updateState = UpdateState.Downloading(release, phase, progress))
                        }
                    }
                }
                launchInstaller(ctx, apk)
            }.exceptionOrNull()
            if (error != null) {
                Log.w(TAG, "app update download failed", error)
                _state.update {
                    it.copy(updateState = UpdateState.Error("更新失败：${error.message ?: error.javaClass.simpleName}"))
                }
            } else {
                _state.update { it.copy(updateState = UpdateState.Available(release, dismissedBanner = true)) }
            }
        }
    }

    fun dismissUpdateBanner() {
        _state.update {
            val cur = it.updateState
            if (cur is UpdateState.Available) {
                it.copy(updateState = cur.copy(dismissedBanner = true))
            } else {
                it
            }
        }
    }

    fun setKeepScreenOn(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PREF_KEEP_SCREEN_ON, enabled).apply()
        _state.update { it.copy(keepScreenOn = enabled) }
    }

    fun setAutoOpenManager(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PREF_AUTO_OPEN_MANAGER, enabled).apply()
        _state.update { it.copy(autoOpenManager = enabled) }
    }

    fun setAutoDisableWireless(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PREF_AUTO_DISABLE_WIRELESS, enabled).apply()
        _state.update { it.copy(autoDisableWireless = enabled) }
    }

    fun setLiveIslandEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PREF_LIVE_ISLAND, enabled).apply()
        _state.update { it.copy(liveIslandEnabled = enabled) }
        if (!enabled) LiveIsland.cancelRootProgress(getApplication())
    }

    fun dismissPermissionsHint() {
        prefs.edit().putBoolean(KEY_PERM_HINT_DISMISSED, true).apply()
        _state.update { it.copy(permissionsHintDismissed = true) }
    }

    fun openPromotedNotificationSettings() = Status.openPromotedNotificationSettings(getApplication())
    fun openBackgroundStartSettings() = Status.openBackgroundStartSettings(getApplication())
    fun openUnknownAppSourcesSettings() = Status.openUnknownAppSourcesSettings(getApplication())

    private fun isSavedInCurrentKernelBoot(): Boolean {
        val hasSavedToken = prefs.contains(KEY_LAST_BOOT_ELAPSED) && prefs.contains(KEY_LAST_BOOT_EPOCH)
        if (!hasSavedToken) return false
        val saved = Status.KernelBootToken(
            bootId = prefs.getString(KEY_LAST_BOOT_ID, null),
            elapsedMs = prefs.getLong(KEY_LAST_BOOT_ELAPSED, Long.MAX_VALUE),
            bootEpochMs = prefs.getLong(KEY_LAST_BOOT_EPOCH, 0L),
        )
        return saved.isSameKernelBoot(Status.kernelBootToken())
    }

    fun setAutoCheckUpdates(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PREF_AUTO_CHECK_UPDATES, enabled).apply()
        _state.update { it.copy(autoCheckUpdates = enabled) }
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString(KEY_PREF_THEME_MODE, mode.name).apply()
        _state.update { it.copy(themeMode = mode) }
    }

    private fun encodeOutcome(o: RootEngine.Outcome): String = when (o) {
        is RootEngine.Outcome.Success -> "ok"
        is RootEngine.Outcome.ScriptFailed -> "script:${o.rc}"
        is RootEngine.Outcome.ConnectionFailed -> "conn:${o.reason.name}"
    }

    private fun decodeOutcome(s: String?, log: List<String>): RootEngine.Outcome? = when {
        s == null -> null
        s == "ok" -> RootEngine.Outcome.Success(log)
        s.startsWith("script:") -> {
            val rc = s.removePrefix("script:").toIntOrNull()
            if (rc == null) null else RootEngine.Outcome.ScriptFailed(rc, log, RootEngine.hintFor(rc, log))
        }
        s.startsWith("conn:") -> {
            val reason = runCatching { RootEngine.Outcome.Reason.valueOf(s.removePrefix("conn:")) }
                .getOrDefault(RootEngine.Outcome.Reason.IO)
            RootEngine.Outcome.ConnectionFailed(reason, RootEngine.detailFor(reason))
        }
        else -> null
    }

    fun startPairing() {
        probeJob?.cancel()
        val ctx = getApplication<Application>()
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) {
            openNotificationSettings()
            _state.update { it.copy(message = "请先允许本应用发送通知，配对码要在通知里输入。") }
            return
        }
        PairingService.clearResult()
        _state.update { it.copy(pairingStatus = PairingStatus.Searching, message = null) }
        PairingService.start(ctx)
        Status.openDeveloperOptions(ctx)
    }

    fun onNotificationPermissionResult(granted: Boolean) {
        refresh()
        if (granted) {
            startPairing()
        } else {
            _state.update { it.copy(message = "未开启通知权限，无法在通知栏输入配对码。可在系统设置中开启。") }
            openNotificationSettings()
        }
    }

    fun cancelPairing() {
        PairingService.stop(getApplication())
        _state.update { it.copy(pairingStatus = PairingStatus.Idle) }
        refresh()
    }

    /** 分屏 / 小窗模式下直接在应用内提交六位配对码。 */
    fun submitPairingCode(code: String) {
        val port = (_state.value.pairingStatus as? PairingStatus.PortFound)?.port ?: return
        val digits = code.filter { it.isDigit() }
        if (digits.length != 6) return
        PairingService.submitCode(getApplication(), port, digits)
    }

    fun clearMessage() {
        PairingService.clearResult()
        _state.update { it.copy(message = null) }
    }

    fun openDeveloperOptions() = Status.openDeveloperOptions(getApplication())

    fun openManager() {
        if (!Status.openManager(getApplication())) {
            _state.update { it.copy(message = "无法打开 KernelSU 管理器，请确认已安装。") }
        }
    }

    fun openNotificationSettings() {
        Status.openNotificationSettings(getApplication())
    }

    /** 检查 tiann/KernelSU 官方最新发行版（LKM + 管理器）。 */
    fun checkKsuUpdate(manual: Boolean) {
        if (_state.value.ksuUpdateState is KsuUpdateState.Checking || _state.value.managerPhase != null) return
        if (manual) {
            _state.update { it.copy(ksuUpdateState = KsuUpdateState.Checking) }
        }
        val ctx = getApplication<Application>()
        val mgrVer = _state.value.device.managerVersion
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { ManagerRelease.checkLatest(ctx, mgrVer) }
            }
            result.onSuccess { check ->
                _state.update {
                    val next = if (check.hasUpdate) {
                        KsuUpdateState.Available(check.latestVersion, check.hasLkmAsset)
                    } else {
                        KsuUpdateState.UpToDate(check.latestVersion, manual = manual)
                    }
                    it.copy(
                        activeLkmVersion = check.currentLkmVersion,
                        ksuUpdateState = next,
                    )
                }
            }.onFailure { e ->
                Log.w(TAG, "ksu update check failed", e)
                if (manual) {
                    _state.update {
                        it.copy(ksuUpdateState = KsuUpdateState.Error("检查失败：${e.message ?: e.javaClass.simpleName}"))
                    }
                }
            }
        }
    }

    /** 切换 HyperOS 系统更新弹窗与后台检查屏蔽状态（写入 /data，重启持久，可随时恢复）。 */
    fun toggleOtaBlock(block: Boolean) {
        if (_state.value.otaBusy || _state.value.busy) return
        val ctx = getApplication<Application>()
        _state.update { it.copy(otaBusy = true, message = null) }
        viewModelScope.launch {
            when (val res = OtaBlocker.setBlocked(ctx, block)) {
                is OtaBlocker.Result.Ok -> _state.update {
                    it.copy(
                        otaBusy = false,
                        otaBlocked = res.blocked,
                        message = if (res.blocked) "已屏蔽系统更新弹窗与后台检测" else "已恢复系统更新默认状态",
                    )
                }
                is OtaBlocker.Result.Failed -> _state.update {
                    it.copy(
                        otaBusy = false,
                        otaBlocked = OtaBlocker.isBlocked(ctx),
                        message = res.reason,
                    )
                }
            }
        }
    }

    /** 手机端一键更新 KernelSU：下载最新官方管理器 APK，并同步校验更新同版本 LKM 与 ksud。 */
    fun installManager(forceUpdate: Boolean = false) {
        if (_state.value.managerPhase != null || _state.value.running) return
        val ctx = getApplication<Application>()
        if (!forceUpdate && _state.value.device.managerInstalled) {
            refresh()
            return
        }
        _state.update { it.copy(managerPhase = "查询最新发行版", progress = null, message = null) }
        viewModelScope.launch {
            var notice: String? = null
            val error = runCatching {
                val res = withContext(Dispatchers.IO) {
                    ManagerRelease.download(ctx) { phase, progress ->
                        _state.update { it.copy(managerPhase = phase, progress = progress) }
                    }
                }
                notice = res.notice
                launchInstaller(ctx, res.apk)
            }.exceptionOrNull()
            error?.let { Log.w(TAG, "manager install failed", it) }
            _state.update {
                val activeLkm = ManagerRelease.activeLkmVersion(ctx)
                it.copy(
                    managerPhase = null,
                    progress = null,
                    activeLkmVersion = activeLkm,
                    ksuUpdateState = if (error == null) KsuUpdateState.UpToDate(activeLkm, manual = true) else it.ksuUpdateState,
                    message = error?.let { e ->
                        "更新 KernelSU 失败：${e.message ?: e.javaClass.simpleName}"
                    } ?: notice,
                )
            }
        }
    }

    private fun launchInstaller(ctx: Application, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        val ok = runCatching {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                },
            )
            true
        }.getOrElse { false }
        if (!ok) throw IOException("无法启动安装器")
    }

    companion object {
        private const val TAG = "PuddingRoot"
        private const val KEY_LAST_LOG = "last_log"
        private const val KEY_LAST_OUTCOME = "last_outcome"
        private const val KEY_LAST_BOOT_ID = "last_boot_id"
        private const val KEY_LAST_BOOT_ELAPSED = "last_boot_elapsed"
        private const val KEY_LAST_BOOT_EPOCH = "last_boot_epoch"
        private const val KEY_PREF_KEEP_SCREEN_ON = "pref_keep_screen_on"
        private const val KEY_PREF_AUTO_OPEN_MANAGER = "pref_auto_open_manager"
        private const val KEY_PREF_AUTO_DISABLE_WIRELESS = "pref_auto_disable_wireless"
        private const val KEY_PREF_LIVE_ISLAND = "pref_live_island"
        private const val KEY_PREF_AUTO_CHECK_UPDATES = "pref_auto_check_updates"
        private const val KEY_PREF_THEME_MODE = "pref_theme_mode"
        private const val KEY_PERM_HINT_DISMISSED = "perm_hint_dismissed"
        private const val KEEP_LOG_LINES = 400
        private const val PROBE_INTERVAL_MS = 8_000L

        private fun parseIslandChip(line: String): String? = when {
            line.contains("检查资产") -> "查资产"
            line.contains("选择 KernelSU LKM") -> "校符号"
            line.contains("开始 plant") -> "加载中"
            line.contains("plant 成功") || line.contains("检测到 root 已可用") -> "已加载"
            line.contains("重启管理器") -> "加冕中"
            line.contains("验收") -> "验收中"
            else -> null
        }

        private fun parseScriptPhase(line: String): String? = when {
            line.contains("检查资产") -> "检查设备端资产"
            line.contains("选择 KernelSU LKM") || line.contains("未定义符号") -> "校验 KernelSU 模块符号"
            line.contains("已有 root，跳过 plant") -> "已有 root，正在刷新管理器"
            line.contains("开始 plant") -> "正在加载内核模块"
            line.contains("plant 运行中") -> "内核模块加载中，请稍候"
            line.contains("plant 成功") || line.contains("检测到 root 已可用") -> "模块加载成功，正在配置"
            line.contains("ksud") && line.contains("同步") -> "同步 ksud 版本"
            line.contains("重启管理器") -> "重启 KernelSU 管理器"
            line.contains("管理器已加冕") -> "恢复 SELinux 状态"
            line.contains("验收") -> "执行最终验收"
            else -> null
        }

        private val LKM_VERSION_REGEX = Regex("""\(v([\w.]+)\)""")

        private fun parseVerification(log: List<String>): VerificationSummary? {
            if (log.isEmpty()) return null
            var lkm: String? = null
            var selinux: String? = null
            var crowned = false
            for (line in log) {
                if (lkm == null && line.contains("选用 ")) {
                    lkm = LKM_VERSION_REGEX.find(line)?.groupValues?.getOrNull(1)
                }
                if (line.startsWith("getenforce")) {
                    selinux = line.substringAfter(':', "").trim().takeIf { it.isNotEmpty() }
                }
                if (line.startsWith("manager") && line.contains("CROWNED")) {
                    crowned = true
                }
            }
            return if (lkm != null || selinux != null || crowned) {
                VerificationSummary(lkmVersion = lkm, selinux = selinux, crowned = crowned)
            } else {
                null
            }
        }
    }
}
