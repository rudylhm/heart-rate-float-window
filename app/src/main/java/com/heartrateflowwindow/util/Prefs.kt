package com.heartrateflowwindow.util

import android.content.Context

/** 轻量本地偏好:绑定的心率带、最大心率、浮窗位置与不透明度 */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("hr_prefs", Context.MODE_PRIVATE)

    /** 已绑定设备的 MAC;null = 尚未绑定(首次扫描任何心率带) */
    var deviceAddress: String?
        get() = sp.getString(KEY_ADDRESS, null)
        set(v) { sp.edit().putString(KEY_ADDRESS, v).apply() }

    var deviceName: String?
        get() = sp.getString(KEY_DEVICE_NAME, null)
        set(v) { sp.edit().putString(KEY_DEVICE_NAME, v).apply() }

    /** 最大心率,默认 220 − 39 = 181 */
    var maxHr: Int
        get() = sp.getInt(KEY_MAX_HR, 181)
        set(v) { sp.edit().putInt(KEY_MAX_HR, v.coerceIn(100, 230)).apply() }

    /** 浮窗背景不透明度 0.3 ~ 0.9 */
    var opacity: Float
        get() = sp.getFloat(KEY_OPACITY, 0.6f)
        set(v) { sp.edit().putFloat(KEY_OPACITY, v.coerceIn(0.3f, 0.9f)).apply() }

    var overlayX: Int
        get() = sp.getInt(KEY_X, 0)
        private set(v) { sp.edit().putInt(KEY_X, v).apply() }

    var overlayY: Int
        get() = sp.getInt(KEY_Y, 0)
        private set(v) { sp.edit().putInt(KEY_Y, v).apply() }

    val hasOverlayPos: Boolean get() = sp.contains(KEY_X)

    fun saveOverlayPos(x: Int, y: Int) {
        sp.edit().putInt(KEY_X, x).putInt(KEY_Y, y).apply()
    }

    // ---------- 统计页的筛选条件(全部只供统计页读写) ----------

    /** 统计页上次用的阈值(心率),默认 125 */
    var lastThreshold: Int
        get() = sp.getInt(KEY_THRESHOLD, DEFAULT_THRESHOLD).coerceIn(MIN_BPM, MAX_BPM)
        set(v) { sp.edit().putInt(KEY_THRESHOLD, v.coerceIn(MIN_BPM, MAX_BPM)).apply() }

    /** 统计页的“合并间隔”(分钟):两次活动间隔不超过它算同一次,默认 3 */
    var mergeGapMinutes: Int
        get() = sp.getInt(KEY_MERGE_GAP, DEFAULT_MERGE_GAP_MINUTES).coerceIn(1, MAX_MERGE_GAP_MINUTES)
        set(v) { sp.edit().putInt(KEY_MERGE_GAP, v.coerceIn(1, MAX_MERGE_GAP_MINUTES)).apply() }

    /**
     * 合并间隔选中的是哪一档:预设值本身("1"/"2"/"3"/"5")或 "custom"。
     * 和分钟数分开记 —— 选了“自定义”但还没改数时,分钟数可能正好等于某个预设值。
     */
    var mergeGapTag: String
        get() = sp.getString(KEY_MERGE_GAP_TAG, null) ?: ""
        set(v) { sp.edit().putString(KEY_MERGE_GAP_TAG, v).apply() }

    /** 统计页上次选的时间范围档位: today / 3d / 7d / 30d / all / custom */
    var rangePreset: String
        get() = sp.getString(KEY_RANGE, null) ?: DEFAULT_RANGE_PRESET
        set(v) { sp.edit().putString(KEY_RANGE, v).apply() }

    /** 自定义时间范围的开始日期(epoch day);-1 = 未设置 */
    var customStartDay: Long
        get() = sp.getLong(KEY_CUSTOM_START, -1L)
        set(v) { sp.edit().putLong(KEY_CUSTOM_START, v).apply() }

    /** 自定义时间范围的结束日期(epoch day);-1 = 未设置 */
    var customEndDay: Long
        get() = sp.getLong(KEY_CUSTOM_END, -1L)
        set(v) { sp.edit().putLong(KEY_CUSTOM_END, v).apply() }

    /** 统计页自定义的“合并间隔”(分钟):与预设档位分开存,切回预设也不会丢;0 = 还没设过 */
    var customGapMinutes: Int
        get() = sp.getInt(KEY_CUSTOM_GAP, 0).coerceIn(0, MAX_MERGE_GAP_MINUTES)
        set(v) { sp.edit().putInt(KEY_CUSTOM_GAP, v.coerceIn(1, MAX_MERGE_GAP_MINUTES)).apply() }

    companion object {
        /** 阈值可输入的范围(与心率带读数的合法区间对齐) */
        const val MIN_BPM = 30
        const val MAX_BPM = 250
        const val DEFAULT_THRESHOLD = 125
        const val DEFAULT_MERGE_GAP_MINUTES = 3
        const val MAX_MERGE_GAP_MINUTES = 30
        const val DEFAULT_RANGE_PRESET = "7d"

        private const val KEY_ADDRESS = "device_address"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_MAX_HR = "max_hr"
        private const val KEY_OPACITY = "opacity"
        private const val KEY_X = "overlay_x"
        private const val KEY_Y = "overlay_y"
        private const val KEY_THRESHOLD = "last_threshold"
        private const val KEY_MERGE_GAP = "merge_gap_minutes"
        private const val KEY_MERGE_GAP_TAG = "merge_gap_tag"
        private const val KEY_RANGE = "range_preset"
        private const val KEY_CUSTOM_START = "custom_start_day"
        private const val KEY_CUSTOM_END = "custom_end_day"
        private const val KEY_CUSTOM_GAP = "custom_gap_minutes"
    }
}
