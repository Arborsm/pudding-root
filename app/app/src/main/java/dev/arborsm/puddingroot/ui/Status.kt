package dev.arborsm.puddingroot.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import dev.arborsm.puddingroot.root.RootEngine
import java.io.File

/** 本机当前状态。全部来自普通 app 能读到的公开信息。 */
data class DeviceState(
    /** 无线调试开关（Settings.Global adb_wifi_enabled）。开着不代表端口在监听。 */
    val wirelessDebuggingEnabled: Boolean,
    /** KernelSU 管理器是否已安装。 */
    val managerInstalled: Boolean,
    val androidVersion: String,
)

object Status {
    const val MANAGER_PACKAGE = "me.weishu.kernelsu"

    /** adb_wifi_enabled 不在公开常量里，按字符串读；读不到当作未开启。 */
    private const val KEY_ADB_WIFI = "adb_wifi_enabled"

    fun read(context: Context): DeviceState {
        val wifi = Settings.Global.getInt(context.contentResolver, KEY_ADB_WIFI, 0) == 1
        val manager = try {
            context.packageManager.getPackageInfo(MANAGER_PACKAGE, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
        return DeviceState(wifi, manager, "Android ${Build.VERSION.RELEASE}")
    }

    /**
     * 打开开发者选项，并直接滚动到「无线调试」开关那一行。
     *
     * 这个开关在列表很靠下的位置。带上 `:settings:fragment_args_key` 后，
     * 系统会自动滚到对应的那一项，用户不用自己翻找（在这台 HyperOS 设备上实测有效：
     * 不带参数时列表停在顶部，看不到无线调试；带上后该行直接出现在屏幕内）。
     */
    fun openDeveloperOptions(context: Context): Boolean = start(
        context,
        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .putExtra(":settings:fragment_args_key", "toggle_adb_wireless"),
    )

    private fun start(context: Context, intent: Intent): Boolean = runCatching {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrElse { false }

    /** 把管理器 APK 从资源释放到缓存目录，返回文件路径（由界面交给安装器）。 */
    fun extractManager(context: Context): File {
        val out = File(context.cacheDir, "KernelSU.apk")
        if (!out.exists() || out.length() == 0L) {
            context.assets.open("manager/KernelSU.apk").use { input ->
                out.outputStream().use { output -> input.copyTo(output) }
            }
        }
        return out
    }

    /** 给界面用的一句话状态。 */
    fun summary(lastOutcome: RootEngine.Outcome?): String = when (lastOutcome) {
        is RootEngine.Outcome.Success -> "本次开机 root 可用"
        is RootEngine.Outcome.ScriptFailed -> RootEngine.hintFor(lastOutcome.rc, lastOutcome.log)
        is RootEngine.Outcome.ConnectionFailed -> lastOutcome.detail
        null -> "尚未运行"
    }
}
