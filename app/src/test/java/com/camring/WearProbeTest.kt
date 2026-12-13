package com.camring

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 探针：**Wear Compose 能不能在非 Wear OS 设备上跑**。
 *
 * 背景：这个 App 跑在 ColorOS Watch（Android 11 / API 30）上，不是 Wear OS 认证机。
 * 之前一直以为 `androidx.wear.compose` 依赖 Wear 系统服务，所以整套 UI 是用
 * 手机版 `androidx.compose.material3` 手搓的圆屏适配。
 *
 * 这个测试就是为了把「以为」变成「已知」：
 * 在 Robolectric 里直接 new 一个裸 `ComponentActivity`（不带任何 Wear 相关配置），
 * 把 Wear M3 的 `MaterialTheme` + `ScalingLazyColumn` + `Button` 塞进去，
 * 看它能不能完成组合、测量、绘制，并把结果存成 PNG。
 *
 * 判定标准：
 * - 不抛异常 → 库不依赖 Wear 系统服务，**能在非 Wear 设备上渲染**；
 * - PNG 里能看见按钮 → 视觉链路（字体、Shape、ColorScheme）完整；
 * - PNG 里上下有渐变/缩放 → `ScalingLazyColumn` 的圆屏边缘效果真实生效。
 *
 * 注意它**不在正式包里**：依赖挂的是 `testImplementation`。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w233dp-h233dp-xhdpi")
class WearProbeTest {

    @Test
    fun wearMaterial3RendersOnNonWearDevice() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()

        activity.setContent {
            MaterialTheme {
                ScalingLazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(7) { index ->
                        Button(
                            onClick = {},
                            modifier = Modifier.padding(vertical = 2.dp),
                        ) {
                            Text("Wear 组件 $index")
                        }
                    }
                }
            }
        }

        // 组合是异步的：setContent 之后要到下一帧才 measure/draw
        repeat(10) {
            Thread.sleep(80)
            shadowOf(Looper.getMainLooper()).idle()
        }

        val decor = activity.window.decorView
        val w = decor.width.takeIf { it > 0 } ?: 466
        val h = decor.height.takeIf { it > 0 } ?: 466

        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))

        val out = File("/workspace/camring/design/shots/probe-wear-compose.png")
        out.parentFile?.mkdirs()
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("WearProbe: ${w}x$h -> ${out.absolutePath}")

        controller.close()
    }
}
