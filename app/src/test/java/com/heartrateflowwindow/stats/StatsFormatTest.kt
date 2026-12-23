package com.heartrateflowwindow.stats

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** 统计页文案格式化测试(纯 JVM;时间一律按系统默认时区构造,和被测代码一致) */
class StatsFormatTest {

    private val zone: ZoneId = ZoneId.systemDefault()

    private fun at(hour: Int, minute: Int, second: Int, day: Int = 23, month: Int = 12, year: Int = 2026): Long =
        LocalDateTime.of(year, month, day, hour, minute, second).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `不足一分钟显示秒`() {
        assertEquals("0 秒", StatsFormat.duration(0))
        assertEquals("30 秒", StatsFormat.duration(30_000))
        assertEquals("59 秒", StatsFormat.duration(59_999))
    }

    @Test
    fun `一分钟到一小时显示分和秒`() {
        assertEquals("1 分", StatsFormat.duration(60_000))
        assertEquals("1 分 30 秒", StatsFormat.duration(90_000))
        assertEquals("18 分 40 秒", StatsFormat.duration(1_120_000))
        assertEquals("59 分 59 秒", StatsFormat.duration(3_599_999))
    }

    @Test
    fun `超过一小时显示小时和分`() {
        assertEquals("1 小时", StatsFormat.duration(3_600_000))
        assertEquals("1 小时 5 分", StatsFormat.duration(3_900_000))
        assertEquals("2 小时 30 分", StatsFormat.duration(9_000_000))
    }

    @Test
    fun `负时长按零处理`() {
        assertEquals("0 秒", StatsFormat.duration(-5_000))
    }

    @Test
    fun `同一天的范围只显示时分秒`() {
        assertEquals("17:21:00~17:21:30", StatsFormat.range(at(17, 21, 0), at(17, 21, 30)))
    }

    @Test
    fun `跨天的范围两端都带日期`() {
        val start = at(23, 50, 0)
        val end = at(0, 20, 0, day = 24)
        assertEquals("12月23日 23:50:00~12月24日 00:20:00", StatsFormat.range(start, end))
    }

    @Test
    fun `日期标签带星期`() {
        val tuesday = LocalDate.of(2026, 12, 22) // 周二
        assertEquals("12月22日 周二", StatsFormat.dayLabel(tuesday, today = tuesday.plusDays(1)))
    }

    @Test
    fun `今天的日期标签有标记`() {
        val today = LocalDate.of(2026, 12, 23)
        assertEquals("12月23日 周三 · 今天", StatsFormat.dayLabel(today, today = today))
    }

    @Test
    fun `不是今年的日期带年份`() {
        val label = StatsFormat.dayLabel(LocalDate.of(2025, 12, 31), today = LocalDate.of(2026, 1, 1))
        assertEquals("2025年12月31日 周三", label)
    }
}
