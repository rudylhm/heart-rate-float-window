package com.heartrateflowwindow.stats

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.heartrateflowwindow.databinding.ItemDayHeaderBinding
import com.heartrateflowwindow.databinding.ItemEventBinding
import com.heartrateflowwindow.history.HrEvent

/** 统计页列表条目:日期分组头 / 一次活动 */
sealed interface StatsItem {
    data class DayHeader(val title: String, val summary: String) : StatsItem
    data class EventRow(val event: HrEvent) : StatsItem
}

/**
 * 统计页列表:按天分组,组内每行一次活动(可展开看内部被中断的命中区间)。
 */
class StatsAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val items = mutableListOf<StatsItem>()
    private val expanded = mutableSetOf<Long>()

    fun submit(newItems: List<StatsItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int =
        if (items[position] is StatsItem.DayHeader) TYPE_HEADER else TYPE_EVENT

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderHolder(ItemDayHeaderBinding.inflate(inflater, parent, false))
        } else {
            EventHolder(ItemEventBinding.inflate(inflater, parent, false), this)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is StatsItem.DayHeader -> (holder as HeaderHolder).bind(item)
            is StatsItem.EventRow -> (holder as EventHolder).bind(item, expanded.contains(item.event.startMs))
        }
    }

    fun toggleExpanded(event: HrEvent) {
        val key = event.startMs
        if (!expanded.add(key)) expanded.remove(key)
        notifyDataSetChanged()
    }

    class HeaderHolder(private val b: ItemDayHeaderBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(item: StatsItem.DayHeader) {
            b.dayText.text = item.title
            b.daySummaryText.text = item.summary
        }
    }

    class EventHolder(
        private val b: ItemEventBinding,
        private val adapter: StatsAdapter,
    ) : RecyclerView.ViewHolder(b.root) {

        fun bind(item: StatsItem.EventRow, expanded: Boolean) {
            val e = item.event
            b.eventRangeText.text = StatsFormat.range(e.startMs, e.endMs)
            b.eventMetaText.text = "${StatsFormat.duration(e.durationMs)} · 平均 ${e.avgBpm} · 峰值 ${e.maxBpm}"

            // 只有一段时没什么可展开的
            val canExpand = e.segments.size > 1
            b.eventExpandText.visibility = if (canExpand) android.view.View.VISIBLE else android.view.View.GONE
            b.eventExpandText.text = if (expanded) "收起明细 ▾" else "展开明细 ▸"

            b.eventDetailBox.removeAllViews()
            if (canExpand && expanded) {
                for (s in e.segments) {
                    val tv = TextView(b.root.context).apply {
                        text = "${StatsFormat.range(s.startMs, s.endMs)} · 平均 ${s.avgBpm}"
                        textSize = 12f
                        alpha = 0.8f
                        setPadding(0, 2, 0, 2)
                    }
                    b.eventDetailBox.addView(tv)
                }
            }
            b.eventDetailBox.visibility =
                if (canExpand && expanded) android.view.View.VISIBLE else android.view.View.GONE

            b.root.setOnClickListener {
                if (canExpand) adapter.toggleExpanded(e)
            }
        }
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_EVENT = 1
    }
}
