package com.heartrateflowwindow

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.heartrateflowwindow.databinding.ActivityMainBinding
import com.heartrateflowwindow.stats.StatsActivity
import com.heartrateflowwindow.util.Prefs
import com.heartrateflowwindow.zones.HrZones
import kotlinx.coroutines.launch

/**
 * 主界面:权限引导链(浮窗 → 蓝牙/通知 → 开蓝牙 → 启动服务)、
 * 状态显示、设置(最大心率/不透明度)、断开并退出。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: Prefs
    private var tipsExpanded = false

    private val overlayPermLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Settings.canDrawOverlays(this)) askRuntimePermissions()
        else toast(getString(R.string.tip_no_overlay))
    }
    private val runtimePermLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) askEnableBluetooth()
        else toast(getString(R.string.tip_no_perms))
    }
    private val btEnableLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (isBluetoothEnabled()) HrService.start(this)
        else toast(getString(R.string.tip_no_bt))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = Prefs(this)

        binding.btnStart.setOnClickListener { ensureOverlayPermission() }
        binding.btnStop.setOnClickListener {
            HrService.stop(this)
            toast(getString(R.string.tip_stopped))
        }
        binding.btnReset.setOnClickListener {
            startService(Intent(this, HrService::class.java).setAction(HrService.ACTION_RESET))
        }
        binding.btnStats.setOnClickListener {
            startActivity(Intent(this, StatsActivity::class.java))
        }

        // 提示卡:默认收起,点标题展开/收起
        binding.sectionTips.setOnClickListener { toggleTips() }
        toggleTips(false)

        // 设置:最大心率
        binding.maxHrEdit.setText(prefs.maxHr.toString())
        binding.maxHrEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                s?.toString()?.toIntOrNull()?.let { prefs.maxHr = it }
            }
        })

        // 设置:浮窗不透明度 0.3~0.9(SeekBar 进度 0~60 对应 30~90)
        binding.opacityBar.max = 60
        binding.opacityBar.progress = ((prefs.opacity * 100).toInt() - 30).coerceIn(0, 60)
        binding.opacityText.text = "${binding.opacityBar.progress + 30}%"
        binding.opacityBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                binding.opacityText.text = "${p + 30}%"
                prefs.opacity = (p + 30) / 100f
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        // 跟随服务状态刷新
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                HrRepository.state.collect { render(it) }
            }
        }
    }

    /** 提示卡折叠:标题后面跟一个箭头指示当前状态 */
    private fun toggleTips(expanded: Boolean = !tipsExpanded) {
        tipsExpanded = expanded
        binding.sectionTips.text = getString(R.string.section_tips) + if (expanded) " ▾" else " ▸"
        binding.tipsBody.visibility = if (expanded) View.VISIBLE else View.GONE
    }

    private fun render(s: HrRepository.UiState) {
        binding.statusText.text = when (s.connection) {
            ConnState.IDLE -> getString(R.string.st_idle)
            ConnState.SCANNING -> getString(R.string.st_scanning)
            ConnState.CONNECTING -> getString(R.string.st_connecting)
            ConnState.CONNECTED -> getString(R.string.st_connected)
            ConnState.RECONNECTING -> getString(R.string.st_reconnecting)
        }
        binding.hrText.text = s.bpm?.toString() ?: "--"
        // 主界面是跟主题走的表面,必须用 colorOnThemed:热身区用本界面主题下的颜色(深色主题白、浅色主题深灰),
        // 其余区用本区颜色。用自己的 Context 取色,颜色永远和这张卡片的主题一致,不依赖服务什么时候重推。
        // (换成 colorOnDarkSurface 会在浅色主题下变成白字叠在浅色卡片上,看不见。)
        binding.hrText.setTextColor(HrZones.colorOnThemed(s.zone, ContextCompat.getColor(this, R.color.zone_warmup)))
        val f: (Int) -> String = { v -> if (s.hasData) v.toString() else "--" }
        binding.statsText.text = getString(R.string.stats_line, f(s.avg), f(s.maxV), f(s.minV))
        val name = s.deviceName ?: getString(R.string.device_none)
        binding.deviceText.text =
            if (s.battery != null) getString(R.string.device_line_battery, name, s.battery)
            else getString(R.string.device_line, name)
    }

    // ---------- 启动链:浮窗权限 → 运行时权限 → 蓝牙 → 服务 ----------

    private fun ensureOverlayPermission() {
        if (Settings.canDrawOverlays(this)) askRuntimePermissions()
        else overlayPermLauncher.launch(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
        )
    }

    private fun askRuntimePermissions() {
        val need = buildList {
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                add(Manifest.permission.POST_NOTIFICATIONS)
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED)
                add(Manifest.permission.BLUETOOTH_SCAN)
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (need.isEmpty()) askEnableBluetooth()
        else runtimePermLauncher.launch(need.toTypedArray())
    }

    private fun askEnableBluetooth() {
        if (isBluetoothEnabled()) HrService.start(this)
        else btEnableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
    }

    private fun isBluetoothEnabled(): Boolean =
        (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.isEnabled == true

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
