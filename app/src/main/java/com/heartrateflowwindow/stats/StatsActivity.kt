package com.heartrateflowwindow.stats

import android.app.DatePickerDialog
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.heartrateflowwindow.ConnState
import com.heartrateflowwindow.HrRepository
import com.heartrateflowwindow.R
import com.heartrateflowwindow.databinding.ActivityStatsBinding
import com.heartrateflowwindow.history.DayGroup
import com.heartrateflowwindow.history.HistoryBus
import com.heartrateflowwindow.history.HrHistoryStore
import com.heartrateflowwindow.history.HrRangeAnalyzer
import com.heartrateflowwindow.util.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 心率统计页:选一个阈值(超过多少 bpm),按天列出"哪些日子做了、做了几次、每次的平均/峰值心率"。
 *
 * 口径:
 * - 命中区间:相邻 30 秒窗口连续超阈值;中间断一格就断开
 * - 活动事件:两个命中区间间隔 ≤ 合并间隔(默认 3 分钟)算同一次(爬楼中途喘口气不会被算成两次)
 * - 时间范围:只显示与范围有交集的事件,且**整段保留**(时长算整段)
 */
class StatsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityStatsBinding
    private lateinit var prefs: Prefs
    private lateinit var store: HrHistoryStore
    private val adapter = StatsAdapter()

    private var threshold = 125
    private var mergeGapMinutes = 3
    private var rangePreset = "7d"
    private var customStart: LocalDate? = null
    private var customEnd: LocalDate? = null
    private var queryJob: Job? = null

    private val zone: ZoneId get() = ZoneId.systemDefault()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityStatsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = Prefs(this)
        store = HrHistoryStore.get(this)
        threshold = prefs.lastThreshold
        mergeGapMinutes = prefs.mergeGapMinutes
        rangePreset = prefs.rangePreset

        binding.btnBack.setOnClickListener { finish() }
        binding.btnClearHistory.setOnClickListener { showClearDialog() }
        binding.btnStartDate.setOnClickListener { showCustomRangeDialog() }
        binding.btnEndDate.setOnClickListener { showCustomEndDialog() }

        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter

        setupQuickChips()
        setupRangeChips()
        setupGapChips()

        binding.thresholdEdit.setText(threshold.toString())
        binding.thresholdEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val v = s?.toString()?.toIntOrNull() ?: return
                val clamped = v.coerceIn(Prefs.MIN_BPM, Prefs.MAX_BPM)
                if (clamped != v) return // 越界时等用户改完再算,不在输入过程中打断
                if (clamped == threshold) return
                threshold = clamped
                prefs.lastThreshold = clamped
                reload()
            }
        })

        // 新数据进来 → 实时刷新(正在累积的那次活动会不断延长)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                HistoryBus.revision.collect { reload() }
            }
        }
        // 心率计是否连接
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                HrRepository.state.collect { s ->
                    binding.offlineHint.visibility =
                        if (s.connection == ConnState.CONNECTED) View.GONE else View.VISIBLE
                }
            }
        }

        reload()
    }

    // ---------- 筛选控件 ----------

    private fun setupQuickChips() {
        val values = intArrayOf(100, 120, 125, 140, 160)
        for (v in values) {
            val chip = Chip(this).apply {
                text = v.toString()
                isCheckable = false
                setOnClickListener {
                    binding.thresholdEdit.setText(v.toString())
                    binding.thresholdEdit.setSelection(binding.thresholdEdit.text?.length ?: 0)
                }
            }
            binding.quickChips.addView(chip)
        }
    }

    private fun setupRangeChips() {
        val presets = listOf(
            "today" to getString(R.string.range_today),
            "3d" to getString(R.string.range_3d),
            "7d" to getString(R.string.range_7d),
            "30d" to getString(R.string.range_30d),
            "all" to getString(R.string.range_all),
            "custom" to getString(R.string.range_custom),
        )
        for ((tag, label) in presets) {
            addFilterChip(binding.rangeChips, label, tag, rangePreset == tag) {
                rangePreset = tag
                prefs.rangePreset = tag
                binding.customRangeBox.visibility = if (tag == "custom") View.VISIBLE else View.GONE
                reload()
            }
        }
        binding.customRangeBox.visibility = if (rangePreset == "custom") View.VISIBLE else View.GONE
    }

    private fun setupGapChips() {
        val presets = listOf("1", "2", "3", "5", "custom")
        // 上次用的是自定义值(如 7 分钟)时,选中“自定义”,别把值改掉
        val current = if (mergeGapMinutes in listOf(1, 2, 3, 5)) mergeGapMinutes.toString() else "custom"
        for (tag in presets) {
            val label = if (tag == "custom") getString(R.string.gap_custom) else "$tag ${getString(R.string.unit_minute)}"
            addFilterChip(binding.gapChips, label, tag, tag == current) {
                if (tag == "custom") {
                    binding.gapCustomLayout.visibility = View.VISIBLE
                    binding.gapCustomEdit.setText(mergeGapMinutes.toString())
                } else {
                    binding.gapCustomLayout.visibility = View.GONE
                    setMergeGap(tag.toInt())
                }
            }
        }
        binding.gapCustomLayout.visibility = if (current == "custom") View.VISIBLE else View.GONE
        binding.gapCustomEdit.setText(mergeGapMinutes.toString())
        binding.gapCustomEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val v = s?.toString()?.toIntOrNull() ?: return
                if (v !in 1..30) return
                setMergeGap(v)
            }
        })
    }

    private fun addFilterChip(
        group: ChipGroup,
        label: String,
        tagValue: String,
        checked: Boolean,
        onPick: (String) -> Unit,
    ) {
        val chip = Chip(this).apply {
            text = label
            tag = tagValue
            isCheckable = true
            isChecked = checked
        }
        chip.setOnCheckedChangeListener { _, isChecked -> if (isChecked) onPick(tagValue) }
        group.addView(chip)
    }

    private fun setMergeGap(minutes: Int) {
        if (minutes == mergeGapMinutes) return
        mergeGapMinutes = minutes
        prefs.mergeGapMinutes = minutes
        reload()
    }

    // ---------- 查询 ----------

    private fun startOfDay(d: LocalDate): Long = d.atStartOfDay(zone).toInstant().toEpochMilli()

    private fun resolveRange(): Pair<Long, Long> {
        val now = System.currentTimeMillis()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return when (rangePreset) {
            "today" -> startOfDay(today) to now
            "3d" -> startOfDay(today.minusDays(2)) to now
            "7d" -> startOfDay(today.minusDays(6)) to now
            "30d" -> startOfDay(today.minusDays(29)) to now
            "all" -> 0L to now
            else -> {
                val s = customStart ?: today
                val e = customEnd ?: today
                val lo = minOf(s, e)
                val hi = maxOf(s, e)
                startOfDay(lo) to (startOfDay(hi.plusDays(1)) - 1)
            }
        }
    }

    private fun reload() {
        val (from, to) = resolveRange()
        val t = threshold
        val gapMs = mergeGapMinutes * 60_000L
        queryJob?.cancel()
        queryJob = lifecycleScope.launch {
            val groups = withContext(Dispatchers.IO) {
                val events = HrRangeAnalyzer.filterByRange(
                    // 多往前取一天:范围边界上的活动可能从更早开始,别把开头切掉
                    HrRangeAnalyzer.buildEvents(store.samplesIn(from - LOOKBACK_MS, to), t, gapMs),
                    from, to
                )
                HrRangeAnalyzer.groupByDay(events)
            }
            render(groups)
        }
    }

    private fun render(groups: List<DayGroup>) {
        val items = mutableListOf<StatsItem>()
        var totalEvents = 0
        var totalDuration = 0L
        for (g in groups) {
            items.add(StatsItem.DayHeader(StatsFormat.dayLabel(g.date), daySummary(g)))
            for (e in g.events) {
                items.add(StatsItem.EventRow(e))
                totalEvents++
                totalDuration += e.durationMs
            }
        }
        adapter.submit(items)
        binding.emptyText.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        binding.emptyText.text = getString(R.string.stats_empty, threshold)
        binding.summaryText.text = getString(
            R.string.stats_summary,
            rangeLabel(),
            threshold,
            totalEvents,
            StatsFormat.duration(totalDuration)
        )
    }

    private fun daySummary(g: DayGroup): String = getString(
        R.string.stats_day_summary,
        g.events.size,
        StatsFormat.duration(g.totalDurationMs),
        g.avgBpm,
        g.maxBpm
    )

    private fun rangeLabel(): String = getString(
        when (rangePreset) {
            "today" -> R.string.range_today
            "3d" -> R.string.range_3d
            "7d" -> R.string.range_7d
            "30d" -> R.string.range_30d
            "all" -> R.string.range_all
            else -> R.string.range_custom
        }
    )

    // ---------- 自定义日期 ----------

    private fun pickDate(initial: LocalDate, onPicked: (LocalDate) -> Unit) {
        DatePickerDialog(
            this,
            { _, y, m, d -> onPicked(LocalDate.of(y, m + 1, d)) },
            initial.year, initial.monthValue - 1, initial.dayOfMonth
        ).show()
    }

    private fun showCustomRangeDialog() {
        val today = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(zone).toLocalDate()
        pickDate(customStart ?: today) { d ->
            customStart = d
            binding.btnStartDate.text = "${d.monthValue}月${d.dayOfMonth}日"
            reload()
        }
    }

    private fun showCustomEndDialog() {
        val today = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(zone).toLocalDate()
        pickDate(customEnd ?: today) { d ->
            customEnd = d
            binding.btnEndDate.text = "${d.monthValue}月${d.dayOfMonth}日"
            reload()
        }
    }

    // ---------- 清空历史 ----------

    private fun showClearDialog() {
        val options = arrayOf(
            getString(R.string.clear_all),
            getString(R.string.clear_before_days, 30),
            getString(R.string.clear_before_days, 90),
            getString(R.string.clear_before_custom)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.btn_clear_history)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> confirmClear { store.deleteAll() }
                    1 -> confirmClear { store.deleteBefore(System.currentTimeMillis() - 30L * 86_400_000L) }
                    2 -> confirmClear { store.deleteBefore(System.currentTimeMillis() - 90L * 86_400_000L) }
                    else -> pickDate(
                        Instant.ofEpochMilli(System.currentTimeMillis()).atZone(zone).toLocalDate()
                    ) { d -> confirmClear { store.deleteBefore(startOfDay(d)) } }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmClear(action: () -> Int) {
        AlertDialog.Builder(this)
            .setTitle(R.string.btn_clear_history)
            .setMessage(R.string.clear_confirm)
            .setPositiveButton(R.string.clear_do) { _, _ ->
                val n = action()
                HistoryBus.notifyChanged()
                reload()
                android.widget.Toast.makeText(this, getString(R.string.clear_done, n), android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private companion object {
        /** 往前多取一天的采样:活动可能从范围边界之前就开始 */
        const val LOOKBACK_MS = 86_400_000L
    }
}
