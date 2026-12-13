package com.camring.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.wear.compose.material3.MaterialTheme
import com.camring.ui.component.Surface
import androidx.wear.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 协议回包（L2，调试用）。
 *
 * 手表上没有 adb 的那个下午，唯一能看到「相机到底回了什么」的地方。
 * 这里不做解析，原样贴出请求路径、HTTP 码、耗时和响应体的前若干字符 ——
 * 解析出错时，要的是原文，不是我们对原文的理解。
 */
@Composable
fun ProtocolScreen(
    lines: List<String>,
    onBack: () -> Unit,
    onExport: (() -> Unit)? = null,
    exportHint: String = "",
) {
    Column(Modifier.fillMaxSize()) {
        Spacer(Modifier.height(44.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "协议回包",
                // titleSmall 而不是 titleMedium：这一行还要塞「导出」和「返回」两个钮，
                // 18sp 的四个汉字会把「返回」挤成竖排
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                // 同上：行盒的下伸部留白会让中文标题看起来偏高
                modifier = Modifier.padding(top = 2.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (onExport != null) {
                    Surface(
                        onClick = onExport,
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Text(
                            text = "导出",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        )
                    }
                }
            }
        }
        if (exportHint.isNotBlank()) {
            Text(
                text = exportHint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 34.dp, vertical = 2.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            if (lines.isEmpty()) {
                Text(
                    text = "还没有数据。回上一页点一次「连接相机」，这里会记下每条请求的原文。",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            lines.forEach { block ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                ) {
                    Text(
                        text = block,
                        // 等宽字体：反斜杠路径、XML 标签对齐才看得懂
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .padding(10.dp),
                    )
                }
            }
            Spacer(Modifier.height(60.dp))
        }
    }
}
