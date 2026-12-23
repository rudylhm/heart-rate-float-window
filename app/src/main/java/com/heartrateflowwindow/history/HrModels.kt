package com.heartrateflowwindow.history

import java.time.LocalDate

/**
 * 一条采样记录。
 * ts = 30 秒窗口的**起始**时刻(epoch millis),bpm = 该窗口内所有心率读数的平均值。
 * 一个窗口覆盖 [ts, ts + 30_000)。
 */
data class HrSample(val ts: Long, val bpm: Int)

/**
 * 一个**命中区间**:心率连续超过阈值的一串窗口。
 * endMs = 末个窗口起点 + 30 秒(即该区间覆盖到的最后时刻)。
 *
 * sumBpm 保留未截断的原始和:avgBpm 是它除以 sampleCount 的**截断**结果,
 * 跨层级汇总(比如按天)时要用 sumBpm 还原,否则误差会被一级级放大。
 */
data class HrSegment(
    val startMs: Long,
    val endMs: Long,
    val avgBpm: Int,
    val maxBpm: Int,
    val sampleCount: Int,
    val sumBpm: Long,
)

/**
 * 一次**活动事件**:若干命中区间按"合并间隔"归并而成
 * (例如爬楼中途喘口气导致心率掉下去,只要间隔够短仍算同一次)。
 * startMs/endMs = 首个命中区间起点 / 末个命中区间终点(含中间的中断)。
 */
data class HrEvent(
    val startMs: Long,
    val endMs: Long,
    val avgBpm: Int,
    val maxBpm: Int,
    val sampleCount: Int,
    val sumBpm: Long,
    val segments: List<HrSegment>,
) {
    /**
     * 活动跨度(含中间中断),按整秒算。
     * 起止时刻显示出来只到秒。起止的毫秒部分不同时(本功能早期按连接时刻切窗口,旧库里留着那样的记录;
     * 或者系统时钟被校准过),直接用毫秒相减再截断,最多会比“显示的结束时刻 − 显示的开始时刻”少 1 秒;
     * 各自先取整秒再相减,两者就对得上。
     */
    val durationMs: Long get() = (endMs / 1000 - startMs / 1000) * 1000
}

/** 按天分组的活动集合 */
data class DayGroup(
    val date: LocalDate,
    val events: List<HrEvent>,
    val totalDurationMs: Long,
    val avgBpm: Int,
    val maxBpm: Int,
)
