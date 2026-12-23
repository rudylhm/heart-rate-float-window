package com.heartrateflowwindow.zones

/**
 * 按“最大心率的百分比”划分 5 区(v1 只变色 + 显示区名,无声音/振动报警)。
 *
 * 五个区的颜色都不能是灰色:灰色留给“没有读数”(未连接、超 5 秒无信号),浮窗和主界面那时显示灰色的 `--`。
 * 静息心率落在最下面的热身区,这一区尤其不能也是灰色 —— 否则戴着心率带时数字和“没读到”看起来一模一样。
 */
object HrZones {
    data class Zone(val name: String, val color: Int)

    /** 没有读数时的颜色(灰) */
    const val NO_READING_COLOR: Int = 0xFF9E9E9E.toInt()

    fun zoneFor(bpm: Int, maxHr: Int): Zone {
        val p = bpm * 100f / maxHr.coerceAtLeast(1)
        return when {
            p >= 90f -> Zone("极限", 0xFFF44336.toInt()) // 红
            p >= 80f -> Zone("无氧", 0xFFFF9800.toInt()) // 橙
            p >= 70f -> Zone("有氧", 0xFF2196F3.toInt()) // 蓝
            p >= 60f -> Zone("燃脂", 0xFF4CAF50.toInt()) // 绿
            else -> Zone("热身", 0xFFAB47BC.toInt()) // 紫(低于 60%)
        }
    }
}
