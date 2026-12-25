package dev.arborsm.puddingroot.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.arborsm.puddingroot.manager.ManagerRelease
import dev.arborsm.puddingroot.pairing.PairingService
import dev.arborsm.puddingroot.pairing.PairingState
import dev.arborsm.puddingroot.root.RootEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class MainViewModel(app: Application) : AndroidViewModel(app) {
    /** 界面只有一个主按钮，当前该推进哪一步由这里决定。 */
    enum class Stage { RUNNING, WIRELESS_OFF, PAIRING, PAIR_REQUIRED, MANAGER_REQUIRED, READY, DONE }

    data class UiState(
        val device: DeviceState = DeviceState(false, false, ""),
        /** 获取 root 的当前阶段，null 表示空闲。 */
        val phase: String? = null,
        val log: List<String> = emptyList(),
        val outcome: RootEngine.Outcome? = null,
        /** 配对服务是否正在运行（等待端口，或等待用户在通知里输入配对码）。 */
        val pairing: Boolean = false,
        /** 是否曾经配对成功过（仅用于提示，实际能否连接以运行结果为准）。 */
        val everPaired: Boolean = false,
        /** 是否允许本应用发通知。配对要在通知里输入配对码，所以这是前提。 */
        val notificationsAllowed: Boolean = true,
        /** 下载/校验/拉起安装器时的阶段，null 表示空闲。 */
        val managerPhase: String? = null,
        val message: String? = null,
    ) {
        val running: Boolean get() = phase != null
        val busy: Boolean get() = running || managerPhase != null
        val stage: Stage get() = when {
            busy -> Stage.RUNNING
            pairing -> Stage.PAIRING
            !device.wirelessDebuggingEnabled -> Stage.WIRELESS_OFF
            !everPaired -> Stage.PAIR_REQUIRED
            !device.managerInstalled -> Stage.MANAGER_REQUIRED
            outcome is RootEngine.Outcome.Success -> Stage.DONE
            else -> Stage.READY
        }
    }

    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val engine = RootEngine(app)
    private val bootCount = Status.bootCount(app)
    private val savedThisBoot = prefs.getInt(KEY_LAST_BOOT, Int.MIN_VALUE) == bootCount
    private var pairingWatch: Job? = null

    private val _state = MutableStateFlow(
        UiState(
            // 上一次的运行结果只在同一 boot 内显示：脚本每次开机都要重新跑，
            // 重启后继续显示「已 root」会误导。应用被系统回收后恢复则仍有结果。
            log = if (savedThisBoot) {
                prefs.getString(KEY_LAST_LOG, null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()
            } else {
                emptyList()
            },
            outcome = if (savedThisBoot) decodeOutcome(prefs.getString(KEY_LAST_OUTCOME, null)) else null,
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    init {
        refresh()
        if (PairingService.isRunning(getApplication())) watchPairing()
    }

    fun refresh() {
        val ctx = getApplication<Application>()
        _state.update {
            it.copy(
                device = Status.read(ctx),
                pairing = PairingService.isRunning(ctx),
                everPaired = PairingState.isPaired(ctx),
                notificationsAllowed = NotificationManagerCompat.from(ctx).areNotificationsEnabled(),
            )
        }
    }

    /** 主按钮：按当前步骤决定做什么，避免在缺条件时直接跑脚本。 */
    fun primary() {
        when (_state.value.stage) {
            Stage.WIRELESS_OFF -> openDeveloperOptions()
            Stage.PAIR_REQUIRED -> startPairing()
            Stage.MANAGER_REQUIRED -> installManager()
            Stage.READY -> run()
            Stage.PAIRING, Stage.RUNNING, Stage.DONE -> Unit
        }
    }

    /** 获取 root。只有配对、无线调试、管理器都就绪时才真正运行。 */
    fun run() {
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
        _state.update { it.copy(phase = "连接中", log = emptyList(), outcome = null, message = null) }
        viewModelScope.launch {
            val outcome = engine.run { step ->
                when (step) {
                    is RootEngine.Step.Connecting -> _state.update {
                        it.copy(phase = if (step.port != null) "连接中（端口 ${step.port}）" else "连接中")
                    }
                    is RootEngine.Step.Deploying -> _state.update {
                        it.copy(phase = if (step.skipped) "检查资源：${step.name} 已就位" else "传输资源：${step.name}")
                    }
                    is RootEngine.Step.Running -> _state.update { it.copy(phase = "运行中", log = it.log + step.line) }
                }
            }
            // 密钥被撤销时退回配对步骤，而不是继续显示「已配对」
            var hint: String? = null
            if (outcome is RootEngine.Outcome.ConnectionFailed && outcome.reason == RootEngine.Outcome.Reason.UNPAIRED) {
                PairingState.clear(ctx)
                hint = "配对已失效（撤销过调试授权会清掉配对），请重新配对。"
            }
            _state.update { it.copy(phase = null, outcome = outcome, message = hint) }
            // 只保留末尾若干行，避免偏好文件过大
            val kept = _state.value.log.takeLast(KEEP_LOG_LINES)
            _state.update { it.copy(log = kept) }
            prefs.edit()
                .putString(KEY_LAST_LOG, kept.joinToString("\n"))
                .putString(KEY_LAST_OUTCOME, encodeOutcome(outcome))
                .putInt(KEY_LAST_BOOT, bootCount)
                .apply()
            refresh()
        }
    }

    private fun encodeOutcome(o: RootEngine.Outcome): String = when (o) {
        is RootEngine.Outcome.Success -> "ok"
        is RootEngine.Outcome.ScriptFailed -> "script:${o.rc}"
        is RootEngine.Outcome.ConnectionFailed -> "conn:${o.reason.name}"
    }

    private fun decodeOutcome(s: String?): RootEngine.Outcome? = when {
        s == null -> null
        s == "ok" -> RootEngine.Outcome.Success(emptyList())
        s.startsWith("script:") -> {
            val rc = s.removePrefix("script:").toIntOrNull()
            if (rc == null) null else RootEngine.Outcome.ScriptFailed(rc, emptyList(), RootEngine.hintFor(rc, emptyList()))
        }
        s.startsWith("conn:") -> {
            val reason = runCatching { RootEngine.Outcome.Reason.valueOf(s.removePrefix("conn:")) }
                .getOrDefault(RootEngine.Outcome.Reason.IO)
            RootEngine.Outcome.ConnectionFailed(reason, RootEngine.detailFor(reason))
        }
        else -> null
    }

    /**
     * 开始配对：启动配对服务并跳到开发者选项的「无线调试」处。
     *
     * 配对码在通知栏里输入，不在本应用里：配对端口只在设置的配对码对话框打开期间有效，
     * 一旦离开设置，对话框就会被关闭。通知栏不受这个限制，用户可以全程留在设置里。
     */
    fun startPairing() {
        val ctx = getApplication<Application>()
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) {
            // 配对码要在通知里输入，没有通知权限就无法完成
            openNotificationSettings()
            _state.update { it.copy(message = "请先允许本应用发送通知，配对码要在通知里输入。") }
            return
        }
        _state.update { it.copy(pairing = true, message = null) }
        PairingService.start(ctx)
        Status.openDeveloperOptions(ctx)
        watchPairing()
    }

    /** 取消配对：停掉通知和配对服务。 */
    fun cancelPairing() {
        PairingService.stop(getApplication())
        _state.update { it.copy(pairing = false) }
        refresh()
    }

    /** 配对过程中每秒同步一次服务与结果，用户从设置回来时界面已经跟上。 */
    private fun watchPairing() {
        if (pairingWatch?.isActive == true) return
        val ctx = getApplication<Application>()
        pairingWatch = viewModelScope.launch {
            val deadline = SystemClock.elapsedRealtime() + PAIR_WATCH_MS
            var seen = false
            var unseenTicks = 0
            while (SystemClock.elapsedRealtime() < deadline) {
                val running = PairingService.isRunning(ctx)
                val paired = PairingState.isPaired(ctx)
                if (running) seen = true else unseenTicks++
                if (seen || paired) _state.update { it.copy(pairing = running, everPaired = paired) }
                if (paired || (seen && !running) || unseenTicks >= 15) break
                delay(1_000)
            }
            refresh()
        }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    fun openDeveloperOptions() = Status.openDeveloperOptions(getApplication())

    fun openNotificationSettings() {
        val ctx = getApplication<Application>()
        runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    /** 安装管理器：从 KernelSU 官方最新发行版下载 APK，交给系统安装器确认。 */
    fun installManager() {
        if (_state.value.managerPhase != null) return
        val ctx = getApplication<Application>()
        if (_state.value.device.managerInstalled) {
            refresh()
            return
        }
        _state.update { it.copy(managerPhase = "获取最新发行版", message = null) }
        viewModelScope.launch {
            val error = runCatching {
                val apk = withContext(Dispatchers.IO) {
                    ManagerRelease.download(ctx) { phase ->
                        _state.update { it.copy(managerPhase = phase) }
                    }
                }
                launchInstaller(ctx, apk)
            }.exceptionOrNull()
            error?.let { Log.w(TAG, "manager install failed", it) }
            _state.update {
                it.copy(
                    managerPhase = null,
                    message = error?.let { e ->
                        "无法安装 KernelSU 管理器：${e.message ?: e.javaClass.simpleName}"
                    },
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
        private const val KEY_LAST_BOOT = "last_boot"
        private const val KEEP_LOG_LINES = 400
        private const val PAIR_WATCH_MS = 150_000L
    }
}
