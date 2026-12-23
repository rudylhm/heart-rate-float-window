package com.heartrateflowwindow.stats

import android.app.DatePickerDialog
import android.content.Context
import android.database.sqlite.SQLiteException
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.SimpleItemAnimator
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
 * 筛选区默认收起、只占一行(把屏幕让给列表),点标题行展开。
 */
class StatsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityStatsBinding
    private lateinit var prefs: Prefs
    private lateinit var store: HrHistoryStore
    private val adapter = StatsAdapter()

    private var threshold = Prefs.DEFAULT_THRESHOLD
    private var mergeGapMinutes = Prefs.DEFAULT_MERGE_GAP_MINUTES
    private var rangePreset = Prefs.DEFAULT_RANGE_PRESET
    private var customStart: LocalDate? = null
    private var customEnd: LocalDate? = null
    private var filterExpanded = false
    private var queryJob: Job? = null

    /** 合并间隔选的是哪一档:预设值本身("1"/"2"/"3"/"5"),或 "custom" */
    private var gapTag = TAG_CUSTOM

    /** 筛选条件变了之后,下一次列表刷新完要回到最顶部(最新记录在最上面)。由最新一次提交的回调兑现 */
    private var scrollToTopOnNextRender = false

    /** 最近一次交给列表的条目,用来判断“这次提交是不是最新的” */
    private var lastSubmitted: List<StatsItem>? = null

    private val zone: ZoneId get() = ZoneId.systemDefault()

    /**
     * 输入停顿一小会儿后,把输入框里的值应用为阈值。
     * 输到一半的数字(125 的“1”“12”)不会被拿去查询;越界的值不生效,直接在输入框下面提示。
     * 固有权衡:如果停顿得够久,越界值前面那一截合法数字(300 中间的 30)会被当成一次有效的输入生效 ——
     * 之后框里会报错,按「完成」或点别处时还原成这个值。
     */
    private val applyThreshold = Runnable {
        val v = binding.thresholdEdit.text?.toString()?.toIntOrNull() ?: return@Runnable // 空:编辑中
        if (v !in Prefs.MIN_BPM..Prefs.MAX_BPM) {
            binding.thresholdLayout.error =
                getString(R.string.stats_threshold_range_error, Prefs.MIN_BPM, Prefs.MAX_BPM)
            return@Runnable
        }
        binding.thresholdLayout.error = null
        setThreshold(v)
    }

    /** 输入停顿后,把输入框里的值应用为自定义合并间隔(规则同阈值) */
    private val applyGap = Runnable {
        val v = binding.gapCustomEdit.text?.toString()?.toIntOrNull() ?: return@Runnable
        if (v !in 1..Prefs.MAX_MERGE_GAP_MINUTES) {
            binding.gapCustomLayout.error = getString(R.string.stats_gap_range_error, Prefs.MAX_MERGE_GAP_MINUTES)
            return@Runnable
        }
        binding.gapCustomLayout.error = null
        prefs.customGapMinutes = v
        setMergeGap(v)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityStatsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = Prefs(this)
        store = HrHistoryStore.get(this)
        threshold = prefs.lastThreshold
        mergeGapMinutes = prefs.mergeGapMinutes
        gapTag = prefs.mergeGapTag.takeIf { it == TAG_CUSTOM || it in GAP_PRESET_TAGS }
            ?: if (mergeGapMinutes in GAP_PRESETS) mergeGapMinutes.toString() else TAG_CUSTOM
        rangePreset = prefs.rangePreset.takeIf { it in RANGE_PRESETS } ?: RANGE_7D
        customStart = prefs.customStartDay.takeIf { it >= 0 }?.let(LocalDate::ofEpochDay)
        customEnd = prefs.customEndDay.takeIf { it >= 0 }?.let(LocalDate::ofEpochDay)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnClearHistory.setOnClickListener { showClearDialog() }
        binding.btnStartDate.setOnClickListener { pickDate(customStart ?: today(), ::setCustomStart) }
        binding.btnEndDate.setOnClickListener { pickDate(customEnd ?: today(), ::setCustomEnd) }
        binding.filterHeader.setOnClickListener { setFilterExpanded(!filterExpanded) }

        // 实时刷新时正在累积的那一行会不停变长,整行淡入淡出会闪,关掉变更动画
        (binding.list.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter

        setupThresholdInput()
        setupRangeChips()
        setupGapChips()
        setFilterExpanded(false)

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

    // ---------- 筛选区:展开 / 收起 ----------

    private fun setFilterExpanded(expanded: Boolean) {
        if (!expanded) {
            // 收起前先把输到一半的值结算掉(空的/越界的会还原成生效值),键盘也随之收起
            hideKeyboard()
            binding.thresholdEdit.clearFocus()
            binding.gapCustomEdit.clearFocus()
        }
        filterExpanded = expanded
        binding.filterBody.visibility = if (expanded) View.VISIBLE else View.GONE
        binding.filterHeaderArrow.text = getString(if (expanded) R.string.arrow_collapse else R.string.arrow_expand)
        renderFilterHeader()
    }

    /** 标题行直接显示当前的筛选条件,收着也知道列表是按什么算的 */
    private fun renderFilterHeader() {
        binding.filterHeaderText.text =
            getString(R.string.stats_filter_summary, threshold, rangeLabel(), mergeGapMinutes)
    }

    /** 收起键盘(光标移开并不会自动收起) */
    private fun hideKeyboard(view: View = binding.root.findFocus() ?: binding.root) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(view.windowToken, 0)
    }

    /** 输入框的「完成」:有的输入法发 IME_ACTION_DONE,有的回车键发 IME_NULL,两种都当成输完了 */
    private val onInputDone = TextView.OnEditorActionListener { v, actionId, _ ->
        if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_NULL) {
            hideKeyboard(v)
            v.clearFocus()
            true
        } else {
            false
        }
    }

    // ---------- 筛选条件:阈值 ----------

    private fun setupThresholdInput() {
        // 快捷值;当前生效的那个保持选中
        for (v in QUICK_THRESHOLDS) {
            val chip = Chip(this).apply {
                text = v.toString()
                tag = v
                isCheckable = true
            }
            chip.setOnCheckedChangeListener { _, isChecked ->
                if (isChecked) {
                    // 先让阈值生效,再去改输入框 —— 输入框的监听会按“已生效的阈值”回写快捷值的选中状态
                    binding.root.removeCallbacks(applyThreshold)
                    binding.thresholdLayout.error = null
                    setThreshold(v)
                    // 框里已经是这个值就别重写:手输到一半正好等于某个快捷值时会走到这里,
                    // 重写会把光标弹回开头,下一个退格键就没反应了
                    if (binding.thresholdEdit.text?.toString()?.toIntOrNull() != v) {
                        binding.thresholdEdit.setText(v.toString())
                    }
                } else if (v == threshold && binding.quickChips.checkedChipIds.isEmpty()) {
                    chip.isChecked = true // 点的是当前生效的那个:不让它被点灭
                }
            }
            binding.quickChips.addView(chip)
        }

        binding.thresholdEdit.setText(threshold.toString())
        binding.thresholdEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                binding.thresholdLayout.error = null
                debounce(applyThreshold)
            }
        })
        // 键盘上的“完成”= 输完了:让输入框失去焦点去结算
        binding.thresholdEdit.setOnEditorActionListener(onInputDone)
        // 失去焦点时立刻结算;框里是空的或越界的,还原成实际生效的阈值
        onFocusLost(binding.thresholdEdit) { settleThresholdInput() }
        syncThresholdChips()
    }

    private fun settleThresholdInput() {
        binding.root.removeCallbacks(applyThreshold)
        applyThreshold.run()
        val shown = binding.thresholdEdit.text?.toString()?.toIntOrNull()
        if (shown == null || shown !in Prefs.MIN_BPM..Prefs.MAX_BPM) {
            binding.thresholdEdit.setText(threshold.toString())
        }
    }

    /** 阈值立即生效,并同步快捷值的选中状态和筛选标题 */
    private fun setThreshold(v: Int) {
        if (v != threshold) {
            threshold = v
            prefs.lastThreshold = v
            reload(scrollToTop = true)
        }
        syncThresholdChips() // 先更新阈值再同步:这两处读到的才是新值
        renderFilterHeader()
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
            addFilterChip(binding.rangeChips, getString(labelRes), tag, tag == rangePreset) { onRangePicked(tag) }
        }
        // 上次停在“自定义”时,日期按钮要跟着显示出来
        binding.customRangeBox.visibility = if (rangePreset == RANGE_CUSTOM) View.VISIBLE else View.GONE
        refreshCustomRangeButtons()
    }

    private fun onRangePicked(tag: String) {
        val custom = tag == RANGE_CUSTOM
        binding.customRangeBox.visibility = if (custom) View.VISIBLE else View.GONE
        if (tag == rangePreset) return
        rangePreset = tag
        prefs.rangePreset = tag
        if (custom && (customStart == null || customEnd == null)) {
            // 还没选过日期:先落到今天,免得“自定义”名不副实
            customStart = customStart ?: today()
            customEnd = customEnd ?: today()
            saveCustomRange()
        }
        renderFilterHeader()
        reload(scrollToTop = true)
    }

    private fun setCustomStart(d: LocalDate) {
        customStart = d
        saveCustomRange()
        reload(scrollToTop = true)
    }

    private fun setCustomEnd(d: LocalDate) {
        customEnd = d
        saveCustomRange()
        reload(scrollToTop = true)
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
    // 三处状态要始终一致:哪一档 chip 被选中(gapTag)、分钟数(mergeGapMinutes)、自定义输入框显示与否。
    // 选“自定义”但还没改数时,分钟数可能正好等于某个预设值,所以“选的哪一档”要单独记。

    private fun setupGapChips() {
        for (minutes in GAP_PRESETS) {
            addFilterChip(
                binding.gapChips, getString(R.string.gap_minutes, minutes),
                minutes.toString(), minutes.toString() == gapTag,
            ) { onGapPresetPicked(minutes) }
        }
        addFilterChip(binding.gapChips, getString(R.string.gap_custom), TAG_CUSTOM, gapTag == TAG_CUSTOM) {
            onCustomGapPicked()
        }
        binding.gapCustomLayout.visibility = if (gapTag == TAG_CUSTOM) View.VISIBLE else View.GONE
        binding.gapCustomEdit.setText(mergeGapMinutes.toString())
        binding.gapCustomEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                binding.gapCustomLayout.error = null
                debounce(applyGap)
            }
        })
        binding.gapCustomEdit.setOnEditorActionListener(onInputDone)
        onFocusLost(binding.gapCustomEdit) { settleGapInput() }
        syncGapChips()
    }

    private fun onGapPresetPicked(minutes: Int) {
        // 先记下“选的是这一档”,再去动输入框:输入框失焦时会把输到一半的值应用掉,
        // 那一步会按 gapTag 回写 chip 的选中状态 —— 此时必须已经是这一档,否则会把“自定义”又选回去
        gapTag = minutes.toString()
        prefs.mergeGapTag = gapTag
        binding.gapCustomLayout.visibility = View.GONE
        // 结算输入框里输到一半的值(空的/越界的会还原),再取消还没执行的延迟应用
        binding.gapCustomEdit.clearFocus()
        binding.root.removeCallbacks(applyGap)
        setMergeGap(minutes)
    }

    private fun onCustomGapPicked() {
        gapTag = TAG_CUSTOM
        prefs.mergeGapTag = gapTag
        binding.gapCustomLayout.visibility = View.VISIBLE
        binding.gapCustomEdit.setText(mergeGapMinutes.toString())
        // 之前存过自定义值就切回那个值;没存过就先沿用当前值,等用户自己改
        prefs.customGapMinutes.takeIf { it > 0 }?.let { custom ->
            binding.gapCustomEdit.setText(custom.toString())
            setMergeGap(custom)
        }
    }

    private fun settleGapInput() {
        binding.root.removeCallbacks(applyGap)
        applyGap.run()
        val shown = binding.gapCustomEdit.text?.toString()?.toIntOrNull()
        if (shown == null || shown !in 1..Prefs.MAX_MERGE_GAP_MINUTES) {
            binding.gapCustomEdit.setText(mergeGapMinutes.toString())
        }
    }

    /** 合并间隔立即生效;选中的那一档(gapTag)不受影响 */
    private fun setMergeGap(minutes: Int) {
        if (minutes != mergeGapMinutes) {
            mergeGapMinutes = minutes
            prefs.mergeGapMinutes = minutes
            reload(scrollToTop = true)
        }
        syncGapChips()
        renderFilterHeader()
    }

    /** 选中 gapTag 对应的那一档 */
    private fun syncGapChips() {
        for (i in 0 until binding.gapChips.childCount) {
            val chip = binding.gapChips.getChildAt(i) as? Chip ?: continue
            chip.isChecked = (chip.tag == gapTag)
        }
    }

    // ---------- 共用 ----------

    /** 输入停顿后才生效 */
    private fun debounce(action: Runnable) {
        binding.root.removeCallbacks(action)
        binding.root.postDelayed(action, INPUT_SETTLE_MS)
    }

    private fun addFilterChip(
        group: ChipGroup,
        label: String,
        tagValue: String,
        checked: Boolean,
        onPick: () -> Unit,
    ) {
        val chip = Chip(this).apply {
            text = label
            tag = tagValue
            isCheckable = true
            isChecked = checked
        }
        chip.setOnCheckedChangeListener { _, isChecked -> if (isChecked) onPick() }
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

    /** 所选时间范围 [from, to](闭区间,epoch 毫秒) */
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

    // ---------- 查询 ----------

    /**
     * 重新查询。[scrollToTop] = 这是筛选条件变了(而不是来了新数据):列表换好后要回到最顶部。
     * 不回顶的话,列表会停在原来的位置,新放进来的最新记录被藏在屏幕上方。
     */
    private fun reload(scrollToTop: Boolean = false) {
        if (scrollToTop) scrollToTopOnNextRender = true
        val (from, to) = resolveRange()
        val t = threshold
        val gapMs = mergeGapMinutes * 60_000L
        // 上一次还没跑完的查询作废(它跑到一半就会停,也不会再刷新界面)
        queryJob?.cancel()
        queryJob = lifecycleScope.launch {
            val groups = try {
                withContext(Dispatchers.IO) {
                    val ctx = kotlin.coroutines.coroutineContext
                    // 读出所有超过阈值的采样来还原完整的活动,再按时间范围挑与范围有交集的那些
                    // (不按时间截取采样:贴着范围边界的活动可能从很早以前就开始,截取会把它切成半截)
                    val events = store.withHits(t) { samples ->
                        // 每读一条查一次是否已被取消
                        HrRangeAnalyzer.buildEvents(samples.map { ctx.ensureActive(); it }, t, gapMs)
                    }
                    HrRangeAnalyzer.groupByDay(HrRangeAnalyzer.filterByRange(events, from, to))
                }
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
        // 回顶请求由“最新一次提交”在真正换好列表后兑现。不能在这里就把请求清掉:
        // 被后一次提交取代的那些提交,回调根本不会被调用(AsyncListDiffer 按代次丢弃),
        // 清早了请求就丢了。
        lastSubmitted = items
        adapter.submit(items) {
            if (scrollToTopOnNextRender && lastSubmitted === items) {
                scrollToTopOnNextRender = false
                binding.list.stopScroll() // 列表可能还在惯性滑动,不停掉的话下一帧又滑走了
                (binding.list.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0)
            }
        }
        binding.emptyText.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        binding.emptyText.text =
            if (failed) getString(R.string.stats_error) else getString(R.string.stats_empty, threshold)
        binding.summaryText.text =
            if (failed) "" else getString(R.string.stats_summary, groups.sumOf { it.events.size }, StatsFormat.duration(totalDuration))
    }

    private fun daySummary(g: DayGroup): String = getString(
        R.string.stats_day_summary,
        g.events.size,
        StatsFormat.duration(g.totalDurationMs),
        g.avgBpm,
        g.maxBpm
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
        if (isFinishing || isDestroyed) return
        val options = arrayOf(
            getString(R.string.clear_all),
            getString(R.string.clear_before_days, 30),
            getString(R.string.clear_before_days, 90),
            getString(R.string.clear_before_custom)
        )
        val now = System.currentTimeMillis()
        AlertDialog.Builder(this)
            .setTitle(R.string.btn_clear_history)
            .setItems(options) { _, which ->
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
        if (isFinishing || isDestroyed) return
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
        val GAP_PRESET_TAGS = GAP_PRESETS.map { it.toString() }.toSet()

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
    }
}
