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

    /** 统计页上次用的阈值(心率),默认 125 */
    var lastThreshold: Int
        get() = sp.getInt(KEY_THRESHOLD, 125)
        set(v) { sp.edit().putInt(KEY_THRESHOLD, v.coerceIn(MIN_BPM, MAX_BPM)).apply() }

    /** 统计页的“合并间隔”(分钟):两次活动间隔不超过它算同一次,默认 3 */
    var mergeGapMinutes: Int
        get() = sp.getInt(KEY_MERGE_GAP, 3)
        set(v) { sp.edit().putInt(KEY_MERGE_GAP, v.coerceIn(1, 30)).apply() }

    /** 统计页上次选的时间范围档位: today / 3d / 7d / 30d / all / custom */
    var rangePreset: String
        get() = sp.getString(KEY_RANGE, "7d") ?: "7d"
        set(v) { sp.edit().putString(KEY_RANGE, v).apply() }

    companion object {
        const val MIN_BPM = 25
        const val MAX_BPM = 250

        private const val KEY_ADDRESS = "device_address"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_MAX_HR = "max_hr"
        private const val KEY_OPACITY = "opacity"
        private const val KEY_X = "overlay_x"
        private const val KEY_Y = "overlay_y"
        private const val KEY_THRESHOLD = "last_threshold"
        private const val KEY_MERGE_GAP = "merge_gap_minutes"
        private const val KEY_RANGE = "range_preset"
    }
}
