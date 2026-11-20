package com.heartrateflowwindow.stats

/**
 * 一个统计周期的累积统计:打开 App 即开始,只有“重置”能清零(实时心率不受影响)。
 * 所有更新都发生在主线程。
 */
class SessionStats {
    private var count = 0
    private var sum = 0
    var min = 0
        private set
    var max = 0
        private set

    val hasData: Boolean get() = count > 0
    val avg: Int get() = if (count == 0) 0 else sum / count

    fun add(bpm: Int) {
        count++
        sum += bpm
        if (min == 0 || bpm < min) min = bpm
        if (bpm > max) max = bpm
    }

    fun reset() {
        count = 0
        sum = 0
        min = 0
        max = 0
    }
}
