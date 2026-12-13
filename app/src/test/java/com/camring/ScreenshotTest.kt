package com.camring

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 把每个界面真的画成 PNG，用来肉眼校对圆屏裁切、字号、层级。
 *
 * 为什么不在真机上截：这台表只能 adb 装包，截图要来回倒腾；
 * 而 Robolectric 的 NATIVE 图形模式跑的是同一套 Skia，布局/绘制结果一致，
 * 差别只在字体（Robolectric 用系统 fallback，不是 OPPO Sans）。
 *
 * 产物在 `design/shots/`，跑法：
 *   gradle testDebugUnitTest --tests "com.camring.ScreenshotTest"
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w233dp-h233dp-xhdpi")
class ScreenshotTest {

    private fun shoot(
        name: String,
        page: Int = 0,
        route: String? = null,
        connected: Boolean? = null,
        detail: String? = null,
    ) {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(ctx, MainActivity::class.java).apply {
            putExtra("page", page)
            route?.let { putExtra("route", it) }
            val auto = connected
                ?: (route == "connection" || route == "camera" || route == "camera-grid" || route == "live")
            putExtra("connected", auto)
            detail?.let { putExtra("detail", it) }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        shadowOf(Looper.getMainLooper()).idle()

        // 缩略图是 produceState + IO 线程解码的，Robolectric 下要等解码线程
        // 真正跑完、再把结果 post 回主线程。给足 1.2s，并每轮都 idle 一次。
        repeat(12) {
            Thread.sleep(100)
            shadowOf(Looper.getMainLooper()).idle()
        }

        val decor = controller.get().window.decorView
        val w = decor.width.takeIf { it > 0 } ?: 466
        val h = decor.height.takeIf { it > 0 } ?: 466

        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))

        val out = File("/workspace/camring/design/shots/$name.png")
        out.parentFile?.mkdirs()
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

        controller.close()
    }

    @Test
    fun home() = shoot("p1-home")

    @Test
    fun album() = shoot("p2-album", page = 1)

    @Test
    fun settings() = shoot("p3-settings", page = 2)

    @Test
    fun connection() = shoot("l0-connection", route = "connection")

    /** 连不上时那三行诊断：真机上最长的一屏，专门校它会不会被圆屏裁掉 */
    /** 协议回包页：真机上解析不出东西时全靠它看原文，这屏必须能读 */
    @Test
    fun protocol() = shoot("l2-protocol", route = "protocol")

    @Test
    fun connectFail() = shoot(
        "l0-connection-fail",
        route = "connection",
        connected = false,
        detail = "192.168.1.254 绑失败\n8192通 80拒绝 HTTP200\n握手10700 连-1/-1",
    )

    @Test
    fun cameraAlbum() = shoot("l1-camera-album", route = "camera")

    /** 网格排布：466 圆屏两列，专门看边角会不会被圆弧切掉 */
    @Test
    fun cameraAlbumGrid() = shoot("l1b-camera-album-grid", route = "camera-grid")

    @Test
    fun live() = shoot("l4-live", route = "live")

    /** 相机地址列表：这一屏之前行内的文字贴在胶囊上沿，专门留一张盯着它 */
    @Test
    fun hostPicker() = shoot("l3-host", route = "host")

    @Test
    fun viewer() = shoot("l5-viewer", route = "viewer")

    /**
     * 相机文件的预览页。这里没有网络，所以它一定会停在「下载失败」——
     * 正好用来钉住这条路径不会崩（之前点一行直接进传输页，这一屏根本不存在）。
     */
    @Test
    fun cameraPreview() = shoot("l7-camera-preview", route = "preview")

    /** 参数页：内容全部来自相机的菜单树。先喂一份真机形状的假表，看排版 */
    @Test
    fun params() {
        // 这一段刻意用**真机原样**的菜单数据（3031 回包截图里的取值），
        // 走和线上同一条翻译路径（ParamMeta），截图才代表用户真会看到的东西。
        fun p(
            cmd: Int,
            key: String,
            ids: List<String>,
            cur: Int,
            scope: com.camring.net.CameraSession.ParamScope =
                com.camring.net.CameraSession.ParamScope.BOTH,
        ): com.camring.net.CameraSession.CameraParam {
            val meta = com.camring.data.ParamMeta.of(cmd, key)
            return com.camring.net.CameraSession.CameraParam(
                cmd = cmd,
                key = key,
                label = meta.label,
                group = meta.group,
                hint = meta.hint,
                options = ids.mapIndexed { i, id ->
                    com.camring.net.CameraSession.ParamOption(
                        i, id, com.camring.data.ParamMeta.translate(meta, id),
                    )
                },
                current = cur,
                toggle = meta.toggle && ids.size == 2,
                scope = scope,
            )
        }
        com.camring.net.CameraSession.seedParamsForTest(
            listOf(
                p(1002, "PHOTO_SIZE", listOf("64M", "48M", "48M(HD)", "36M", "32M(HD)", "21M", "16M", "16M(HD)", "12M", "12M(HD)", "8M", "5M"), 7),
                p(9987, "QUALITY", listOf("ECONOMY", "NORMAL", "FINE"), 1),
                p(9990, "ISO", listOf("AUTO", "100", "200", "400", "800", "1600", "3200", "6400"), 0),
                p(2005, "EV", listOf("+3.0", "+2.0", "+1.0", "0.0", "-1.0", "-2.0", "-3.0"), 3),
                p(9991, "WB", listOf("AUTO", "DAYLIGHT", "CLOUDY", "FLUORESCENT", "TUNGSTEN"), 0),
                p(9986, "COLOR_EFFECT", listOf("NORMAL", "VIVID", "JAPAN", "DOPAMINE", "CCD_EXPOSURE", "HONG_KONG_STYLE"), 2),
                p(9985, "SHARPNESS", listOf("STRONG", "NORMAL", "SOFT"), 1),
                p(5992, "LIVEPHOTO", listOf("OFF", "ON"), 0),
                p(3105, "BEEP", listOf("OFF", "ON"), 1),
            )
        )
        try {
            shoot("l6-params", route = "params")
        } finally {
            com.camring.net.CameraSession.seedParamsForTest(emptyList())
        }
    }

    /**
     * 参数页（录像档）。
     *
     * 这一张专门钉住「切到录像后参数要跟着变」：同一份假表里同时有拍照版
     * 和录像版，录像档下必须只剩 5996–6000 那组 + 通用项。
     */
    @Test
    fun paramsVideo() {
        fun p(
            cmd: Int,
            key: String,
            ids: List<String>,
            cur: Int,
            scope: com.camring.net.CameraSession.ParamScope,
        ): com.camring.net.CameraSession.CameraParam {
            val meta = com.camring.data.ParamMeta.of(cmd, key)
            return com.camring.net.CameraSession.CameraParam(
                cmd = cmd,
                key = key,
                label = meta.label,
                group = meta.group,
                hint = meta.hint,
                options = ids.mapIndexed { i, id ->
                    com.camring.net.CameraSession.ParamOption(
                        i, id, com.camring.data.ParamMeta.translate(meta, id),
                    )
                },
                current = cur,
                toggle = meta.toggle && ids.size == 2,
                scope = scope,
            )
        }
        val VIDEO = com.camring.net.CameraSession.ParamScope.VIDEO
        val PHOTO = com.camring.net.CameraSession.ParamScope.PHOTO
        val BOTH = com.camring.net.CameraSession.ParamScope.BOTH
        com.camring.net.CameraSession.seedParamsForTest(
            listOf(
                p(1002, "PHOTO_SIZE", listOf("64M", "48M", "32M(HD)", "16M"), 1, PHOTO),
                p(9991, "WB", listOf("AUTO", "DAYLIGHT", "CLOUDY", "TUNGSTEN"), 0, PHOTO),
                p(9986, "COLOR_EFFECT", listOf("NORMAL", "VIVID", "JAPAN"), 1, PHOTO),
                p(2005, "EV", listOf("+2.0", "+1.0", "0.0", "-1.0"), 2, PHOTO),
                p(5998, "WB", listOf("AUTO", "DAYLIGHT", "CLOUDY", "TUNGSTEN"), 0, VIDEO),
                p(6000, "COLOR_EFFECT", listOf("NORMAL", "VIVID", "JAPAN"), 1, VIDEO),
                p(5999, "EV", listOf("+2.0", "+1.0", "0.0", "-1.0"), 2, VIDEO),
                p(5996, "SHARPNESS", listOf("STRONG", "NORMAL", "SOFT"), 1, VIDEO),
                p(5997, "ISO", listOf("AUTO", "100", "200", "400"), 0, VIDEO),
                p(2008, "MOVIE_DATEIMPRINT", listOf("OFF", "ON", "DATETIME"), 0, VIDEO),
                p(3105, "BEEP", listOf("OFF", "ON"), 1, BOTH),
                p(3007, "AUTO_POWER_OFF", listOf("OFF", "3MIN", "5MIN", "10MIN"), 0, BOTH),
            )
        )
        com.camring.net.CameraSession.seedModeForTest(1)
        try {
            shoot("l6b-params-video", route = "params")
        } finally {
            com.camring.net.CameraSession.seedModeForTest(0)
            com.camring.net.CameraSession.seedParamsForTest(emptyList())
        }
    }
}
