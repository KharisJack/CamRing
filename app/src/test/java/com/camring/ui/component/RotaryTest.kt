package com.camring.ui.component

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 表冠算法 —— 连续跟手 + 「一串事件 = 一格」的自校准。
 *
 * 这一组测试钉住四件事：
 *
 * 1. 轴值是**连续累积**的，消费方按差值换格数，不存在「每个事件跳一格」；
 * 2. 震动只在跨过整格边界时给一次，快转跨三格也只震一下；
 * 3. 「一格多少轴值」从 burst 节奏里学，25 分位、半格与长串不参与；
 * 4. 灵敏度倍数、反向、非法值我行我素地生效。
 */
class RotaryTest {

    @After
    fun tearDown() {
        RotaryHub.resetLearningForTest()
    }

    // ── 一行多高（纯函数） ───────────────────────────────────────────

    /** 列表：相邻两项的 offset 差就是一行高（含间距）。 */
    @Test
    fun pitchComesFromAdjacentOffsets() {
        val p = RotaryMath.pitchPx(listOf(0, 108, 216), listOf(108, 108, 108))
        assertEquals(108f, p, 0.01f)
    }

    /** 网格：同一行三格的 offset 完全相同，去重后相邻差 = 行距。 */
    @Test
    fun gridPitchIgnoresSameRowOffsets() {
        val offsets = listOf(0, 0, 0, 144, 144, 144)
        val sizes = List(6) { 136 }
        assertEquals(144f, RotaryMath.pitchPx(offsets, sizes), 0.01f)
    }

    /** 只有一项可见时拿不到间距，退回它自身的高度。 */
    @Test
    fun fallsBackToItemSizeWhenSingleItem() {
        assertEquals(320f, RotaryMath.pitchPx(listOf(0), listOf(320)), 0.01f)
    }

    /** 一项都没有（首帧）返回 0，调用方据此退回固定值。 */
    @Test
    fun returnsZeroWhenEmpty() {
        assertEquals(0f, RotaryMath.pitchPx(emptyList(), emptyList()), 0.01f)
    }

    // ── 连续位移 ────────────────────────────────────────────────────

    /**
     * 轴值是一分一分攒的：三个 1.0 才凑满出厂的一格（3.0）。
     *
     * 这条钉住「不再每个事件都走一格」——那正是 v5.8 之前
     * 「滚一点就滑太多」的根源。
     */
    @Test
    fun unitsAccumulateAndCrossDetentOnce() {
        RotaryHub.resetLearningForTest()
        assertEquals(3f, RotaryHub.unitsPerDetent, 0.001f)

        assertFalse(RotaryHub.feed(1f, 0))
        assertEquals(1f, RotaryHub.units, 0.001f)
        assertFalse(RotaryHub.feed(1f, 8))
        assertEquals(2f, RotaryHub.units, 0.001f)
        assertTrue("第三个事件才跨过整格", RotaryHub.feed(1f, 16))
        assertEquals(3f, RotaryHub.units, 0.001f)
    }

    /** 格数是浮点数：半格就是 0.5 格，不是 0 也不是 1。 */
    @Test
    fun notchesAreContinuous() {
        RotaryHub.resetLearningForTest()
        RotaryHub.forceUnitsForTest(4f)

        RotaryHub.feed(2f, 0)
        assertEquals(0.5f, RotaryHub.notches(0f, RotaryHub.units), 0.001f)

        RotaryHub.feed(1f, 8)
        assertEquals(0.75f, RotaryHub.notches(0f, RotaryHub.units), 0.001f)
    }

    /** 反向是负格数，方向立刻生效，没有「先还债」的迟滞。 */
    @Test
    fun reverseProducesNegativeNotches() {
        RotaryHub.resetLearningForTest()
        RotaryHub.forceUnitsForTest(2f)

        RotaryHub.feed(0.8f, 0)
        RotaryHub.feed(-1.6f, 8)
        // 0.8 → -0.8，差 -1.6，一格 2 → -0.8 格
        assertEquals(-0.8f, RotaryHub.notches(0.8f, RotaryHub.units), 0.001f)
    }

    /**
     * 一个事件跨了三格：震动只给一下。
     *
     * 手上的体感是「转了一下」，不是「响三声」；位移仍然按三格算。
     */
    @Test
    fun oneHugeEventStrikesOnce() {
        RotaryHub.resetLearningForTest()
        RotaryHub.forceUnitsForTest(2f)

        assertTrue(RotaryHub.feed(7f, 0))
        assertEquals(7f, RotaryHub.units, 0.001f)
        assertFalse("同一次跨格里不该再震", RotaryHub.feed(0f, 1))
        assertFalse(RotaryHub.feed(0f, 50))
    }

    /** 反向回到上一格会再震一次 —— 和「一格一格」的手感一致。 */
    @Test
    fun reverseCrossingStrikesAgain() {
        RotaryHub.resetLearningForTest()
        RotaryHub.forceUnitsForTest(2f)

        assertTrue(RotaryHub.feed(2f, 0))    // 跨到 1
        assertFalse(RotaryHub.feed(0.5f, 50))
        assertTrue(RotaryHub.feed(-0.6f, 100))  // 回落到 0.9 → 震一下
    }

    /** 0 和非法值不产生位移，也不该触发震动。 */
    @Test
    fun ignoresZeroAndNaN() {
        RotaryHub.resetLearningForTest()
        assertFalse(RotaryHub.feed(0f, 0))
        assertFalse(RotaryHub.feed(Float.NaN, 10))
        assertFalse(RotaryHub.feed(Float.POSITIVE_INFINITY, 20))
        assertEquals(0f, RotaryHub.units, 0.001f)
    }

    // ── 自校准 ──────────────────────────────────────────────────────

    /**
     * 核心用例：一格被拆成 5 个 1.0 的事件。
     *
     * 第一串结束时量到 5，「一格」立刻变成 5；第二串同样 5 个事件
     * 就只跨一格。这一条直接对应「一格 = 一行」。
     */
    @Test
    fun burstOfSeveralEventsIsLearnedAsOneDetent() {
        RotaryHub.resetLearningForTest()
        assertEquals("出厂值故意偏大，先别冲出去", 3f, RotaryHub.unitsPerDetent, 0.001f)

        burst(startAt = 0, count = 5, stepMs = 8)
        assertEquals(5f, RotaryHub.unitsPerDetent, 0.001f)

        val before = RotaryHub.units
        var strikes = 0
        repeat(5) { i -> if (RotaryHub.feed(1f, 400L + i * 8)) strikes++ }
        assertEquals("第二串 5 个事件正好一格", 1, strikes)
        assertEquals(5f, RotaryHub.units - before, 0.001f)
    }

    /** 学习用 25 分位：6/3/8 三个样本取 3，不被合并出来的大串带跑。 */
    @Test
    fun learningUsesLowerQuartile() {
        RotaryHub.resetLearningForTest()
        burst(startAt = 0, count = 6, stepMs = 8)
        burst(startAt = 300, count = 3, stepMs = 8)
        burst(startAt = 600, count = 8, stepMs = 8)
        assertEquals(3f, RotaryHub.unitsPerDetent, 0.001f)
    }

    /** 半格（0.6 单位）不算一格，不能被学进去 —— 否则整机手感被教坏。 */
    @Test
    fun partialBurstIsNotLearned() {
        RotaryHub.resetLearningForTest()
        RotaryHub.feed(0.6f, 0)
        RotaryHub.feed(0.6f, 200)    // 结算上一串
        RotaryHub.feed(0.0f, 400)
        assertEquals(3f, RotaryHub.unitsPerDetent, 0.001f)
    }

    /** 连续快转：一串拖了 200ms，是「转了很多格」，不是「一格很大」，不学。 */
    @Test
    fun longBurstIsNotLearned() {
        RotaryHub.resetLearningForTest()
        burst(startAt = 0, count = 25, stepMs = 8)   // 200ms 的长串
        assertEquals(3f, RotaryHub.unitsPerDetent, 0.001f)
    }

    /** 一条静默超过 20ms 才切串：15ms 的间隔仍属于同一格。 */
    @Test
    fun quietGapSplitsBursts() {
        RotaryHub.resetLearningForTest()
        burst(startAt = 0, count = 4, stepMs = 15)
        assertEquals(4f, RotaryHub.unitsPerDetent, 0.001f)
    }

    /** 灵敏度：慢档要两倍的轴值才走一格。 */
    @Test
    fun gainScalesTheDetent() {
        RotaryHub.resetLearningForTest()
        RotaryHub.forceUnitsForTest(2f)
        RotaryHub.gain = RotaryHub.gainForSpeed(0)   // 慢 ×2
        assertEquals(4f, RotaryHub.stepUnits(), 0.001f)

        assertFalse(RotaryHub.feed(2f, 0))
        assertFalse(RotaryHub.feed(1.9f, 100))
        assertTrue(RotaryHub.feed(0.1f, 200))
    }

    /** 复位要把累计轴值和震动落点一起清掉，否则换页后的第一格会立刻震。 */
    @Test
    fun resetClearsEverything() {
        RotaryHub.resetLearningForTest()
        RotaryHub.forceUnitsForTest(2f)
        RotaryHub.feed(5f, 0)
        RotaryHub.reset()

        assertEquals(0f, RotaryHub.units, 0.001f)
        assertEquals(0f, RotaryHub.struckForTest(), 0.001f)
        assertFalse("复位后不足一格不该震", RotaryHub.feed(0.5f, 100))
    }

    /**
     * 按下 `count` 个事件、每个间隔 `stepMs`，模拟「转一格」，然后用一发
     * 极小的「哑事件」把这一串结算掉。
     *
     * 哑事件（0.05）低于学习下限，只负责制造静默间隔，不会污染刻度。
     */
    private fun burst(startAt: Long, count: Int, stepMs: Long) {
        repeat(count) { i -> RotaryHub.feed(1f, startAt + i * stepMs) }
        RotaryHub.feed(0.05f, startAt + count * stepMs + 120)
    }
}
