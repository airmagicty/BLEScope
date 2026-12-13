package com.athanas.blescope.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.athanas.blescope.databinding.ItemLogBinding
import com.athanas.blescope.log.LogEntry

class LogAdapter : RecyclerView.Adapter<LogAdapter.VH>() {

    private val items = ArrayList<LogEntry>()

    class VH(val binding: ItemLogBinding) : RecyclerView.ViewHolder(binding.root)

    fun submit(entries: List<LogEntry>) {
        items.clear()
        items.addAll(entries)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemLogBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.binding.logLine.text = items[position].render()
    }
}
