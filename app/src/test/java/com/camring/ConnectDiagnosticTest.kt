package com.camring

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.camring.net.CameraSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 连接失败时，错误必须**可解释**。
 *
 * 真机上最难查的问题就是「SDK 未就绪」这种一句话 —— 它背后可能是
 * so 没进包、ABI 不匹配、ADSEClient 初始化抛异常、或者 connect 抛异常。
 * 这个测试保证：失败路径一定带回 detail，而不是把异常吞掉。
 *
 * Robolectric 环境里没有 libadselink.so，所以这里必然走「so 加载失败」分支 ——
 * 正好用来验证这条链是通的。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ConnectDiagnosticTest {

    @Test
    fun failure_carries_detail() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val r = CameraSession.connect(ctx, "192.168.1.1")
        println("MESSAGE=" + r.message)
        println("DETAIL=" + r.detail)
        assertFalse("没有 so 时不应报告成功", r.ok)
        assertNotNull("失败必须带 detail，否则用户只看到一句无能的话", r.detail)
    }
}
