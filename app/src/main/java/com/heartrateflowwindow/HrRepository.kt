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
        init {
            // 有读数就一定有区,没有读数就一定没有区。否则会出现“有读数却是灰色”、或通知里冒出 "70 bpm · null"
            require((bpm == null) == (zone == null)) { "bpm 与 zone 必须同时有或同时没有:bpm=$bpm zone=$zone" }
        }
    }

    /**
     * 浮窗只认这个:里面只有它自己要的字段,颜色是**在黑底上该用的那个**。
     * 构造器是私有的,只能由 [of] 从共享状态算出来 —— 别的代码没法自己拼一个,也就没法把跟主题走的颜色塞进来
     * (之前的高危问题就是浮窗用错了颜色)。故意不用 data class:它的 copy() 会绕开私有的构造器。
     */
    class OverlayState private constructor(
        val connection: ConnState,
        val bpm: Int?,
        val color: Int,
        val zoneName: String?,
        val avg: Int,
        val maxV: Int,
        val minV: Int,
        val hasData: Boolean,
    ) {
        companion object {
            /** 浮窗看到的状态;颜色永远走 [HrZones.colorOnDarkSurface] */
            fun of(s: UiState) = OverlayState(
                connection = s.connection,
                bpm = s.bpm,
                color = HrZones.colorOnDarkSurface(s.zone),
                zoneName = s.zone?.name,
                avg = s.avg,
                maxV = s.maxV,
                minV = s.minV,
                hasData = s.hasData,
            )
        }
    }

    val state = MutableStateFlow(UiState())
}
