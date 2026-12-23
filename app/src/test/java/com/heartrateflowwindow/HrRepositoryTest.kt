package com.heartrateflowwindow

import com.heartrateflowwindow.zones.HrZones
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 共享状态到各表面的映射测试(纯 JVM) */
class HrRepositoryTest {

    private val maxHr = 181

    /** 浅色主题下主界面给热身区的颜色 */
    private val darkGray = 0xFF212121.toInt()

    @Test
    fun `浮窗拿到的是黑底上该用的颜色,不是主界面跟主题走的那份`() {
        val s = HrRepository.UiState(connection = ConnState.CONNECTED, bpm = 70, zone = HrZones.zoneFor(70, maxHr))
        // 主界面在浅色主题下是深灰;浮窗是黑底,必须是白色
        assertEquals(darkGray, HrZones.colorOnThemed(s.zone, darkGray))
        assertEquals(HrZones.WARMUP_COLOR_ON_DARK, s.toOverlayState().color)
    }

    @Test
    fun `没有读数时浮窗是灰色`() {
        assertEquals(HrZones.NO_READING_COLOR, HrRepository.UiState().toOverlayState().color)
        assertEquals(HrZones.NO_READING_COLOR, HrRepository.UiState(bpm = null, zone = null).toOverlayState().color)
    }

    @Test
    fun `其它区在浮窗上用本区颜色`() {
        val zone = HrZones.zoneFor(120, maxHr)
        val s = HrRepository.UiState(bpm = 120, zone = zone)
        assertEquals(zone.color, s.toOverlayState().color)
    }

    @Test
    fun `浮窗状态带上它要显示的其余字段`() {
        val s = HrRepository.UiState(
            connection = ConnState.CONNECTED, deviceName = "HR50", battery = 96, bpm = 70,
            zone = HrZones.zoneFor(70, maxHr), avg = 71, maxV = 73, minV = 68, hasData = true,
        )
        val o = s.toOverlayState()
        assertEquals(ConnState.CONNECTED, o.connection)
        assertEquals(70, o.bpm)
        assertEquals("热身", o.zoneName)
        assertEquals(71, o.avg)
        assertEquals(73, o.maxV)
        assertEquals(68, o.minV)
        assertTrue(o.hasData)
    }
}
