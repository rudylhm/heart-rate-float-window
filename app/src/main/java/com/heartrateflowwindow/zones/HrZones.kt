package com.heartrateflowwindow.zones

/**
 * 按“最大心率的百分比”划分 5 区(只变色 + 显示区名,无声音/振动报警)。
 *
 * 颜色的两条规矩:
 * 1. **灰色只表示“没有读数”**(未连接、超 5 秒无信号,见 [NO_READING_COLOR])。静息心率落在最下面的热身区,
 *    这一区尤其不能也是灰色 —— 否则戴着心率带时数字和“没读到”看起来一模一样。
 * 2. **颜色跟着所在的表面走**,所以共享状态里只放“处于哪个区”,由每个表面自己取色:
 *    - 主界面是跟主题走的卡片:热身区用本界面主题下的颜色(深色主题白、浅色主题深灰,见 [colorOnThemed]);
 *    - 浮窗永远是黑底:热身区固定白色(见 [colorOnDarkSurface])。
 */
object HrZones {
    /**
     * 一个区。color 是本区在**黑底表面**上的颜色;isWarmup 表示这是最下面那一档(<60%),
     * 它在跟主题走的表面上的颜色由那个表面自己给。
     */
    data class Zone(val name: String, val color: Int, val isWarmup: Boolean)

    /** 没有读数时的颜色(灰) */
    const val NO_READING_COLOR: Int = 0xFF9E9E9E.toInt()

    /** 热身区在黑底表面(浮窗)上的颜色 */
    const val WARMUP_COLOR_ON_DARK: Int = 0xFFFFFFFF.toInt()

    fun zoneFor(bpm: Int, maxHr: Int): Zone {
        val p = bpm * 100f / maxHr.coerceAtLeast(1)
        return when {
            p >= 90f -> Zone("极限", 0xFFF44336.toInt(), false) // 红
            p >= 80f -> Zone("无氧", 0xFFFF9800.toInt(), false) // 橙
            p >= 70f -> Zone("有氧", 0xFF2196F3.toInt(), false) // 蓝
            p >= 60f -> Zone("燃脂", 0xFF4CAF50.toInt(), false) // 绿
            else -> Zone("热身", WARMUP_COLOR_ON_DARK, true) // 低于 60%
        }
    }

    /**
     * 跟主题走的表面(主界面)上该用的颜色。
     * @param warmupColor 热身区在本界面主题下的颜色(资源 `color/zone_warmup`),由调用方从自己的 Context 取了传进来 ——
     *        本对象保持纯 Kotlin,可以在 JVM 单元测试里跑。
     */
    fun colorOnThemed(zone: Zone?, warmupColor: Int): Int = when {
        zone == null -> NO_READING_COLOR
        zone.isWarmup -> warmupColor
        else -> zone.color
    }

    /**
     * 永远是黑底的表面(浮窗)上该用的颜色:没有读数是灰色,热身区固定白色,其余区用本区的颜色。
     * 热身区再特判一次,是为了手写构造的 Zone 也不会在黑底上用错颜色。
     */
    fun colorOnDarkSurface(zone: Zone?): Int = when {
        zone == null -> NO_READING_COLOR
        zone.isWarmup -> WARMUP_COLOR_ON_DARK
        else -> zone.color
    }
}
