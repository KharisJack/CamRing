package com.camring.ui.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults

import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.camring.ui.component.Glyphs
import com.camring.ui.component.StatusDot
import com.camring.ui.theme.Status

/**
 * 相机连接详情（L0）。
 *
 * 首页那张卡只回答「通没通」，这一页回答「连的是谁、能拿多少、下一步做什么」。
 *
 * 圆屏可用高度只有约 190dp（去掉顶部时钟和底部弧线），上一版塞了 54dp 图标 +
 * 四行文字 + 三个按钮，直接溢出到屏幕外，按钮全被裁掉。
 * 现在：**状态用一行文字 + 状态点**，数字并进副标题，按钮按连接状态二选一。
 */
@Composable
fun ConnectionScreen(
    connected: Boolean,
    serviceName: String,
    host: String,
    cameraCount: Int,
    cameraBytesText: String,
    onBrowse: () -> Unit,
    onLiveView: () -> Unit,
    onRecheck: () -> Unit,
    onBack: () -> Unit,
    onProtocol: () -> Unit = {},
    busy: Boolean = false,
    error: String? = null,
    /** 底层真实原因（异常类名 + message），单独一行小字，便于定位连不上的原因。 */
    detail: String? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            // 底部 40dp 是给 Pager 那三个圆点让位的：连接页是叠在
            // Pager 之上的一层，圆点仍然画在下面，内容压过去会糊成一团
            .padding(bottom = 26.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(34.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatusDot(online = connected)
                Text(
                    text = if (connected) "已连接" else "未连接",
                    style = MaterialTheme.typography.titleLarge,
                    color = if (connected) Status.online else MaterialTheme.colorScheme.onSurface,
                )
            }

            Spacer(Modifier.height(6.dp))

            Text(
                text = when {
                    connected -> "$serviceName · $host"
                    busy -> "正在连接相机…"
                    error != null -> error
                    else -> "先在系统设置里连上相机 Wi-Fi"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (error != null && !connected) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            if (detail != null && !connected) {
                Spacer(Modifier.height(4.dp))
                // 诊断串固定三行：地址与绑定 / 端口与 HTTP / 握手指令连接。
                // 10sp + 13sp 行高是圆屏 193dp 内容宽下能放下 20 个汉字的上限。
                Text(
                    text = detail,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        letterSpacing = 0.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // 相机端的数量不在这页显示：这一屏要塞进
            // 返回 + 状态 + 地址 + 主按钮 + 两个次按钮，233dp 里没有第六行的地方。
            // 数量在「浏览相机相册」里面，那里才是它有意义的位置。
            Spacer(Modifier.height(8.dp))

            if (connected) {
                Button(
                    // 不再写死 42dp：Wear 的 Button 有 52dp 的最小高度，
                    // 强行压矮会把「图标 + 文字」挤成一条缝（之前「取景」就是这么被裁的）
                    onClick = onBrowse,
                    modifier = Modifier.fillMaxWidth(0.88f),
                ) {
                    // Wear 的 Button 在「宽度被拉满」时内容仍按内容宽度排，
                    // 于是「浏览相机相册」贴在左边、右边空一大块 —— 看起来像没对齐。
                    // 让 Text 自己撑满再居中，和胶囊的中轴对齐。
                    Text(
                        "浏览相机相册",
                        style = MaterialTheme.typography.labelLarge,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Spacer(Modifier.height(2.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 并排两个按钮时不要再塞图标：233dp 宽里
                    // 「图标 + 取景」+「重新检测」会把两边都挤变形（文字和图标叠在一起）
                    // 两个按钮都给同一宽度、文字各自居中。
                    // Wear 的 TextButton 有 48dp 最小宽度，两个字的「取景」
                    // 会被撑成和三四个字一样宽，整组就偏到右边去了。
                    TextButton(
                        onClick = onLiveView,
                        modifier = Modifier
                            .width(84.dp)
                            .height(32.dp),
                    ) {
                        Text(
                            "取景",
                            style = MaterialTheme.typography.labelMedium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    TextButton(
                        onClick = onRecheck,
                        enabled = !busy,
                        modifier = Modifier
                            .width(84.dp)
                            .height(32.dp),
                    ) {
                        Text(
                            if (busy) "检测中…" else "重新检测",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            } else {
                Button(
                    onClick = onRecheck,
                    enabled = !busy,
                    // 不写死高度：Wear Button 有 52dp 最小高度，
                    // 压到 42dp 会把文字挤成一条缝（之前「取景」就这么被裁的）。
                    modifier = Modifier.fillMaxWidth(0.78f),
                ) {
                    Text(
                        if (busy) "连接中…" else "连接相机",
                        style = MaterialTheme.typography.labelLarge,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Spacer(Modifier.height(10.dp))

                // 调试入口：相机回了什么原文。解析不出东西时，这是唯一能看的地方，
                // 所以不用藏进设置页 —— 现在正是它最有用的时候。
                TextButton(
                    onClick = onProtocol,
                    modifier = Modifier.height(32.dp),
                ) {
                    Text(
                        "查看协议回包",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    )
                }

                // 有诊断串时这一行省略：圆屏垂直空间只够三行小字 + 一个按钮
                if (detail == null) {
                    Text(
                        text = "连上后这里会显示相机端的照片数量",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}
