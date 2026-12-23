package com.heartrateflowwindow.stats

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.heartrateflowwindow.R
import com.heartrateflowwindow.databinding.ItemDayHeaderBinding
import com.heartrateflowwindow.databinding.ItemEventBinding
import com.heartrateflowwindow.databinding.ItemSegmentBinding
import com.heartrateflowwindow.history.HrEvent
import java.time.LocalDate

/** 统计页列表条目:某一天的分组头 / 一次活动 */
sealed interface StatsItem {
    data class DayHeader(val date: LocalDate, val title: String, val summary: String) : StatsItem
    data class EventRow(val event: HrEvent) : StatsItem
}

/**
 * 统计页列表:按天分组,组内每行一次活动(可展开看内部被中断的命中区间)。
 *
 * 用 ListAdapter 做增量刷新:每 30 秒来一条新数据时列表会重排,
 * 整表刷新会让正在滚动的位置跳动。
 */
class StatsAdapter : ListAdapter<StatsItem, RecyclerView.ViewHolder>(DIFF) {

    /** 展开着的活动(以开始时刻为键,刷新后保持展开) */
    private val expanded = mutableSetOf<Long>()

    /** 提交新列表;[onCommitted] 在列表真正换好之后执行(可能是异步的) */
    fun submit(items: List<StatsItem>, onCommitted: () -> Unit = {}) = submitList(items) { onCommitted() }

    override fun getItemViewType(position: Int): Int =
        if (getItem(position) is StatsItem.DayHeader) TYPE_HEADER else TYPE_EVENT

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderHolder(ItemDayHeaderBinding.inflate(inflater, parent, false))
        } else {
            EventHolder(ItemEventBinding.inflate(inflater, parent, false)) { position -> toggleExpanded(position) }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        // 展开/收起不带动画:原地重绑即可
        onBindViewHolder(holder, position)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is StatsItem.DayHeader -> (holder as HeaderHolder).bind(item)
            is StatsItem.EventRow -> (holder as EventHolder).bind(item, item.event.startMs in expanded)
        }
    }

    private fun toggleExpanded(position: Int) {
        val item = getItem(position) as? StatsItem.EventRow ?: return
        val key = item.event.startMs
        if (!expanded.remove(key)) expanded.add(key)
        notifyItemChanged(position, PAYLOAD_EXPAND)
    }

    class HeaderHolder(private val b: ItemDayHeaderBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(item: StatsItem.DayHeader) {
            b.dayText.text = item.title
            b.daySummaryText.text = item.summary
        }
    }

    class EventHolder(
        private val b: ItemEventBinding,
        private val onToggle: (Int) -> Unit,
    ) : RecyclerView.ViewHolder(b.root) {

        fun bind(item: StatsItem.EventRow, isExpanded: Boolean) {
            val e = item.event
            val ctx = b.root.context
            b.eventRangeText.text = StatsFormat.range(e.startMs, e.endMs)
            b.eventMetaText.text =
                ctx.getString(R.string.stats_event_meta, StatsFormat.duration(e.durationMs), e.avgBpm, e.maxBpm)

            // 只有一段时没什么可展开的
            val canExpand = e.segments.size > 1
            b.eventExpandText.visibility = if (canExpand) View.VISIBLE else View.GONE
            b.eventExpandText.text =
                ctx.getString(if (isExpanded) R.string.stats_expand_hide else R.string.stats_expand_show)

            b.eventDetailBox.removeAllViews()
            if (canExpand && isExpanded) {
                for (s in e.segments) {
                    val row = ItemSegmentBinding.inflate(LayoutInflater.from(ctx), b.eventDetailBox, false)
                    row.segmentText.text = ctx.getString(R.string.stats_segment_line, StatsFormat.range(s.startMs, s.endMs), s.avgBpm)
                    b.eventDetailBox.addView(row.root)
                }
            }
            b.eventDetailBox.visibility = if (canExpand && isExpanded) View.VISIBLE else View.GONE

            b.root.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onToggle(pos)
            }
            // setOnClickListener 会把整行设成可点;只有一段的没什么可展开,不要留着点了没反应的涟漪
            b.root.isClickable = canExpand
        }
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_EVENT = 1
        val PAYLOAD_EXPAND = Any()

        val DIFF = object : DiffUtil.ItemCallback<StatsItem>() {
            override fun areItemsTheSame(a: StatsItem, b: StatsItem): Boolean = when {
                a is StatsItem.DayHeader && b is StatsItem.DayHeader -> a.date == b.date
                a is StatsItem.EventRow && b is StatsItem.EventRow -> a.event.startMs == b.event.startMs
                else -> false
            }

            override fun areContentsTheSame(a: StatsItem, b: StatsItem): Boolean = a == b
        }
    }
}
