package dev.arborsm.puddingroot.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arborsm.puddingroot.BuildConfig
import dev.arborsm.puddingroot.R
import dev.arborsm.puddingroot.pairing.PairingStatus
import dev.arborsm.puddingroot.root.RootEngine
import dev.arborsm.puddingroot.ui.MainViewModel.Stage
import dev.arborsm.puddingroot.ui.MainViewModel.UpdateState
import dev.arborsm.puddingroot.update.AppUpdate
import kotlinx.coroutines.delay
import studio.pudding.ui.PuddingGlyph
import studio.pudding.ui.PuddingIcon
import studio.pudding.ui.PuddingSpace
import studio.pudding.ui.ThemeMode

private enum class MainTab(val label: String, val icon: PuddingIcon) {
    HOME("主页", PuddingIcon.Shield),
    LOGS("日志", PuddingIcon.Terminal),
    SETTINGS("设置", PuddingIcon.Settings),
}

private enum class LogFilter(val label: String) {
    ALL("全部"),
    KEY("关键节点"),
    ERROR("异常"),
}

@Composable
fun MainScreen(
    state: MainViewModel.UiState,
    darkTheme: Boolean,
    vm: MainViewModel,
) {
    val colors = MaterialTheme.colorScheme
    val view = LocalView.current

    var currentTab by rememberSaveable { mutableStateOf(MainTab.HOME) }
    var showPairingHelp by rememberSaveable { mutableStateOf(false) }
    var showPermissionsGuide by rememberSaveable { mutableStateOf(false) }
    var showRepairDialog by rememberSaveable { mutableStateOf(false) }
    var showUpdateDialog by rememberSaveable { mutableStateOf(false) }
    var showSoftRebootConfirm by rememberSaveable { mutableStateOf(false) }

    // 根据偏好设置，在运行/下载期间自动保持屏幕常亮
    val shouldKeepOn = state.keepScreenOn && (state.busy || state.updateState is UpdateState.Downloading)
    DisposableEffect(view, shouldKeepOn) {
        view.keepScreenOn = shouldKeepOn
        onDispose { view.keepScreenOn = false }
    }

    // 仅在本次运行结束产生新结果时触发触觉反馈
    var wasRunning by remember { mutableStateOf(false) }
    LaunchedEffect(state.running, state.outcome) {
        if (state.running) {
            wasRunning = true
        } else if (wasRunning && state.outcome != null) {
            wasRunning = false
            val haptic = if (state.outcome is RootEngine.Outcome.Success) {
                HapticFeedbackConstants.CONFIRM
            } else {
                HapticFeedbackConstants.REJECT
            }
            view.performHapticFeedback(haptic)
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        vm.onNotificationPermissionResult(granted)
    }

    fun triggerPairing() {
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        if (!state.notificationsAllowed) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            vm.startPairing()
        }
    }

    if (showPairingHelp) {
        PairingHelpDialog(
            pairingStatus = state.pairingStatus,
            onOpenNotificationSettings = { vm.openNotificationSettings() },
            onDismiss = { showPairingHelp = false },
        )
    }

    if (showPermissionsGuide) {
        PermissionsGuideDialog(
            permissions = state.permissions,
            onRequestNotifications = {
                if (!state.permissions.notificationsAllowed) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    vm.openNotificationSettings()
                }
            },
            onOpenPromoted = { vm.openPromotedNotificationSettings() },
            onOpenBackgroundStart = { vm.openBackgroundStartSettings() },
            onOpenUnknownSources = { vm.openUnknownAppSourcesSettings() },
            onOpenFloatNotificationSettings = { vm.openNotificationSettings() },
            onDismiss = { showPermissionsGuide = false },
        )
    }

    if (showRepairDialog) {
        AlertDialog(
            onDismissRequest = { showRepairDialog = false },
            title = { Text("重新配对无线调试？") },
            text = {
                Text(
                    "通常只需配对一次。如果之前撤销过 USB 调试授权或始终连不上无线调试，可以重新配对。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRepairDialog = false
                        triggerPairing()
                    },
                ) { Text("开始配对") }
            },
            dismissButton = {
                TextButton(onClick = { showRepairDialog = false }) { Text("取消") }
            },
        )
    }

    val availableRelease = (state.updateState as? UpdateState.Available)?.release
        ?: (state.updateState as? UpdateState.Downloading)?.release
    if (showUpdateDialog && availableRelease != null) {
        UpdateReleaseDialog(
            release = availableRelease,
            downloading = state.updateState as? UpdateState.Downloading,
            onDownload = { vm.downloadAndInstallAppUpdate() },
            onDismiss = { showUpdateDialog = false },
        )
    }

    // 非首次安装下：重新获取临时 root 成功后自动弹出软重启对话框
    if (state.showSoftRebootPrompt) {
        AlertDialog(
            onDismissRequest = { vm.dismissSoftRebootPrompt() },
            title = { Text("临时 Root 已生效") },
            text = {
                Text(
                    "检测到为非首次安装环境，建议立即执行一次软重启，让系统框架与已装模块重新加载生效。\n\n软重启仅重启系统框架，不会丢失本次 Root 权限。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        vm.softReboot()
                    },
                ) { Text("立即软重启") }
            },
            dismissButton = {
                TextButton(onClick = { vm.dismissSoftRebootPrompt() }) { Text("稍后") }
            },
        )
    }

    // 手动点击「软重启」按钮时的二次确认框
    if (showSoftRebootConfirm) {
        AlertDialog(
            onDismissRequest = { showSoftRebootConfirm = false },
            title = { Text("执行软重启？") },
            text = {
                Text(
                    "将重启 Android 系统框架（zygote），约 5–10 秒后回到锁屏或桌面。本次开机获取的临时 Root 与 KernelSU 均会保留。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSoftRebootConfirm = false
                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        vm.softReboot()
                    },
                ) { Text("软重启") }
            },
            dismissButton = {
                TextButton(onClick = { showSoftRebootConfirm = false }) { Text("取消") }
            },
        )
    }

    Surface(Modifier.fillMaxSize(), color = colors.background) {
        Column(Modifier.fillMaxSize()) {
            // 主内容区（占满底栏以上的固定高度空间）
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .statusBarsPadding(),
                contentAlignment = Alignment.TopCenter,
            ) {
                Box(
                    Modifier
                        .widthIn(max = PuddingSpace.readingWidth)
                        .fillMaxSize(),
                ) {
                    AnimatedContent(
                        targetState = currentTab,
                        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
                        label = "tabSwitch",
                    ) { tab ->
                        when (tab) {
                            MainTab.HOME -> HomeTab(
                                state = state,
                                darkTheme = darkTheme,
                                vm = vm,
                                onOrbClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                    when {
                                        state.stage == Stage.READY && state.needsReboot -> currentTab = MainTab.LOGS
                                        state.stage == Stage.PAIRING -> vm.openDeveloperOptions()
                                        state.stage == Stage.PAIR_REQUIRED && !state.notificationsAllowed ->
                                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        else -> vm.primary()
                                    }
                                },
                                onWirelessClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                    vm.openDeveloperOptions()
                                },
                                onPairClick = {
                                    if (state.everPaired) {
                                        showRepairDialog = true
                                    } else {
                                        triggerPairing()
                                    }
                                },
                                onManagerClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                    if (state.device.managerInstalled) vm.openManager() else vm.installManager()
                                },
                                onShowPairingHelp = { showPairingHelp = true },
                                onOpenPermissionsGuide = { showPermissionsGuide = true },
                                onOpenUpdateDialog = { showUpdateDialog = true },
                                onRequestSoftReboot = { showSoftRebootConfirm = true },
                            )

                            MainTab.LOGS -> LogsTab(state = state)

                            MainTab.SETTINGS -> SettingsTab(
                                state = state,
                                vm = vm,
                                onRequestRepair = { showRepairDialog = true },
                                onShowPairingHelp = { showPairingHelp = true },
                                onOpenPermissionsGuide = { showPermissionsGuide = true },
                                onRequestNotifPermission = {
                                    if (!state.notificationsAllowed) {
                                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        vm.openNotificationSettings()
                                    }
                                },
                                onOpenUpdateDialog = { showUpdateDialog = true },
                                onRequestSoftReboot = { showSoftRebootConfirm = true },
                            )
                        }
                    }
                }
            }

            val showingPinPad = currentTab == MainTab.HOME &&
                state.stage == Stage.PAIRING &&
                state.pairingStatus is PairingStatus.PortFound
            if (!showingPinPad) {
                BottomNavBar(
                    current = currentTab,
                    hasUpdateDot = state.hasAvailableUpdate,
                    hasLogErrorDot = state.outcome is RootEngine.Outcome.ScriptFailed,
                    onSelect = { tab ->
                        if (tab != currentTab) {
                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            currentTab = tab
                        }
                    },
                )
            }
        }
    }
}

/* ============================================================================
 * Tab 1: 主页（B2 陶瓷微光居中大开关 · 固定一屏高度）
 * ============================================================================ */

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeTab(
    state: MainViewModel.UiState,
    darkTheme: Boolean,
    vm: MainViewModel,
    onOrbClick: () -> Unit,
    onWirelessClick: () -> Unit,
    onPairClick: () -> Unit,
    onManagerClick: () -> Unit,
    onShowPairingHelp: () -> Unit,
    onOpenPermissionsGuide: () -> Unit,
    onOpenUpdateDialog: () -> Unit,
    onRequestSoftReboot: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val view = LocalView.current
    val stage = state.stage

    // 已发现配对端口时，切为专属 6 位密码格 + 自绘九宫格数字键盘（免唤起系统输入法，适配小窗/分屏）
    val foundPort = (state.pairingStatus as? PairingStatus.PortFound)?.port
    if (stage == Stage.PAIRING && foundPort != null) {
        PairingPinPadView(
            port = foundPort,
            onSubmit = { code ->
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                vm.submitPairingCode(code)
            },
            onCancel = {
                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                vm.cancelPairing()
            },
            onShowHelp = onShowPairingHelp,
        )
        return
    }

    val semanticAccent by animateColorAsState(
        targetValue = when {
            stage == Stage.DONE -> colors.tertiary
            stage == Stage.READY && state.needsReboot -> colors.error
            state.pairingStatus is PairingStatus.PortFound -> colors.tertiary
            else -> colors.primary
        },
        animationSpec = tween(260),
        label = "orbAccent",
    )

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // 全尺寸主屏需要约 630dp 才能轻松放下 228dp 圆钮 + 提示条 + 底部三格；小窗/分屏自动进紧凑模式
        val compact = maxHeight < 630.dp
        val veryCompact = maxHeight < 460.dp

        Column(
            Modifier
                .fillMaxSize()
                .padding(
                    horizontal = if (compact) PuddingSpace.inset else PuddingSpace.gutter,
                    vertical = if (compact) PuddingSpace.small else PuddingSpace.gap,
                ),
            verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else PuddingSpace.small),
        ) {
            // 顶部栏
            Row(
                Modifier.fillMaxWidth().padding(top = if (compact) 0.dp else 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        stringResource(R.string.app_name),
                        Modifier.semantics { heading() },
                        style = if (compact) type.titleLarge else type.headlineLarge,
                    )
                    if (!veryCompact) {
                        Text(
                            "Xiaomi 17 · ${state.device.androidVersion}",
                            style = type.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                StatusPill(
                    label = stageStatusLabel(state),
                    dotColor = semanticAccent,
                )
            }

            // 新版本 / 权限引导轻量提示条（极小窗下自动收敛，避免挤占核心圆钮）
            val available = state.updateState as? UpdateState.Available
            if (!veryCompact && available != null && !available.dismissedBanner) {
                CompactBanner(
                    text = "发现新版本 v${available.release.version}",
                    actionLabel = "查看",
                    tint = colors.primary,
                    onAction = onOpenUpdateDialog,
                    onDismiss = { vm.dismissUpdateBanner() },
                )
            } else if (!veryCompact && !state.permissions.allGranted && !state.permissionsHintDismissed && state.message == null) {
                CompactBanner(
                    text = "还有 ${state.permissions.missingCount} 项推荐权限未开启",
                    actionLabel = "去引导",
                    tint = colors.primary,
                    onAction = onOpenPermissionsGuide,
                    onDismiss = { vm.dismissPermissionsHint() },
                )
            }

            // 瞬态消息提示条
            state.message?.let { msg ->
                CompactBanner(
                    text = msg,
                    actionLabel = "知道了",
                    tint = colors.error,
                    onAction = { vm.clearMessage() },
                )
            }

            // 居中核心陶瓷球体区：始终启用 verticalScroll 兜底，任何窗口高度/字体缩放下都不会把底部按钮压扁成一条线
            val centerScroll = rememberScrollState()
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(centerScroll),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                CeramicOrb(
                    accent = semanticAccent,
                    darkTheme = darkTheme,
                    compact = compact,
                    icon = when {
                        state.softRebooting -> PuddingIcon.Refresh
                        stage == Stage.DONE -> PuddingIcon.Check
                        stage == Stage.READY && state.needsReboot -> PuddingIcon.Warn
                        else -> PuddingIcon.Power
                    },
                    mainText = orbMainLabel(state),
                    subText = orbSubLabel(state),
                    spinning = stage == Stage.RUNNING && state.progress == null || stage == Stage.PAIRING,
                    progress = if (stage == Stage.RUNNING) state.progress else null,
                    enabled = stage != Stage.RUNNING,
                    onClick = onOrbClick,
                )

                Spacer(Modifier.height(if (compact) 10.dp else 22.dp))

                AnimatedContent(
                    targetState = listOf(stage, state.needsReboot, state.managerPhase != null, state.softRebooting),
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                    label = "orbCaption",
                ) {
                    Column(
                        Modifier.padding(horizontal = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 6.dp),
                    ) {
                        Text(
                            homeTitle(stage, state.needsReboot, state.managerPhase != null, state.softRebooting, state.pairingStatus),
                            style = if (compact) type.titleMedium else type.titleLarge,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            homeDesc(stage, state.needsReboot, state.managerPhase != null, state.softRebooting, state.pairingStatus, state.phase, state.managerPhase, state.outcome, state.device.wirelessDebuggingEnabled),
                            style = if (compact) type.bodySmall else type.bodyMedium,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = if (compact) 2 else 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(Modifier.height(if (compact) 8.dp else 12.dp))

                // 紧凑指标胶囊或上下文辅助操作
                when {
                    stage == Stage.PAIRING -> Row(
                        horizontalArrangement = Arrangement.spacedBy(PuddingSpace.small),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        InlineChipAction("配对步骤", colors.primary, onClick = onShowPairingHelp)
                        InlineChipAction("取消配对", colors.onSurfaceVariant) { vm.cancelPairing() }
                    }

                    stage == Stage.PAIR_REQUIRED -> InlineChipAction("查看配对步骤指南", colors.primary, onClick = onShowPairingHelp)

                    stage == Stage.READY && state.outcome is RootEngine.Outcome.ConnectionFailed -> Row(
                        horizontalArrangement = Arrangement.spacedBy(PuddingSpace.small),
                    ) {
                        InlineChipAction("打开无线调试", colors.primary) { vm.openDeveloperOptions() }
                        InlineChipAction("重新配对", colors.onSurfaceVariant, onClick = onPairClick)
                    }

                    stage == Stage.DONE -> Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!veryCompact) {
                            val chips = buildHomeChips(state)
                            if (chips.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    chips.forEach { (label, highlight) ->
                                        Surface(
                                            shape = CircleShape,
                                            color = colors.surface,
                                            border = BorderStroke(
                                                1.dp,
                                                if (highlight) semanticAccent.copy(alpha = 0.35f) else colors.outlineVariant,
                                            ),
                                        ) {
                                            Text(
                                                label,
                                                Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                                style = type.labelMedium,
                                                color = if (highlight) semanticAccent else colors.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        InlineChipAction(
                            label = "软重启（使框架生效）",
                            tint = colors.primary,
                            icon = PuddingIcon.Refresh,
                            onClick = onRequestSoftReboot,
                        )
                    }

                    else -> if (!veryCompact) {
                        val chips = buildHomeChips(state)
                        if (chips.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                chips.forEach { (label, highlight) ->
                                    Surface(
                                        shape = CircleShape,
                                        color = colors.surface,
                                        border = BorderStroke(
                                            1.dp,
                                            if (highlight) semanticAccent.copy(alpha = 0.35f) else colors.outlineVariant,
                                        ),
                                    ) {
                                        Text(
                                            label,
                                            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                            style = type.labelMedium,
                                            color = if (highlight) semanticAccent else colors.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 底部三项紧凑状态微卡片
            val interactive = !state.busy && !state.pairing
            Row(
                Modifier.fillMaxWidth().padding(bottom = if (compact) 0.dp else 4.dp),
                horizontalArrangement = Arrangement.spacedBy(PuddingSpace.small),
            ) {
                QuickStatusTile(
                    modifier = Modifier.weight(1f),
                    compact = compact,
                    icon = PuddingIcon.Wifi,
                    label = "无线调试",
                    value = if (state.device.wirelessDebuggingEnabled) "已开启" else "未开启",
                    done = state.device.wirelessDebuggingEnabled,
                    active = stage == Stage.WIRELESS_OFF,
                    enabled = interactive,
                    onClick = onWirelessClick,
                )
                QuickStatusTile(
                    modifier = Modifier.weight(1f),
                    compact = compact,
                    icon = PuddingIcon.Key,
                    label = "配对",
                    value = when {
                        state.pairing -> "进行中"
                        state.everPaired -> "已配对"
                        else -> "待配对"
                    },
                    done = state.everPaired && !state.pairing,
                    active = state.pairing || stage == Stage.PAIR_REQUIRED,
                    enabled = interactive && state.device.wirelessDebuggingEnabled,
                    onClick = onPairClick,
                )
                QuickStatusTile(
                    modifier = Modifier.weight(1f),
                    compact = compact,
                    icon = PuddingIcon.Apps,
                    label = "管理器",
                    value = when {
                        state.managerPhase != null -> "安装中"
                        state.device.managerInstalled -> state.device.managerVersion?.let {
                            if (it.startsWith("v", ignoreCase = true)) it else "v$it"
                        } ?: "已安装"
                        else -> "未安装"
                    },
                    done = state.device.managerInstalled,
                    active = state.managerPhase != null || stage == Stage.MANAGER_REQUIRED,
                    enabled = interactive,
                    onClick = onManagerClick,
                )
            }
        }
    }
}

/**
 * 已发现配对端口时的专属 6 位 PIN 框 + 自绘九键数字键盘。
 * 不唤起系统输入法，在分屏与小米小窗下也能单手精准点击，输满 6 位自动提交。
 */
@Composable
private fun PairingPinPadView(
    port: Int,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
    onShowHelp: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val view = LocalView.current
    var code by remember(port) { mutableStateOf("") }

    fun appendDigit(d: String) {
        if (code.length >= 6) return
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        val next = code + d
        code = next
        if (next.length == 6) {
            onSubmit(next)
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().navigationBarsPadding()) {
        val compact = maxHeight < 420.dp
        Column(
            Modifier
                .fillMaxSize()
                .padding(
                    horizontal = if (compact) PuddingSpace.inset else PuddingSpace.gutter,
                    vertical = if (compact) PuddingSpace.small else PuddingSpace.gap,
                ),
            verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
        ) {
            // 顶部精简状态行
            Row(
                Modifier.fillMaxWidth().padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "输入六位配对码",
                        style = if (compact) type.titleMedium else type.titleLarge,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(7.dp).background(colors.tertiary, CircleShape))
                        Text(
                            "端口 $port · 输满自动配对",
                            style = type.bodySmall,
                            color = colors.tertiary,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(
                        onClick = onShowHelp,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) { Text("步骤", style = type.labelMedium) }
                    TextButton(
                        onClick = onCancel,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) { Text("取消", style = type.labelMedium, color = colors.onSurfaceVariant) }
                }
            }

            // 6 位密码展示格
            Row(
                Modifier.fillMaxWidth().padding(vertical = if (compact) 0.dp else 4.dp),
                horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
            ) {
                for (i in 0 until 6) {
                    val ch = code.getOrNull(i)?.toString().orEmpty()
                    val isCurrent = i == code.length
                    val filled = ch.isNotEmpty()
                    val borderColor = when {
                        isCurrent -> colors.primary
                        filled -> colors.tertiary.copy(alpha = 0.5f)
                        else -> colors.outlineVariant
                    }
                    val bgColor = when {
                        filled -> colors.tertiary.copy(alpha = 0.08f)
                        isCurrent -> colors.primary.copy(alpha = 0.06f)
                        else -> colors.surface
                    }
                    Surface(
                        modifier = Modifier.weight(1f).height(if (compact) 40.dp else 50.dp),
                        shape = MaterialTheme.shapes.small,
                        color = bgColor,
                        border = BorderStroke(if (isCurrent) 1.8.dp else 1.dp, borderColor),
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (filled) {
                                Text(
                                    ch,
                                    style = (if (compact) type.titleLarge else type.headlineMedium).copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                    color = colors.onSurface,
                                )
                            } else if (isCurrent) {
                                Box(
                                    Modifier
                                        .size(width = 12.dp, height = 2.dp)
                                        .background(colors.primary, CircleShape),
                                )
                            }
                        }
                    }
                }
            }

            // 自绘 3x4 九宫格数字键盘（小窗/分屏自动压缩适配，全屏保持舒适键高不拉扁）
            val rows = listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9"),
                listOf("清空", "0", "⌫"),
            )
            val keyGap = if (compact) 6.dp else 8.dp
            Box(
                Modifier.weight(1f).fillMaxWidth().padding(bottom = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 276.dp),
                    verticalArrangement = Arrangement.spacedBy(keyGap),
                ) {
                    rows.forEach { rowKeys ->
                        Row(
                            Modifier.weight(1f).fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(keyGap),
                        ) {
                            rowKeys.forEach { key ->
                                val isAction = key == "清空" || key == "⌫"
                                val enabled = if (isAction) code.isNotEmpty() else code.length < 6
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxSize()
                                        .clip(MaterialTheme.shapes.medium)
                                        .clickable(enabled = enabled, role = Role.Button) {
                                            when (key) {
                                                "清空" -> {
                                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                                    code = ""
                                                }
                                                "⌫" -> {
                                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                                    if (code.isNotEmpty()) code = code.dropLast(1)
                                                }
                                                else -> appendDigit(key)
                                            }
                                        },
                                    shape = MaterialTheme.shapes.medium,
                                    color = if (isAction) colors.surfaceContainerHigh else colors.surface,
                                    border = BorderStroke(
                                        1.dp,
                                        if (isAction) Color.Transparent else colors.outlineVariant,
                                    ),
                                ) {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text(
                                            text = key,
                                            style = when {
                                                isAction && compact -> type.labelMedium
                                                isAction -> type.labelLarge
                                                compact -> type.titleMedium.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                                else -> type.headlineMedium.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                            },
                                            color = when {
                                                !enabled -> colors.onSurfaceVariant.copy(alpha = 0.35f)
                                                isAction -> colors.onSurfaceVariant
                                                else -> colors.onSurface
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** B2 陶瓷微光居中大圆钮：浅色温润白瓷 + 蓝/绿微光环，深色磨砂石板玻璃 + 柔和光晕。 */
@Composable
private fun CeramicOrb(
    accent: Color,
    darkTheme: Boolean,
    compact: Boolean,
    icon: PuddingIcon,
    mainText: String,
    subText: String,
    spinning: Boolean,
    progress: Float?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val infinite = rememberInfiniteTransition(label = "orbSpin")
    val spinAngle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1150, easing = LinearEasing), RepeatMode.Restart),
        label = "spinAngle",
    )
    val animatedProgress by animateFloatAsState(
        targetValue = (progress ?: 0f).coerceIn(0f, 1f),
        animationSpec = tween(220),
        label = "arcProgress",
    )

    val orbGradient = if (darkTheme) {
        Brush.verticalGradient(listOf(Color(0xFF1F2738), Color(0xFF141925)))
    } else {
        Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFF1F5F9)))
    }
    val borderColor = accent.copy(alpha = if (darkTheme) 0.36f else 0.24f)
    val shadowColor = if (darkTheme) Color.Black.copy(alpha = 0.6f) else accent.copy(alpha = 0.24f)
    val outerSize = if (compact) 154.dp else 228.dp
    val innerSize = if (compact) 110.dp else 156.dp
    val trackInsetDp = if (compact) 15.dp else 23.dp
    val haloInsetDp = if (compact) 6.dp else 10.dp

    Box(
        Modifier.size(outerSize),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = if (darkTheme) 0.24f else 0.16f), Color.Transparent),
                    center = center,
                    radius = size.minDimension / 2f,
                ),
                radius = size.minDimension / 2f,
                center = center,
            )
            drawCircle(
                color = accent.copy(alpha = 0.18f),
                radius = (size.minDimension / 2f) - haloInsetDp.toPx(),
                center = center,
                style = Stroke(width = 1.2.dp.toPx()),
            )
            val trackInset = trackInsetDp.toPx()
            val arcSize = Size(size.width - trackInset * 2, size.height - trackInset * 2)
            drawArc(
                color = accent.copy(alpha = 0.20f),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(trackInset, trackInset),
                size = arcSize,
                style = Stroke(width = 2.5.dp.toPx()),
            )
            when {
                progress != null -> drawArc(
                    color = accent,
                    startAngle = -90f,
                    sweepAngle = animatedProgress * 360f,
                    useCenter = false,
                    topLeft = Offset(trackInset, trackInset),
                    size = arcSize,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                )
                spinning -> drawArc(
                    color = accent,
                    startAngle = spinAngle - 90f,
                    sweepAngle = 105f,
                    useCenter = false,
                    topLeft = Offset(trackInset, trackInset),
                    size = arcSize,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }

        // 中央陶瓷圆钮本体
        Box(
            Modifier
                .size(innerSize)
                .shadow(
                    elevation = if (darkTheme) 16.dp else 14.dp,
                    shape = CircleShape,
                    ambientColor = shadowColor,
                    spotColor = shadowColor,
                )
                .clip(CircleShape)
                .background(orbGradient)
                .border(1.5.dp, borderColor, CircleShape)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .clearAndSetSemantics { contentDescription = "$mainText，$subText" },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 5.dp),
            ) {
                PuddingGlyph(
                    icon = icon,
                    size = if (compact) 26.dp else 34.dp,
                    tint = accent,
                    strokeWidth = if (compact) 2.dp else 2.2.dp,
                )
                Text(
                    mainText,
                    style = (if (compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium).copy(
                        fontWeight = FontWeight.Bold,
                        fontFamily = if (mainText.contains(':')) FontFamily.Monospace else FontFamily.Default,
                    ),
                    color = accent,
                )
                Text(
                    subText,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = if (compact) 10.sp else 12.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun QuickStatusTile(
    icon: PuddingIcon,
    label: String,
    value: String,
    done: Boolean,
    active: Boolean,
    enabled: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val icoBg = when {
        done -> colors.tertiary.copy(alpha = 0.13f)
        active -> colors.primary.copy(alpha = 0.12f)
        else -> colors.surfaceContainerHigh
    }
    val icoTint = when {
        done -> colors.tertiary
        active -> colors.primary
        else -> colors.onSurfaceVariant
    }

    Surface(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .clearAndSetSemantics { contentDescription = "$label，$value" },
        shape = MaterialTheme.shapes.medium,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(
            Modifier.padding(horizontal = 6.dp, vertical = if (compact) 7.dp else 11.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 3.dp),
        ) {
            Box(
                Modifier
                    .size(if (compact) 22.dp else 28.dp)
                    .background(icoBg, RoundedCornerShape(if (compact) 7.dp else 9.dp)),
                contentAlignment = Alignment.Center,
            ) {
                PuddingGlyph(icon = icon, size = if (compact) 13.dp else 15.dp, tint = icoTint, strokeWidth = 1.9.dp)
            }
            if (!compact) Spacer(Modifier.height(1.dp))
            Text(
                label,
                style = type.bodySmall.copy(fontSize = if (compact) 10.sp else 12.sp),
                color = colors.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                value,
                style = type.labelMedium.copy(
                    fontSize = if (compact) 11.sp else 12.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StatusPill(label: String, dotColor: Color) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(7.dp).background(dotColor, CircleShape))
            Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun CompactBanner(
    text: String,
    actionLabel: String,
    tint: Color,
    onAction: () -> Unit,
    onDismiss: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = tint.copy(alpha = 0.09f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.25f)),
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = tint,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(
                onClick = onAction,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(actionLabel, style = MaterialTheme.typography.labelMedium, color = tint)
            }
            if (onDismiss != null) {
                TextButton(
                    onClick = onDismiss,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text("忽略", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun InlineChipAction(
    label: String,
    tint: Color,
    icon: PuddingIcon? = null,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .heightIn(min = 34.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        shape = CircleShape,
        color = tint.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.24f)),
    ) {
        Row(
            Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (icon != null) {
                PuddingGlyph(icon = icon, size = 14.dp, tint = tint, strokeWidth = 2.dp)
            }
            Text(
                label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = tint,
            )
        }
    }
}

/* ============================================================================
 * Tab 2: 日志（固定满屏高度终端视图 + 筛选 + 一键复制）
 * ============================================================================ */

@Composable
private fun LogsTab(state: MainViewModel.UiState) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val context = LocalContext.current
    val view = LocalView.current
    val listState = rememberLazyListState()

    var filter by rememberSaveable { mutableStateOf(LogFilter.ALL) }
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000)
            copied = false
        }
    }

    val errorCount = remember(state.log) {
        state.log.count { it.contains("[-]") || it.contains("PARKED") }
    }
    val filteredLines = remember(state.log, filter) {
        when (filter) {
            LogFilter.ALL -> state.log
            LogFilter.KEY -> state.log.filter {
                it.contains("[+]") || it.contains("[-]") || it.contains("[*]") ||
                    it.contains("PARKED") || it.contains("CROWNED") || it.startsWith("===")
            }
            LogFilter.ERROR -> state.log.filter { it.contains("[-]") || it.contains("PARKED") }
        }
    }

    LaunchedEffect(filteredLines.size) {
        if (filteredLines.isNotEmpty()) {
            listState.scrollToItem(filteredLines.lastIndex)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = PuddingSpace.gutter, vertical = PuddingSpace.gap),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("运行日志", Modifier.semantics { heading() }, style = type.headlineLarge)
                Text("仅保留本次开机最近一次记录", style = type.bodySmall, color = colors.onSurfaceVariant)
            }
            if (state.log.isNotEmpty()) {
                Surface(
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.small)
                        .clickable(role = Role.Button) {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("PuddingRoot Log", state.log.joinToString("\n")))
                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            copied = true
                        },
                    shape = MaterialTheme.shapes.small,
                    color = colors.surface,
                    border = BorderStroke(1.dp, colors.outlineVariant),
                ) {
                    Text(
                        if (copied) "已复制 ✓" else "复制全文",
                        Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        style = type.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (copied) colors.tertiary else colors.onSurface,
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LogFilter.entries.forEach { f ->
                val selected = filter == f
                val text = when (f) {
                    LogFilter.ALL -> "${f.label} (${state.log.size})"
                    LogFilter.KEY -> f.label
                    LogFilter.ERROR -> "${f.label} ($errorCount)"
                }
                Surface(
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(role = Role.Button) { filter = f },
                    shape = CircleShape,
                    color = if (selected) colors.primary else colors.surface,
                    border = if (selected) null else BorderStroke(1.dp, colors.outlineVariant),
                ) {
                    Text(
                        text,
                        Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        style = type.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                    )
                }
            }
        }

        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth().padding(bottom = 4.dp),
            shape = MaterialTheme.shapes.large,
            color = colors.surface,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            if (filteredLines.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (state.log.isEmpty()) "运行后日志会显示在这里" else "当前筛选下暂无记录",
                        style = type.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            } else {
                SelectionContainer {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(14.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        items(filteredLines) { line ->
                            val lineColor = when {
                                line.contains("[-]") || line.contains("PARKED") -> colors.error
                                line.contains("[+]") || line.contains("CROWNED") -> colors.tertiary
                                line.contains("[*]") -> colors.primary
                                line.startsWith("===") || line.startsWith("---") -> colors.onSurface
                                else -> colors.onSurfaceVariant
                            }
                            val lineWeight = when {
                                line.contains("[-]") || line.contains("PARKED") ||
                                    line.contains("[+]") || line.contains("CROWNED") -> FontWeight.Medium
                                line.startsWith("===") || line.startsWith("---") -> FontWeight.SemiBold
                                else -> FontWeight.Normal
                            }
                            Text(
                                text = line,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                fontWeight = lineWeight,
                                color = lineColor,
                            )
                        }
                    }
                }
            }
        }
    }
}

/* ============================================================================
 * Tab 3: 设置（更新 / 配对 / 管理器 / 偏好 / 安全边界）
 * ============================================================================ */

@Composable
private fun SettingsTab(
    state: MainViewModel.UiState,
    vm: MainViewModel,
    onRequestRepair: () -> Unit,
    onShowPairingHelp: () -> Unit,
    onOpenPermissionsGuide: () -> Unit,
    onRequestNotifPermission: () -> Unit,
    onOpenUpdateDialog: () -> Unit,
    onRequestSoftReboot: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = PuddingSpace.gutter, vertical = PuddingSpace.gap),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("设置", Modifier.semantics { heading() }, style = type.headlineLarge)
            Surface(
                shape = CircleShape,
                color = colors.surface,
                border = BorderStroke(1.dp, colors.outlineVariant),
            ) {
                Text(
                    "v${BuildConfig.VERSION_NAME}",
                    Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    style = type.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = colors.onSurfaceVariant,
                )
            }
        }

        // ---- 权限与 HyperOS 适配 ----
        SettingsSectionHeader("权限与 HyperOS 适配")
        SettingsCard {
            SettingsRow(
                icon = PuddingIcon.Shield,
                iconHighlight = !state.permissions.allGranted,
                title = "权限引导（HyperOS 完整体验）",
                subtitle = if (state.permissions.allGranted) {
                    "通知、超级岛、后台弹出与安装权限已全部就绪"
                } else {
                    "一键配置通知、小米超级岛、后台自动跳回与安装权限"
                },
                trailingText = "${state.permissions.grantedCount}/${state.permissions.totalCount}",
                trailingColor = if (state.permissions.allGranted) colors.tertiary else colors.primary,
                onClick = onOpenPermissionsGuide,
            )
            SettingsDivider()
            SettingsSwitchRow(
                icon = PuddingIcon.Bell,
                title = "小米超级岛 / 实时更新",
                subtitle = "配对与获取 Root 期间在超级岛显示实时胶囊进度",
                checked = state.liveIslandEnabled,
                onCheckedChange = { vm.setLiveIslandEnabled(it) },
            )
        }

        // ---- 应用更新 ----
        SettingsSectionHeader("应用更新")
        SettingsCard {
            val updateSubtitle = when (val u = state.updateState) {
                is UpdateState.Idle -> "当前 v${BuildConfig.VERSION_NAME} · 从 GitHub Releases 检查"
                is UpdateState.Checking -> "正在查询最新发布包…"
                is UpdateState.UpToDate -> if (u.manual) "已是最新版本（v${BuildConfig.VERSION_NAME}）" else "当前 v${BuildConfig.VERSION_NAME}"
                is UpdateState.Available -> "发现新版本 v${u.release.version}，点此查看并安装"
                is UpdateState.Downloading -> u.phase
                is UpdateState.Error -> u.message
            }
            val updateBadge = when (state.updateState) {
                is UpdateState.Available -> "有更新"
                is UpdateState.Checking -> "检查中"
                is UpdateState.Downloading -> "下载中"
                else -> "检查"
            }
            val badgeColor = if (state.updateState is UpdateState.Available) colors.primary else colors.onSurfaceVariant
            SettingsRow(
                icon = PuddingIcon.Download,
                iconHighlight = state.updateState is UpdateState.Available,
                title = "检查应用更新",
                subtitle = updateSubtitle,
                trailingText = updateBadge,
                trailingColor = badgeColor,
                onClick = {
                    when (state.updateState) {
                        is UpdateState.Available, is UpdateState.Downloading -> onOpenUpdateDialog()
                        else -> vm.checkAppUpdate(manual = true)
                    }
                },
            )
            if (state.updateState is UpdateState.Downloading) {
                val p = state.updateState.progress
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    if (p != null) {
                        LinearProgressIndicator(
                            progress = { p },
                            modifier = Modifier.fillMaxWidth().height(4.dp),
                            strokeCap = StrokeCap.Round,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(4.dp),
                            strokeCap = StrokeCap.Round,
                        )
                    }
                }
            }
            SettingsDivider()
            SettingsSwitchRow(
                icon = PuddingIcon.Bell,
                title = "启动时自动检查更新",
                subtitle = "仅在联网时静默检查最新 Release",
                checked = state.autoCheckUpdates,
                onCheckedChange = { vm.setAutoCheckUpdates(it) },
            )
        }

        // ---- 无线调试与配对 ----
        SettingsSectionHeader("无线调试与配对")
        SettingsCard {
            SettingsRow(
                icon = PuddingIcon.Wifi,
                title = "打开无线调试",
                subtitle = "直达开发者选项中的无线调试开关",
                trailingText = if (state.device.wirelessDebuggingEnabled) "已开启" else "未开启",
                trailingColor = if (state.device.wirelessDebuggingEnabled) colors.tertiary else colors.onSurfaceVariant,
                onClick = { vm.openDeveloperOptions() },
            )
            SettingsDivider()
            SettingsRow(
                icon = PuddingIcon.Key,
                title = "重新配对本机",
                subtitle = "撤销 USB 调试授权或配对失效后使用",
                trailingText = if (state.everPaired) "已配对" else "未配对",
                trailingColor = if (state.everPaired) colors.tertiary else colors.onSurfaceVariant,
                onClick = onRequestRepair,
            )
            SettingsDivider()
            SettingsRow(
                icon = PuddingIcon.Bell,
                title = "通知权限与配对样式",
                subtitle = "配对码在通知栏输入，HyperOS 需原生通知样式",
                trailingText = if (state.notificationsAllowed) "已授权" else "未开启",
                trailingColor = if (state.notificationsAllowed) colors.tertiary else colors.error,
                onClick = onRequestNotifPermission,
            )
            SettingsDivider()
            SettingsRow(
                icon = PuddingIcon.Info,
                title = "配对步骤指南",
                subtitle = "查看四步配对与通知设置说明",
                onClick = onShowPairingHelp,
            )
        }

        // ---- KernelSU 管理器 ----
        SettingsSectionHeader("KernelSU 管理器")
        SettingsCard {
            SettingsRow(
                icon = PuddingIcon.Apps,
                title = "打开 KernelSU 管理器",
                subtitle = if (state.device.managerInstalled) {
                    "当前已安装 ${state.device.managerVersion ?: "官方版"}"
                } else {
                    "尚未安装管理器"
                },
                onClick = {
                    if (state.device.managerInstalled) vm.openManager() else vm.installManager(forceUpdate = false)
                },
            )
            SettingsDivider()
            SettingsRow(
                icon = PuddingIcon.Download,
                title = if (state.device.managerInstalled) "下载 / 更新官方管理器" else "下载并安装管理器",
                subtitle = state.managerPhase ?: "从 tiann/KernelSU 官方最新 Release 下载校验",
                onClick = { vm.installManager(forceUpdate = true) },
            )
            SettingsDivider()
            SettingsRow(
                icon = PuddingIcon.Refresh,
                title = "软重启（重启系统框架）",
                subtitle = "仅重启 zygote，保留本次临时 Root 并使模块生效",
                onClick = onRequestSoftReboot,
            )
            if (state.managerPhase != null) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    val p = state.progress
                    if (p != null) {
                        LinearProgressIndicator(
                            progress = { p },
                            modifier = Modifier.fillMaxWidth().height(4.dp),
                            strokeCap = StrokeCap.Round,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(4.dp),
                            strokeCap = StrokeCap.Round,
                        )
                    }
                }
            }
        }

        // ---- 体验与偏好 ----
        SettingsSectionHeader("体验与偏好")
        SettingsCard {
            SettingsSwitchRow(
                icon = PuddingIcon.Sun,
                title = "执行期间保持常亮",
                subtitle = "防止加载内核模块期间息屏中断",
                checked = state.keepScreenOn,
                onCheckedChange = { vm.setKeepScreenOn(it) },
            )
            SettingsDivider()
            SettingsSwitchRow(
                icon = PuddingIcon.Refresh,
                title = "获取 Root 后提示软重启",
                subtitle = "非首次安装拿回权限后弹出软重启对话框",
                checked = state.promptSoftReboot,
                onCheckedChange = { vm.setPromptSoftReboot(it) },
            )
            SettingsDivider()
            SettingsSwitchRow(
                icon = PuddingIcon.Apps,
                title = "成功后自动打开管理器",
                subtitle = "Root 验收通过后直接跳转到 KernelSU",
                checked = state.autoOpenManager,
                onCheckedChange = { vm.setAutoOpenManager(it) },
            )
            SettingsDivider()
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("外观主题", style = type.labelLarge)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(colors.surfaceContainerHigh, MaterialTheme.shapes.small)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    ThemeMode.entries.forEach { mode ->
                        val selected = state.themeMode == mode
                        Box(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (selected) colors.surface else Color.Transparent)
                                .clickable(role = Role.RadioButton) { vm.setThemeMode(mode) }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                mode.label,
                                style = type.labelMedium.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                color = if (selected) colors.primary else colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        // ---- 设备与安全边界 ----
        SettingsSectionHeader("设备与安全边界")
        SettingsCard {
            SettingsRow(
                icon = PuddingIcon.Shield,
                title = "适配环境",
                subtitle = "Xiaomi 17 (pudding) · ${state.device.androidVersion} · 内置 LKM v3.3.2",
                showChevron = false,
                onClick = null,
            )
            SettingsDivider()
            SettingsRow(
                icon = PuddingIcon.Info,
                title = "发布仓库",
                subtitle = "github.com/${BuildConfig.GITHUB_REPO}",
                showChevron = false,
                onClick = null,
            )
        }

        Surface(
            Modifier.fillMaxWidth().padding(bottom = 12.dp),
            shape = MaterialTheme.shapes.medium,
            color = colors.surfaceContainerHigh,
        ) {
            Text(
                "安全提示：全程仅在内存中临时提权，不写入任何分区、不动 Bootloader；每次开机仅允许加载一次模块。若日志出现 PARKED，切勿手动强杀后台进程，直接重启手机即可。",
                Modifier.padding(14.dp),
                style = type.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

/* ============================================================================
 * 底部导航栏 & 通用弹窗组件
 * ============================================================================ */

@Composable
private fun BottomNavBar(
    current: MainTab,
    hasUpdateDot: Boolean,
    hasLogErrorDot: Boolean,
    onSelect: (MainTab) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surface,
        tonalElevation = 0.dp,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            HorizontalDivider(thickness = 1.dp, color = colors.outlineVariant)
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MainTab.entries.forEach { tab ->
                    val selected = tab == current
                    val tint = if (selected) colors.primary else colors.onSurfaceVariant
                    val showDot = (tab == MainTab.SETTINGS && hasUpdateDot) ||
                        (tab == MainTab.LOGS && hasLogErrorDot)
                    val dotColor = if (tab == MainTab.LOGS) colors.error else colors.primary

                    Column(
                        Modifier
                            .clip(MaterialTheme.shapes.medium)
                            .clickable(role = Role.Tab) { onSelect(tab) }
                            .padding(horizontal = 20.dp, vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Box(
                            Modifier
                                .clip(CircleShape)
                                .background(if (selected) colors.primary.copy(alpha = 0.12f) else Color.Transparent)
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            PuddingGlyph(icon = tab.icon, size = 20.dp, tint = tint)
                            if (showDot) {
                                Box(
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .size(6.dp)
                                        .background(dotColor, CircleShape),
                                )
                            }
                        }
                        Text(
                            tab.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = tint,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionHeader(title: String) {
    Text(
        title,
        Modifier.padding(start = 4.dp, top = 4.dp),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(content = content)
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        Modifier.padding(horizontal = 16.dp),
        thickness = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
    )
}

@Composable
private fun SettingsRow(
    icon: PuddingIcon,
    title: String,
    subtitle: String,
    iconHighlight: Boolean = false,
    trailingText: String? = null,
    trailingColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    showChevron: Boolean = true,
    onClick: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(32.dp)
                .background(
                    if (iconHighlight) colors.primary.copy(alpha = 0.12f) else colors.surfaceContainerHigh,
                    RoundedCornerShape(10.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            PuddingGlyph(
                icon = icon,
                size = 16.dp,
                tint = if (iconHighlight) colors.primary else colors.onSurface,
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = type.labelLarge, color = colors.onSurface)
            Text(subtitle, style = type.bodySmall, color = colors.onSurfaceVariant)
        }
        if (trailingText != null) {
            Text(
                trailingText,
                style = type.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = trailingColor,
            )
        }
        if (showChevron && onClick != null) {
            PuddingGlyph(
                icon = PuddingIcon.ChevronRight,
                size = 16.dp,
                tint = colors.onSurfaceVariant.copy(alpha = 0.5f),
            )
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: PuddingIcon,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Switch) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(32.dp)
                .background(colors.surfaceContainerHigh, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            PuddingGlyph(icon = icon, size = 16.dp, tint = colors.onSurface)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = type.labelLarge, color = colors.onSurface)
            Text(subtitle, style = type.bodySmall, color = colors.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedTrackColor = colors.primary,
                checkedThumbColor = colors.onPrimary,
            ),
        )
    }
}

@Composable
private fun PairingHelpDialog(
    pairingStatus: PairingStatus,
    onOpenNotificationSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    val portFound = pairingStatus is PairingStatus.PortFound
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("配对步骤指南") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                StepRow(1, "点「开始配对」，自动跳到开发者选项的「无线调试」")
                StepRow(2, "确认开关已打开，再点「无线调试」这一行进入详情")
                StepRow(3, "选「使用配对码配对设备」，保持配对码弹窗不要关闭")
                StepRow(4, "在弹出的悬浮通知或下拉通知栏里输入六位配对码", highlight = portFound)
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = colors.surfaceContainerHigh,
                ) {
                    Text(
                        "HyperOS 免长按提示：在本应用通知设置中打开「悬浮通知」，发现端口会直接顶部弹出输入框；若仍被折叠，可在「设置 → 通知与状态栏 → 通知显示设置」临时切换为「原生样式」。",
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        style = type.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("知道了") }
        },
        dismissButton = {
            TextButton(onClick = onOpenNotificationSettings) { Text("通知设置") }
        },
    )
}

@Composable
private fun PermissionsGuideDialog(
    permissions: PermissionStatus,
    onRequestNotifications: () -> Unit,
    onOpenPromoted: () -> Unit,
    onOpenBackgroundStart: () -> Unit,
    onOpenUnknownSources: () -> Unit,
    onOpenFloatNotificationSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("权限引导")
                Text(
                    "${permissions.grantedCount}/${permissions.totalCount} 已就绪",
                    style = type.labelMedium,
                    color = if (permissions.allGranted) colors.tertiary else colors.primary,
                )
            }
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PermissionGuideItem(
                    title = "通知权限（必需）",
                    desc = "配对码输入与实时进度通知；建议顺手打开「悬浮通知」免长按输入",
                    granted = permissions.notificationsAllowed,
                    onClick = onRequestNotifications,
                )
                PermissionGuideItem(
                    title = "小米超级岛 / 实时更新",
                    desc = "允许实时更新后，配对与加载模块进度将直接显示在超级岛胶囊",
                    granted = permissions.liveIslandAllowed,
                    onClick = onOpenPromoted,
                )
                PermissionGuideItem(
                    title = "后台弹出界面（HyperOS）",
                    desc = "开启后配对完成会自动跳回布丁 Root，不再被系统拦截",
                    granted = permissions.backgroundStartAllowed,
                    onClick = onOpenBackgroundStart,
                )
                PermissionGuideItem(
                    title = "安装未知应用",
                    desc = "用于下载并安装 KernelSU 管理器及应用内自动更新",
                    granted = permissions.installPackagesAllowed,
                    onClick = onOpenUnknownSources,
                )
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.small,
                    color = colors.surfaceContainerHigh,
                ) {
                    Column(
                        Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            "HyperOS 通知输入提示",
                            style = type.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurface,
                        )
                        Text(
                            "小米样式通知默认会折叠操作按钮。点下方「悬浮通知」开启横幅弹出，发现配对端口时可直接点击输入；或到系统「通知显示设置」切换为「原生样式」。",
                            style = type.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("完成") }
        },
        dismissButton = {
            TextButton(onClick = onOpenFloatNotificationSettings) { Text("悬浮通知") }
        },
    )
}

@Composable
private fun PermissionGuideItem(
    title: String,
    desc: String,
    granted: Boolean,
    onClick: () -> Unit,
) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClick = onClick),
        shape = MaterialTheme.shapes.small,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = type.labelLarge, color = colors.onSurface)
                Text(desc, style = type.bodySmall, color = colors.onSurfaceVariant)
            }
            Surface(
                shape = CircleShape,
                color = if (granted) colors.tertiary.copy(alpha = 0.13f) else colors.primary.copy(alpha = 0.12f),
            ) {
                Text(
                    if (granted) "已开启" else "去开启",
                    Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    style = type.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (granted) colors.tertiary else colors.primary,
                )
            }
        }
    }
}

@Composable
private fun UpdateReleaseDialog(
    release: AppUpdate.Release,
    downloading: UpdateState.Downloading?,
    onDownload: () -> Unit,
    onDismiss: () -> Unit,
) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = { if (downloading == null) onDismiss() },
        title = { Text("发现新版本 v${release.version}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "当前版本 v${BuildConfig.VERSION_NAME} → 最新版本 ${release.tagName}",
                    style = type.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                if (release.notes.isNotBlank()) {
                    Surface(
                        Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.small,
                        color = colors.surfaceContainerHigh,
                    ) {
                        Text(
                            release.notes.take(600),
                            Modifier.padding(12.dp),
                            style = type.bodySmall,
                            color = colors.onSurface,
                        )
                    }
                }
                if (downloading != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val p = downloading.progress
                        if (p != null) {
                            LinearProgressIndicator(
                                progress = { p },
                                modifier = Modifier.fillMaxWidth().height(5.dp),
                                strokeCap = StrokeCap.Round,
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().height(5.dp),
                                strokeCap = StrokeCap.Round,
                            )
                        }
                        Text(downloading.phase, style = type.bodySmall, color = colors.primary)
                    }
                }
            }
        },
        confirmButton = {
            if (downloading == null) {
                TextButton(onClick = onDownload) { Text("立即下载安装") }
            }
        },
        dismissButton = {
            if (downloading == null) {
                TextButton(onClick = onDismiss) { Text("稍后") }
            }
        },
    )
}

@Composable
private fun StepRow(number: Int, text: String, highlight: Boolean = false) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .padding(top = 2.dp)
                .size(20.dp)
                .background(
                    if (highlight) colors.tertiary else colors.surfaceContainerHigh,
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "$number",
                style = type.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (highlight) colors.onTertiary else colors.onSurface,
            )
        }
        Text(
            text,
            Modifier.weight(1f),
            style = type.bodyMedium,
            fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Normal,
            color = if (highlight) colors.tertiary else colors.onSurface,
        )
    }
}

/* ============================================================================
 * 文案辅助函数
 * ============================================================================ */

private fun formatElapsed(seconds: Int): String = "%02d:%02d".format(seconds / 60, seconds % 60)

private fun stageStatusLabel(state: MainViewModel.UiState): String = when (state.stage) {
    Stage.WIRELESS_OFF -> "待开启"
    Stage.PAIR_REQUIRED -> "待配对"
    Stage.PAIRING -> "配对中"
    Stage.MANAGER_REQUIRED -> "待安装"
    Stage.RUNNING -> when {
        state.softRebooting -> "软重启中"
        state.managerPhase != null -> "安装中"
        else -> "执行中"
    }
    Stage.READY -> if (state.needsReboot) "需重启" else "就绪"
    Stage.DONE -> "已 Root"
}

private fun orbMainLabel(state: MainViewModel.UiState): String = when (state.stage) {
    Stage.WIRELESS_OFF -> "无线调试"
    Stage.PAIR_REQUIRED -> if (state.notificationsAllowed) "开始配对" else "授权通知"
    Stage.PAIRING -> if (state.pairingStatus is PairingStatus.PortFound) "填配对码" else "等待端口"
    Stage.MANAGER_REQUIRED -> "安装管理器"
    Stage.RUNNING -> when {
        state.softRebooting -> "软重启中"
        state.managerPhase != null -> state.progress?.let { "${(it * 100).toInt()}%" } ?: "下载中"
        else -> formatElapsed(state.elapsedSeconds)
    }
    Stage.READY -> if (state.needsReboot) "请先重启" else "获取 Root"
    Stage.DONE -> "已生效"
}

private fun orbSubLabel(state: MainViewModel.UiState): String = when (state.stage) {
    Stage.WIRELESS_OFF -> "步骤 1 / 3"
    Stage.PAIR_REQUIRED -> "步骤 2 / 3"
    Stage.PAIRING -> if (state.pairingStatus is PairingStatus.PortFound) "下拉通知栏" else "点此回设置"
    Stage.MANAGER_REQUIRED -> "步骤 3 / 3"
    Stage.RUNNING -> when {
        state.softRebooting -> "请稍候"
        state.managerPhase != null -> "KernelSU"
        else -> "加载模块中"
    }
    Stage.READY -> if (state.needsReboot) "查看日志" else "点击启动"
    Stage.DONE -> "打开管理器"
}

private fun homeTitle(
    stage: Stage,
    needsReboot: Boolean,
    managerBusy: Boolean,
    softRebooting: Boolean,
    pairingStatus: PairingStatus,
): String = when (stage) {
    Stage.WIRELESS_OFF -> "先打开无线调试"
    Stage.PAIR_REQUIRED -> "配对本机无线调试"
    Stage.PAIRING -> when (pairingStatus) {
        is PairingStatus.PortFound -> "已发现配对端口"
        is PairingStatus.Working -> "正在验证配对码"
        else -> "等待配对端口"
    }
    Stage.MANAGER_REQUIRED -> "安装 KernelSU 管理器"
    Stage.RUNNING -> when {
        softRebooting -> "正在执行软重启"
        managerBusy -> "正在安装管理器"
        else -> "正在获取临时 Root"
    }
    Stage.READY -> if (needsReboot) "请先重启手机" else "一键获取临时 Root"
    Stage.DONE -> "Root 权限已生效"
}

private fun homeDesc(
    stage: Stage,
    needsReboot: Boolean,
    managerBusy: Boolean,
    softRebooting: Boolean,
    pairingStatus: PairingStatus,
    phase: String?,
    managerPhase: String?,
    outcome: RootEngine.Outcome?,
    wifiEnabled: Boolean,
): String = when (stage) {
    Stage.WIRELESS_OFF -> "前往开发者选项打开「无线调试」，开启后此处会自动进入下一步。"
    Stage.PAIR_REQUIRED -> "首次使用配对一次即可；保持设置弹窗打开，下拉通知栏输入配对码。"
    Stage.PAIRING -> when (pairingStatus) {
        is PairingStatus.PortFound -> "端口 ${pairingStatus.port} 已就绪，请立刻下拉通知栏填入六位配对码。"
        is PairingStatus.Working -> "正在与本机建立无线调试信任，请稍候…"
        else -> "请在设置里点击「使用配对码配对设备」，并保持对话框打开。"
    }
    Stage.MANAGER_REQUIRED -> "从 KernelSU 官方最新 Release 下载并校验安装包，需要联网。"
    Stage.RUNNING -> when {
        softRebooting -> "正在重启 Android 系统框架（zygote），约 5–10 秒后恢复，本次 Root 权限将保留。"
        managerBusy -> managerPhase ?: "正在下载并校验安装包，完成后拉起系统安装器。"
        else -> phase ?: "正在执行脚本，请保持应用在前台。"
    }
    Stage.READY -> when {
        needsReboot -> "每次开机仅允许加载一次模块，切勿强杀后台进程，直接重启手机。"
        outcome is RootEngine.Outcome.ConnectionFailed -> {
            if (outcome.reason == RootEngine.Outcome.Reason.NOT_RUNNING && wifiEnabled) {
                "无线调试未响应，请先关闭再重新打开无线调试；若曾撤销授权请重新配对。"
            } else {
                outcome.detail
            }
        }
        outcome is RootEngine.Outcome.ScriptFailed -> outcome.hint
        else -> "所有前置条件已就绪，点击中央按钮即可启动，本次开机内有效。"
    }
    Stage.DONE -> "KernelSU 与管理器已就绪，SELinux 已恢复 Enforcing，重启后失效。"
}

private fun buildHomeChips(state: MainViewModel.UiState): List<Pair<String, Boolean>> = when (state.stage) {
    Stage.DONE -> buildList {
        state.verification?.lkmVersion?.let { add("KernelSU v$it" to true) }
        if (state.verification?.crowned == true) add("CROWNED" to true)
        state.verification?.selinux?.let { add("SELinux $it" to false) }
        if (isEmpty()) add("本次开机有效" to true)
    }
    Stage.READY -> if (state.needsReboot) {
        listOf("安全保护已触发" to true, "请重启手机" to false)
    } else {
        listOf("LKM v3.3.2" to false, "内存态 · 不写分区" to false)
    }
    Stage.RUNNING -> buildList {
        if (state.keepScreenOn) add("防息屏已开" to false)
        if (state.running) add("保持前台运行" to false)
    }
    else -> emptyList()
}
