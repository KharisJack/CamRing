package com.camring.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 导航栈：只按 [depth] 的增减维护层数。
 *
 * 渲染层只取最后两层（前景 + 背景），所以这里钉的是「栈深对不对」——
 * 深度对了，拖动时露出来的就一定是上一页。
 */
class NavHostTest {

    @Test
    fun goingDeeperPushesOneLayerPerLevel() {
        val nav = NavHost(Route.Pager)
        assertEquals(1, nav.stackSizeForTest)

        nav.route = Route.Connection
        assertEquals(2, nav.stackSizeForTest)

        nav.route = Route.Protocol
        assertEquals(3, nav.stackSizeForTest)

        nav.route = Route.Params
        assertEquals(4, nav.stackSizeForTest)
    }

    @Test
    fun goingBackPopsTheSameNumber() {
        val nav = NavHost(Route.Pager)
        nav.route = Route.Connection
        nav.route = Route.Protocol
        nav.route = Route.Params

        // 直接跳回根（BackHandler / onBack 的常见写法），要一次弹干净
        nav.route = Route.Pager
        assertEquals("栈底永远留着", 1, nav.stackSizeForTest)
        assertNull(nav.below)
    }

    @Test
    fun sameDepthReplacesInPlace() {
        val nav = NavHost(Route.Pager)
        nav.route = Route.Viewer(0)
        assertEquals(2, nav.stackSizeForTest)

        nav.route = Route.Viewer(3)
        assertEquals("同层换图不该多留一层", 2, nav.stackSizeForTest)
        assertEquals(Route.Viewer(3), nav.route)
    }

    @Test
    fun popStopsAtRoot() {
        val nav = NavHost(Route.Pager)
        nav.pop()
        assertEquals(1, nav.stackSizeForTest)
        assertEquals(Route.Pager, nav.route)
    }

    @Test
    fun belowIsThePreviousLayer() {
        val nav = NavHost(Route.Pager)
        nav.route = Route.Connection
        nav.route = Route.CameraLive
        assertEquals(Route.Connection, nav.below)
    }
}
