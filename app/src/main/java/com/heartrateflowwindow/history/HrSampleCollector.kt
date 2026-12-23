package com.heartrateflowwindow.history

/**
 * 30 秒窗口采样器:把心率带的高频读数聚合成"每 30 秒一个平均心率"。
 *
 * 规则:
 * - 窗口从**连接成功那一刻**起切分:[t0, t0+30)、[t0+30, t0+60)…
 * - 窗口值 = 该窗口内**所有读数的平均**;窗口内至少 1 条读数才作数,否则丢弃(不留痕)。
 * - 读数按**到达时间**落到所属窗口,结算滞后也不会归错窗。
 * - 断开连接时,**已经走完但还没结算**的窗口先结算掉,只有末尾那个没满 30 秒的窗口直接丢弃。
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

    private var originMs = -1L
    private var windowStartMs = 0L
    private var sum = 0L
    private var count = 0

    val isRunning: Boolean get() = originMs >= 0

    /** 连接成功:从此刻开始切窗口 */
    fun start(nowMs: Long) {
        originMs = nowMs
        windowStartMs = nowMs
        sum = 0
        count = 0
    }

    /**
     * 断开:先把**已经走完**的窗口结算掉(别白白丢掉),末尾没满一个窗口的直接丢弃。
     */
    fun stop(nowMs: Long) {
        if (originMs >= 0) {
            while (nowMs - windowStartMs >= windowMs) {
                emit()
                windowStartMs += windowMs
            }
        }
        originMs = -1L
        sum = 0
        count = 0
    }

    /** 收到一条心率读数 */
    fun addReading(nowMs: Long, bpm: Int) {
        if (originMs < 0) return
        val elapsed = nowMs - originMs
        if (elapsed < 0) return // 时钟被校回:丢弃
        if (nowMs < windowStartMs) return // 迟到读数:所属窗口已经结算过,丢弃
        // 该读数所属窗口的起点
        val curStart = originMs + (elapsed / windowMs) * windowMs
        // 先把已经结束、还没结算的窗口落下来
        while (windowStartMs < curStart) {
            emit()
            windowStartMs += windowMs
        }
        sum += bpm
        count++
    }

    /** 周期调用(如每秒一次):把已经结束但还没结算的窗口落下来,避免最后一段丢失 */
    fun tick(nowMs: Long) {
        if (originMs < 0) return
        while (nowMs - windowStartMs >= windowMs) {
            emit()
            windowStartMs += windowMs
        }
    }

    private fun emit() {
        if (count > 0) onSample(windowStartMs, (sum / count).toInt())
        sum = 0
        count = 0
    }
}
