package dev.arborsm.puddingroot.root

import android.content.Context
import android.content.res.AssetManager
import dev.arborsm.puddingroot.adb.AdbNotRunning
import dev.arborsm.puddingroot.adb.AdbUnpaired
import dev.arborsm.puddingroot.adb.AssetDeployer
import dev.arborsm.puddingroot.adb.LocalAdb
import dev.arborsm.puddingroot.adb.ShellSession
import dev.arborsm.puddingroot.manager.ManagerRelease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * 一次「获取 root」的完整流程：连接 → 部署资源 → 运行 pudding-root.sh。
 *
 * 单次尝试的保护（每 boot 只 plant 一次）由设备端脚本 pudding-root.sh 负责，
 * 这里不重复判断，只把脚本的输出和退出码原样交给界面。
 */
class RootEngine(context: Context) {
    sealed class Step {
        data class Connecting(val port: Int?) : Step()
        data class Deploying(val name: String, val skipped: Boolean, val index: Int, val total: Int) : Step()
        data class Running(val line: String) : Step()
    }

    sealed class Outcome {
        /** 脚本以 0 退出。 */
        data class Success(val log: List<String>) : Outcome()

        /** 脚本以非 0 退出。[hint] 是给用户看的一句话。 */
        data class ScriptFailed(val rc: Int, val log: List<String>, val hint: String) : Outcome()

        /** 没能进入脚本（无线调试没开 / 没配对 / 超时）。 */
        data class ConnectionFailed(val reason: Reason, val detail: String) : Outcome()

        enum class Reason { NOT_RUNNING, UNPAIRED, TIMEOUT, IO }
    }

    private val appContext = context.applicationContext
    private val adb = LocalAdb(appContext)
    private val assets: AssetManager = appContext.assets
    private val log = ArrayList<String>()

    /** 单个调用者独占引擎；同一时间只允许一次运行。 */
    @Volatile
    private var busy = false

    fun isBusy() = busy

    suspend fun run(
        disableWirelessOnSuccess: Boolean = false,
        onStep: (Step) -> Unit,
    ): Outcome {
        check(!busy) { "already running" }
        busy = true
        log.clear()
        try {
            val connected = withContext(Dispatchers.IO) {
                try {
                    adb.discoverAndConnect(CONNECT_TIMEOUT_MS) { onStep(Step.Connecting(it)) }
                    null
                } catch (e: AdbNotRunning) {
                    onStep(Step.Connecting(null))
                    Outcome.ConnectionFailed(Outcome.Reason.NOT_RUNNING, detailFor(Outcome.Reason.NOT_RUNNING))
                } catch (e: AdbUnpaired) {
                    Outcome.ConnectionFailed(Outcome.Reason.UNPAIRED, detailFor(Outcome.Reason.UNPAIRED))
                } catch (e: IOException) {
                    Outcome.ConnectionFailed(Outcome.Reason.IO, e.message ?: e.javaClass.simpleName)
                } catch (e: InterruptedException) {
                    Outcome.ConnectionFailed(Outcome.Reason.IO, "interrupted")
                }
            }
            if (connected != null) {
                return connected
            }
            return withContext(Dispatchers.IO) {
                try {
                    // ShellSession 没有需要释放的资源：每条命令的流在内部已关闭
                    val shell = ShellSession(adb)
                    AssetDeployer(assets, shell, ManagerRelease.lkmOverrideDir(appContext)).deploy { p ->
                        onStep(Step.Deploying(p.name, p.skipped, p.index, p.total))
                    }
                    val outcome = runScript(shell, onStep)
                    if (outcome is Outcome.Success && disableWirelessOnSuccess) {
                        disableWirelessDebugging(shell, onStep)
                    }
                    outcome
                } catch (e: AdbUnpaired) {
                    android.util.Log.e(TAG, "unpaired", e)
                    Outcome.ConnectionFailed(Outcome.Reason.UNPAIRED, detailFor(Outcome.Reason.UNPAIRED))
                } catch (e: IOException) {
                    android.util.Log.e(TAG, "io failure", e)
                    Outcome.ConnectionFailed(Outcome.Reason.IO, e.message ?: e.javaClass.simpleName)
                } catch (e: Exception) {
                    android.util.Log.e(TAG, "unexpected failure", e)
                    Outcome.ConnectionFailed(Outcome.Reason.IO, "${e.javaClass.simpleName}: ${e.message}")
                }
            }
        } finally {
            busy = false
            withContext(Dispatchers.IO) { runCatching { adb.disconnect() } }
        }
    }

    private fun disableWirelessDebugging(shell: ShellSession, onStep: (Step) -> Unit) {
        // 关闭 adb_wifi_enabled 后本机无线调试监听会立刻断开，IOException 属预期行为
        runCatching {
            shell.run(
                "su -c 'settings put global adb_wifi_enabled 0' >/dev/null 2>&1 || settings put global adb_wifi_enabled 0 >/dev/null 2>&1",
                4_000,
            )
        }
        val line = "[*] 已自动关闭无线调试"
        log += line
        onStep(Step.Running(line))
    }

    private fun runScript(shell: ShellSession, onStep: (Step) -> Unit): Outcome {
        val lines = ArrayList<String>()
        val rc = try {
            shell.exec("sh /data/local/tmp/pudding-root.sh", SCRIPT_TIMEOUT_MS) { line ->
                lines += line
                onStep(Step.Running(line))
            }
        } catch (e: ShellSession.Timeout) {
            return Outcome.ScriptFailed(-1, lines, "脚本超过 ${SCRIPT_TIMEOUT_MS / 1000} 秒没有结束")
        }
        log += lines
        return if (rc == 0) {
            Outcome.Success(lines)
        } else {
            Outcome.ScriptFailed(rc, lines, hintFor(rc, lines))
        }
    }

    companion object {
        private const val TAG = "PuddingRoot"
        const val CONNECT_TIMEOUT_MS = 8_000L
        /** 脚本自己最多等 600 秒，再留 60 秒给加冕和验收。 */
        const val SCRIPT_TIMEOUT_MS = 660_000L

        /** 连接失败原因对应的说明；持久化后重新解码也用它。 */
        fun detailFor(reason: Outcome.Reason): String = when (reason) {
            Outcome.Reason.NOT_RUNNING -> "无线调试没有在运行"
            Outcome.Reason.UNPAIRED -> "adb 密钥没有和这台手机配对"
            Outcome.Reason.TIMEOUT -> "连接超时"
            Outcome.Reason.IO -> "连接失败"
        }

        /** 是否需要重启手机才能再次安全运行（本 boot 已 plant 或出现 PARKED）。 */
        fun needsReboot(rc: Int, lines: List<String>): Boolean =
            rc == 2 || rc == 4 || lines.any { it.contains("PARKED") }

        /** 退出码含义与 README 的「退出码」一节保持一致。 */
        fun hintFor(rc: Int, lines: List<String>): String = when (rc) {
            1 -> "设备上缺少运行所需的文件。资源刚刚部署过，出现这个说明部署没有成功"
            2 -> "这次开机已经尝试过一次但没有成功，请重启手机后再运行"
            3 -> "加载已结束但 root 不可用。如果日志里出现 PARKED，请不要结束进程，重启手机"
            4 -> "等待超时，或管理器没有就绪。请重启手机后再试"
            5 -> "符号表不覆盖所选 KernelSU 模块引用的符号，未执行加载；补齐后可直接重试"
            else -> "脚本以退出码 $rc 结束"
        }
    }
}
