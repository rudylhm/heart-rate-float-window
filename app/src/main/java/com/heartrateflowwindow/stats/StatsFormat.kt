package com.heartrateflowwindow.stats

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** 统计页的文案格式化(纯 Kotlin,便于单测) */
object StatsFormat {

    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val timeFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val WEEKDAYS = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

    /**
     * 时间范围:同一天只显示时分秒(17:21:00~17:21:30),
     * 跨天则两端都带日期(12月23日 23:50:00~12月24日 00:20:00)。
     */
    fun range(startMs: Long, endMs: Long): String {
        val s = Instant.ofEpochMilli(startMs).atZone(zone)
        val e = Instant.ofEpochMilli(endMs).atZone(zone)
        return if (s.toLocalDate() == e.toLocalDate()) {
            "${s.format(timeFmt)}~${e.format(timeFmt)}"
        } else {
            "${dateTime(s)}~${dateTime(e)}"
        }
    }

    private fun dateTime(t: ZonedDateTime): String = "${datePart(t.toLocalDate(), t.year)} ${t.format(timeFmt)}"

    /**
     * 日期标签:12月23日 周二。不是今年的日期前面带年份;今天的那组加一句“今天”。
     */
    fun dayLabel(date: LocalDate, today: LocalDate = LocalDate.now(zone)): String {
        val label = "${datePart(date, today.year)} ${WEEKDAYS[date.dayOfWeek.value - 1]}"
        return if (date == today) "$label · 今天" else label
    }

    private fun datePart(date: LocalDate, referenceYear: Int): String =
        if (date.year == referenceYear) "${date.monthValue}月${date.dayOfMonth}日"
        else "${date.year}年${date.monthValue}月${date.dayOfMonth}日"

    /** 时长:不足 1 分钟显示秒,否则分(+秒),超过 1 小时显示小时(+分) */
    fun duration(ms: Long): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        if (totalSec < 60) return "$totalSec 秒"
        val m = totalSec / 60
        val s = totalSec % 60
        if (m < 60) return if (s == 0L) "$m 分" else "$m 分 $s 秒"
        val h = m / 60
        val mm = m % 60
        return if (mm == 0L) "$h 小时" else "$h 小时 $mm 分"
    }
}
