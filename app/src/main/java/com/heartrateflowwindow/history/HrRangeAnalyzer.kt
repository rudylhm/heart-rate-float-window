package com.heartrateflowwindow.history

import java.time.Instant
import java.time.ZoneId

/**
 * 心率区间分析:**纯 Kotlin**(只依赖 java.time),不碰任何 Android API,可在 JVM 单元测试里直接跑。
 *
 * 三层概念:
 * 1. 采样点 → 命中区间:窗口时间戳恰好相差 30 秒才算连续;中间隔了一个窗口(60 秒)即断开。
 * 2. 命中区间 → 活动事件:两区间之间的空隙 ≤ 合并间隔时归为同一次活动(时间上重叠的也算)。
 * 3. 活动事件 → 按天分组:按事件**开始**日期归属,组内按开始时间倒序,天与天之间倒序。
 *
 * 防御性约定:采样点的时间戳必须**严格递增**。重复或倒序的行(例如系统时钟被校回)
 * 一律丢弃,否则会切出时间互相重叠的区间,并把同一时刻的两次测量混进平均值。
 */
object HrRangeAnalyzer {

    /** 采样窗口长度(毫秒) */
    const val SAMPLE_INTERVAL_MS = 30_000L

    /**
     * 把采样点流式地解析成活动事件。
     *
     * @param samples 按 ts 升序的采样点
     * @param threshold 命中阈值,bpm >= threshold 记为命中
     * @param mergeGapMs 合并间隔:两个命中区间之间的空隙不超过它就归为同一次活动
     */
    fun buildEvents(
        samples: Sequence<HrSample>,
        threshold: Int,
        mergeGapMs: Long,
    ): List<HrEvent> {
        val events = mutableListOf<HrEvent>()

        // 当前命中区间
        var segStartMs = 0L
        var segLastTs = 0L
        var segSum = 0L
        var segCount = 0
        var segMax = 0
        var prevHitTs = Long.MIN_VALUE

        // 时间戳守卫:只接受严格递增的采样点
        var lastSeenTs = Long.MIN_VALUE

        // 当前活动事件
        var evStartMs = 0L
        var evEndMs = 0L
        var evSum = 0L
        var evCount = 0
        var evMax = 0
        var evSegments = mutableListOf<HrSegment>()

        fun closeSegment() {
            if (segCount == 0) return
            val seg = HrSegment(
                startMs = segStartMs,
                endMs = segLastTs + SAMPLE_INTERVAL_MS,
                avgBpm = (segSum / segCount).toInt(),
                maxBpm = segMax,
                sampleCount = segCount,
                sumBpm = segSum,
            )
            // 与上一个区间之间的空隙。正常 ≥ 0;系统时钟被校回过的话可能为负(两段在时间上重叠),
            // 重叠的同样算同一次活动,并把事件终点取较晚的那个,免得同一段时间被算两遍
            val gap = seg.startMs - evEndMs
            if (evCount > 0 && gap <= mergeGapMs) {
                // 空隙够近 → 并入当前事件
                if (seg.endMs > evEndMs) evEndMs = seg.endMs
                evSum += segSum
                evCount += segCount
                if (segMax > evMax) evMax = segMax
                evSegments.add(seg)
            } else {
                // 空隙太远 → 收尾当前事件,另起一个
                if (evCount > 0) {
                    events.add(
                        HrEvent(
                            startMs = evStartMs,
                            endMs = evEndMs,
                            avgBpm = (evSum / evCount).toInt(),
                            maxBpm = evMax,
                            sampleCount = evCount,
                            sumBpm = evSum,
                            segments = evSegments.toList(),
                        )
                    )
                }
                evStartMs = seg.startMs
                evEndMs = seg.endMs
                evSum = segSum
                evCount = segCount
                evMax = segMax
                evSegments = mutableListOf(seg)
            }
            segSum = 0
            segCount = 0
            segMax = 0
        }

        for (s in samples) {
            if (s.ts <= lastSeenTs) continue // 重复/倒序的时间戳:丢弃,防止区间重叠
            lastSeenTs = s.ts

            if (s.bpm < threshold) {
                // 不命中:当前命中区间到此结束
                if (segCount > 0) closeSegment()
                continue
            }
            // 命中:只有和上一个命中点严丝合缝地相邻(正好 30 秒)才算连续
            if (segCount > 0 && s.ts - prevHitTs != SAMPLE_INTERVAL_MS) closeSegment()
            if (segCount == 0) segStartMs = s.ts
            segLastTs = s.ts
            segSum += s.bpm
            segCount++
            if (s.bpm > segMax) segMax = s.bpm
            prevHitTs = s.ts
        }
        if (segCount > 0) closeSegment()
        if (evCount > 0) {
            events.add(
                HrEvent(
                    startMs = evStartMs,
                    endMs = evEndMs,
                    avgBpm = (evSum / evCount).toInt(),
                    maxBpm = evMax,
                    sampleCount = evCount,
                    sumBpm = evSum,
                    segments = evSegments.toList(),
                )
            )
        }
        return events
    }

    /**
     * 按时间范围过滤事件:**只要有交集就整段保留**(时长也按整段算)。
     * 事件与 [fromMs, toMs] 相交 ⇔ endMs > fromMs 且 startMs <= toMs。
     */
    fun filterByRange(events: List<HrEvent>, fromMs: Long, toMs: Long): List<HrEvent> =
        events.filter { it.endMs > fromMs && it.startMs <= toMs }

    /**
     * 按事件**开始**日期分组,天倒序、组内事件倒序,并算出每天的汇总。
     *
     * 日平均心率用各事件的**原始和**加权还原,而不是用已截断的事件均值再加权,
     * 否则每天的数值会偏低最多约 1 bpm。
     */
    fun groupByDay(events: List<HrEvent>): List<DayGroup> {
        if (events.isEmpty()) return emptyList()
        val zone = ZoneId.systemDefault()
        return events
            .groupBy { Instant.ofEpochMilli(it.startMs).atZone(zone).toLocalDate() }
            .map { (date, list) ->
                val sorted = list.sortedByDescending { it.startMs }
                val totalSamples = sorted.sumOf { it.sampleCount }
                val weightedSum = sorted.sumOf { it.sumBpm }
                DayGroup(
                    date = date,
                    events = sorted,
                    totalDurationMs = sorted.sumOf { it.durationMs },
                    avgBpm = if (totalSamples == 0) 0 else (weightedSum / totalSamples).toInt(),
                    maxBpm = sorted.maxOfOrNull { it.maxBpm } ?: 0,
                )
            }
            .sortedByDescending { it.date }
    }
}
