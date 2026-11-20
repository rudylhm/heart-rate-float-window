package com.heartrateflowwindow.zones

/** 按“最大心率的百分比”划分 5 区(v1 只变色 + 显示区名,无声音/振动报警) */
object HrZones {
    data class Zone(val name: String, val color: Int)

    fun zoneFor(bpm: Int, maxHr: Int): Zone {
        val p = bpm * 100f / maxHr.coerceAtLeast(1)
        return when {
            p >= 90f -> Zone("极限", 0xFFF44336.toInt())
            p >= 80f -> Zone("无氧", 0xFFFF9800.toInt())
            p >= 70f -> Zone("有氧", 0xFF2196F3.toInt())
            p >= 60f -> Zone("燃脂", 0xFF4CAF50.toInt())
            else -> Zone("热身", 0xFF9E9E9E.toInt()) // 低于 60% 一律灰色(含热身区)
        }
    }
}
