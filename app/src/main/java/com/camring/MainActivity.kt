package com.camring

import android.content.Context
import android.os.Bundle
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import com.camring.data.CamLog
import com.camring.data.LocalMedia
import com.camring.data.PlaceholderImage
import com.camring.net.CameraSession
import com.camring.ui.CamRingApp
import com.camring.ui.component.RotaryHub
import com.camring.ui.component.createHaptics
import com.camring.ui.theme.CamRingTheme
import java.io.File

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 全屏铺满圆屏，系统栏不占位
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // 日志从进程第一行就开始记：连接那几秒的原文，事后是补不回来的
        CamLog.init(this)
        CamLog.d("APP", "onCreate")
        DemoSeeder.seedIfEmpty(this)

        // 预热 SDK。`Link.init()` 内部会发起一个「去掉 INTERNET 能力」的 Wi-Fi
        // NetworkRequest，`onAvailable` 是异步回调。等到用户点「连接」才 init 的话，
        // SDK 手里的网络句柄 `lksg` 还是 null 就 connect 了 —— 那一步必然返回 -1。
        // init 是阻塞的，扔到后台线程，不占启动路径。
        Thread {
            runCatching { CameraSession.warmUp(applicationContext) }
        }.apply { isDaemon = true }.start()

        // 截图 / 调试用的入口参数：
        //   adb shell am start -n com.camring/.MainActivity --ei page 1
        //   adb shell am start -n com.camring/.MainActivity --es route connection
        val startPage = intent?.getIntExtra("page", 0) ?: 0
        val startRoute = intent?.getStringExtra("route")
        // connected 显式给 false 时才算「未连接」，方便截失败态
        val autoConnect = intent?.hasExtra("connected") == true &&
            intent.getBooleanExtra("connected", false)
        val startDetail = intent?.getStringExtra("detail")

        setContent {
            CamRingTheme {
                CamRingApp(
                    startPage = startPage,
                    startRoute = startRoute,
                    autoConnect = autoConnect,
                    startDetail = startDetail,
                )
            }
        }
    }

    /** 表冠每一步的触觉。官方在这件事上也是「真走了一格才震，且 40ms 内不重复」。 */
    private val crownHaptics by lazy { createHaptics(this, window.decorView) }

    /**
     * 表冠。
     *
     * ColorOS Watch 把旋转表冠投递成 `ACTION_SCROLL`，走 generic motion 通道 ——
     * 不是 Wear OS 的 `onRotaryScrollEvent`，也不是按键。所以只能在 Activity 这一层截。
     *
     * 为什么拦在 `dispatchGenericMotionEvent` 而不是 `onGenericMotionEvent`：
     * 后者只有"没有任何 View 消费"时才会轮到 Activity，ComposeView 在部分 ROM 上
     * 会先把事件吃掉，导致表冠时灵时不灵。dispatch 这一层是无条件先手。
     *
     * 判定顺序照抄官方（`HeyControllerView`）：
     * `isFromSource(SOURCE_CLASS_POINTER)` → `AXIS_VSCROLL(9)`；
     * `isFromSource(SOURCE_ROTARY_ENCODER)` → 旋转滚动轴 `26`。
     * 但那两个分支在这台机器上都不命中 —— ColorOS 把值塞在 `AXIS_SCROLL` 里，
     * 所以后面还要兜底扫一遍常见轴。
     *
     * 返回 true 表示已处理，避免系统再拿它去做别的滚动。
     */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_SCROLL) {
            val delta = readCrownDelta(event)
            if (delta != 0f) {
                if (BuildConfig.DEBUG) {
                    android.util.Log.d("CamRing", "rotary axis delta=$delta")
                }
                // 轴值一律喂进去（消费方靠连续差值跟手），但只有**跨过整格
                // 边界**那一下才震 —— 中间那些「还没够一格」的事件不该有反馈。
                if (RotaryHub.feed(delta)) crownHaptics.notch()
                return true
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    /**
     * 取这一次事件的轴值。
     *
     * 方向约定：正值 = 内容往后走（列表下滚、看图缩小、变焦拉远）。
     * 个别 ROM 反着发，改这里的符号即可（所有消费方都按这个约定写，
     * 不要在别处再翻一次）。
     */
    private fun readCrownDelta(event: MotionEvent): Float {
        if (event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) {
            val v = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (v != 0f) return v
        }
        if (event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            // API 30+ 的 AXIS_GESTURE_SCROLL_Y 就是 26；低版本只有数字可用
            val v = event.getAxisValue(26)
            if (v != 0f) return v
        }
        // 兜底：这台 ColorOS 表实际走的是 AXIS_SCROLL
        for (axis in intArrayOf(
            MotionEvent.AXIS_SCROLL,
            MotionEvent.AXIS_VSCROLL,
            MotionEvent.AXIS_HSCROLL,
            MotionEvent.AXIS_Z,
        )) {
            val v = event.getAxisValue(axis)
            if (v != 0f) return v
        }
        return 0f
    }
}

/**
 * 首次启动时往相册里塞三张示例图。
 *
 * 目的只有一个：让 P2 / 看图 / 删除 / 缩放流程在**没有相机**的情况下也能验证。
 * 真实导入后它们会被自然挤到后面，也可以在设置里清空。
 */
object DemoSeeder {

    fun seedIfEmpty(context: Context) {
        val dir = LocalMedia.dir(context)
        if (!dir.listFiles().isNullOrEmpty()) return

        runCatching {
            repeat(3) { index ->
                val bmp = PlaceholderImage.render(index)
                PlaceholderImage.save(File(dir, "DEMO_000${index + 1}.jpg"), bmp)
                bmp.recycle()
            }
        }
    }
}
