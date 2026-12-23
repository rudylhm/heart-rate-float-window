package com.heartrateflowwindow.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** 心率区间分析的核心算法测试(纯 JVM,不依赖 Android) */
class HrRangeAnalyzerTest {

    private val zone = ZoneId.systemDefault()

    private fun dayStart(date: LocalDate): Long = date.atStartOfDay(zone).toInstant().toEpochMilli()

    private val base = dayStart(LocalDate.of(2026, 12, 23))

    private fun seq(vararg pairs: Pair<Long, Int>): Sequence<HrSample> =
        pairs.map { HrSample(it.first, it.second) }.asSequence()

    /** 一个采样窗口 = 30 秒(连续命中的两个点必须正好差这么多) */
    private val step = 30_000L

    /** 一分钟 */
    private val min = 60_000L

    private val threeMin = 180_000L

    // ---------- 基本切分 ----------

    @Test
    fun `空输入没有事件`() {
        assertTrue(HrRangeAnalyzer.buildEvents(emptySequence(), 125, threeMin).isEmpty())
    }

    @Test
    fun `全部低于阈值没有事件`() {
        val s = seq(base to 100, base + step to 110, base + 2 * step to 90)
        assertTrue(HrRangeAnalyzer.buildEvents(s, 125, threeMin).isEmpty())
    }

    @Test
    fun `连续命中合成一个区间`() {
        val s = seq(base to 130, base + step to 140, base + 2 * step to 135)
        val events = HrRangeAnalyzer.buildEvents(s, 125, threeMin)
        assertEquals(1, events.size)
        val e = events[0]
        assertEquals(base, e.startMs)
        assertEquals(base + 2 * step + 30_000L, e.endMs) // 末个窗口起点 + 30 秒
        assertEquals(1, e.segments.size)
        assertEquals(135, e.avgBpm)
        assertEquals(140, e.maxBpm)
        assertEquals(3, e.sampleCount)
        assertEquals(90_000L, e.durationMs)
    }

    @Test
    fun `阈值含等于`() {
        val s = seq(base to 125)
        val events = HrRangeAnalyzer.buildEvents(s, 125, threeMin)
        assertEquals(1, events.size)
        assertEquals(125, events[0].avgBpm)
    }

    @Test
    fun `单个命中点也算一个事件且覆盖 30 秒`() {
        val s = seq(base to 130)
        val e = HrRangeAnalyzer.buildEvents(s, 125, threeMin)[0]
        assertEquals(base, e.startMs)
        assertEquals(base + 30_000L, e.endMs)
        assertEquals(30_000L, e.durationMs)
    }

    @Test
    fun `中间不命中会断开区间`() {
        // 130(命中) - 100(不命中) - 140(命中) - 135(命中)
        val s = seq(base to 130, base + step to 100, base + 2 * step to 140, base + 3 * step to 135)
        // 合并间隔为 0:严格分段 → 2 个事件
        val strict = HrRangeAnalyzer.buildEvents(s, 125, 0)
        assertEquals(2, strict.size)
        assertEquals(base, strict[0].startMs)
        assertEquals(base + 30_000L, strict[0].endMs)
        assertEquals(base + 2 * step, strict[1].startMs)
        assertEquals(base + 3 * step + 30_000L, strict[1].endMs)
        assertEquals(1, strict[0].segments.size)
        assertEquals(1, strict[1].segments.size) // 140 和 135 相邻 30 秒,同属一个区间
        assertEquals(137, strict[1].avgBpm)
    }

    @Test
    fun `缺一个窗口也算断开`() {
        // 两个命中点相隔 60 秒(中间那个窗口没有数据)
        val s = seq(base to 130, base + 2 * step to 140)
        val strict = HrRangeAnalyzer.buildEvents(s, 125, 0)
        assertEquals(2, strict.size)
        val merged = HrRangeAnalyzer.buildEvents(s, 125, threeMin)
        assertEquals(1, merged.size)
        assertEquals(2, merged[0].segments.size)
    }

    // ---------- 活动事件合并 ----------

    @Test
    fun `间隔在合并间隔内归为同一次活动`() {
        // 命中一次,歇 30 秒(心率掉下去)后又命中 → 算同一次爬楼
        val s = seq(base to 130, base + step to 100, base + 2 * step to 140, base + 3 * step to 135)
        val events = HrRangeAnalyzer.buildEvents(s, 125, threeMin)
        assertEquals(1, events.size)
        val e = events[0]
        assertEquals(2, e.segments.size)
        assertEquals(base, e.startMs)
        assertEquals(base + 3 * step + 30_000L, e.endMs) // 跨度含中间中断
        assertEquals(135, e.avgBpm) // 只统计命中点
        assertEquals(140, e.maxBpm)
    }

    @Test
    fun `间隔超过合并间隔算两次活动`() {
        // 两段命中之间隔了 10 分钟
        val s = seq(base to 130, base + 10 * min to 140)
        val events = HrRangeAnalyzer.buildEvents(s, 125, threeMin)
        assertEquals(2, events.size)
        assertEquals(base, events[0].startMs)
        assertEquals(base + 10 * min, events[1].startMs)
    }

    @Test
    fun `平均心率只统计命中点`() {
        // 200 命中,50 不命中(不能把 50 混进平均)
        val s = seq(base to 200, base + step to 50)
        val e = HrRangeAnalyzer.buildEvents(s, 125, threeMin)[0]
        assertEquals(200, e.avgBpm)
        assertEquals(200, e.maxBpm)
        assertEquals(1, e.sampleCount)
    }

    // ---------- 时间范围过滤 ----------

    @Test
    fun `范围过滤保留整段`() {
        val s = seq(base to 130, base + step to 140)
        val events = HrRangeAnalyzer.buildEvents(s, 125, threeMin)
        // 完全不相交
        assertTrue(HrRangeAnalyzer.filterByRange(events, base + 10 * min, base + 11 * min).isEmpty())
        // 只和后半段相交 → 整段保留,时长算整段
        val hit = HrRangeAnalyzer.filterByRange(events, base + 45_000L, base + 46_000L)
        assertEquals(1, hit.size)
        assertEquals(base, hit[0].startMs)
        assertEquals(base + step + 30_000L, hit[0].endMs)
        assertEquals(60_000L, hit[0].durationMs)
    }

    // ---------- 按天分组 ----------

    @Test
    fun `按开始日期分组且倒序`() {
        val day1 = base
        val day2 = dayStart(LocalDate.of(2026, 12, 24))
        val s = seq(
            day1 to 130,
            day1 + step to 135,
            day2 to 140,
            day2 + step to 145,
        )
        val groups = HrRangeAnalyzer.groupByDay(HrRangeAnalyzer.buildEvents(s, 125, threeMin))
        assertEquals(2, groups.size)
        assertEquals(LocalDate.of(2026, 12, 24), groups[0].date)
        assertEquals(LocalDate.of(2026, 12, 23), groups[1].date)
        assertEquals(1, groups[0].events.size)
        assertEquals(60_000L, groups[0].totalDurationMs)
        assertEquals(142, groups[0].avgBpm) // (140+145)/2
        assertEquals(145, groups[0].maxBpm)
    }

    @Test
    fun `同一天多次活动组内倒序`() {
        val s = seq(
            base to 130,
            base + 10 * min to 140,
        )
        val groups = HrRangeAnalyzer.groupByDay(HrRangeAnalyzer.buildEvents(s, 125, threeMin))
        assertEquals(1, groups.size)
        assertEquals(2, groups[0].events.size)
        assertEquals(base + 10 * min, groups[0].events[0].startMs) // 新的在前
        assertEquals(base, groups[0].events[1].startMs)
    }

    @Test
    fun `空事件列表分组结果为空`() {
        assertTrue(HrRangeAnalyzer.groupByDay(emptyList()).isEmpty())
    }

    // ---------- 边界与防御 ----------

    @Test
    fun `合并间隔恰好相等时算同一次活动`() {
        // 两段命中之间空隙正好 30 秒
        val s = seq(base to 130, base + 2 * step to 140)
        val gap = 30_000L
        assertEquals(1, HrRangeAnalyzer.buildEvents(s, 125, gap).size)
        assertEquals(2, HrRangeAnalyzer.buildEvents(s, 125, gap - 1).size)
    }

    @Test
    fun `重复的时间戳会被丢弃`() {
        // 同一个窗口被记了两次(重连/时钟回拨导致)
        val s = seq(base to 130, base + step to 140, base + step to 160)
        val events = HrRangeAnalyzer.buildEvents(s, 125, threeMin)
        assertEquals(1, events.size)
        assertEquals(2, events[0].sampleCount) // 重复那条不算
        assertEquals(135, events[0].avgBpm) // (130+140)/2,不是 (130+140+160)/3
        assertEquals(1, events[0].segments.size)
    }

    @Test
    fun `倒序的时间戳会被丢弃`() {
        val s = seq(base + step to 140, base to 130)
        val events = HrRangeAnalyzer.buildEvents(s, 125, threeMin)
        assertEquals(1, events.size)
        assertEquals(1, events[0].sampleCount)
        assertEquals(140, events[0].avgBpm)
    }

    @Test
    fun `范围过滤的边界`() {
        val s = seq(base to 130)
        val events = HrRangeAnalyzer.buildEvents(s, 125, threeMin)
        // 事件恰好结束于 fromMs → 整段都在范围之前 → 排除
        assertTrue(HrRangeAnalyzer.filterByRange(events, base + 30_000L, base + 60_000L).isEmpty())
        // 起点恰好等于 toMs → 计入
        assertEquals(1, HrRangeAnalyzer.filterByRange(events, base, base).size)
    }

    @Test
    fun `日均用原始和还原而不是用截断后的事件均值`() {
        // 事件A:两个窗口 130/133(截断后均值 131,真实和 263)
        // 事件B:一个窗口 139
        // 用截断均值加权 → 401/3 = 133;用原始和 → 402/3 = 134
        val s = seq(base to 130, base + step to 133, base + 10 * step to 139)
        val groups = HrRangeAnalyzer.groupByDay(HrRangeAnalyzer.buildEvents(s, 125, threeMin))
        assertEquals(1, groups.size)
        assertEquals(2, groups[0].events.size)
        assertEquals(134, groups[0].avgBpm)
        assertEquals(139, groups[0].maxBpm)
    }

    @Test
    fun `跨午夜的活动归到开始那天`() {
        val start = base + 23 * 3_600_000L + 59 * 60_000L + 30_000L // 23:59:30
        val s = seq(start to 130, start + step to 140) // 第二个窗口已跨到次日
        val groups = HrRangeAnalyzer.groupByDay(HrRangeAnalyzer.buildEvents(s, 125, threeMin))
        assertEquals(1, groups.size)
        assertEquals(LocalDate.of(2026, 12, 23), groups[0].date)
        assertEquals(start + step + 30_000L, groups[0].events[0].endMs) // 事件整段保留
    }

    @Test
    fun `命中区间的字段`() {
        val s = seq(base to 130, base + step to 140)
        val seg = HrRangeAnalyzer.buildEvents(s, 125, threeMin)[0].segments[0]
        assertEquals(base, seg.startMs)
        assertEquals(base + 2 * step, seg.endMs) // 末个窗口起点 + 30 秒
        assertEquals(135, seg.avgBpm)
        assertEquals(140, seg.maxBpm)
        assertEquals(2, seg.sampleCount)
        assertEquals(270L, seg.sumBpm)
    }

    @Test
    fun `时间上重叠的区间并成一次活动且不重复计时`() {
        // 两次连接的窗口错开了 10 秒(系统时钟被校回过),窗口在时间上重叠
        val s = seq(base to 130, base + step to 140, base + 40_000L to 150, base + 70_000L to 145)
        val events = HrRangeAnalyzer.buildEvents(s, 125, threeMin)
        assertEquals(1, events.size)
        val e = events[0]
        assertEquals(base, e.startMs)
        assertEquals(base + 100_000L, e.endMs) // 取较晚的那个终点
        assertEquals(4, e.sampleCount)
        assertEquals(141, e.avgBpm)
        assertEquals(150, e.maxBpm)
        assertEquals(2, e.segments.size)
    }

    @Test
    fun `活动时长与显示的起止时刻对得上(重连后毫秒更小)`() {
        // 两次连接的窗口起点分别带 .900 秒和 .100 秒
        val a = base + 900L
        val b = base + 90_100L
        val s = seq(a to 130, a + step to 140, b to 135, b + step to 145)
        val e = HrRangeAnalyzer.buildEvents(s, 125, threeMin)[0]
        assertEquals(2, e.segments.size)
        assertEquals(a, e.startMs)
        assertEquals(b + step + 30_000L, e.endMs)
        // 显示的起止时刻相差 150 秒;直接用毫秒相减再截断会变成 149 秒
        assertEquals(150_000L, e.durationMs)
    }

    @Test
    fun `活动时长与显示的起止时刻对得上(重连后毫秒更大)`() {
        // 镜像用例:分别带 .100 秒和 .900 秒。把差值向上取整会多算成 151 秒
        val a = base + 100L
        val b = base + 90_900L
        val s = seq(a to 130, a + step to 140, b to 135, b + step to 145)
        val e = HrRangeAnalyzer.buildEvents(s, 125, threeMin)[0]
        assertEquals(a, e.startMs)
        assertEquals(b + step + 30_000L, e.endMs)
        assertEquals(150_000L, e.durationMs)
    }

    @Test
    fun `采集器的输出可以直接喂给分析器`() {
        val samples = mutableListOf<HrSample>()
        val c = HrSampleCollector { ts, bpm -> samples.add(HrSample(ts, bpm)) }
        for (i in 0 until 5) c.addReading(base + i * 30_000L + 1_000, 130)
        c.tick(base + 5 * 30_000L)

        assertEquals(5, samples.size)
        val events = HrRangeAnalyzer.buildEvents(samples.asSequence(), 125, threeMin)
        assertEquals(1, events.size)
        assertEquals(5, events[0].sampleCount)
        assertEquals(base, events[0].startMs)
        assertEquals(base + 5 * 30_000L, events[0].endMs)
        assertEquals(130, events[0].avgBpm)
    }

    @Test
    fun `短暂断连不会把一次活动切碎`() {
        // 第 1 格只有前 9 秒有读数,随后断开 13 秒;重连后一直有读数
        val samples = mutableListOf<HrSample>()
        val c = HrSampleCollector { ts, bpm -> samples.add(HrSample(ts, bpm)) }
        for (ms in listOf(1_000L, 5_000L, 9_000L)) c.addReading(base + ms, 130)
        for (ms in 22_000L..149_000L step 3_000L) c.addReading(base + ms, 135)
        c.tick(base + 5 * 30_000L)

        val events = HrRangeAnalyzer.buildEvents(samples.asSequence(), 125, threeMin)
        assertEquals(1, events.size)
        assertEquals(5, events[0].sampleCount) // 5 格连成一格不漏
        assertEquals(1, events[0].segments.size) // 没有因为断连被切成两段
        assertEquals(base, events[0].startMs)
        assertEquals(base + 5 * 30_000L, events[0].endMs)
    }
}
