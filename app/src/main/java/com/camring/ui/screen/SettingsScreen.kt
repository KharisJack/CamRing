package com.camring.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import com.camring.ui.component.EdgeScrollIndicator
import com.camring.ui.component.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.wear.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.camring.data.Settings
import com.camring.ui.component.RotaryListEffect
import com.camring.ui.component.circularTransform

/**
 * P3 设置。
 *
 * 只保留「会影响传输结果」的项。固件升级、语言、隐私政策这类东西全部砍掉 ——
 * 手表上没有足够的屏幕和耐心处理它们。
 *
 * 行高从 60dp 压到 52dp：上一版四行加标题要 330dp，圆屏下半部分全被占满，
 * 最后一行贴着弧线，点起来很难受。
 */
@Composable
fun SettingsScreen(
    settings: Settings,
    usedBytesText: String,
    logBytesText: String,
    onEditHost: () -> Unit,
    onExportLog: () -> Unit,
    onClearCache: () -> Unit,
    onToggleMotion: (Boolean) -> Unit,
    onToggleKeepVideo: (Boolean) -> Unit,
    onToggleHaptics: (Boolean) -> Unit = {},
    rotaryEnabled: Boolean = true,
) {
    val listState = rememberLazyListState()
    RotaryListEffect(listState, enabled = rotaryEnabled)

    // 每行都带「离视口中心多远」的缩放：圆屏上下两端的可用宽度只有中间的
    // 六成，不缩的话第一行和最后一行必被弧线切角 —— 那正是「元素歪了」的观感。
    // Wear 的 ScalingLazyColumn 干的就是这件事，这里用 itemsIndexed 拿到
    // 真实下标，喂给同一个 circularTransform。
    val rows = listOf(
        SettingSpec(
            title = "相机地址",
            valueText = settings.cameraHost,
            onClick = onEditHost,
        ),
        SettingSpec(
            title = "诊断日志",
            valueText = logBytesText,
            onClick = onExportLog,
        ),
        SettingSpec(
            title = "清理缓存",
            valueText = usedBytesText,
            onClick = onClearCache,
        ),
        SettingSpec(
            title = "自动合成实况",
            valueText = "",
            onClick = { onToggleMotion(!settings.autoMotionPhoto) },
            checked = settings.autoMotionPhoto,
            onChecked = onToggleMotion,
        ),
        SettingSpec(
            title = "震动反馈",
            valueText = "",
            onClick = { onToggleHaptics(!settings.haptics) },
            checked = settings.haptics,
            onChecked = onToggleHaptics,
        ),
        // 表冠的「一格」是自动量的，但手感是主观的：有人嫌滑得多、有人嫌转不动。
        // 给一个三档的钮，改完立刻生效，不用重装。
        SettingSpec(
            title = "表冠灵敏度",
            valueText = settings.crownSpeedLabel,
            onClick = { settings.cycleCrownSpeed() },
        ),
        SettingSpec(
            title = "保留原始视频",
            valueText = "",
            onClick = { onToggleKeepVideo(!settings.keepOriginalVideo) },
            checked = settings.keepOriginalVideo,
            onChecked = onToggleKeepVideo,
        ),
    )

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 56.dp, bottom = 64.dp, start = 20.dp, end = 24.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            itemsIndexed(rows, key = { _, it -> it.title }) { index, row ->
                SettingRow(
                    title = row.title,
                    onClick = row.onClick,
                    modifier = Modifier.circularTransform(listState, index),
                    trailing = {
                        if (row.onChecked != null) {
                            Switch(
                                checked = row.checked,
                                onCheckedChange = row.onChecked,
                                modifier = Modifier.graphicsLayer { scaleX = 0.66f; scaleY = 0.66f },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                                ),
                            )
                        } else {
                            Text(
                                text = row.valueText,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                )
            }
        }

        // 贴着圆边的那道弧：跟着列表一起走，位置在 3dp 外沿
        EdgeScrollIndicator(state = listState, modifier = Modifier.fillMaxSize())
    }
}

/** 一行的描述。lambda 存在数据类里，key 用标题，重组时不会丢滚动位置。 */
private data class SettingSpec(
    val title: String,
    val valueText: String,
    val onClick: () -> Unit,
    val checked: Boolean = false,
    val onChecked: ((Boolean) -> Unit)? = null,
)

@Composable
private fun SettingRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .height(54.dp),
        shape = RoundedCornerShape(27.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 0.dp,
    ) {
        // fillMaxSize 是必须的：`Surface` 的内容区是一个 Box，Row 不主动撑开就
        // 只有一行文字那么高，会被摆到 54dp 胶囊的**上沿** —— 观感就是「文字偏上」。
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 15.dp, end = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            trailing()
        }
    }
}

/**
 * 相机地址编辑。
 *
 * 手表上不弹软键盘 —— 在 1.5 英寸屏上打字是折磨。
 * 改为「候选地址列表」，三个常见网段一键切换。
 */
@Composable
fun HostPickerScreen(
    current: String,
    onPick: (String) -> Unit,
    onBack: () -> Unit,
) {
    val listState = rememberLazyListState()
    RotaryListEffect(listState)

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 44.dp, bottom = 48.dp, start = 14.dp, end = 18.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item {
            Text(
                text = "相机地址",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, bottom = 2.dp),
            )
        }
        items(HOST_CANDIDATES) { host ->
                val selected = host == current
                Surface(
                    onClick = { onPick(host) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(20.dp),
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainer,
                    tonalElevation = 0.dp,
                ) {
                    Row(
                        // 同上：不撑满就贴顶，48dp 的胶囊里文字会浮在上半部
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 15.dp, end = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = host,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (selected) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
        }
    }
}

private val HOST_CANDIDATES = listOf("192.168.1.254", "192.168.1.1", "192.168.0.1", "192.72.1.1")
