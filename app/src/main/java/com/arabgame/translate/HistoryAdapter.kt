package com.arabgame.translate

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HistoryAdapter : RecyclerView.Adapter<HistoryAdapter.VH>() {

    private var items: List<HistoryEntry> = emptyList()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    fun submit(list: List<HistoryEntry>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_history, parent, false)
        return VH(view)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val entry = items[position]
        holder.meta.text = "${entry.sourceLang.uppercase()} → ${entry.targetLang.uppercase()}  •  ${entry.engine}"
        holder.time.text = if (entry.timestampMs > 0L) timeFormat.format(Date(entry.timestampMs)) else ""
        holder.source.text = entry.sourceText
        holder.translated.text = entry.translatedText
        val isRtl = TranslatorSettings.isRtlLanguage(entry.targetLang) || TextDetector.isMostlyArabic(entry.translatedText)
        holder.translated.textDirection = if (isRtl) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_LTR
    }

    override fun getItemCount(): Int = items.size

    class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val meta: TextView = itemView.findViewById(R.id.tvHistoryMeta)
        val time: TextView = itemView.findViewById(R.id.tvHistoryTime)
        val source: TextView = itemView.findViewById(R.id.tvHistorySource)
        val translated: TextView = itemView.findViewById(R.id.tvHistoryTranslated)
    }
}
