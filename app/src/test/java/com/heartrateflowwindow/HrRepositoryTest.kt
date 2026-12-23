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

    private fun overlayOf(s: HrRepository.UiState) = HrRepository.OverlayState.of(s)

    @Test
    fun `浮窗拿到的是黑底上该用的颜色,不是主界面跟主题走的那份`() {
        val s = HrRepository.UiState(connection = ConnState.CONNECTED, bpm = 70, zone = HrZones.zoneFor(70, maxHr))
        // 主界面在浅色主题下是深灰;浮窗是黑底,必须是白色
        assertEquals(darkGray, HrZones.colorOnThemed(s.zone, darkGray))
        assertEquals(HrZones.WARMUP_COLOR_ON_DARK, overlayOf(s).color)
    }

    @Test
    fun `手写的热身区在浮窗上也是白色`() {
        // 就算有人手写了一个带着主题色的热身区,浮窗(黑底)上也必须是白色
        val s = HrRepository.UiState(bpm = 70, zone = HrZones.Zone("热身", darkGray, true))
        assertEquals(HrZones.WARMUP_COLOR_ON_DARK, overlayOf(s).color)
    }

    @Test
    fun `没有读数时浮窗是灰色`() {
        assertEquals(HrZones.NO_READING_COLOR, overlayOf(HrRepository.UiState()).color)
    }

    @Test
    fun `其它区在浮窗上用本区颜色`() {
        val zone = HrZones.zoneFor(120, maxHr)
        assertEquals(zone.color, overlayOf(HrRepository.UiState(bpm = 120, zone = zone)).color)
    }

    @Test
    fun `浮窗状态带上它要显示的其余字段`() {
        val s = HrRepository.UiState(
            connection = ConnState.CONNECTED, deviceName = "HR50", battery = 96, bpm = 70,
            zone = HrZones.zoneFor(70, maxHr), avg = 71, maxV = 73, minV = 68, hasData = true,
        )
        val o = overlayOf(s)
        assertEquals(ConnState.CONNECTED, o.connection)
        assertEquals(70, o.bpm)
        assertEquals("热身", o.zoneName)
        assertEquals(71, o.avg)
        assertEquals(73, o.maxV)
        assertEquals(68, o.minV)
        assertTrue(o.hasData)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `有读数却没有区会被拒绝`() {
        HrRepository.UiState(bpm = 70, zone = null) // 会让“有读数”显示成灰色,或让通知里出现 "70 bpm · null"
    }

    @Test(expected = IllegalArgumentException::class)
    fun `没有读数却有区会被拒绝`() {
        HrRepository.UiState(bpm = null, zone = HrZones.zoneFor(70, maxHr))
    }
}
