package com.athanas.blescope.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.athanas.blescope.ble.Distance
import com.athanas.blescope.databinding.ItemRadarBinding
import java.util.Locale

class RadarAdapter : RecyclerView.Adapter<RadarAdapter.VH>() {

    private val items = ArrayList<DeviceUi>()

    class VH(val binding: ItemRadarBinding) : RecyclerView.ViewHolder(binding.root)

    fun submit(devices: List<DeviceUi>) {
        items.clear()
        items.addAll(devices)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemRadarBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val device = items[position]
        val b = holder.binding
        b.radarName.text = device.displayName
        b.radarAddress.text = device.address
        b.radarDistance.text = Distance.label(device.distance)
        val arrow = when {
            device.trend < -0.4 -> " ↓ ближе"
            device.trend > 0.4 -> " ↑ дальше"
            else -> ""
        }
        b.radarRssi.text = String.format(
            Locale.US, "%d dBm · %s%s", device.rssi, Distance.zone(device.distance), arrow
        )
    }
}
