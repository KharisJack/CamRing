package com.camring

import com.camring.net.CameraSession
import com.camring.net.CameraSession.ParamScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 参数页的「按档位过滤」。
 *
 * 这一条是用户反复提的：「参数调节那边没有针对视频发生变更」。
 * 根因不在 UI —— 相机 `3031` 会把拍照和录像两套参数一起交出来，
 * `3014` 却只报拍照那一套的当前值，于是录像版（`5996–6000`）被
 * 当成「别名 / 没当前值」整批剔掉了，两档看到的当然是同一页。
 *
 * 这里用最小假数据钉住三件事：
 * 1. 录像档不出现拍照专属项（照片尺寸、测光…）；
 * 2. 录像档要出现录像版（白平衡 / 曝光 / 锐度 / ISO / 滤镜）；
 * 3. 通用项（按键音、自动关机）两档都在。
 */
class ParamScopeTest {

    private fun p(cmd: Int, scope: ParamScope) = CameraSession.CameraParam(
        cmd = cmd,
        key = "K$cmd",
        label = "L$cmd",
        group = com.camring.data.ParamMeta.of(cmd, "K$cmd").group,
        hint = "",
        options = listOf(CameraSession.ParamOption(0, "A", "A")),
        current = 0,
        scope = scope,
    )

    private val all = listOf(
        p(1002, ParamScope.PHOTO),   // 照片尺寸
        p(9991, ParamScope.PHOTO),   // 白平衡（拍照）
        p(5998, ParamScope.VIDEO),   // 白平衡（录像）
        p(5999, ParamScope.VIDEO),   // 曝光（录像）
        p(2008, ParamScope.VIDEO),   // 视频日期水印
        p(3105, ParamScope.BOTH),    // 按键音
        p(3007, ParamScope.BOTH),    // 自动关机
    )

    @Test
    fun videoModeHidesPhotoOnly() {
        val shown = CameraSession.visibleParams(all, videoMode = true).map { it.cmd }
        assertFalse("录像档不该出现照片尺寸", 1002 in shown)
        assertFalse("录像档不该出现拍照版白平衡", 9991 in shown)
        assertTrue("录像档要有录像版白平衡", 5998 in shown)
        assertTrue("录像档要有录像版曝光", 5999 in shown)
        assertTrue("录像档要有视频日期水印", 2008 in shown)
    }

    @Test
    fun photoModeHidesVideoOnly() {
        val shown = CameraSession.visibleParams(all, videoMode = false).map { it.cmd }
        assertTrue("拍照档要有照片尺寸", 1002 in shown)
        assertTrue("拍照档要有拍照版白平衡", 9991 in shown)
        assertFalse("拍照档不该出现录像版白平衡", 5998 in shown)
        assertFalse("拍照档不该出现视频日期水印", 2008 in shown)
    }

    @Test
    fun sharedParamsShowInBothModes() {
        val photo = CameraSession.visibleParams(all, videoMode = false).map { it.cmd }
        val video = CameraSession.visibleParams(all, videoMode = true).map { it.cmd }
        assertTrue("按键音两档都要有", 3105 in photo && 3105 in video)
        assertTrue("自动关机两档都要有", 3007 in photo && 3007 in video)
    }

    @Test
    fun videoAndPhotoPagesAreNotIdentical() {
        val photo = CameraSession.visibleParams(all, videoMode = false)
        val video = CameraSession.visibleParams(all, videoMode = true)
        assertEquals("两档显示的项数应当不同", false, photo.size == video.size)
    }
}
