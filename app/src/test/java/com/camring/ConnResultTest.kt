package com.camring

import com.camring.bridge.LinkBridge
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 连接成功的判定条件：`code == 0` 且 `state == 2`。
 *
 * 这是 2.4 里最容易漏的一处：只看 `getCode() == 0` 就当成连上了，
 * 而 SDK 在「指令已下发、状态还是 CONNECTING(1)」时同样返回 code = 0。
 * 于是紧接着去拉文件列表，永远拿到空数组 —— 表现成「连上了但一张图都没有」。
 */
class ConnResultTest {

    @Test
    fun connect_ok_requires_both_code_and_state() {
        val r = LinkBridge.ConnResult()

        // 指令成功、状态 CONNECTING —— 不能算连上
        r.code = 0
        r.state = 1
        assertFalse("code=0 但 state=1 不是已连接", r.ok())

        // 状态对、code 不对 —— 也不能算
        r.code = -1
        r.state = LinkBridge.STATE_CONNECTED
        assertFalse("code=-1 即使 state=2 也不算", r.ok())

        // 两者都对
        r.code = 0
        r.state = LinkBridge.STATE_CONNECTED
        assertTrue("code=0 且 state=2 才算连上", r.ok())
    }

    @Test
    fun connect_state_constant_is_two_not_one() {
        // 反编译的 LinkCode.ConnectionState 里就是这样：0 NONE / 1 CONNECTING / 2 CONNECTED
        assertTrue(LinkBridge.STATE_CONNECTED == 2)
    }
}
