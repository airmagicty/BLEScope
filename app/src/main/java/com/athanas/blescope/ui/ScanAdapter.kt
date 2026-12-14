package com.athanas.blescope.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.athanas.blescope.R
import com.athanas.blescope.ble.Distance
import com.athanas.blescope.ble.Knowledge
import com.athanas.blescope.settings.Prefs
import com.athanas.blescope.databinding.ItemDeviceBinding
import java.util.Locale

class ScanAdapter(
    private val onClick: (DeviceUi) -> Unit
) : RecyclerView.Adapter<ScanAdapter.VH>() {

    private val items = ArrayList<DeviceUi>()

    class VH(val binding: ItemDeviceBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemDeviceBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val device = items[position]
        val b = holder.binding
        b.deviceName.text = device.label
        b.deviceIcon.setImageResource(iconFor(device))
        b.deviceAddress.text = device.address
        b.deviceSummary.text = device.summary
        b.deviceRssi.text = String.format(Locale.US, "%d dBm", device.rssi)
        b.deviceRssi.setTextColor(rssiColor(b.root.context, device.rssi))
        b.deviceSeen.text = if (device.distance > 0.0) {
            Distance.label(device.distance)
        } else {
            seenText(b.root.context, device.lastSeen)
        }
        b.root.setOnClickListener { onClick(device) }
    }

    fun submitAll(devices: Collection<DeviceUi>) {
        items.clear()
        items.addAll(devices.sortedByDescending { it.rssi })
        notifyDataSetChanged()
    }

    fun refresh(device: DeviceUi, visible: Boolean) {
        val index = items.indexOfFirst { it.address == device.address }
        when {
            visible && index >= 0 -> notifyItemChanged(index)
            visible -> {
                val place = items.indexOfFirst { it.rssi < device.rssi }
                val at = if (place < 0) items.size else place
                items.add(at, device)
                notifyItemInserted(at)
            }
            index >= 0 -> {
                items.removeAt(index)
                notifyItemRemoved(index)
            }
        }
    }

    fun clear() {
        items.clear()
        notifyDataSetChanged()
    }

    private fun seenText(context: Context, lastSeen: Long): String {
        val delta = (System.currentTimeMillis() - lastSeen) / 1000
        return when {
            delta < 2 -> context.getString(R.string.ui_now)
            delta < 60 -> context.getString(R.string.ui_age_seconds, delta)
            else -> context.getString(R.string.ui_age_minutes, delta / 60)
        }
    }

    private fun rssiColor(context: Context, rssi: Int): Int = when {
        rssi >= -65 -> ContextCompat.getColor(context, R.color.rssi_strong)
        rssi >= -80 -> ContextCompat.getColor(context, R.color.rssi_medium)
        else -> ContextCompat.getColor(context, R.color.rssi_weak)
    }

    private fun iconFor(device: DeviceUi): Int {
        val cyber = Prefs.theme == 3
        if (device.isApple) return R.drawable.ic_apple
        if (device.isWindows) return R.drawable.ic_windows
        return when (device.kind) {
            Knowledge.DeviceKind.HEADPHONES ->
                if (cyber) R.drawable.tex_ic_headphones else R.drawable.ic_headphones
            Knowledge.DeviceKind.SPEAKER ->
                if (cyber) R.drawable.tex_ic_speaker else R.drawable.ic_speaker
            Knowledge.DeviceKind.HID ->
                if (cyber) R.drawable.tex_ic_hid else R.drawable.ic_hid
            Knowledge.DeviceKind.WATCH ->
                if (cyber) R.drawable.tex_ic_watch else R.drawable.ic_watch
            Knowledge.DeviceKind.TRACKER ->
                if (cyber) R.drawable.tex_ic_tracker else R.drawable.ic_tracker
            Knowledge.DeviceKind.COMPUTER -> R.drawable.ic_computer
            Knowledge.DeviceKind.PHONE -> R.drawable.ic_phone
            else -> if (cyber) R.drawable.tex_ic_device else R.drawable.ic_device
        }
    }
}
