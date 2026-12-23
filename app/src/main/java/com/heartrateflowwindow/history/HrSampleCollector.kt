package com.heartrateflowwindow.history

/**
 * 30 秒窗口采样器:把心率带的高频读数聚合成“每 30 秒一个平均心率”。
 *
 * 规则:
 * - 窗口按**绝对时间**对齐:每分钟的 :00 和 :30 是边界,和什么时候连上无关。
 *   一个窗口覆盖 [ts, ts + 30 秒),ts 就是落库的时间戳。
 * - 窗口值 = 该窗口内**所有读数的平均**;窗口内一条读数都没有就不记录。
 * - 短暂断连不打断记录:断开再连上,只要这个窗口里收到过读数,照常记录
 *   (断得久的那几个窗口里没有读数,自然跳过)。重连前后的窗口也因此永远是对齐的,
 *   不会把一段连续的心率切碎。
 * - 窗口走完才结算。「断开并退出」时已经走完的窗口保留,还没走完的那个丢弃 ——
 *   它没写进库,下次连接若落在同一个窗口里,也不会互相覆盖。
 *
 * 纯逻辑(只用时间戳),可在 JVM 单元测试里跑。**非线程安全**,只在主线程调用。
 */
class HrSampleCollector(
    private val windowMs: Long = 30_000L,
    private val onSample: (ts: Long, bpm: Int) -> Unit,
) {

    init {
        require(windowMs > 0) { "windowMs 必须为正数" }
    }

    /** 手上这个还没结算的窗口的起点;[NO_WINDOW] = 手上没有 */
    private var windowStartMs = NO_WINDOW
    private var sum = 0L
    private var count = 0

    /** 已经结算过的窗口里最晚的那个 */
    private var lastFlushedMs = NO_WINDOW

    /** 收到一条心率读数:按到达时刻落到所属窗口 */
    fun addReading(nowMs: Long, bpm: Int) {
        val curStart = nowMs / windowMs * windowMs
        if (curStart <= lastFlushedMs) return // 系统时钟被校回到已经结算过的窗口:丢弃,免得覆盖已落库的记录
        if (curStart != windowStartMs) {
            // 换窗口了(也可能是时钟被校回到更早的窗口):先把手上那个落下来
            flush()
            windowStartMs = curStart
        }
        sum += bpm
        count++
    }

    /** 周期调用(如每秒一次):把已经走完的窗口落下来 */
    fun tick(nowMs: Long) {
        if (windowStartMs != NO_WINDOW && nowMs - windowStartMs >= windowMs) flush()
    }

    /** 停止记录:已经走完的窗口落下来,还没走完的那个丢弃 */
    fun stop(nowMs: Long) {
        tick(nowMs)
        windowStartMs = NO_WINDOW
        sum = 0
        count = 0
    }

    private fun flush() {
        if (windowStartMs == NO_WINDOW) return
        if (count > 0) onSample(windowStartMs, (sum / count).toInt())
        lastFlushedMs = maxOf(lastFlushedMs, windowStartMs)
        sum = 0
        count = 0
    }

    private companion object {
        val NO_WINDOW = Long.MIN_VALUE
    }
}
