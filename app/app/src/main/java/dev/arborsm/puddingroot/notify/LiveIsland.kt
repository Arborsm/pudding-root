package dev.arborsm.puddingroot.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import dev.arborsm.puddingroot.MainActivity
import dev.arborsm.puddingroot.R
import org.json.JSONObject

/**
 * 小米超级岛（HyperIsland）与 Android 16/17 原生实时更新（Live Updates）双向适配。
 *
 * 1. Android 16+（API 36+）原生实时更新：通过 `POST_PROMOTED_NOTIFICATIONS` +
 *    `setRequestPromotedOngoing(true)` + `setShortCriticalText(...)` + `ProgressStyle`，
 *    在 HyperOS 4 上可由用户直接在系统通知设置中允许上岛，无需厂商白名单。
 * 2. 小米焦点通知 / 超级岛扩展：附带轻量 `miui.focus.param`（param_v2）与 `miui.focus.pics`，
 *    兼容已开启焦点通知或桥接模块的 HyperOS 环境。
 */
object LiveIsland {
    private const val CHANNEL_PROGRESS = "root_live_progress"
    private const val NOTIF_ROOT_ID = 1002
    private const val COLOR_PRIMARY = 0xFF2563EB.toInt()
    private const val COLOR_SUCCESS = 0xFF10B981.toInt()
    private const val COLOR_ERROR = 0xFFEF4444.toInt()

    /**
     * 为任意进行中通知附加「原生实时更新 + 小米超级岛」元数据。
     * 注意：不设置 customContentView、不 colorize，以完全满足 Android 16+ 上岛规范。
     */
    fun applyIsland(
        context: Context,
        builder: Notification.Builder,
        chipText: String,
        title: String,
        subtitle: String,
        accentColor: Int = COLOR_PRIMARY,
        progressPercent: Int? = null,
        indeterminate: Boolean = false,
        applyProgressStyle: Boolean = false,
        islandActions: List<Notification.Action> = emptyList(),
    ) {
        if (Build.VERSION.SDK_INT >= 36) {
            builder.setRequestPromotedOngoing(true)
            builder.setShortCriticalText(chipText.take(7))
            if (applyProgressStyle) {
                val style = Notification.ProgressStyle()
                if (progressPercent != null) {
                    style.addProgressSegment(
                        Notification.ProgressStyle.Segment(100).setColor(accentColor),
                    )
                    style.setProgress(progressPercent.coerceIn(0, 100))
                    style.setProgressIndeterminate(false)
                } else {
                    style.setProgressIndeterminate(indeterminate)
                }
                builder.setStyle(style)
            }
        }

        // 附加小米超级岛 / 焦点通知 param_v2 参数（严格控制在 1KB 内）
        runCatching {
            val picKey = "miui.focus.pic_app"
            val pics = Bundle().apply {
                putParcelable(picKey, Icon.createWithResource(context, R.drawable.ic_pudding_notif))
            }
            val hexColor = "#%06X".format(0xFFFFFF and accentColor)
            val param = JSONObject().apply {
                put(
                    "param_v2",
                    JSONObject().apply {
                        put("business", "pudding_root")
                        put("ticker", chipText)
                        put("enableFloat", true)
                        put(
                            "baseInfo",
                            JSONObject().apply {
                                put("title", title)
                                put("content", subtitle)
                                put("colorTitle", hexColor)
                            },
                        )
                        put(
                            "picInfo",
                            JSONObject().apply {
                                put("type", 1)
                                put("pic", picKey)
                            },
                        )
                        put(
                            "island",
                            JSONObject().apply {
                                put("islandProperty", 1)
                                put(
                                    "smallIslandArea",
                                    JSONObject().apply {
                                        put(
                                            "picInfo",
                                            JSONObject().apply {
                                                put("type", 1)
                                                put("pic", picKey)
                                            },
                                        )
                                    },
                                )
                                put(
                                    "bigIslandArea",
                                    JSONObject().apply {
                                        put(
                                            "imageTextInfoLeft",
                                            JSONObject().apply {
                                                put("type", 1)
                                                put(
                                                    "picInfo",
                                                    JSONObject().apply {
                                                        put("type", 1)
                                                        put("pic", picKey)
                                                    },
                                                )
                                                put(
                                                    "textInfo",
                                                    JSONObject().apply {
                                                        put("title", chipText)
                                                    },
                                                )
                                            },
                                        )
                                        put(
                                            "textInfoRight",
                                            JSONObject().apply {
                                                put("title", subtitle.take(12))
                                            },
                                        )
                                    },
                                )
                            },
                        )
                    },
                )
            }
            val extras = Bundle().apply {
                putBundle("miui.focus.pics", pics)
                putString("miui.focus.param", param.toString())
                putString("miui.focus.ticker", chipText)
                if (islandActions.isNotEmpty()) {
                    putParcelableArray("miui.focus.actions", islandActions.toTypedArray())
                }
            }
            builder.addExtras(extras)
        }
    }

    /** 在获取临时 Root 期间推送/更新超级岛实时进度通知。 */
    fun showRootProgress(
        context: Context,
        chipText: String,
        title: String,
        detail: String,
        progressPercent: Int? = null,
        showChronometer: Boolean = false,
        startWallTimeMs: Long = System.currentTimeMillis(),
    ) {
        ensureProgressChannel(context)
        val tap = mainActivityIntent(context)
        val builder = Notification.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_pudding_notif)
            .setContentTitle(title)
            .setContentText(detail)
            .setContentIntent(tap)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)

        if (showChronometer) {
            builder.setWhen(startWallTimeMs).setShowWhen(true).setUsesChronometer(true)
        }
        if (progressPercent != null) {
            builder.setProgress(100, progressPercent.coerceIn(0, 100), false)
        } else {
            builder.setProgress(0, 0, true)
        }

        applyIsland(
            context = context,
            builder = builder,
            chipText = chipText,
            title = title,
            subtitle = detail,
            accentColor = COLOR_PRIMARY,
            progressPercent = progressPercent,
            indeterminate = progressPercent == null,
            applyProgressStyle = true,
        )
        runCatching {
            context.getSystemService(NotificationManager::class.java).notify(NOTIF_ROOT_ID, builder.build())
        }
    }

    /** Root 流程结束：短暂展示结果后自动收起。 */
    fun showRootFinished(
        context: Context,
        success: Boolean,
        title: String,
        detail: String,
    ) {
        ensureProgressChannel(context)
        val tap = mainActivityIntent(context)
        val builder = Notification.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_pudding_notif)
            .setContentTitle(title)
            .setContentText(detail)
            .setContentIntent(tap)
            .setOngoing(false)
            .setAutoCancel(true)
            .setTimeoutAfter(6_000L)

        applyIsland(
            context = context,
            builder = builder,
            chipText = if (success) "已Root" else "未完成",
            title = title,
            subtitle = detail,
            accentColor = if (success) COLOR_SUCCESS else COLOR_ERROR,
            progressPercent = if (success) 100 else null,
            applyProgressStyle = false,
        )
        runCatching {
            context.getSystemService(NotificationManager::class.java).notify(NOTIF_ROOT_ID, builder.build())
        }
    }

    fun cancelRootProgress(context: Context) {
        runCatching {
            context.getSystemService(NotificationManager::class.java).cancel(NOTIF_ROOT_ID)
        }
    }

    private fun ensureProgressChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_PROGRESS) != null) return
        val channel = NotificationChannel(
            CHANNEL_PROGRESS,
            "Root 实时进度",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun mainActivityIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            20,
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}
