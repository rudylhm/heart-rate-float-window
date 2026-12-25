package com.heartrateflowwindow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.sqlite.SQLiteException
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.heartrateflowwindow.ble.HrBleClient
import com.heartrateflowwindow.history.HistoryBus
import com.heartrateflowwindow.history.HrHistoryStore
import com.heartrateflowwindow.history.HrSampleCollector
import com.heartrateflowwindow.overlay.HrOverlayController
import com.heartrateflowwindow.stats.SessionStats
import com.heartrateflowwindow.util.Prefs
import com.heartrateflowwindow.zones.HrZones
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 前台服务:持有 BLE 连接、统计、浮窗、常驻通知(实时心率 + 重置按钮)、心率历史记录。
 * 打开即记录,只有“重置实时”能清实时统计(不影响历史记录);“断开并退出”由主界面按钮触发。
 * 心率带的电量在每次连上后读一次(设备不支持的话就没有)。
 */
class HrService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var ble: HrBleClient
    private lateinit var overlay: HrOverlayController
    private lateinit var history: HrHistoryStore
    private val stats = SessionStats()

    /**
     * 落库用:写库不能占着主线程。
     * 这个 scope 不在 onDestroy 里取消 —— 服务停止时队列里可能还有刚结算的窗口没写完,
     * 取消会把它们丢掉。服务实例被回收后 scope 随之回收,剩下几条会正常写完。
     */
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 30 秒窗口采样器:把高频读数聚合成“每 30 秒一个平均心率”后落库。
     * 窗口按绝对时间对齐,所以连接断开、重连都不用动它 —— 短暂断连不打断记录。
     * 写库失败(磁盘满/库损坏)只记日志,不能让它把整个 App 带崩。
     */
    private val collector = HrSampleCollector { ts, bpm ->
        ioScope.launch {
            try {
                if (history.insert(ts, bpm)) {
                    HistoryBus.notifyChanged()
                } else {
                    Log.w(TAG, "历史写入失败 ts=$ts bpm=$bpm")
                }
            } catch (e: SQLiteException) {
                Log.w(TAG, "历史写入异常 ts=$ts", e)
            }
        }
    }

    private var running = false
    private var connState = ConnState.IDLE
    private var deviceName: String? = null
    private var latestBpm: Int? = null
    private var lastBeatAt = 0L

    /** 心率带最后一次读到的电量(%);null = 这台设备不提供电量、或者还没读到 */
    private var batteryPercent: Int? = null
    private var lastNotifAt = 0L
    private var lastNotifTitle: String? = null
    private var lastNotifText: String? = null

    /** 每秒跑一次:把最新状态推给浮窗/主界面/通知,并做“5 秒无读数 → --”的判定 */
    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            collector.tick(System.currentTimeMillis()) // 结算已经走完的 30 秒窗口
            publish()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        history = HrHistoryStore.get(this)
        overlay = HrOverlayController(
            context = this,
            prefs = prefs,
            onReset = {
                stats.reset()
                publish(forceNotification = true)
            },
            onExit = { shutdown() }, // 浮窗上的退出按钮:关浮窗、断连、撤通知、停服务
            onOpen = { openApp() }, // 浮窗上的「打开应用」:把 App 切到前台
        )
        ble = HrBleClient(this, object : HrBleClient.Listener {
            override fun onConnectionStateChanged(state: ConnState, deviceName: String?) {
                if (!running) return // 服务已停:丢弃迟到回调,防止复活通知/污染状态
                connState = state
                if (deviceName != null) this@HrService.deviceName = deviceName
                // 这里不碰采样器:窗口按绝对时间对齐,断连重连不打断记录;只有停止服务时才结算收尾
                publish()
            }

            override fun onHeartRate(bpm: Int) {
                if (!running) return
                stats.add(bpm)
                latestBpm = bpm
                lastBeatAt = SystemClock.elapsedRealtime()
                collector.addReading(System.currentTimeMillis(), bpm)
                publish()
            }

            override fun onBatteryLevel(percent: Int) {
                if (!running) return
                batteryPercent = percent
                Log.i(TAG, "心率机电量 $percent%")
                publish()
            }

            override fun onDeviceBound(address: String, name: String) {
                prefs.deviceAddress = address
                prefs.deviceName = name
                deviceName = name
            }
        })
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 通知的“重置”用 getForegroundService 过来:先把前台通知立起来再处理动作
        ensureForeground()
        when (intent?.action ?: ACTION_START) {
            ACTION_START -> if (!running) {
                running = true
                overlay.show()
                ble.targetAddress = prefs.deviceAddress
                ble.start()
                handler.postDelayed(tick, 1000)
            }
            ACTION_RESET -> if (running) {
                stats.reset()
                publish(forceNotification = true)
            } else {
                shutdown() // 服务没在跑却收到重置:不要留下僵尸前台通知
            }
            ACTION_STOP -> shutdown()
        }
        return START_STICKY // 被系统回收后自动重启继续记录(强停除外)
    }

    /**
     * “回到 App”用的启动意图:MAIN + LAUNCHER + 指向主界面 + NEW_TASK + RESET_TASK_IF_NEEDED。
     * 浮窗的「打开应用」和通知栏的点击共用它。
     *
     * 它的 action / category / 目标页面和点桌面图标发的一致(系统比较时认为相等)。
     * 为什么必须这样:系统判断“是切回已有任务,还是在上面再开一个主界面”,只看一件事 ——
     * **任务最初的启动意图**和这次的意图是否相等(比较 action / category / data / type;
     * 目标页面和包名会被归一化,不参与)。相等就只把任务切到前台(上面叠着统计页的话统计页原样保留);
     * 不相等就会再开一个主界面,越点越多。
     * 桌面图标建的任务,最初的意图正是 MAIN + LAUNCHER + 主界面,所以和这里相等。
     * 反之,裸的 `Intent(this, MainActivity::class.java)`(没有 action / category)既会在已有任务上叠主界面,
     * 它自己建起来的任务又会反过来让别的入口也叠 —— 所以本 App 内部一律用这一个意图,不要各写各的。
     *
     * [Intent.FLAG_ACTIVITY_NEW_TASK]:从 Service 直接启动必须带(没有来源任务,不带会被系统拒绝);
     * 从通知启动时系统会自动补上,这里一并带上,少一条告警。
     * [Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED]:桌面图标启动时系统会带的标记,这里保持一致。
     * 它只影响声明了“回到任务时自动关闭 / 可被迁移”的页面,本 App 都没有 —— 对叠不叠没有影响。
     *
     * 注意不能“只给类别、不指定页面”:主界面的 intent-filter 里没有 CATEGORY_DEFAULT,系统会直接报
     * ActivityNotFoundException(真机实测)。
     */
    private fun launchIntent(): Intent =
        Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClass(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

    /**
     * 浮窗上的「打开应用」:把 App 已有的任务切到前台 —— 之前停在哪个页面就回到哪个页面。
     * 启动后浮窗保持原样(不会自动收起)。
     */
    private fun openApp() {
        try {
            startActivity(launchIntent())
        } catch (e: Exception) {
            Log.w(TAG, "打开 App 失败", e)
        }
    }

    private fun shutdown() {
        running = false
        lastNotifTitle = null
        lastNotifText = null
        handler.removeCallbacks(tick)
        collector.stop(System.currentTimeMillis()) // 已经走完的窗口落库,还没走完的那个丢弃
        ble.stop()
        overlay.hide()
        latestBpm = null
        batteryPercent = null
        connState = ConnState.IDLE
        HrRepository.state.value = HrRepository.UiState()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** 汇总最新状态,推给 主界面(Repository)/ 浮窗 / 通知 */
    private fun publish(forceNotification: Boolean = false) {
        if (!running) return
        val now = SystemClock.elapsedRealtime()
        val bpm = latestBpm?.takeIf { connState == ConnState.CONNECTED && now - lastBeatAt <= NO_SIGNAL_MS }
        val zone = bpm?.let { HrZones.zoneFor(it, prefs.maxHr) }
        val state = HrRepository.UiState(
            connection = connState,
            deviceName = deviceName ?: prefs.deviceName,
            battery = batteryPercent,
            bpm = bpm,
            zone = zone, // 颜色不在这里定:主界面和浮窗各自按自己的表面取色
            avg = stats.avg,
            maxV = stats.max,
            minV = stats.min,
            hasData = stats.hasData,
        )
        HrRepository.state.value = state
        overlay.update(HrRepository.OverlayState.of(state)) // 浮窗只拿到“在黑底上该用的颜色”
        if (forceNotification || now - lastNotifAt >= 900) {
            lastNotifAt = now
            val title = notifTitle(state)
            val text = notifText(state)
            if (title != lastNotifTitle || text != lastNotifText) { // 内容没变就不刷,空闲时省电
                lastNotifTitle = title
                lastNotifText = text
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(state))
            }
        }
    }

    // ---------- 通知 ----------

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "心率状态", NotificationManager.IMPORTANCE_LOW) // LOW:静默
        )
    }

    private fun ensureForeground() {
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(HrRepository.state.value),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } catch (e: Exception) {
            stopSelf() // 极端情况(权限被中途收回):宁可退出也不崩
        }
    }

    private fun buildNotification(s: HrRepository.UiState): Notification {
        val resetPI = PendingIntent.getForegroundService(
            this, 1,
            Intent(this, HrService::class.java).setAction(ACTION_RESET),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        // 和浮窗「打开应用」共用同一个意图:否则点通知会在已有任务上再叠一个主界面
        val openPI = PendingIntent.getActivity(
            this, 2,
            launchIntent(),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val title = notifTitle(s)
        val text = notifText(s)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_heart)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPI)
            .addAction(0, getString(R.string.btn_reset), resetPI)
            .build()
    }

    private fun fmt(v: Int, has: Boolean) = if (has) v.toString() else "--"

    private fun notifTitle(s: HrRepository.UiState) = when {
        s.bpm != null -> "${s.bpm} bpm · ${s.zone?.name}"
        s.hasData -> "统计中 · ${connLabel(s.connection)}"
        else -> connLabel(s.connection)
    }

    private fun notifText(s: HrRepository.UiState) =
        "平均 ${fmt(s.avg, s.hasData)} · 最高 ${fmt(s.maxV, s.hasData)} · 最低 ${fmt(s.minV, s.hasData)}"

    companion object {
        private const val TAG = "HrService"
        private const val CHANNEL_ID = "hr_status"
        private const val NOTIFICATION_ID = 1001
        private const val NO_SIGNAL_MS = 5000L

        const val ACTION_START = "com.heartrateflowwindow.action.START"
        const val ACTION_RESET = "com.heartrateflowwindow.action.RESET"
        const val ACTION_STOP = "com.heartrateflowwindow.action.STOP"

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context, Intent(context, HrService::class.java).setAction(ACTION_START)
            )
        }

        fun stop(context: Context) {
            context.startService(Intent(context, HrService::class.java).setAction(ACTION_STOP))
        }
    }
}
