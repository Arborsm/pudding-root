package dev.arborsm.puddingroot.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings

/** 本机当前状态。全部来自普通 app 能读到的公开信息。 */
data class DeviceState(
    /** 无线调试开关（Settings.Global adb_wifi_enabled）。开着不代表端口在监听。 */
    val wirelessDebuggingEnabled: Boolean,
    /** KernelSU 管理器是否已安装。 */
    val managerInstalled: Boolean,
    /** 已安装的管理器版本名（未安装或读不到时为 null）。 */
    val managerVersion: String?,
    val androidVersion: String,
)

object Status {
    const val MANAGER_PACKAGE = "me.weishu.kernelsu"

    /** adb_wifi_enabled 不在公开常量里，按字符串读；读不到当作未开启。 */
    private const val KEY_ADB_WIFI = "adb_wifi_enabled"

    /** 用于 ContentObserver 实时监听无线调试开关变化（分屏或快捷开关场景）。 */
    val ADB_WIFI_URI: Uri = Settings.Global.getUriFor(KEY_ADB_WIFI)

    /** 本次开机的序号；用来丢弃上一次开机留下的运行结果。 */
    fun bootCount(context: Context): Int = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT)
    }.getOrDefault(-1)

    fun read(context: Context): DeviceState {
        val wifi = Settings.Global.getInt(context.contentResolver, KEY_ADB_WIFI, 0) == 1
        val managerInfo = try {
            context.packageManager.getPackageInfo(MANAGER_PACKAGE, 0)
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
        return DeviceState(
            wirelessDebuggingEnabled = wifi,
            managerInstalled = managerInfo != null,
            managerVersion = managerInfo?.versionName?.takeIf { it.isNotBlank() },
            androidVersion = "Android ${Build.VERSION.RELEASE}",
        )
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

    /** 打开已安装的 KernelSU 管理器。 */
    fun openManager(context: Context): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(MANAGER_PACKAGE) ?: return false
        return start(context, intent)
    }

    private fun start(context: Context, intent: Intent): Boolean = runCatching {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrElse { false }
}
