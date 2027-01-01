package com.mobiinfer.demo.market

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.mobiinfer.demo.R

enum class MarketRowAction { DOWNLOAD, BUILTIN_DOWNLOAD, CANCEL, INSTALLED, RETRY, DETAIL_ONLY }

data class MarketRow(
    val entry: MarketEntry,
    val fit: MarketFitResult,
    val action: MarketRowAction,
    val actionLabel: String,
    val installed: Boolean = false,
    val progress: Float = 0f,
    val progressText: String? = null,
    val reasonText: String = "",
    val typeLabel: String = "",
) {
    val contentKey: String
        get() = listOf(
            entry.id, fit.level, action, installed, reasonText, typeLabel,
            progressText != null, (progress * 100).toInt(),
        ).joinToString("|")
}

class MarketAdapter(
    private val onAction: (MarketRow) -> Unit,
    private val onDetail: (MarketRow) -> Unit,
) : ListAdapter<MarketRow, MarketAdapter.ViewHolder>(DIFF) {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.tv_market_title)
        val fitBadge: TextView = view.findViewById(R.id.tv_market_fit_badge)
        val meta: TextView = view.findViewById(R.id.tv_market_meta)
        val reason: TextView = view.findViewById(R.id.tv_market_reason)
        val backend: TextView = view.findViewById(R.id.tv_market_backend)
        val source: TextView = view.findViewById(R.id.tv_market_source)
        val detailButton: MaterialButton = view.findViewById(R.id.btn_market_detail)
        val actionButton: MaterialButton = view.findViewById(R.id.btn_market_action)
        val progressContainer: LinearLayout = view.findViewById(R.id.container_market_progress)
        val progressBar: LinearProgressIndicator = view.findViewById(R.id.progress_market)
        val progressText: TextView = view.findViewById(R.id.tv_market_progress)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_market_model, parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val row = getItem(position)
        val context = holder.itemView.context
        val entry = row.entry
        holder.title.text = entry.title
        holder.meta.text = listOf(
            row.typeLabel,
            entry.architecture,
            MarketFormatting.params(entry.paramsBillion),
            entry.quant.ifBlank { "—" },
            MarketFormatting.bytes(entry.totalBytes),
        ).joinToString(" · ")

        holder.fitBadge.text = MarketTextFormatter.fitLabel(context, row.fit.level)
        val (fitBg, fitText) = when (row.fit.level) {
            MarketFitLevel.PERFECT -> R.color.settings_ready_badge_bg to R.color.settings_ready_badge_text
            MarketFitLevel.RUNNABLE -> R.color.settings_backend_badge_bg to R.color.settings_backend_badge_text
            MarketFitLevel.CPU_ONLY -> R.color.monitor_badge_warn_bg to R.color.monitor_badge_warn_text
            MarketFitLevel.NOT_RECOMMENDED -> R.color.monitor_badge_err_bg to R.color.monitor_badge_err_text
        }
        tintBadge(holder.fitBadge, fitBg, fitText)

        holder.reason.text = row.reasonText
        holder.backend.text = row.fit.backend?.badge ?: "—"
        tintBadge(holder.backend, R.color.settings_backend_badge_bg, R.color.settings_backend_badge_text)
        holder.source.text = entry.source.hfRepo
            ?: entry.source.msRepo
            ?: entry.builtinModelId
            ?: "—"

        holder.detailButton.setOnClickListener { onDetail(row) }
        if (row.action == MarketRowAction.DETAIL_ONLY) {
            holder.actionButton.visibility = View.GONE
        } else {
            holder.actionButton.visibility = View.VISIBLE
            holder.actionButton.text = row.actionLabel
            holder.actionButton.isEnabled = true
            holder.actionButton.setOnClickListener { onAction(row) }
        }

        if (row.progressText != null) {
            holder.progressContainer.visibility = View.VISIBLE
            holder.progressBar.setProgressCompat((row.progress * 100f).toInt().coerceIn(0, 100), true)
            holder.progressText.text = row.progressText
        } else {
            holder.progressContainer.visibility = View.GONE
        }
    }

    private fun tintBadge(view: TextView, bgRes: Int, textRes: Int) {
        val context = view.context
        ViewCompat.setBackgroundTintList(
            view,
            ColorStateList.valueOf(ContextCompat.getColor(context, bgRes)),
        )
        view.setTextColor(ContextCompat.getColor(context, textRes))
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<MarketRow>() {
            override fun areItemsTheSame(oldItem: MarketRow, newItem: MarketRow): Boolean =
                oldItem.entry.id == newItem.entry.id

            override fun areContentsTheSame(oldItem: MarketRow, newItem: MarketRow): Boolean =
                oldItem.contentKey == newItem.contentKey
        }
    }
}
