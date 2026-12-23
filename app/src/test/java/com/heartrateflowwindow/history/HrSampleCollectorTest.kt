package com.heartrateflowwindow.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 30 秒窗口采样器测试(纯 JVM)。
 * 窗口按绝对时间对齐:base 取成一个 30 秒边界,方便对着看。
 */
class HrSampleCollectorTest {

    private val base = 1_700_000_010_000L / 30_000L * 30_000L
    private val step = 30_000L
    private val emitted = mutableListOf<Pair<Long, Int>>()
    private val collector = HrSampleCollector { ts, bpm -> emitted.add(ts to bpm) }

    private fun t(offsetMs: Long) = base + offsetMs

    // ---------- 对齐与取平均 ----------

    @Test
    fun `窗口按绝对时间对齐,与读数从什么时候开始无关`() {
        // 连接发生在第 12.5 秒:第一格只剩后半截,时间戳仍是这一格的起点
        collector.addReading(t(12_500), 120)
        collector.addReading(t(20_000), 130)
        collector.tick(t(step))
        assertEquals(1, emitted.size)
        assertEquals(t(0) to 125, emitted[0])
    }

    @Test
    fun `整点边界的读数归到后一格`() {
        collector.addReading(t(step - 1), 120)
        collector.addReading(t(step), 130)
        assertEquals(listOf(t(0) to 120), emitted)
        collector.tick(t(2 * step))
        assertEquals(t(step) to 130, emitted[1])
    }

    @Test
    fun `一格里的所有读数取平均`() {
        collector.addReading(t(1_000), 120)
        collector.addReading(t(2_000), 140)
        collector.addReading(t(29_999), 141)
        collector.tick(t(step))
        assertEquals(listOf(t(0) to 133), emitted) // (120 + 140 + 141) / 3 = 133.67 → 133
    }

    // ---------- 容忍短暂断连 ----------

    @Test
    fun `同一格里断开又连上,读数合在一起取平均`() {
        // 0~10 秒有读数,10~20 秒断开,20~30 秒又有读数
        collector.addReading(t(1_000), 100)
        collector.addReading(t(9_000), 110)
        collector.addReading(t(21_000), 130)
        collector.addReading(t(29_000), 140)
        collector.tick(t(step))
        assertEquals(listOf(t(0) to 120), emitted)
    }

    @Test
    fun `跨格子的短暂断连不打断连续性`() {
        // 0:00~0:10 有读数,0:10~0:22 断开,之后一直有读数
        for (ms in listOf(1_000L, 5_000L, 9_000L)) collector.addReading(t(ms), 130)
        for (ms in 22_000L..119_000L step 3_000L) collector.addReading(t(ms), 140)
        collector.tick(t(150_000))
        // 四格都记上了,时间戳一格接一格
        assertEquals(listOf(0L, step, 2 * step, 3 * step), emitted.map { it.first - base })
        // 第一格 = 断开前的 3 个 130 和重连后的 3 个 140 的平均;(130×3 + 140×3) / 6 = 135
        assertEquals(listOf(135, 140, 140, 140), emitted.map { it.second })
    }

    @Test
    fun `断开很久再连上,中间的空格都跳过`() {
        collector.addReading(t(1_000), 120)
        collector.addReading(t(10 * step + 5_000), 150) // 10 分钟后才回来
        assertEquals(listOf(t(0) to 120), emitted)
        collector.tick(t(11 * step))
        assertEquals(t(10 * step) to 150, emitted[1])
    }

    @Test
    fun `没有读数的格子不产生记录`() {
        collector.addReading(t(1_000), 120)
        collector.tick(t(step)) // 第一格结算
        collector.tick(t(2 * step)) // 第二格没有读数 → 不记
        collector.tick(t(3 * step)) // 第三格也没有 → 不记
        assertEquals(listOf(t(0) to 120), emitted)
    }

    @Test
    fun `从没收到过读数时什么都不产生`() {
        collector.tick(t(10 * step))
        collector.stop(t(20 * step))
        assertTrue(emitted.isEmpty())
    }

    // ---------- 停止 ----------

    @Test
    fun `停止时已经走完的格子保留,还没走完的丢弃`() {
        collector.addReading(t(1_000), 120)
        collector.addReading(t(step + 1_000), 140)
        collector.stop(t(step + 5_000))
        assertEquals(listOf(t(0) to 120), emitted)
    }

    @Test
    fun `格子刚走完就停止,靠停止时的结算把这一格留下来`() {
        // 格子在 :30.000 走完,:30.500 收到「断开并退出」—— 下一次每秒 tick 还没到,只能靠 stop 把它结算出来
        collector.addReading(t(1_000), 120)
        collector.addReading(t(29_000), 122)
        collector.stop(t(step + 500))
        assertEquals(listOf(t(0) to 121), emitted)
    }

    @Test
    fun `停止后重新开始,落在同一格里的读数从头算`() {
        collector.addReading(t(1_000), 120)
        collector.stop(t(10_000)) // 这一格没走完,丢弃
        collector.addReading(t(20_000), 160)
        collector.tick(t(step))
        assertEquals(listOf(t(0) to 160), emitted) // 不会被停之前那次的读数污染
    }

    // ---------- 系统时钟被校回 ----------

    @Test
    fun `时钟被校回到已经结算过的格子时读数丢弃,不覆盖`() {
        collector.addReading(t(1_000), 120)
        collector.tick(t(step))
        assertEquals(listOf(t(0) to 120), emitted)
        collector.addReading(t(2_000), 999) // 时钟被校回,落回第一格
        collector.tick(t(5 * step))
        assertEquals(listOf(t(0) to 120), emitted)
    }

    @Test
    fun `时钟被校回到更早的格子但那一格还没结算过时照常记`() {
        collector.addReading(t(step + 1_000), 140) // 第二格
        collector.addReading(t(1_000), 100) // 时钟被校回:先把第二格落下来,再从第一格重新开始
        assertEquals(listOf(t(step) to 140), emitted)
        collector.tick(t(step))
        assertEquals(t(0) to 100, emitted[1])
        // 时钟又跳回第二格:第二格已经结算过,读数不能被接受,更不能把完整的那条覆盖掉
        collector.addReading(t(step + 2_000), 999)
        collector.tick(t(3 * step))
        assertEquals(listOf(t(step) to 140, t(0) to 100), emitted)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `窗口长度必须为正数`() {
        HrSampleCollector(0L) { _, _ -> }
    }
}
