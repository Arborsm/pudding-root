package dev.arborsm.puddingroot.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.arborsm.puddingroot.manager.ManagerRelease
import dev.arborsm.puddingroot.pairing.PairingService
import dev.arborsm.puddingroot.pairing.PairingState
import dev.arborsm.puddingroot.root.RootEngine
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class MainViewModel(app: Application) : AndroidViewModel(app) {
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
        val busy: Boolean get() = running
    }

    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val engine = RootEngine(app)

    private val _state = MutableStateFlow(
        UiState(
            // 上一次的运行结果保存在本地：脚本最后会让管理器跳到前台，
            // 本应用若在此期间被系统回收，回来时仍能看到结果
            log = prefs.getString(KEY_LAST_LOG, null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty(),
            outcome = decodeOutcome(prefs.getString(KEY_LAST_OUTCOME, null)),
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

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

    /** 主按钮：获取 root。 */
    fun run() {
        if (_state.value.busy) return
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
            _state.update { it.copy(phase = null, outcome = outcome) }
            // 只保留末尾若干行，避免偏好文件过大
            val kept = _state.value.log.takeLast(KEEP_LOG_LINES)
            _state.update { it.copy(log = kept) }
            prefs.edit()
                .putString(KEY_LAST_LOG, kept.joinToString("\n"))
                .putString(KEY_LAST_OUTCOME, encodeOutcome(outcome))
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
        s.startsWith("script:") -> RootEngine.Outcome.ScriptFailed(s.removePrefix("script:").toInt(), emptyList(), "")
        s.startsWith("conn:") -> {
            val reason = runCatching { RootEngine.Outcome.Reason.valueOf(s.removePrefix("conn:")) }
                .getOrDefault(RootEngine.Outcome.Reason.IO)
            RootEngine.Outcome.ConnectionFailed(reason, "")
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
            ctx.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            _state.update { it.copy(message = "请先允许本应用发送通知，配对码要在通知里输入。允许后再点一次「配对」。") }
            return
        }
        _state.update { it.copy(pairing = true, message = null) }
        PairingService.start(ctx)
        Status.openDeveloperOptions(ctx)
    }

    /** 取消配对：停掉通知和配对服务。 */
    fun cancelPairing() {
        PairingService.stop(getApplication())
        _state.update { it.copy(pairing = false) }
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
        private const val KEEP_LOG_LINES = 400
    }
}
