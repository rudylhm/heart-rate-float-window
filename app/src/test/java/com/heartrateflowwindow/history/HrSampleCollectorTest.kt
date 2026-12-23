package com.heartrateflowwindow.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 30 秒窗口采样器测试(纯 JVM) */
class HrSampleCollectorTest {

    private val base = 1_700_000_000_000L
    private val step = 30_000L
    private val emitted = mutableListOf<Pair<Long, Int>>()
    private val collector = HrSampleCollector { ts, bpm -> emitted.add(ts to bpm) }

    @Test
    fun `未开始时读数无效`() {
        collector.addReading(base, 120)
        collector.tick(base + 10 * step)
        assertTrue(emitted.isEmpty())
    }

    @Test
    fun `窗口内取平均并以窗口起点为时间戳`() {
        collector.start(base)
        collector.addReading(base + 1_000, 120)
        collector.addReading(base + 2_000, 140)
        collector.tick(base + step)
        assertEquals(1, emitted.size)
        assertEquals(base to 130, emitted[0])
    }

    @Test
    fun `空窗口不产生记录`() {
        collector.start(base)
        collector.addReading(base + 1_000, 120)
        collector.tick(base + step) // 第一个窗口结算
        collector.tick(base + 2 * step) // 第二个窗口没有读数 → 不记
        collector.tick(base + 3 * step) // 第三个窗口也没有读数 → 不记
        assertEquals(1, emitted.size)
        assertEquals(base to 120, emitted[0])
    }

    @Test
    fun `读数跨到下一个窗口时自动结算前一个窗口`() {
        collector.start(base)
        collector.addReading(base + 1_000, 120)
        collector.addReading(base + step + 1_000, 140) // 落在第二个窗口
        assertEquals(1, emitted.size)
        assertEquals(base to 120, emitted[0]) // 第一个窗口已被结算
        collector.tick(base + 2 * step)
        assertEquals(2, emitted.size)
        assertEquals(base + step to 140, emitted[1])
    }

    @Test
    fun `断连时未满的窗口被丢弃`() {
        collector.start(base)
        collector.addReading(base + 1_000, 120)
        collector.stop(base + 10_000) // 窗口还没走完
        collector.tick(base + 10 * step)
        assertTrue(emitted.isEmpty())
    }

    @Test
    fun `断连时已走完但还没结算的窗口要保留`() {
        collector.start(base)
        collector.addReading(base + 1_000, 120)
        // 窗口 [base, base+30s) 已经走完,但还没来得及 tick 结算就断连了
        collector.stop(base + 35_000)
        assertEquals(1, emitted.size)
        assertEquals(base to 120, emitted[0])
    }

    @Test
    fun `连续三个窗口依次结算`() {
        collector.start(base)
        collector.addReading(base + 1_000, 120)
        collector.addReading(base + step + 1_000, 130)
        collector.addReading(base + 2 * step + 1_000, 140)
        collector.tick(base + 3 * step)
        assertEquals(3, emitted.size)
        assertEquals(base to 120, emitted[0])
        assertEquals(base + step to 130, emitted[1])
        assertEquals(base + 2 * step to 140, emitted[2])
    }

    @Test
    fun `重启后窗口重新对齐且丢弃残缺窗口`() {
        collector.start(base)
        collector.addReading(base + 1_000, 120)
        collector.stop(base + 2_000) // 断开:未满 30 秒的窗口直接丢弃,不落库
        collector.start(base + 10 * step) // 重新连接,从此刻切窗口
        collector.addReading(base + 10 * step + 1_000, 150)
        collector.tick(base + 11 * step)
        assertEquals(1, emitted.size) // 断连前的残缺窗口没有记录
        assertEquals(base + 10 * step to 150, emitted[0])
    }

    @Test
    fun `读数跨过多个空窗时中间窗口不记`() {
        collector.start(base)
        collector.addReading(base + 1_000, 120)
        collector.addReading(base + 200_000, 150) // 跨过 5 个空窗
        assertEquals(1, emitted.size)
        assertEquals(base to 120, emitted[0])
        collector.tick(base + 7 * step)
        assertEquals(2, emitted.size)
        assertEquals(base + 6 * step to 150, emitted[1])
    }

    @Test
    fun `边界整点的读数归到后一个窗口`() {
        collector.start(base)
        collector.addReading(base + step - 1, 120) // 第一个窗口
        collector.addReading(base + step, 130) // 正好 30 秒 → 第二个窗口
        assertEquals(1, emitted.size)
        assertEquals(base to 120, emitted[0])
        collector.tick(base + 2 * step)
        assertEquals(2, emitted.size)
        assertEquals(base + step to 130, emitted[1])
    }

    @Test
    fun `时钟回拨的读数被丢弃`() {
        collector.start(base + 10 * step)
        collector.addReading(base + 5 * step, 120) // 比连接时刻还早
        collector.tick(base + 20 * step)
        assertTrue(emitted.isEmpty())
    }

    @Test
    fun `迟到的读数被丢弃`() {
        collector.start(base)
        collector.addReading(base + 1_000, 120)
        collector.tick(base + 2 * step) // 窗口已经推进到 base+60s
        collector.addReading(base + 40_000, 160) // 落在已结算的窗口里
        collector.tick(base + 3 * step)
        assertEquals(1, emitted.size)
        assertEquals(base to 120, emitted[0])
    }

    @Test(expected = IllegalArgumentException::class)
    fun `窗口长度必须为正数`() {
        HrSampleCollector(0L) { _, _ -> }
    }
}
