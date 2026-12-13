package com.camring

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 在「非本机」的手表分辨率上再画一遍，守住「任意 Android 手表」这个承诺。
 *
 * 227dp @ 320dpi ≈ 454×454 px，是 Wear OS 上最常见的圆屏规格（Galaxy Watch、
 * TicWatch、Pixel Watch 都在这个量级），比本机的 233dp 更小。
 * 只要这一档还能完整排出三页，就不至于在别人的表上挤出屏幕。
 *
 * 产物 `design/shots/wear-home.png` / `wear-settings.png`。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w227dp-h227dp-320dpi")
class WearSizeScreenshotTest {

    private fun shoot(name: String, page: Int) {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(ctx, MainActivity::class.java).apply {
            putExtra("page", page)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        shadowOf(Looper.getMainLooper()).idle()
        repeat(8) {
            Thread.sleep(100)
            shadowOf(Looper.getMainLooper()).idle()
        }

        val decor = controller.get().window.decorView
        val w = decor.width.takeIf { it > 0 } ?: 454
        val h = decor.height.takeIf { it > 0 } ?: 454
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))

        // 全黑说明这一档根本没画上去 —— 比截图难看更值得报警
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        assertTrue("$name 在 ${w}x$h 上一片纯黑，布局没画出来", pixels.any { it != 0 })

        val out = File("/workspace/camring/design/shots/$name.png")
        out.parentFile?.mkdirs()
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

        controller.close()
    }

    @Test
    fun home() = shoot("wear-home", 0)

    @Test
    fun settings() = shoot("wear-settings", 2)
}
