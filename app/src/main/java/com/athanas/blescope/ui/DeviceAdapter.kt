package com.athanas.blescope.ui

import android.bluetooth.BluetoothGattCharacteristic
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.athanas.blescope.ble.BleUuids
import com.athanas.blescope.ble.Hex
import com.athanas.blescope.ble.Knowledge
import com.athanas.blescope.databinding.ItemAdvLineBinding
import com.athanas.blescope.databinding.ItemCharBinding
import com.athanas.blescope.databinding.ItemFindingBinding
import com.athanas.blescope.databinding.ItemSectionBinding
import com.athanas.blescope.databinding.ItemServiceBinding
import java.util.Locale
import androidx.core.content.ContextCompat
import com.athanas.blescope.R
import com.athanas.blescope.ble.VulnScanner

class DeviceAdapter(
    private val onCharacteristic: (BluetoothGattCharacteristic) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    var rows: List<DeviceRow> = emptyList()
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is DeviceRow.Section -> TYPE_SECTION
        is DeviceRow.Adv -> TYPE_ADV
        is DeviceRow.Service -> TYPE_SERVICE
        is DeviceRow.Characteristic -> TYPE_CHAR
        is DeviceRow.Finding -> TYPE_FINDING
    }

    override fun getItemCount(): Int = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_SECTION -> SectionVH(ItemSectionBinding.inflate(inflater, parent, false))
            TYPE_ADV -> AdvVH(ItemAdvLineBinding.inflate(inflater, parent, false))
            TYPE_SERVICE -> ServiceVH(ItemServiceBinding.inflate(inflater, parent, false))
            TYPE_FINDING -> FindingVH(ItemFindingBinding.inflate(inflater, parent, false))
            else -> CharVH(ItemCharBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is DeviceRow.Section -> (holder as SectionVH).binding.sectionTitle.text = row.title
            is DeviceRow.Adv -> (holder as AdvVH).bind(row)
            is DeviceRow.Service -> (holder as ServiceVH).bind(row)
            is DeviceRow.Characteristic -> (holder as CharVH).bind(row)
            is DeviceRow.Finding -> (holder as FindingVH).bind(row)
        }
    }

    inner class SectionVH(val binding: ItemSectionBinding) : RecyclerView.ViewHolder(binding.root)

    inner class AdvVH(val binding: ItemAdvLineBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: DeviceRow.Adv) {
            val entry = row.entry
            binding.advName.text = String.format(
                Locale.US, "%s (0x%02X)", entry.name, entry.type
            )
            binding.advDecoded.text = entry.decoded.ifBlank { "—" }
            binding.advHex.text = Hex.format(entry.value)
        }
    }

    inner class ServiceVH(val binding: ItemServiceBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: DeviceRow.Service) {
            val service = row.service
            val name = Knowledge.serviceName(service.uuid)
            binding.serviceUuid.text = if (name != null) {
                "$name (${BleUuids.short(service.uuid)})"
            } else {
                BleUuids.short(service.uuid)
            }
            val type = if (service.type == android.bluetooth.BluetoothGattService.SERVICE_TYPE_PRIMARY)
                "primary" else "secondary"
            binding.serviceType.text = binding.root.context.getString(R.string.ui_characteristics, type, service.characteristics.size)
        }
    }

    inner class CharVH(val binding: ItemCharBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: DeviceRow.Characteristic) {
            val ch = row.ch
            binding.charUuid.text = Knowledge.characteristicLabel(ch.uuid)
            val props = properties(ch)
            binding.charProps.text = if (row.subscribed) binding.root.context.getString(R.string.ui_subscription_label, props) else props
            binding.root.setOnClickListener { onCharacteristic(ch) }
        }
    }

    inner class FindingVH(val binding: ItemFindingBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: DeviceRow.Finding) {
            binding.findingSeverity.text = row.severity.name
            binding.findingSeverity.setTextColor(severityColor(binding.root.context, row.severity))
            binding.findingTitle.text = row.title
            binding.findingDetail.text = row.detail
        }
    }

    private fun properties(ch: BluetoothGattCharacteristic): String {
        val p = ch.properties
        val result = ArrayList<String>(6)
        if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) result += "READ"
        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) result += "WRITE"
        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) result += "WRITE_NR"
        if (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) result += "NOTIFY"
        if (p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) result += "INDICATE"
        if (p and BluetoothGattCharacteristic.PROPERTY_SIGNED_WRITE != 0) result += "SIGNED"
        if (result.isEmpty()) result += "—"
        return result.joinToString(" | ")
    }

    companion object {
        private const val TYPE_SECTION = 0
        private const val TYPE_ADV = 1
        private const val TYPE_SERVICE = 2
        private const val TYPE_CHAR = 3
        private const val TYPE_FINDING = 4
    }

    private fun severityColor(context: android.content.Context, severity: VulnScanner.Severity): Int {
        val color = when (severity) {
            VulnScanner.Severity.CRITICAL -> R.color.sev_critical
            VulnScanner.Severity.HIGH -> R.color.sev_high
            VulnScanner.Severity.MEDIUM -> R.color.sev_medium
            VulnScanner.Severity.LOW -> R.color.sev_low
            VulnScanner.Severity.INFO -> R.color.sev_info
        }
        return ContextCompat.getColor(context, color)
    }
}
