package com.heartrateflowwindow.history

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 历史数据变更通知:写入一条采样后 revision +1,统计页监听它重新查询(实时刷新)。
 * 只在本进程内传递,跨进程重启不丢——统计页每次进入都会主动查一次。
 */
object HistoryBus {
    private val _revision = MutableStateFlow(0L)
    val revision = _revision.asStateFlow()

    fun notifyChanged() {
        _revision.update { it + 1 }
    }
}
