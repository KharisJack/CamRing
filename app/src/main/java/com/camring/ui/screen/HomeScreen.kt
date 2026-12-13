package com.camring.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.camring.ui.component.Glyphs
import com.camring.ui.component.IconBubble
import com.camring.ui.component.StatusDot
import com.camring.ui.component.Surface
import com.camring.ui.theme.Status

/**
 * P1 首页。
 *
 * 两个入口，两条卡片，没有第三个东西。
 *
 * 「相机」仍然是指示器而不是按钮：D9 Ultra 的真实用法是先在系统设置里连好
 * 相机 Wi-Fi，App 里再摆一个「连接」按钮等于把做完的事让用户再做一遍。
 * 点开才进详情。
 *
 * 「手表相册」点一下直接滑到第二页，省一次手势。
 */
@Composable
fun HomeScreen(
    connected: Boolean,
    serviceName: String,
    cameraCount: Int,
    localCount: Int,
    localBytesText: String,
    onOpenConnection: () -> Unit,
    onOpenAlbum: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            // 顶部 46dp：TimeText 是沿圆弧排的，占 8~40dp，
            // 再留 6dp 才不会让第一张卡压到时间的下缘
            .padding(start = 12.dp, end = 12.dp, top = 46.dp, bottom = 30.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EntryCard(
            title = "相机",
            subtitle = if (connected) "已连接 · $serviceName" else "未连接",
            subtitleColor = if (connected) Status.online else MaterialTheme.colorScheme.onSurfaceVariant,
            onClick = onOpenConnection,
            leading = {
                IconBubble(
                    icon = Glyphs.Camera,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    background = MaterialTheme.colorScheme.primaryContainer,
                    sizeDp = 38,
                    iconDp = 20,
                )
            },
            trailing = { StatusDot(online = connected) },
        )

        Spacer(Modifier.height(8.dp))

        EntryCard(
            title = "手表相册",
            subtitle = if (localCount == 0) "还没有导入过内容" else "$localCount 项 · $localBytesText",
            subtitleColor = MaterialTheme.colorScheme.onSurfaceVariant,
            onClick = onOpenAlbum,
            leading = {
                IconBubble(
                    icon = Glyphs.Image,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    background = MaterialTheme.colorScheme.secondaryContainer,
                    sizeDp = 38,
                    iconDp = 20,
                )
            },
            trailing = {},
        )
    }
}

/**
 * 首页入口卡。
 *
 * 胶囊形（高度的一半做圆角）+ 66dp 高，和相册行、设置行保持同一个比例 ——
 * 三页之间来回滑的时候，卡片边缘的弧度不会跳。
 */
@Composable
private fun EntryCard(
    title: String,
    subtitle: String,
    subtitleColor: Color,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(66.dp),
        shape = RoundedCornerShape(33.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 12.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leading()

            Spacer(Modifier.width(12.dp))

            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
                Spacer(Modifier.height(1.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = subtitleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.width(10.dp))
            trailing()
        }
    }
}
