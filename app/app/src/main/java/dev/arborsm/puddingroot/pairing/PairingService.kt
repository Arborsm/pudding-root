package dev.arborsm.puddingroot.pairing

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.app.RemoteInput
import dev.arborsm.puddingroot.MainActivity
import dev.arborsm.puddingroot.R
import dev.arborsm.puddingroot.adb.LocalAdb
import dev.arborsm.puddingroot.adb.PortDiscovery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 配对服务的实时进度，供界面直接观察，避免定时轮询与静默失败。 */
sealed interface PairingStatus {
    data object Idle : PairingStatus
    data object Searching : PairingStatus
    data class PortFound(val port: Int) : PairingStatus
    data object Working : PairingStatus
    data object Succeeded : PairingStatus
    data class Failed(val message: String) : PairingStatus

    val active: Boolean
        get() = this is Searching || this is PortFound || this is Working
}

/**
 * 通过通知栏完成 adb 配对。
 *
 * 为什么要走通知：配对端口只在设置的「使用配对码配对设备」对话框打开期间有效，
 * 而一旦离开设置回到本应用，系统就会关闭那个对话框、端口随之失效（悬浮窗也不行，
 * 对话框出现时系统会强制隐藏非系统悬浮窗）。所以配对码不能在应用界面里输入。
 * 通知栏不受这个限制：用户在设置里保持对话框开着，下拉通知栏，直接在通知里
 * 填入六位配对码，全程不离开设置。
 *
 * 流程：启动服务 → 通知显示「正在等待」→ 用户在设置里打开配对码对话框 →
 *       服务发现配对端口，通知变成「输入配对码」→ 用户在通知里提交 →
 *       通知显示结果，几秒后自动消失。
 *
 * 需要通知权限；服务以前台形式运行，应用退到后台时配对也不会中断。
 */
class PairingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var searchJob: Job? = null

    override fun onBind(intent: Intent?): android.os.IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.pair_channel),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            setSound(null, null)
            setShowBadge(false)
            setAllowBubbles(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_REPLY -> {
                val code = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(KEY_CODE)?.toString()?.trim().orEmpty()
                val port = intent.getIntExtra(KEY_PORT, -1)
                if (port > 0 && code.isNotEmpty()) {
                    pair(code, port)
                } else {
                    // 用户没有输入就收起了输入框：保持当前状态
                    startForegroundWithType(waitingNotification())
                }
            }
            ACTION_STOP -> {
                searchJob?.cancel()
                _status.value = PairingStatus.Idle
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> startSearch()
        }
        return START_NOT_STICKY
    }

    private fun startSearch() {
        searchJob?.cancel()
        _status.value = PairingStatus.Searching
        startForegroundWithType(waitingNotification())
        searchJob = scope.launch {
            val port = withContext(Dispatchers.IO) {
                PortDiscovery.awaitPairingPort(this@PairingService, WAIT_MS)
            }
            if (port == null) {
                val msg = getString(R.string.pair_timeout)
                _status.value = PairingStatus.Failed(msg)
                postThenStop(msg)
            } else {
                // 配对端口已出现。前台服务的通知只能由服务本身更新：用普通通知接口重发同一条，
                // 系统不会替换前台服务的通知，输入框就出不来。
                _status.value = PairingStatus.PortFound(port)
                startForegroundWithType(inputNotification(port))
            }
        }
    }

    private fun pair(code: String, port: Int) {
        searchJob?.cancel()
        _status.value = PairingStatus.Working
        startForegroundWithType(workingNotification())
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { LocalAdb(applicationContext).pairWithCode(port, code) }.getOrDefault(false)
            }
            if (ok) {
                PairingState.markPaired(applicationContext)
                _status.value = PairingStatus.Succeeded
                // 趁前台服务与通知回复的 BAL 豁免窗口有效，配对成功后自动跳回应用
                bringAppToFront()
            } else {
                _status.value = PairingStatus.Failed(getString(R.string.pair_fail))
            }
            postThenStop(getString(if (ok) R.string.pair_ok else R.string.pair_fail))
        }
    }

    private fun bringAppToFront() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
            )
        }
        runCatching { startActivity(intent) }
    }

    private fun postThenStop(text: String) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        val tap = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(text)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setTimeoutAfter(RESULT_DISMISS_MS)
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_ID + 1, notification) }
        stopSelf()
    }

    private fun startForegroundWithType(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun flags(mutable: Boolean): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (mutable) PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            else PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

    private fun waitingNotification(): Notification {
        val stop = PendingIntent.getService(
            this, REQ_STOP,
            Intent(this, PairingService::class.java).setAction(ACTION_STOP),
            flags(mutable = false),
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(getString(R.string.pair_searching))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.pair_cancel), stop).build())
            .build()
    }

    /**
     * 带输入框的通知：点「输入配对码」直接在通知栏里填写，不必打开本应用。
     * 与 Shizuku 的做法保持一致：只用系统原生接口，不设正文和展开样式。
     * 小米的通知系统对兼容库生成的、带展开样式的通知，会把操作收进需要长按展开的区域。
     * 输入框和端口都挂在同一个可变的 PendingIntent 上，系统回传时把它们一起交回来。
     */
    private fun inputNotification(port: Int): Notification {
        val remoteInput = RemoteInput.Builder(KEY_CODE)
            .setLabel(getString(R.string.pair_code_hint))
            .build()
        val reply = PendingIntent.getForegroundService(
            this, REQ_REPLY,
            Intent(this, PairingService::class.java).setAction(ACTION_REPLY).putExtra(KEY_PORT, port),
            flags(mutable = true),
        )
        val inputAction = Notification.Action.Builder(null, getString(R.string.pair_submit), reply)
            .addRemoteInput(remoteInput)
            .build()
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(getString(R.string.pair_found))
            .setOngoing(true)
            .addAction(inputAction)
            .build()
    }

    private fun workingNotification(): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(getString(R.string.pair_working))
            .setOngoing(true)
            .build()

    override fun onDestroy() {
        if (_status.value.active) {
            _status.value = PairingStatus.Idle
        }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "pairing"
        private const val NOTIF_ID = 1001
        private const val REQ_REPLY = 1
        private const val REQ_STOP = 2
        private const val ACTION_REPLY = "dev.arborsm.puddingroot.action.PAIRING_REPLY"
        private const val ACTION_STOP = "dev.arborsm.puddingroot.action.PAIRING_STOP"
        private const val KEY_CODE = "pairing_code"
        private const val KEY_PORT = "pairing_port"
        private const val WAIT_MS = 120_000L
        private const val RESULT_DISMISS_MS = 8_000L

        private val _status = MutableStateFlow<PairingStatus>(PairingStatus.Idle)
        val status: StateFlow<PairingStatus> = _status.asStateFlow()

        fun clearResult() {
            if (!_status.value.active) {
                _status.value = PairingStatus.Idle
            }
        }

        fun start(context: Context) {
            _status.value = PairingStatus.Searching
            runCatching {
                context.startForegroundService(
                    Intent(context, PairingService::class.java).setAction(Intent.ACTION_MAIN),
                )
            }.onFailure {
                _status.value = PairingStatus.Failed("无法启动配对服务：${it.message ?: it.javaClass.simpleName}")
            }
        }

        fun stop(context: Context) {
            _status.value = PairingStatus.Idle
            runCatching {
                context.startService(
                    Intent(context, PairingService::class.java).setAction(ACTION_STOP),
                )
            }
        }
    }
}

/** 记录「已经配对过」，只用于界面提示；真正的判定以实际连接结果为准。 */
object PairingState {
    private const val PREFS = "settings"
    private const val KEY = "paired"

    fun markPaired(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, true).apply()
    }

    /** 连接时发现密钥不再受信任（撤销过调试授权），清掉标记，界面会退回配对步骤。 */
    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }

    fun isPaired(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
}
