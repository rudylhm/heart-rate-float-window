package com.heartrateflowwindow

import com.heartrateflowwindow.zones.HrZones
import kotlinx.coroutines.flow.MutableStateFlow

/** 连接状态(全局共享) */
enum class ConnState { IDLE, SCANNING, CONNECTING, CONNECTED, RECONNECTING }

fun connLabel(s: ConnState): String = when (s) {
    ConnState.IDLE -> "未运行"
    ConnState.SCANNING -> "扫描心率带中…"
    ConnState.CONNECTING -> "连接中…"
    ConnState.CONNECTED -> "已连接"
    ConnState.RECONNECTING -> "重连中…"
}

/** 进程内共享的 UI 状态:前台服务写入,主界面 / 浮窗 / 通知读取 */
object HrRepository {
    data class UiState(
        val connection: ConnState = ConnState.IDLE,
        val deviceName: String? = null,
        val bpm: Int? = null, // null = 无读数(未连接或超 5 秒无信号),浮窗显示 "--"
        val zone: HrZones.Zone? = null, // 当前心率所在的区;null = 没有读数。颜色由各表面自己按 [HrZones] 取
        val battery: Int? = null, // 心率带电量(%);null = 设备不提供,或者还没读到
        val avg: Int = 0,
        val maxV: Int = 0,
        val minV: Int = 0,
        val hasData: Boolean = false,
    ) {
        /** 浮窗看到的状态:color 已经是在黑底上该用的那个 */
        fun toOverlayState() = OverlayState(
            connection = connection,
            bpm = bpm,
            color = HrZones.colorOnDarkSurface(zone),
            zoneName = zone?.name,
            avg = avg,
            maxV = maxV,
            minV = minV,
            hasData = hasData,
        )
    }

    /**
     * 浮窗只认这个:里面只有它自己要的字段,颜色是**在黑底上该用的那个**(由 [UiState.toOverlayState] 算好)。
     * 它拿不到“跟主题走”的那份颜色,所以不可能误用 —— 之前的高危问题就是浮窗用错了颜色字段。
     */
    data class OverlayState(
        val connection: ConnState,
        val bpm: Int?,
        val color: Int,
        val zoneName: String?,
        val avg: Int,
        val maxV: Int,
        val minV: Int,
        val hasData: Boolean,
    )

    val state = MutableStateFlow(UiState())
}
