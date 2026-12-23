package com.heartrateflowwindow.zones

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** 心率分区测试(纯 JVM) */
class HrZonesTest {

    private val maxHr = 181

    /** 深色主题下传入的热身区颜色 */
    private val white = 0xFFFFFFFF.toInt()

    /** 浅色主题下传入的热身区颜色 */
    private val darkGray = 0xFF212121.toInt()

    @Test
    fun `按最大心率的百分比分区,边界含下限`() {
        fun zone(bpm: Int) = HrZones.zoneFor(bpm, maxHr, white).name
        assertEquals("热身", zone(60))   // 33%
        assertEquals("热身", zone(108))  // 59.7%
        assertEquals("燃脂", zone(109))  // 60.2%
        assertEquals("有氧", zone(127))  // 70.2%
        assertEquals("无氧", zone(145))  // 80.1%
        assertEquals("极限", zone(163))  // 90.1%
        assertEquals("极限", zone(200))
    }

    @Test
    fun `热身区用调用方传入的颜色(跟主题走),其它区是固定颜色`() {
        assertEquals(white, HrZones.zoneFor(70, maxHr, white).color)
        assertEquals(darkGray, HrZones.zoneFor(70, maxHr, darkGray).color)
        // 传入的颜色只影响热身区
        assertEquals(HrZones.zoneFor(120, maxHr, white), HrZones.zoneFor(120, maxHr, darkGray))
    }

    @Test
    fun `有读数时每个区的颜色都不是灰色`() {
        // 灰色只表示“没有读数”;静息心率的数字必须一眼能看出和“--”不一样
        for (warmup in listOf(white, darkGray)) {
            val colors = listOf(60, 109, 127, 145, 163).map { HrZones.zoneFor(it, maxHr, warmup).color }
            assertFalse("热身区颜色 $warmup", colors.contains(HrZones.NO_READING_COLOR))
            assertEquals(5, colors.toSet().size) // 五个区颜色互不相同
        }
    }

    @Test
    fun `浮窗是固定黑底,热身区永远用白色,不跟主题走`() {
        // 浅色主题下主界面用深灰,但同一个心率在浮窗上必须还是白色 —— 深灰叠在黑底上会看不见
        val lightWarmup = HrZones.zoneFor(70, maxHr, darkGray)
        assertEquals(darkGray, lightWarmup.color)
        assertEquals(white, HrZones.colorOnDarkSurface(lightWarmup))
        assertEquals(white, HrZones.colorOnDarkSurface(HrZones.zoneFor(70, maxHr, white)))
    }

    @Test
    fun `浮窗上其它区的颜色不变,没有读数时是灰色`() {
        for (bpm in listOf(109, 127, 145, 163)) {
            val zone = HrZones.zoneFor(bpm, maxHr, darkGray)
            assertEquals(zone.color, HrZones.colorOnDarkSurface(zone))
        }
        assertEquals(HrZones.NO_READING_COLOR, HrZones.colorOnDarkSurface(null))
    }

    @Test
    fun `最大心率填了零或负数也不会除零崩溃`() {
        HrZones.zoneFor(70, 0, white) // 被 coerceAtLeast(1) 兜底
        HrZones.zoneFor(70, -5, white)
        assertEquals("极限", HrZones.zoneFor(70, 0, white).name)
    }
}
