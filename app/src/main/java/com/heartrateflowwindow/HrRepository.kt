package com.heartrateflowwindow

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
        val zoneName: String? = null,
        val zoneColor: Int = 0xFF9E9E9E.toInt(),
        val avg: Int = 0,
        val maxV: Int = 0,
        val minV: Int = 0,
        val hasData: Boolean = false,
    )

    val state = MutableStateFlow(UiState())
}
