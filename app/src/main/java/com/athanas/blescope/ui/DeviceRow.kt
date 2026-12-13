package com.athanas.blescope.ui

import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import com.athanas.blescope.ble.AdParser
import com.athanas.blescope.ble.VulnScanner

sealed class DeviceRow {
    data class Section(val title: String) : DeviceRow()
    data class Adv(val entry: AdParser.Entry) : DeviceRow()
    data class Service(val service: BluetoothGattService) : DeviceRow()
    data class Characteristic(
        val ch: BluetoothGattCharacteristic,
        val subscribed: Boolean
    ) : DeviceRow()

    data class Finding(
        val severity: VulnScanner.Severity,
        val title: String,
        val detail: String
    ) : DeviceRow()
}
