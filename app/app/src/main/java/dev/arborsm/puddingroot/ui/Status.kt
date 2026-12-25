package dev.arborsm.puddingroot.ui

import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import java.io.File
import kotlin.math.abs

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

/** 与配对、自动跳回、超级岛和安装器相关的关键系统权限状态。 */
data class PermissionStatus(
    /** 通知权限（必需：配对码输入与进度提示）。 */
    val notificationsAllowed: Boolean = true,
    /** Android 16+ 实时更新 / 小米超级岛（焦点通知）展示权限。 */
    val liveIslandAllowed: Boolean = false,
    /** HyperOS「后台弹出界面」权限（配对完成后自动跳回 App）。 */
    val backgroundStartAllowed: Boolean = true,
    /** 安装未知应用权限（下载并安装 KernelSU 管理器与自更新 APK）。 */
    val installPackagesAllowed: Boolean = true,
) {
    val grantedCount: Int
        get() = listOf(
            notificationsAllowed,
            liveIslandAllowed,
            backgroundStartAllowed,
            installPackagesAllowed,
        ).count { it }

    val totalCount: Int get() = 4
    val missingCount: Int get() = totalCount - grantedCount
    val allGranted: Boolean get() = missingCount == 0
}

object Status {
    const val MANAGER_PACKAGE = "me.weishu.kernelsu"

    /** adb_wifi_enabled 不在公开常量里，按字符串读；读不到当作未开启。 */
    private const val KEY_ADB_WIFI = "adb_wifi_enabled"

    /** 小米 MIUI / HyperOS 内部的「后台弹出界面」AppOps 编号。 */
    private const val OP_MIUI_BACKGROUND_START_ACTIVITY = 10021

    /** 用于 ContentObserver 实时监听无线调试开关变化（分屏或快捷开关场景）。 */
    val ADB_WIFI_URI: Uri = Settings.Global.getUriFor(KEY_ADB_WIFI)

    /**
     * 当前内核启动标识：用于判断两次打开 App 是否仍在同一次内核开机内。
     *
     * Android 的 `Settings.Global.BOOT_COUNT` 在软重启（`ctl.restart zygote`）时也会 +1，
     * 会导致软重启后误判为整机重启而清空已生效状态。
     * 这里优先读 `/proc/sys/kernel/random/boot_id`（仅整机重启才变化）；若受 SELinux 限制读不到，
     * 则使用内核 `CLOCK_BOOTTIME`（`SystemClock.elapsedRealtime`）与推算的内核开机时间戳联合判断。
     */
    data class KernelBootToken(
        val bootId: String?,
        val elapsedMs: Long,
        val bootEpochMs: Long,
    ) {
        fun isSameKernelBoot(other: KernelBootToken): Boolean {
            if (!bootId.isNullOrBlank() && !other.bootId.isNullOrBlank()) {
                return bootId == other.bootId
            }
            if (other.elapsedMs < elapsedMs) return false
            return abs(other.bootEpochMs - bootEpochMs) < 15_000L
        }
    }

    fun kernelBootToken(): KernelBootToken {
        val bootId = runCatching {
            File("/proc/sys/kernel/random/boot_id").readText().trim().takeIf { it.isNotEmpty() }
        }.getOrNull()
        val elapsed = SystemClock.elapsedRealtime()
        val epoch = System.currentTimeMillis() - elapsed
        return KernelBootToken(bootId = bootId, elapsedMs = elapsed, bootEpochMs = epoch)
    }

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

    fun readPermissions(context: Context): PermissionStatus {
        val notif = NotificationManagerCompat.from(context).areNotificationsEnabled()
        val promoted = if (Build.VERSION.SDK_INT >= 36) {
            runCatching {
                context.getSystemService(NotificationManager::class.java).canPostPromotedNotifications()
            }.getOrDefault(false)
        } else {
            false
        }
        val miuiFocus = hasMiuiFocusPermission(context)
        val bgStart = hasMiuiBackgroundStartPermission(context)
        val canInstall = runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(true)
        return PermissionStatus(
            notificationsAllowed = notif,
            liveIslandAllowed = notif && (promoted || miuiFocus),
            backgroundStartAllowed = bgStart,
            installPackagesAllowed = canInstall,
        )
    }

    private fun hasMiuiFocusPermission(context: Context): Boolean = runCatching {
        val uri = Uri.parse("content://miui.statusbar.notification.public")
        val extras = Bundle().apply { putString("package", context.packageName) }
        val res = context.contentResolver.call(uri, "canShowFocus", null, extras)
        res?.getBoolean("canShowFocus", false) ?: false
    }.getOrDefault(false)

    private fun hasMiuiBackgroundStartPermission(context: Context): Boolean = runCatching {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return true
        val method = ops.javaClass.getMethod(
            "checkOpNoThrow",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            String::class.java,
        )
        val mode = method.invoke(ops, OP_MIUI_BACKGROUND_START_ACTIVITY, Process.myUid(), context.packageName) as? Int
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(true)

    /**
     * 打开开发者选项，并直接滚动到「无线调试」开关那一行。
     */
    fun openDeveloperOptions(context: Context): Boolean = start(
        context,
        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .putExtra(":settings:fragment_args_key", "toggle_adb_wireless"),
    )

    /** 打开本应用的系统通知设置（含悬浮通知开关）。 */
    fun openNotificationSettings(context: Context): Boolean = start(
        context,
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
    )

    /** 打开 Android 16+ 实时更新 / 小米超级岛通知权限页，不支持时回退到应用通知设置。 */
    fun openPromotedNotificationSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 36) {
            val ok = start(
                context,
                Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
            )
            if (ok) return true
        }
        return openNotificationSettings(context)
    }

    /** 打开小米 HyperOS 安全中心本应用权限页（开启「后台弹出界面」），失败则回退到应用详情页。 */
    fun openBackgroundStartSettings(context: Context): Boolean {
        val miuiIntent = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
            component = ComponentName(
                "com.miui.securitycenter",
                "com.miui.permcenter.permissions.AppPermissionsEditorActivity",
            )
            putExtra("extra_pkgname", context.packageName)
        }
        if (start(context, miuiIntent)) return true
        val genericMiui = Intent("miui.intent.action.APP_PERM_EDITOR")
            .putExtra("extra_pkgname", context.packageName)
        if (start(context, genericMiui)) return true
        return openAppDetails(context)
    }

    /** 打开本应用的「安装未知应用」授权页。 */
    fun openUnknownAppSourcesSettings(context: Context): Boolean = start(
        context,
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
            .setData(Uri.parse("package:${context.packageName}")),
    ) || openAppDetails(context)

    fun openAppDetails(context: Context): Boolean = start(
        context,
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.fromParts("package", context.packageName, null)),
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
