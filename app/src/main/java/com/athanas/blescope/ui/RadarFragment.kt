package com.athanas.blescope.ui

import android.Manifest
import android.bluetooth.le.ScanResult
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.athanas.blescope.R
import com.athanas.blescope.ble.BleScanner
import com.athanas.blescope.ble.Distance
import com.athanas.blescope.databinding.FragmentRadarBinding
import com.athanas.blescope.log.EventLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import java.util.ArrayDeque

class RadarFragment : Fragment(R.layout.fragment_radar) {

    private var _binding: FragmentRadarBinding? = null
    private val binding get() = _binding!!

    private val adapter = RadarAdapter()
    private val scanner by lazy { BleScanner(requireContext()) }
    private val known = LinkedHashMap<String, DeviceUi>()
    private val newArrivals = ArrayDeque<Long>()
    private var scanJob: Job? = null
    private var scanning = false
    private var lastSpamLogAt = 0L

    private val permissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) startScan() else toast("Нужны разрешения Bluetooth")
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentRadarBinding.bind(view)
        binding.radarList.layoutManager = LinearLayoutManager(requireContext())
        binding.radarList.adapter = adapter
        binding.radarView.showLabels = false

        binding.radarStart.setOnClickListener { requestStart() }
        binding.radarStop.setOnClickListener { stopScan() }
        binding.radarMap.setOnClickListener {
            startActivity(Intent(requireContext(), RadarMapActivity::class.java))
        }

        requestStart()
    }

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun requestStart() {
        if (scanner.adapter?.isEnabled != true) {
            binding.radarStatus.text = "Bluetooth выключен"
            return
        }
        val missing = requiredPermissions().filter {
            ContextCompat.checkSelfPermission(requireContext(), it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) startScan() else permissions.launch(missing.toTypedArray())
    }

    private fun startScan() {
        if (scanJob?.isActive == true) return
        scanning = true
        setScanningUi(true)
        binding.radarView.startSweep()
        EventLog.info("RADAR", "старт сканирования радара")
        scanJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                scanner.scan()
                    .catch { error -> binding.radarStatus.text = error.message ?: "Ошибка сканирования" }
                    .collect { result -> onResult(result) }
            } finally {
                scanning = false
                _binding?.let {
                    setScanningUi(false)
                    it.radarView.stopSweep()
                }
            }
        }
    }

    private fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        scanning = false
        EventLog.info("RADAR", "радар остановлен, устройств: ${known.size}")
        if (_binding != null) {
            setScanningUi(false)
            binding.radarView.stopSweep()
        }
    }

    private fun setScanningUi(active: Boolean) {
        binding.radarStart.isEnabled = !active
        binding.radarStop.isEnabled = active
        if (!active) binding.radarStatus.text = "Остановлено · устройств: ${known.size}"
    }

    private fun onResult(result: ScanResult) {
        val address = result.device.address
        val existing = known[address]
        val fresh = DeviceUi.from(result)
        val target = existing ?: fresh
        if (existing == null) {
            known[address] = fresh
            newArrivals.addLast(System.currentTimeMillis())
        } else {
            existing.mergeFrom(fresh)
        }
        val instant = Distance.meters(target.rssi)
        target.distance = if (target.distance <= 0.0) instant else target.distance * 0.7 + instant * 0.3
        target.trend = instant - target.distance
        updateUi()
    }

    private fun updateUi() {
        val list = known.values.sortedBy { it.distance }
        adapter.submit(list)
        binding.radarView.submit(
            list.map {
                RadarView.Blip(it.address, it.displayName, it.distance, it.trend)
            }
        )
        binding.radarStatus.text = "Устройств: ${list.size} · дальность оценена по RSSI"
        detectSpam()
    }

    private fun detectSpam() {
        val now = System.currentTimeMillis()
        while (newArrivals.isNotEmpty() && now - newArrivals.first() > 60_000) {
            newArrivals.removeFirst()
        }
        binding.radarAlert.text = if (newArrivals.size >= 20) {
            "⚠ За минуту появилось ${newArrivals.size} новых адресов — похоже на BLE-спам/ротацию."
        } else {
            ""
        }
        if (newArrivals.size >= 20 && now - lastSpamLogAt > 60_000) {
            lastSpamLogAt = now
            EventLog.warn(
                "RADAR",
                "возможен BLE-спам: ${newArrivals.size} новых адресов за минуту"
            )
        }
    }

    private fun toast(text: String) {
        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        stopScan()
        _binding = null
        super.onDestroyView()
    }
}
