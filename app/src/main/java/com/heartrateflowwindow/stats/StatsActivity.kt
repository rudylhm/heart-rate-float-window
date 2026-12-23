package com.heartrateflowwindow.stats

import android.app.DatePickerDialog
import android.database.sqlite.SQLiteException
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.widget.Toast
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
import kotlinx.coroutines.ensureActive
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
 *
 * 筛选条件(阈值 / 时间范围 / 合并间隔)全部记在 Prefs 里,下次进来还是上次的设置。
 */
class StatsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityStatsBinding
    private lateinit var prefs: Prefs
    private lateinit var store: HrHistoryStore
    private val adapter = StatsAdapter()

    private var threshold = Prefs.DEFAULT_THRESHOLD
    private var mergeGapMinutes = Prefs.DEFAULT_MERGE_GAP_MINUTES
    private var rangePreset = RANGE_7D
    private var customStart: LocalDate? = null
    private var customEnd: LocalDate? = null
    private var queryJob: Job? = null

    private val zone: ZoneId get() = ZoneId.systemDefault()

    /** 把输入框里的值应用为阈值(在输完、停顿之后才执行) */
    private val applyThreshold = Runnable {
        val v = binding.thresholdEdit.text?.toString()?.toIntOrNull() ?: return@Runnable
        if (v in Prefs.MIN_BPM..Prefs.MAX_BPM && v != threshold) {
            threshold = v
            prefs.lastThreshold = v
            reload()
        }
    }

    /** 把输入框里的值应用为自定义合并间隔(在输完、停顿之后才执行) */
    private val applyGap = Runnable {
        val v = binding.gapCustomEdit.text?.toString()?.toIntOrNull() ?: return@Runnable
        if (v !in 1..Prefs.MAX_MERGE_GAP_MINUTES) return@Runnable
        prefs.customGapMinutes = v
        setMergeGap(v)
    }

    /**
     * 输入停顿一小会儿后才生效:输到一半的数字(125 的“1”“12”,或者最终越界的“300”中间的“30”)
     * 不会被当成阈值拿去查询。
     */
    private fun debounce(action: Runnable) {
        binding.root.removeCallbacks(action)
        binding.root.postDelayed(action, INPUT_SETTLE_MS)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityStatsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = Prefs(this)
        store = HrHistoryStore.get(this)
        threshold = prefs.lastThreshold
        mergeGapMinutes = prefs.mergeGapMinutes
        rangePreset = prefs.rangePreset.takeIf { it in RANGE_PRESETS } ?: RANGE_7D
        customStart = prefs.customStartDay.takeIf { it >= 0 }?.let(LocalDate::ofEpochDay)
        customEnd = prefs.customEndDay.takeIf { it >= 0 }?.let(LocalDate::ofEpochDay)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnClearHistory.setOnClickListener { showClearDialog() }
        binding.btnStartDate.setOnClickListener { pickDate(customStart ?: today(), ::setCustomStart) }
        binding.btnEndDate.setOnClickListener { pickDate(customEnd ?: today(), ::setCustomEnd) }

        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter

        setupThresholdInput()
        setupRangeChips()
        setupGapChips()

        // 进入页面(首次发射)和每次有新数据(每 30 秒一条)都会触发查询 → 列表实时刷新
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                HistoryBus.revision.collect { reload() }
            }
        }
        // 心率计没连上时提示一句(历史照常可看)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                HrRepository.state.collect { s ->
                    binding.offlineHint.visibility =
                        if (s.connection == ConnState.CONNECTED) View.GONE else View.VISIBLE
                }
            }
        }
    }

    // ---------- 筛选条件:阈值 ----------

    private fun setupThresholdInput() {
        // 快捷值;当前生效的那个保持高亮
        for (v in QUICK_THRESHOLDS) {
            val chip = Chip(this).apply {
                text = v.toString()
                tag = v
                isCheckable = true
            }
            chip.setOnCheckedChangeListener { _, isChecked ->
                if (isChecked) binding.thresholdEdit.setText(v.toString())
            }
            binding.quickChips.addView(chip)
        }

        binding.thresholdEdit.setText(threshold.toString())
        binding.thresholdEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                debounce(applyThreshold)
                syncThresholdChips()
            }
        })
        // 离开输入框时立刻生效;框里是空的或越界的,还原成实际生效的阈值
        onFocusLost(binding.thresholdEdit) {
            binding.root.removeCallbacks(applyThreshold)
            applyThreshold.run()
            if (binding.thresholdEdit.text?.toString()?.toIntOrNull() != threshold) {
                binding.thresholdEdit.setText(threshold.toString())
            }
        }
        syncThresholdChips()
    }

    private fun syncThresholdChips() {
        for (i in 0 until binding.quickChips.childCount) {
            val chip = binding.quickChips.getChildAt(i) as? Chip ?: continue
            chip.isChecked = (chip.tag == threshold)
        }
    }

    // ---------- 筛选条件:时间范围 ----------

    private fun setupRangeChips() {
        val presets = listOf(
            RANGE_TODAY to R.string.range_today,
            RANGE_3D to R.string.range_3d,
            RANGE_7D to R.string.range_7d,
            RANGE_30D to R.string.range_30d,
            RANGE_ALL to R.string.range_all,
            RANGE_CUSTOM to R.string.range_custom,
        )
        for ((tag, labelRes) in presets) {
            addFilterChip(binding.rangeChips, getString(labelRes), tag, tag == rangePreset, ::onRangePicked)
        }
        binding.customRangeBox.visibility = if (rangePreset == RANGE_CUSTOM) View.VISIBLE else View.GONE
        refreshCustomRangeButtons()
    }

    private fun onRangePicked(tag: String) {
        if (tag == RANGE_CUSTOM && (customStart == null || customEnd == null)) {
            // 还没选过日期:先落到今天,免得“自定义”名不副实
            customStart = customStart ?: today()
            customEnd = customEnd ?: today()
            saveCustomRange()
        }
        rangePreset = tag
        prefs.rangePreset = tag
        binding.customRangeBox.visibility = if (tag == RANGE_CUSTOM) View.VISIBLE else View.GONE
        reload()
    }

    private fun setCustomStart(d: LocalDate) {
        customStart = d
        saveCustomRange()
        reload()
    }

    private fun setCustomEnd(d: LocalDate) {
        customEnd = d
        saveCustomRange()
        reload()
    }

    private fun saveCustomRange() {
        prefs.customStartDay = customStart?.toEpochDay() ?: -1L
        prefs.customEndDay = customEnd?.toEpochDay() ?: -1L
        refreshCustomRangeButtons()
    }

    private fun refreshCustomRangeButtons() {
        binding.btnStartDate.text = customStart?.let(::shortDate) ?: getString(R.string.stats_start_date)
        binding.btnEndDate.text = customEnd?.let(::shortDate) ?: getString(R.string.stats_end_date)
    }

    private fun shortDate(d: LocalDate) = "${d.monthValue}月${d.dayOfMonth}日"

    // ---------- 筛选条件:合并间隔 ----------

    private fun setupGapChips() {
        for (minutes in GAP_PRESETS) {
            addFilterChip(
                binding.gapChips, getString(R.string.gap_minutes, minutes),
                minutes.toString(), minutes == mergeGapMinutes,
            ) { setMergeGap(minutes) }
        }
        val isCustom = mergeGapMinutes !in GAP_PRESETS
        addFilterChip(binding.gapChips, getString(R.string.gap_custom), TAG_CUSTOM, isCustom) {
            // 自定义值单独保存:切到预设再切回来,不会丢。
            // 第一次用“自定义”时沿用当前值,等用户自己改
            val custom = prefs.customGapMinutes.takeIf { it > 0 } ?: mergeGapMinutes
            binding.gapCustomLayout.visibility = View.VISIBLE
            binding.gapCustomEdit.setText(custom.toString())
            setMergeGap(custom)
        }
        binding.gapCustomLayout.visibility = if (isCustom) View.VISIBLE else View.GONE
        binding.gapCustomEdit.setText(mergeGapMinutes.toString())
        binding.gapCustomEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = debounce(applyGap)
        })
        onFocusLost(binding.gapCustomEdit) {
            binding.root.removeCallbacks(applyGap)
            applyGap.run()
            if (binding.gapCustomEdit.text?.toString()?.toIntOrNull() !in 1..Prefs.MAX_MERGE_GAP_MINUTES) {
                binding.gapCustomEdit.setText(mergeGapMinutes.toString())
            }
        }
    }

    private fun setMergeGap(minutes: Int) {
        if (minutes == mergeGapMinutes) return
        mergeGapMinutes = minutes
        prefs.mergeGapMinutes = minutes
        reload()
    }

    // ---------- 共用 ----------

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

    /** 监听“失去焦点”,并保留控件原有的焦点监听(TextInputLayout 自己也依赖它) */
    private fun onFocusLost(view: View, action: () -> Unit) {
        val existing = view.onFocusChangeListener
        view.onFocusChangeListener = View.OnFocusChangeListener { v, hasFocus ->
            existing?.onFocusChange(v, hasFocus)
            if (!hasFocus) action()
        }
    }

    private fun today(): LocalDate = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(zone).toLocalDate()

    private fun startOfDay(d: LocalDate): Long = d.atStartOfDay(zone).toInstant().toEpochMilli()

    private fun resolveRange(): Pair<Long, Long> {
        val now = System.currentTimeMillis()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return when (rangePreset) {
            RANGE_TODAY -> startOfDay(today) to now
            RANGE_3D -> startOfDay(today.minusDays(2)) to now
            RANGE_7D -> startOfDay(today.minusDays(6)) to now
            RANGE_30D -> startOfDay(today.minusDays(29)) to now
            RANGE_ALL -> 0L to now
            else -> {
                val lo = minOf(customStart ?: today, customEnd ?: today)
                val hi = maxOf(customStart ?: today, customEnd ?: today)
                startOfDay(lo) to (startOfDay(hi.plusDays(1)) - 1)
            }
        }
    }

    // ---------- 查询 ----------

    private fun reload() {
        val (from, to) = resolveRange()
        val t = threshold
        val gapMs = mergeGapMinutes * 60_000L
        // 上一次还没跑完的查询作废(它跑到一半就会停,也不会再刷新界面)
        queryJob?.cancel()
        queryJob = lifecycleScope.launch {
            val groups = try {
                withContext(Dispatchers.IO) {
                    val ctx = kotlin.coroutines.coroutineContext
                    val events = store.withSamples(
                        // 范围两侧都多取一天:贴着边界的活动可能从更早开始、或延续到更晚。
                        // 不多取的话会被切成半段(口径要求“整段保留”)
                        from - EDGE_PAD_MS, to + EDGE_PAD_MS, t,
                    ) { samples ->
                        // 只读 bpm >= 阈值的采样;每读一条查一次是否已被取消
                        HrRangeAnalyzer.buildEvents(samples.map { ctx.ensureActive(); it }, t, gapMs)
                    }
                    HrRangeAnalyzer.filterByRange(events, from, to)
                }.let { HrRangeAnalyzer.groupByDay(it) }
            } catch (e: SQLiteException) {
                Log.w(TAG, "读取历史失败", e)
                render(emptyList(), failed = true)
                return@launch
            }
            render(groups, failed = false)
        }
    }

    private fun render(groups: List<DayGroup>, failed: Boolean) {
        val items = mutableListOf<StatsItem>()
        var totalDuration = 0L
        for (g in groups) {
            items.add(StatsItem.DayHeader(g.date, StatsFormat.dayLabel(g.date, today()), daySummary(g)))
            for (e in g.events) {
                items.add(StatsItem.EventRow(e))
                totalDuration += e.durationMs
            }
        }
        adapter.submit(items)
        binding.emptyText.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        binding.emptyText.text =
            if (failed) getString(R.string.stats_error) else getString(R.string.stats_empty, threshold)
        binding.summaryText.text =
            if (failed) "" else getString(
                R.string.stats_summary, rangeLabel(), threshold, groups.sumOf { it.events.size }, StatsFormat.duration(totalDuration)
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
            RANGE_TODAY -> R.string.range_today
            RANGE_3D -> R.string.range_3d
            RANGE_7D -> R.string.range_7d
            RANGE_30D -> R.string.range_30d
            RANGE_ALL -> R.string.range_all
            else -> R.string.range_custom
        }
    )

    // ---------- 日期选择 ----------

    /**
     * 弹日期选择器。[onPicked] 在选择器**关闭之后**才执行 —— 紧接着还要弹确认框的话,
     * 在回调里直接弹会被还没消失的选择器挡住。
     */
    private fun pickDate(initial: LocalDate, onPicked: (LocalDate) -> Unit) {
        var picked: LocalDate? = null
        DatePickerDialog(
            this,
            { _, y, m, d -> picked = LocalDate.of(y, m + 1, d) },
            initial.year, initial.monthValue - 1, initial.dayOfMonth
        ).apply {
            setOnDismissListener { picked?.let(onPicked) }
        }.show()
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
                val now = System.currentTimeMillis()
                when (which) {
                    0 -> confirmClear { store.deleteAll() }
                    1 -> confirmClear { store.deleteBefore(now - 30L * DAY_MS) }
                    2 -> confirmClear { store.deleteBefore(now - 90L * DAY_MS) }
                    else -> pickDate(today()) { d -> confirmClear { store.deleteBefore(startOfDay(d)) } }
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
                lifecycleScope.launch {
                    // 删除走 IO 线程:历史多的时候在主线程删库会卡死界面
                    val n = withContext(Dispatchers.IO) {
                        try {
                            action()
                        } catch (e: SQLiteException) {
                            Log.w(TAG, "清空历史失败", e)
                            -1
                        }
                    }
                    val msg = if (n >= 0) getString(R.string.clear_done, n) else getString(R.string.clear_failed)
                    Toast.makeText(this@StatsActivity, msg, Toast.LENGTH_SHORT).show()
                    HistoryBus.notifyChanged() // 列表随之刷新
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private companion object {
        const val TAG = "StatsActivity"
        const val TAG_CUSTOM = "custom"

        val QUICK_THRESHOLDS = listOf(100, 120, 125, 140, 160)
        val GAP_PRESETS = listOf(1, 2, 3, 5)

        const val RANGE_TODAY = "today"
        const val RANGE_3D = "3d"
        const val RANGE_7D = "7d"
        const val RANGE_30D = "30d"
        const val RANGE_ALL = "all"
        const val RANGE_CUSTOM = "custom"
        val RANGE_PRESETS = setOf(RANGE_TODAY, RANGE_3D, RANGE_7D, RANGE_30D, RANGE_ALL, RANGE_CUSTOM)

        const val DAY_MS = 86_400_000L

        /** 输入停顿多久才算输完了 */
        const val INPUT_SETTLE_MS = 400L

        /** 查询时范围两侧各多取的时间 */
        const val EDGE_PAD_MS = DAY_MS
    }
}
