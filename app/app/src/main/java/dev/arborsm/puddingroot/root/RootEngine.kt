package dev.arborsm.puddingroot.root

import android.content.Context
import android.content.res.AssetManager
import dev.arborsm.puddingroot.adb.AdbNotRunning
import dev.arborsm.puddingroot.adb.AdbUnpaired
import dev.arborsm.puddingroot.adb.AssetDeployer
import dev.arborsm.puddingroot.adb.LocalAdb
import dev.arborsm.puddingroot.adb.ShellSession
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

    sealed interface SoftRebootResult {
        data object Triggered : SoftRebootResult
        data class Failed(val reason: String) : SoftRebootResult
    }

    private val adb = LocalAdb(context)
    private val assets: AssetManager = context.assets
    private val log = ArrayList<String>()

    /** 单个调用者独占引擎；同一时间只允许一次运行。 */
    @Volatile
    private var busy = false

    fun isBusy() = busy

    suspend fun run(onStep: (Step) -> Unit): Outcome {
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
                    AssetDeployer(assets, shell).deploy { p ->
                        onStep(Step.Deploying(p.name, p.skipped, p.index, p.total))
                    }
                    runScript(shell, onStep)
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

    /**
     * 执行软重启（重启 zygote / Android 系统框架），保留内存中的 KernelSU 模块与临时 root。
     *
     * 优先走无线调试 uid 2000 shell 调 `su -c 'setprop ctl.restart zygote'`（无需给本应用单独授权 root）；
     * 若无线调试未开，则尝试直接执行 `su` 兜底。
     */
    suspend fun softReboot(): SoftRebootResult {
        if (busy) return SoftRebootResult.Failed("当前有任务正在执行，请稍后再试")
        busy = true
        try {
            return withContext(Dispatchers.IO) {
                // 1) 首选本机无线调试通道（与 pudding-root.sh 保持一致）
                val adbError = runCatching {
                    adb.discoverAndConnect(SOFT_REBOOT_CONNECT_MS) {}
                    val shell = ShellSession(adb)
                    val idOut = shell.run("su -c id 2>/dev/null", 5_000).out
                    if (!idOut.contains("uid=0(root)")) {
                        return@withContext SoftRebootResult.Failed("当前未检测到可用 root 权限，请先获取临时 root")
                    }
                    // zygote 重启过程中连接可能立刻断开，属于正常现象
                    runCatching {
                        shell.exec("su -c 'setprop ctl.restart zygote'", 6_000) {}
                    }
                    return@withContext SoftRebootResult.Triggered
                }.exceptionOrNull()

                // 2) 无线调试不可用时尝试直接调用 su 兜底（需已在 KernelSU 管理器中授权）
                val directOk = runCatching {
                    val check = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
                    val out = check.inputStream.bufferedReader().readText()
                    if (check.waitFor() == 0 && out.contains("uid=0(root)")) {
                        ProcessBuilder("su", "-c", "setprop ctl.restart zygote").start()
                        true
                    } else {
                        false
                    }
                }.getOrDefault(false)
                if (directOk) return@withContext SoftRebootResult.Triggered

                val detail = when (adbError) {
                    is AdbNotRunning -> "请先保持无线调试开启（或在管理器中授予本应用 root 权限）后再执行软重启"
                    is AdbUnpaired -> "无线调试配对已失效，请重新配对后再试"
                    else -> "无法执行软重启：${adbError?.message ?: "未获取到 root 权限"}"
                }
                SoftRebootResult.Failed(detail)
            }
        } finally {
            busy = false
            withContext(Dispatchers.IO) { runCatching { adb.disconnect() } }
        }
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
        const val SOFT_REBOOT_CONNECT_MS = 5_000L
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
