package com.heartrateflowwindow.zones

/**
 * 按“最大心率的百分比”划分 5 区(只变色 + 显示区名,无声音/振动报警)。
 *
 * 颜色的两条规矩:
 * 1. **灰色只表示“没有读数”**(未连接、超 5 秒无信号,见 [NO_READING_COLOR])。静息心率落在最下面的热身区,
 *    这一区尤其不能也是灰色 —— 否则戴着心率带时数字和“没读到”看起来一模一样。
 * 2. **热身区的颜色跟着所在的表面走**,而不是跟着系统主题:
 *    - 主界面是浅色/深色卡片,跟主题:深色主题白色、浅色主题深灰(资源 `color/zone_warmup`,由调用方传入);
 *    - 浮窗永远是黑底,不跟主题:固定白色(见 [colorOnDarkSurface])。
 */
object HrZones {
    data class Zone(val name: String, val color: Int, val isWarmup: Boolean = false)

    /** 没有读数时的颜色(灰) */
    const val NO_READING_COLOR: Int = 0xFF9E9E9E.toInt()

    /** 热身区在浮窗(固定黑底)上的颜色 */
    const val WARMUP_COLOR_ON_DARK: Int = 0xFFFFFFFF.toInt()

    /**
     * @param warmupColor 热身区(<60%)在**跟主题走的表面**(主界面)上的颜色。
     *        由调用方从资源里取了传进来 —— 本对象保持纯 Kotlin,可以在 JVM 单元测试里跑。
     */
    fun zoneFor(bpm: Int, maxHr: Int, warmupColor: Int): Zone {
        val p = bpm * 100f / maxHr.coerceAtLeast(1)
        return when {
            p >= 90f -> Zone("极限", 0xFFF44336.toInt()) // 红
            p >= 80f -> Zone("无氧", 0xFFFF9800.toInt()) // 橙
            p >= 70f -> Zone("有氧", 0xFF2196F3.toInt()) // 蓝
            p >= 60f -> Zone("燃脂", 0xFF4CAF50.toInt()) // 绿
            else -> Zone("热身", warmupColor, isWarmup = true) // 低于 60%
        }
    }

    /** 在“永远是黑底”的表面(浮窗)上该用的颜色:没有读数是灰色,热身区固定白色,其余区就用本区的颜色 */
    fun colorOnDarkSurface(zone: Zone?): Int = when {
        zone == null -> NO_READING_COLOR
        zone.isWarmup -> WARMUP_COLOR_ON_DARK
        else -> zone.color
    }
}
