package dev.arborsm.puddingroot.root

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import dev.arborsm.puddingroot.adb.AdbNotRunning
import dev.arborsm.puddingroot.adb.AdbUnpaired
import dev.arborsm.puddingroot.adb.LocalAdb
import dev.arborsm.puddingroot.adb.ShellSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 安全屏蔽 / 恢复 HyperOS 系统更新弹窗与后台检测。
 *
 * 仅针对 `com.android.updater`（独立 UID 6102）的后台定时检查、开机自启、推送接收器与桌面弹窗组件
 * 做精准禁用 + AppOps 静默 + 清理已排队任务与提醒缓存；**绝不禁用或卸载包本体**，
 * 保留 `MainActivity` / `UpdateSettingActivity` / `UpdateProvider` 完整可用，零卡米风险，
 * 且规则持久化于 `/data`，整机重启后依然生效，随时可一键恢复。
 */
object OtaBlocker {
    private const val PKG = "com.android.updater"
    private const val CONNECT_TIMEOUT_MS = 6_000L

    private val NAG_COMPONENTS = listOf(
        "$PKG/.DailyCheckJobService",
        "$PKG/.receiver.LauncherDialogReceiver",
        "$PKG/.receiver.DailyCheckReceiver",
        "$PKG/.receiver.BootCompletedReceiver",
        "$PKG/.push.MIPushMessageReceiver",
        "$PKG/.push.FCMMessagingService",
        "$PKG/com.xiaomi.push.service.receivers.NetworkStatusReceiver",
        "$PKG/com.xiaomi.push.service.receivers.PingReceiver",
        "$PKG/com.google.firebase.iid.FirebaseInstanceIdReceiver",
    )

    private val PROBE_COMPONENTS = listOf(
        ComponentName(PKG, "$PKG.DailyCheckJobService"),
        ComponentName(PKG, "$PKG.receiver.LauncherDialogReceiver"),
    )

    private val APPOPS = listOf(
        "POST_NOTIFICATION",
        "RUN_IN_BACKGROUND",
        "RUN_ANY_IN_BACKGROUND",
        "WAKE_LOCK",
        "START_FOREGROUND",
    )

    sealed interface Result {
        data class Ok(val blocked: Boolean) : Result
        data class Failed(val reason: String) : Result
    }

    /** 通过公开 PackageManager API 实时读取核心弹窗/定时检查组件是否已被禁用。 */
    fun isBlocked(context: Context): Boolean {
        val pm = context.packageManager
        return PROBE_COMPONENTS.all { comp ->
            val state = runCatching { pm.getComponentEnabledSetting(comp) }
                .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
            state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
        }
    }

    /** 切换屏蔽状态。优先尝试本应用直接 su，未授权时走无线调试 shell 调 su。 */
    suspend fun setBlocked(context: Context, block: Boolean): Result = withContext(Dispatchers.IO) {
        val script = buildScript(block)

        // 1) 优先直连 su（无需保持无线调试开启）
        val directRan = runDirectSu(script)
        if (directRan && isBlocked(context) == block) {
            return@withContext Result.Ok(block)
        }

        // 2) 走本机无线调试 uid 2000 shell 调 su（无需在 KernelSU 管理器里单独授权本应用）
        val adb = LocalAdb(context)
        val adbError = try {
            adb.discoverAndConnect(CONNECT_TIMEOUT_MS) {}
            val shell = ShellSession(adb)
            val idOut = shell.run("su -c id 2>/dev/null", 5_000).out
            if (!idOut.contains("uid=0(root)")) {
                return@withContext Result.Failed("请先获取临时 Root 后再切换")
            }
            val escaped = script.replace("'", "'\\''")
            shell.run("su -c '$escaped'", 15_000)
            null
        } catch (e: Exception) {
            e
        } finally {
            runCatching { adb.disconnect() }
        }

        if (isBlocked(context) == block) {
            return@withContext Result.Ok(block)
        }

        val reason = when (adbError) {
            is AdbNotRunning -> "需要开启无线调试（或在 KernelSU 管理器授予本应用 Root 权限）"
            is AdbUnpaired -> "无线调试配对已失效，请重新配对"
            null -> "操作未生效，请确认 Root 已生效"
            else -> adbError.message ?: "执行失败"
        }
        Result.Failed(reason)
    }

    private fun buildScript(block: Boolean): String = if (block) {
        buildString {
            for (c in NAG_COMPONENTS) {
                append("pm disable '").append(c).append("' >/dev/null 2>&1; ")
            }
            for (op in APPOPS) {
                append("appops set ").append(PKG).append(' ').append(op).append(" ignore >/dev/null 2>&1; ")
            }
            append("settings put global ota_disable_automatic_update 1 >/dev/null 2>&1; ")
            append("cmd jobscheduler cancel ").append(PKG).append(" 100 >/dev/null 2>&1; ")
            append("am force-stop ").append(PKG).append(" >/dev/null 2>&1; ")
            append("pm clear ").append(PKG).append(" >/dev/null 2>&1")
        }
    } else {
        buildString {
            for (c in NAG_COMPONENTS) {
                append("pm default-state '").append(c).append("' >/dev/null 2>&1 || pm enable '").append(c).append("' >/dev/null 2>&1; ")
            }
            for (op in APPOPS) {
                append("appops set ").append(PKG).append(' ').append(op).append(" default >/dev/null 2>&1; ")
            }
            append("true")
        }
    }

    private fun runDirectSu(script: String): Boolean = runCatching {
        val check = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
        val idOut = check.inputStream.bufferedReader().readText()
        if (check.waitFor() != 0 || !idOut.contains("uid=0(root)")) return@runCatching false
        val p = ProcessBuilder("su", "-c", script).redirectErrorStream(true).start()
        p.inputStream.bufferedReader().readText()
        p.waitFor() == 0
    }.getOrDefault(false)
}
