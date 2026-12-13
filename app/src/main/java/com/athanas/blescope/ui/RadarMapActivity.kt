package com.athanas.blescope.ui

import android.Manifest
import android.bluetooth.le.ScanResult
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.athanas.blescope.ble.BleScanner
import com.athanas.blescope.ble.Distance
import com.athanas.blescope.databinding.ActivityRadarMapBinding
import com.athanas.blescope.log.EventLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

class RadarMapActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRadarMapBinding
    private val scanner by lazy { BleScanner(applicationContext) }
    private val known = LinkedHashMap<String, DeviceUi>()
    private var scanJob: Job? = null

    private val permissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) startScan() else toast("Нужны разрешения Bluetooth")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRadarMapBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.mapView.showLabels = true

        binding.mapStart.setOnClickListener { requestStart() }
        binding.mapStop.setOnClickListener { stopScan() }
    }

    private fun requestStart() {
        if (scanner.adapter?.isEnabled != true) {
            binding.mapStatus.text = "Bluetooth выключен"
            return
        }
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) startScan() else permissions.launch(missing.toTypedArray())
    }

    private fun startScan() {
        if (scanJob?.isActive == true) return
        binding.mapStart.isEnabled = false
        binding.mapStop.isEnabled = true
        binding.mapView.startSweep()
        binding.mapStatus.text = "Сканирование…"
        EventLog.info("RADAR", "открыта карта сигналов, сканирование")
        scanJob = lifecycleScope.launch {
            try {
                scanner.scan()
                    .catch { binding.mapStatus.text = it.message ?: "Ошибка" }
                    .collect { onResult(it) }
            } finally {
                binding.mapView.stopSweep()
                binding.mapStart.isEnabled = true
                binding.mapStop.isEnabled = false
            }
        }
    }

    private fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        binding.mapView.stopSweep()
        binding.mapStart.isEnabled = true
        binding.mapStop.isEnabled = false
        binding.mapStatus.text = "Остановлено · устройств: ${known.size}"
        EventLog.info("RADAR", "карта сигналов остановлена, устройств: ${known.size}")
    }

    private fun onResult(result: ScanResult) {
        val address = result.device.address
        val existing = known[address]
        val fresh = DeviceUi.from(result)
        val target = existing ?: fresh
        if (existing == null) {
            known[address] = fresh
        } else {
            existing.mergeFrom(fresh)
        }
        val instant = Distance.meters(target.rssi)
        target.distance = if (target.distance <= 0.0) instant else target.distance * 0.7 + instant * 0.3
        target.trend = instant - target.distance

        val list = known.values.sortedBy { it.distance }
        binding.mapView.submit(
            list.map { RadarView.Blip(it.address, it.displayName, it.distance, it.trend) }
        )
        binding.mapStatus.text = "Устройств: ${list.size} · ближайшее: " +
            (list.firstOrNull()?.let { Distance.label(it.distance) } ?: "—")
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        scanJob?.cancel()
        super.onDestroy()
    }
}
