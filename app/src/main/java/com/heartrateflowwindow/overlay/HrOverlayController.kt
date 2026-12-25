package com.heartrateflowwindow.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import com.heartrateflowwindow.ConnState
import com.heartrateflowwindow.HrRepository
import com.heartrateflowwindow.R
import com.heartrateflowwindow.util.Prefs
import kotlin.math.abs

/**
 * 悬浮窗:收起态=半透明胶囊只显示实时心率(按区间变色);
 * 点按展开 avg/max/min + 区名 + 打开应用/重置/退出;拖动可挪位置并记住;
 * 位移超过 touchSlop 判定为拖动,否则判定为点按。
 */
@SuppressLint("ClickableViewAccessibility")
class HrOverlayController(
    private val context: Context,
    private val prefs: Prefs,
    private val onReset: () -> Unit,
    private val onExit: () -> Unit,
    private val onOpen: () -> Unit,
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: View? = null
    private lateinit var params: WindowManager.LayoutParams
    private var shown = false
    private var isExpanded = false

    private var collapsedPanel: View? = null
    private var expandedPanel: View? = null
    private var hrCollapsed: TextView? = null
    private var hrExpanded: TextView? = null
    private var zoneText: TextView? = null
    private var avgText: TextView? = null
    private var maxText: TextView? = null
    private var minText: TextView? = null

    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()

    fun show() {
        if (shown) return
        if (!Settings.canDrawOverlays(context)) return // 没权限就不显示(主界面负责引导授权)
        // 服务上下文没有 App 主题,包一层让 Material 组件能正常实例化
        val themed = ContextThemeWrapper(context, R.style.Theme_HrFlow)
        val v = LayoutInflater.from(themed).inflate(R.layout.overlay_hr, null)
        root = v
        collapsedPanel = v.findViewById(R.id.collapsedPanel)
        expandedPanel = v.findViewById(R.id.expandedPanel)
        hrCollapsed = v.findViewById(R.id.hrTextCollapsed)
        hrExpanded = v.findViewById(R.id.hrTextExpanded)
        zoneText = v.findViewById(R.id.zoneText)
        avgText = v.findViewById(R.id.avgText)
        maxText = v.findViewById(R.id.maxText)
        minText = v.findViewById(R.id.minText)
        v.findViewById<Button>(R.id.openBtn).setOnClickListener { onOpen() }
        v.findViewById<Button>(R.id.resetBtn).setOnClickListener { onReset() }
        v.findViewById<Button>(R.id.exitBtn).setOnClickListener { onExit() }

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.START
        if (prefs.hasOverlayPos) {
            params.x = prefs.overlayX
            params.y = prefs.overlayY
        } else {
            params.x = dp(12)
            params.y = dp(48) // 先占位,布局完成后挪到右上角
        }
        attachDrag(v)
        try {
            wm.addView(v, params)
        } catch (e: Exception) {
            root = null // 悬浮窗权限被中途收回等极端情况:放弃显示,不崩
            return
        }
        shown = true
        v.post { // 布局完成后:默认位置贴右上角;恢复的位置 clamp 进当前屏幕(防旋转/分辨率变化后落屏外)
            val b = wm.currentWindowMetrics.bounds
            if (!prefs.hasOverlayPos) {
                params.x = b.width() - v.width - dp(12)
                params.y = dp(48)
            }
            params.x = params.x.coerceIn(0, (b.width() - v.width).coerceAtLeast(0))
            params.y = params.y.coerceIn(0, (b.height() - v.height).coerceAtLeast(0))
            try {
                wm.updateViewLayout(v, params)
                prefs.saveOverlayPos(params.x, params.y)
            } catch (_: Exception) {}
        }
    }

    /** 前台服务在状态变化时调用(主线程)。浮窗只拿到 OverlayState:里面的 color 已经是在黑底上该用的颜色 */
    fun update(s: HrRepository.OverlayState) {
        if (!shown) return
        val bpmText = s.bpm?.toString() ?: "--"
        hrCollapsed?.text = bpmText
        hrCollapsed?.setTextColor(s.color)
        hrExpanded?.text = bpmText
        hrExpanded?.setTextColor(s.color)
        zoneText?.text = if (s.bpm != null) (s.zoneName ?: "") else connShort(s.connection)
        val d: (Int) -> String = { v -> if (s.hasData) v.toString() else "--" }
        avgText?.text = d(s.avg)
        maxText?.text = d(s.maxV)
        minText?.text = d(s.minV)
        applyOpacity() // 实时应用设置页改的不透明度
    }

    private fun connShort(s: ConnState) = when (s) {
        ConnState.CONNECTED -> "--"
        ConnState.CONNECTING -> "连接中…"
        ConnState.SCANNING -> "扫描中…"
        ConnState.RECONNECTING -> "重连中…"
        ConnState.IDLE -> "未连接"
    }

    /** 半透明背景按设置的不透明度调整(文字保持不透明) */
    private fun applyOpacity() {
        val alpha = (prefs.opacity * 255).toInt()
        collapsedPanel?.background?.mutate()?.alpha = alpha
        expandedPanel?.background?.mutate()?.alpha = alpha
    }

    private fun toggleExpanded() {
        isExpanded = !isExpanded
        collapsedPanel?.visibility = if (isExpanded) View.GONE else View.VISIBLE
        expandedPanel?.visibility = if (isExpanded) View.VISIBLE else View.GONE
        root?.let { try { wm.updateViewLayout(it, params) } catch (_: Exception) {} }
    }

    private fun attachDrag(v: View) {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = e.rawX
                    downRawY = e.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downRawX
                    val dy = e.rawY - downRawY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) moved = true
                    if (moved) {
                        val bounds = wm.currentWindowMetrics.bounds
                        params.x = (startX + dx).toInt().coerceIn(0, (bounds.width() - v.width).coerceAtLeast(0))
                        params.y = (startY + dy).toInt().coerceIn(0, (bounds.height() - v.height).coerceAtLeast(0))
                        try { wm.updateViewLayout(v, params) } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (moved) prefs.saveOverlayPos(params.x, params.y)
                    else if (e.actionMasked == MotionEvent.ACTION_UP) toggleExpanded()
                    v.performClick()
                    true
                }
                else -> false
            }
        }
    }

    fun hide() {
        if (!shown) return
        shown = false
        root?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        root = null
        isExpanded = false
    }
}
