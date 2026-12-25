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
import studio.pudding.ui.PuddingButton
import studio.pudding.ui.PuddingCard
import studio.pudding.ui.PuddingDisclosure
import studio.pudding.ui.PuddingSpace

@Composable
fun MainScreen(state: MainViewModel.UiState, vm: MainViewModel) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    var stepsExpanded by rememberSaveable { mutableStateOf(false) }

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
                PairingCard(state, vm, stepsExpanded) { stepsExpanded = it }
                if (!state.device.managerInstalled) ManagerCard(state, vm)
                LogCard(state, Modifier.padding(top = PuddingSpace.gap))
            }
        }
    }
}

@Composable
private fun ActionCard(state: MainViewModel.UiState, vm: MainViewModel) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    val outcome = state.outcome
    PuddingCard(featured = true) {
        Text(Status.summary(outcome), style = type.titleLarge)
        Text(
            if (state.busy) "运行期间请保持本应用在前台。" else "仅本次开机有效，重启后消失，不写入任何分区。",
            style = type.bodyMedium,
        )
        PuddingButton(
            label = if (state.busy) "正在获取 root" else "获取 root",
            onClick = { vm.run() },
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.busy,
        )
        if (state.busy) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(PuddingSpace.small),
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(state.phase ?: "处理中", style = type.bodySmall)
            }
        }
        if (outcome is RootEngine.Outcome.ConnectionFailed) {
            Text(
                "无线调试的开关在「开发者选项 → 调试」分组里。也可以把「无线调试」快捷磁贴加到通知面板，开关更方便。",
                style = type.bodySmall,
            )
            // 这台手机上没有可以直达无线调试的入口，只能打开开发者选项
            TextButton(onClick = { vm.openDeveloperOptions() }) {
                Text("打开开发者选项", style = type.labelLarge)
            }
        }
    }
}

@Composable
private fun PairingCard(
    state: MainViewModel.UiState,
    vm: MainViewModel,
    stepsExpanded: Boolean,
    onStepsExpandedChange: (Boolean) -> Unit,
) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    PuddingCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PuddingSpace.small)) {
            Text(
                "配对",
                Modifier.weight(1f).semantics { heading() },
                style = type.titleMedium,
            )
            if (state.everPaired) {
                Pill("已配对", colors.tertiaryContainer, colors.onTertiaryContainer)
            } else {
                Pill("未配对", colors.surfaceContainerHighest, colors.onSurfaceVariant)
            }
        }
        Text(
            "配对码在通知栏里输入，全程不用离开设置。",
            style = type.bodyMedium,
            color = colors.onSurfaceVariant,
        )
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
        if (!state.notificationsAllowed) {
            Text(
                "配对需要通知权限：本应用当前不能发送通知，配对码无处输入。",
                style = type.bodyMedium,
                color = colors.error,
            )
            TextButton(onClick = { vm.openNotificationSettings() }) {
                Text("去开启通知权限", style = type.labelLarge)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PuddingSpace.gap)) {
            if (state.pairing) {
                OutlinedButton(
                    onClick = { vm.cancelPairing() },
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.medium,
                ) { Text("取消配对", style = type.labelLarge) }
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("等待配对码，请看通知栏", style = type.bodySmall)
            } else {
                OutlinedButton(
                    onClick = { vm.startPairing() },
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.medium,
                    enabled = !state.busy,
                ) { Text(if (state.everPaired) "重新配对" else "开始配对", style = type.labelLarge) }
            }
        }
    }
}

@Composable
private fun ManagerCard(state: MainViewModel.UiState, vm: MainViewModel) {
    val type = MaterialTheme.typography
    val phase = state.managerPhase
    PuddingCard {
        Text("KernelSU 管理器", Modifier.semantics { heading() }, style = type.titleMedium)
        Text(
            "从 KernelSU 官方最新发行版下载并安装，需要联网。装好后再获取 root。",
            style = type.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (phase != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(PuddingSpace.small),
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(phase, style = type.bodySmall)
            }
        }
        PuddingButton(
            label = if (phase != null) "正在获取管理器" else "安装 KernelSU 管理器",
            onClick = { vm.installManager() },
            modifier = Modifier.fillMaxWidth(),
            enabled = phase == null,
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
