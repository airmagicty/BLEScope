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
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.athanas.blescope.R
import com.athanas.blescope.ble.AttackClassifier
import com.athanas.blescope.ble.BleScanner
import com.athanas.blescope.ble.Distance
import com.athanas.blescope.ble.Hex
import com.athanas.blescope.databinding.FragmentRadarBinding
import com.athanas.blescope.log.EventLog
import com.athanas.blescope.settings.AppControl
import com.athanas.blescope.settings.Prefs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import java.util.ArrayDeque
import java.util.Locale

class RadarFragment : Fragment(R.layout.fragment_radar) {

    private var _binding: FragmentRadarBinding? = null
    private val binding get() = _binding!!

    private val adapter = RadarAdapter()
    private val scanner by lazy { BleScanner(requireContext()) }
    private val known = LinkedHashMap<String, DeviceUi>()
    private val newArrivals = ArrayDeque<Long>()
    private val classifier = AttackClassifier()
    private var scanJob: Job? = null
    private var scanning = false
    private var lastSpamLogAt = 0L
    private var calibratingAddress: String? = null
    private var calibrationEndsAt = 0L
    private val calibrationSamples = ArrayList<Int>()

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
        binding.radarNamed.isChecked = Prefs.namedOnlyDefault
        binding.radarRange.text = "30 м"

        binding.radarView.onRangeChanged = { range ->
            binding.radarRange.text = String.format(Locale.US, "%.0f м", range)
        }
        binding.radarStart.setOnClickListener { requestStart() }
        binding.radarStop.setOnClickListener { stopScan() }
        binding.radarMap.setOnClickListener {
            startActivity(Intent(requireContext(), RadarMapActivity::class.java))
        }
        binding.radarCalibrate.setOnClickListener { startCalibration() }
        binding.radarFilter.doOnTextChanged { _, _, _, _ -> updateUi() }
        binding.radarNamed.setOnCheckedChangeListener { _, _ -> updateUi() }

        AppControl.register("radar") { stopScan() }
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
        known.clear()
        newArrivals.clear()
        classifier.reset()
        adapter.submit(emptyList())
        binding.radarView.submit(emptyList())
        binding.radarAlert.text = ""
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
        val instant = Distance.meters(target.rssi, Prefs.txPower)
        target.distance = if (target.distance <= 0.0) instant else target.distance * 0.7 + instant * 0.3
        target.trend = instant - target.distance

        handleCalibration(address, target.rssi, System.currentTimeMillis())
        classifier.onObservation(address, signature(target), System.currentTimeMillis())
            .forEach { alert ->
                binding.radarAlert.text = "⚠ ${alert.type}: ${alert.detail}"
                EventLog.warn("DETECT", "${alert.type}: ${alert.detail}")
            }
        updateUi()
    }

    private fun signature(device: DeviceUi): String {
        val mfg = device.entries.firstOrNull { it.type == 0xFF }?.let { Hex.compact(it.value) }.orEmpty()
        val uuids = device.entries.filter { it.type in 0x02..0x07 }
            .joinToString(",") { Hex.compact(it.value) }
        val serviceData = device.entries.firstOrNull { it.type == 0x16 }
            ?.let { Hex.compact(it.value) }.orEmpty()
        val joined = "$mfg|$uuids|$serviceData"
        return if (joined == "||") "none" else joined
    }

    private fun updateUi() {
        val visible = known.values.filter { matches(it) }.sortedBy { it.distance }
        adapter.submit(visible)
        binding.radarView.submit(
            visible.map { RadarView.Blip(it.address, it.displayName, it.distance, it.trend) }
        )
        binding.radarStatus.text = "Показано: ${visible.size} из ${known.size} · дальность по RSSI"
        detectSpam()
    }

    private fun matches(device: DeviceUi): Boolean {
        if (binding.radarNamed.isChecked && device.name.isNullOrBlank()) return false
        val query = binding.radarFilter.text?.toString()?.trim().orEmpty()
        if (query.isEmpty()) return true
        return device.name?.contains(query, ignoreCase = true) == true ||
            device.address.contains(query, ignoreCase = true)
    }

    private fun detectSpam() {
        val now = System.currentTimeMillis()
        while (newArrivals.isNotEmpty() && now - newArrivals.first() > 60_000) {
            newArrivals.removeFirst()
        }
        if (newArrivals.size >= 20) {
            binding.radarAlert.text =
                "⚠ За минуту появилось ${newArrivals.size} новых адресов — похоже на BLE-спам."
            if (now - lastSpamLogAt > 60_000) {
                lastSpamLogAt = now
                EventLog.warn("RADAR", "возможен BLE-спам: ${newArrivals.size} новых адресов за минуту")
            }
        }
    }

    private fun startCalibration() {
        val list = known.values.sortedBy { it.distance }
        if (list.isEmpty()) {
            toast("Сначала включите сканирование и дождитесь устройств")
            return
        }
        val names = list.map { "${it.displayName} · ${it.address}" }.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle("Калибровка: телефон в 1 метре от устройства")
            .setItems(names) { _, which ->
                calibratingAddress = list[which].address
                calibrationSamples.clear()
                calibrationEndsAt = System.currentTimeMillis() + 10_000
                binding.radarStatus.text = "Калибровка: держите 1 м, 10 секунд…"
                viewLifecycleOwner.lifecycleScope.launch {
                    delay(10_000)
                    if (calibratingAddress != null) finishCalibration()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun handleCalibration(address: String, rssi: Int, now: Long) {
        if (address != calibratingAddress) return
        if (now >= calibrationEndsAt) {
            finishCalibration()
            return
        }
        calibrationSamples += rssi
    }

    private fun finishCalibration() {
        val samples = calibrationSamples.sorted()
        calibratingAddress = null
        if (samples.isEmpty()) {
            binding.radarStatus.text = "Калибровка не удалась: нет пакетов"
            return
        }
        val median = samples[samples.size / 2]
        Prefs.txPower = median
        EventLog.info(
            "RADAR",
            "калибровка txPower: ${median} dBm",
            details = "выборка: ${samples.size} пакетов"
        )
        binding.radarStatus.text = "Калибровка: опорный уровень ${median} dBm"
        toast("Сохранено: ${median} dBm на 1 м")
    }

    private fun toast(text: String) {
        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        AppControl.unregister("radar")
        stopScan()
        _binding = null
        super.onDestroyView()
    }
}
