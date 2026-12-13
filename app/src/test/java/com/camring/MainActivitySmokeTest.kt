package com.camring

import android.os.Looper
import androidx.test.core.app.ActivityScenario
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 启动冒烟测试。
 *
 * 唯一目的：在没有真机的情况下，把 MainActivity 真正走一遍 onCreate → setContent →
 * 首帧组合，任何类缺失、资源 id 对不上、CompositionLocal 没提供，都会在这里炸出堆栈。
 *
 * 手搓 aapt2+d8 那条链就是因为缺库资源/缺传递依赖在这里级别的崩溃上栽的。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w466dp-h466dp-xhdpi")
class MainActivitySmokeTest {

    @Test
    fun `启动不崩溃`() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                // 触发一次 measure/layout，确保首帧真的能走完
                val root = activity.window.decorView
                root.measure(
                    android.view.View.MeasureSpec.makeMeasureSpec(466, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(466, android.view.View.MeasureSpec.EXACTLY),
                )
                root.layout(0, 0, 466, 466)
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
    }
}
