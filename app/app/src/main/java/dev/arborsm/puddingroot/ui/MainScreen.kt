package dev.arborsm.puddingroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arborsm.puddingroot.R
import dev.arborsm.puddingroot.root.RootEngine
import dev.arborsm.puddingroot.ui.MainViewModel.Stage
import studio.pudding.ui.PuddingButton
import studio.pudding.ui.PuddingCard
import studio.pudding.ui.PuddingDisclosure
import studio.pudding.ui.PuddingSpace

@Composable
fun MainScreen(state: MainViewModel.UiState, vm: MainViewModel) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    var stepsExpanded by rememberSaveable { mutableStateOf(false) }
    val stage = state.stage

    Surface(Modifier.fillMaxSize(), color = colors.background) {
        Box(Modifier.safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = PuddingSpace.readingWidth).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = PuddingSpace.gutter, vertical = PuddingSpace.section),
                verticalArrangement = Arrangement.spacedBy(PuddingSpace.gap),
            ) {
                Text(
                    "PUDDING ROOT",
                    style = type.labelMedium.copy(fontFamily = FontFamily.Monospace, letterSpacing = 2.sp),
                    color = colors.primary,
                )
                Text(
                    stringResource(R.string.app_name),
                    Modifier.semantics { heading() },
                    style = type.headlineLarge,
                )
                Text(
                    "${state.device.androidVersion} · 管理器${if (state.device.managerInstalled) "已安装" else "未安装"}",
                    style = type.bodyMedium,
                    color = colors.onSurfaceVariant,
                )

                ActionCard(state, vm)
                state.message?.let {
                    Text(it, style = type.bodyMedium, color = colors.error)
                }
                StepsCard(state, stepsExpanded) { stepsExpanded = it }
                if (state.running || state.log.isNotEmpty() || state.outcome != null) {
                    LogCard(state, Modifier.padding(top = PuddingSpace.gap))
                }
            }
        }
    }
}

/** 当前只能推进的一步；按钮做该做的准备，不在缺条件时直接跑脚本。 */
@Composable
private fun ActionCard(state: MainViewModel.UiState, vm: MainViewModel) {
    val type = MaterialTheme.typography
    val stage = state.stage
    PuddingCard(featured = true) {
        Text(
            if (stage == Stage.RUNNING && state.managerPhase != null) "正在安装管理器" else stageTitle(stage),
            style = type.titleLarge,
        )
        Text(stageBody(state), style = type.bodyMedium)
        if (stage == Stage.RUNNING) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(PuddingSpace.small),
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(state.phase ?: state.managerPhase ?: "处理中", style = type.bodySmall)
            }
        }
        if (stage != Stage.PAIRING) {
            PuddingButton(
                label = stageLabel(state),
                onClick = { vm.primary() },
                modifier = Modifier.fillMaxWidth(),
                enabled = stage != Stage.RUNNING && stage != Stage.DONE,
            )
        }
        if (stage == Stage.PAIR_REQUIRED && !state.notificationsAllowed) {
            OutcomeNotice("配对需要通知权限：配对码在通知栏里输入。")
        }
        if (stage == Stage.PAIRING) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(PuddingSpace.small),
            ) {
                OutlinedButton(
                    onClick = { vm.cancelPairing() },
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.medium,
                ) { Text("取消配对", style = type.labelLarge) }
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("等待配对码，请看通知栏", style = type.bodySmall)
            }
        }
        if (stage == Stage.READY) {
            when (val outcome = state.outcome) {
                is RootEngine.Outcome.ScriptFailed -> OutcomeNotice(outcome.hint)
                is RootEngine.Outcome.ConnectionFailed -> {
                    OutcomeNotice(outcome.detail)
                    TextButton(onClick = { vm.openDeveloperOptions() }) {
                        Text("打开开发者选项", style = type.labelLarge)
                    }
                }
                is RootEngine.Outcome.Success -> Unit
                null -> Unit
            }
        }
    }
}

@Composable
private fun StepsCard(
    state: MainViewModel.UiState,
    stepsExpanded: Boolean,
    onStepsExpandedChange: (Boolean) -> Unit,
) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    PuddingCard {
        Text("准备状态", Modifier.semantics { heading() }, style = type.titleMedium)
        StepRow(
            title = "无线调试",
            hint = "开发者选项 → 无线调试",
            status = if (state.device.wirelessDebuggingEnabled) "已开启" else "未开启",
            done = state.device.wirelessDebuggingEnabled,
        )
        StepRow(
            title = "配对",
            hint = "配对码在通知栏输入",
            status = when {
                state.everPaired -> "已配对"
                state.pairing -> "进行中"
                else -> "未配对"
            },
            done = state.everPaired,
            active = state.pairing,
        )
        StepRow(
            title = "KernelSU 管理器",
            hint = "从官方最新发行版安装",
            status = if (state.device.managerInstalled) "已安装" else "未安装",
            done = state.device.managerInstalled,
        )
        if (!state.everPaired) {
            HorizontalDivider()
            PuddingDisclosure(
                title = "配对步骤",
                expanded = stepsExpanded,
                actionLabel = if (stepsExpanded) "收起" else "展开",
                onExpandedChange = onStepsExpandedChange,
            ) {
                Text("1. 点「开始配对」，会自动跳到开发者选项的「无线调试」处", style = type.bodyMedium)
                Text("2. 打开右边的开关；然后点「无线调试」这一行的左边，进入下一页", style = type.bodyMedium)
                Text("3. 点「使用配对码配对设备」，保持这个对话框开着", style = type.bodyMedium)
                Text("4. 下拉通知栏，在「布丁 Root」的通知里点「输入配对码」，填入六位数字", style = type.bodyMedium)
            }
            Text(
                "小米设备如果通知里无法输入，请到 设置 → 通知与状态栏 → 通知显示设置，把通知样式改成「原生样式」。",
                style = type.bodySmall,
                color = colors.tertiary,
            )
        }
    }
}

@Composable
private fun StepRow(title: String, hint: String, status: String, done: Boolean, active: Boolean = false) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(PuddingSpace.gap),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = type.bodyLarge)
            Text(hint, style = type.bodySmall, color = colors.onSurfaceVariant)
        }
        when {
            done -> Pill(status, colors.tertiaryContainer, colors.onTertiaryContainer)
            active -> Pill(status, colors.secondaryContainer, colors.onSecondaryContainer)
            else -> Pill(status, colors.surfaceContainerHighest, colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun OutcomeNotice(text: String) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Text(
            text,
            Modifier.padding(PuddingSpace.gap),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun LogCard(state: MainViewModel.UiState, modifier: Modifier = Modifier) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    val listState = rememberLazyListState()
    LaunchedEffect(state.log.size) {
        if (state.log.isNotEmpty()) listState.scrollToItem(state.log.lastIndex)
    }
    PuddingCard(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("运行日志", Modifier.weight(1f).semantics { heading() }, style = type.titleMedium)
            if (state.log.isNotEmpty()) {
                Text("${state.log.size} 行", style = type.labelMedium, color = colors.onSurfaceVariant)
            }
        }
        if (state.log.isEmpty()) {
            Text("运行后这里会显示每一步进展。", style = type.bodyMedium, color = colors.onSurfaceVariant)
        } else {
            Surface(shape = MaterialTheme.shapes.medium, color = colors.surfaceContainerHigh) {
                SelectionContainer {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxWidth().height(240.dp).padding(PuddingSpace.gap),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        items(state.log) { line ->
                            Text(
                                line,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Pill(text: String, container: Color, content: Color) {
    Surface(shape = CircleShape, color = container, contentColor = content) {
        Text(
            text,
            Modifier.padding(horizontal = PuddingSpace.gap, vertical = PuddingSpace.tiny),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

private fun stageTitle(stage: Stage): String = when (stage) {
    Stage.WIRELESS_OFF -> "打开无线调试"
    Stage.PAIR_REQUIRED -> "完成配对"
    Stage.PAIRING -> "等待配对码"
    Stage.MANAGER_REQUIRED -> "安装 KernelSU 管理器"
    Stage.RUNNING -> "正在运行"
    Stage.READY -> "准备就绪"
    Stage.DONE -> "本次开机已 root"
}

private fun stageBody(state: MainViewModel.UiState): String = when (state.stage) {
    Stage.WIRELESS_OFF -> "无线调试没有开启。到开发者选项打开「无线调试」开关，再回到这里。"
    Stage.PAIR_REQUIRED -> "首次使用要用配对码把本应用的 adb 密钥加入手机，配对码在通知栏输入。"
    Stage.PAIRING -> "在设置里保持「使用配对码配对设备」对话框打开，下拉通知栏填入六位数字。"
    Stage.MANAGER_REQUIRED -> "管理器用于加冕与授权。安装包从 KernelSU 官方最新发行版下载，需要联网。"
    Stage.RUNNING -> if (state.managerPhase != null) {
        "正在下载并校验管理器，请稍候。"
    } else {
        "保持本应用在前台。首次运行需要把约 12 MB 资源部署到设备。"
    }
    Stage.READY -> "无线调试、配对和管理器均已就绪。运行约十几秒，成功后本次开机内有效。"
    Stage.DONE -> "root 与 KernelSU 均可用，重启后失效。"
}

private fun stageLabel(state: MainViewModel.UiState): String = when (state.stage) {
    Stage.WIRELESS_OFF -> "打开开发者选项"
    Stage.PAIR_REQUIRED -> if (state.notificationsAllowed) "开始配对" else "开启通知权限"
    Stage.PAIRING -> "等待配对码"
    Stage.MANAGER_REQUIRED -> "下载并安装管理器"
    Stage.RUNNING -> if (state.managerPhase != null) "正在获取管理器" else "正在获取 root"
    Stage.READY -> if (state.outcome == null) "获取 root" else "重试获取 root"
    Stage.DONE -> "已获取 root"
}
