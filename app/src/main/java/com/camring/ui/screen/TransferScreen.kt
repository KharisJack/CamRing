package com.camring.ui.screen

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.wear.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.camring.ui.theme.Ink

/**
 * L2 传输页。
 *
 * 传输是唯一的长任务，所以是唯一给「全屏进度」的页面。
 * 退到后台不中断（前台服务 + WifiLock），回到前台还在这页。
 */
@Composable
fun TransferScreen(
    fileName: String,
    currentIndex: Int,
    totalCount: Int,
    progress: Float,
    speedText: String,
    error: String? = null,
    onCancel: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(46.dp))

        Spacer(Modifier.height(2.dp))

        Box(contentAlignment = Alignment.Center) {
            ProgressRing(progress = progress.coerceIn(0f, 1f), sizeDp = 172)

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = "${(progress.coerceIn(0f, 1f) * 100).toInt()}",
                        color = Ink.Text,
                        fontSize = 38.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-1.2).sp,
                    )
                    Text(
                        text = "%",
                        color = Ink.TextDim,
                        fontSize = 16.sp,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }
                Text(
                    text = "$currentIndex / $totalCount 项",
                    color = Ink.TextMute,
                    fontSize = 11.5.sp,
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        Text(
            text = fileName,
            color = Ink.Text,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 46.dp),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = error ?: speedText,
            color = if (error != null) Ink.Accent else Ink.TextMute,
            fontSize = 11.5.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 34.dp),
        )

        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier
                .clip(CircleShape)
                .clickable(onClick = onCancel)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = if (error != null) "返回" else "可退出，后台继续",
                color = Ink.TextDim,
                fontSize = 11.sp,
            )
        }
    }
}

@Composable
private fun ProgressRing(progress: Float, sizeDp: Int) {
    val stroke = 13.dp
    Canvas(Modifier.size(sizeDp.dp)) {
        val s = stroke.toPx()
        val d = size.minDimension - s
        val topLeft = Offset((size.width - d) / 2f, (size.height - d) / 2f)
        val arcSize = Size(d, d)

        drawArc(
            color = Color.White.copy(alpha = 0.08f),
            startAngle = -90f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = s, cap = StrokeCap.Round),
        )
        if (progress > 0f) {
            drawArc(
                color = Ink.Accent,
                startAngle = -90f,
                sweepAngle = 360f * progress,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = s, cap = StrokeCap.Round),
            )
        }
    }
}
