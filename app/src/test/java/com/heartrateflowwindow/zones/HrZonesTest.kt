package com.heartrateflowwindow.zones

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 心率分区测试(纯 JVM) */
class HrZonesTest {

    private val maxHr = 181

    /** 深色主题下主界面给热身区的颜色 */
    private val white = 0xFFFFFFFF.toInt()

    /** 浅色主题下主界面给热身区的颜色 */
    private val darkGray = 0xFF212121.toInt()

    private fun zone(bpm: Int) = HrZones.zoneFor(bpm, maxHr)

    @Test
    fun `按最大心率的百分比分区,边界含下限`() {
        assertEquals("热身", zone(60).name)   // 33%
        assertEquals("热身", zone(108).name)  // 59.7%
        assertEquals("燃脂", zone(109).name)  // 60.2%
        assertEquals("有氧", zone(127).name)  // 70.2%
        assertEquals("无氧", zone(145).name)  // 80.1%
        assertEquals("极限", zone(163).name)  // 90.1%
        assertEquals("极限", zone(200).name)
        assertTrue(zone(60).isWarmup)
        assertFalse(zone(109).isWarmup)
    }

    @Test
    fun `主界面上热身区用主题给的颜色,其它区用本区颜色`() {
        assertEquals(darkGray, HrZones.colorOnThemed(zone(70), darkGray))
        assertEquals(white, HrZones.colorOnThemed(zone(70), white))
        for (bpm in listOf(109, 127, 145, 163)) {
            val z = zone(bpm)
            assertEquals(z.color, HrZones.colorOnThemed(z, darkGray)) // 主题色只影响热身区
        }
    }

    @Test
    fun `浮窗是固定黑底,热身区永远用白色,不跟主题走`() {
        // 浅色主题下主界面是深灰,但同一个心率在浮窗上必须还是白色 —— 深灰叠在黑底上会看不见
        assertEquals(HrZones.WARMUP_COLOR_ON_DARK, zone(70).color)
        assertEquals(HrZones.WARMUP_COLOR_ON_DARK, HrZones.colorOnDarkSurface(zone(70)))
        // 手写构造的热身区(哪怕带着主题色)在黑底上也还是白色
        assertEquals(HrZones.WARMUP_COLOR_ON_DARK, HrZones.colorOnDarkSurface(HrZones.Zone("热身", darkGray, true)))
    }

    @Test
    fun `浮窗上其它区用本区颜色`() {
        for (bpm in listOf(109, 127, 145, 163)) {
            assertEquals(zone(bpm).color, HrZones.colorOnDarkSurface(zone(bpm)))
        }
    }

    @Test
    fun `没有读数时两种表面都是灰色`() {
        assertEquals(HrZones.NO_READING_COLOR, HrZones.colorOnThemed(null, white))
        assertEquals(HrZones.NO_READING_COLOR, HrZones.colorOnDarkSurface(null))
    }

    @Test
    fun `有读数时两种表面上每个区的颜色都不是灰色,且五区互不相同`() {
        // 灰色只表示“没有读数”;静息心率的数字必须一眼能看出和“--”不一样
        for (warmup in listOf(white, darkGray)) {
            val themed = listOf(60, 109, 127, 145, 163).map { HrZones.colorOnThemed(zone(it), warmup) }
            assertFalse("主界面热身区颜色 $warmup", themed.contains(HrZones.NO_READING_COLOR))
            assertEquals(5, themed.toSet().size)
        }
        val dark = listOf(60, 109, 127, 145, 163).map { HrZones.colorOnDarkSurface(zone(it)) }
        assertFalse(dark.contains(HrZones.NO_READING_COLOR))
        assertEquals(5, dark.toSet().size)
    }

    @Test
    fun `最大心率填了零或负数也不会除零崩溃`() {
        HrZones.zoneFor(70, 0) // 被 coerceAtLeast(1) 兜底
        HrZones.zoneFor(70, -5)
        assertEquals("极限", HrZones.zoneFor(70, 0).name)
    }
}
