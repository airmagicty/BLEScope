package com.athanas.blescope.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.athanas.blescope.R
import com.athanas.blescope.ble.BleScanner
import com.athanas.blescope.ble.Hex
import com.athanas.blescope.databinding.FragmentScanBinding
import com.athanas.blescope.log.EventLog
import com.athanas.blescope.settings.AppControl
import com.athanas.blescope.settings.Prefs
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

class ScanFragment : Fragment(R.layout.fragment_scan) {

    private var _binding: FragmentScanBinding? = null
    private val binding get() = _binding!!

    private val adapter = ScanAdapter { openDevice(it) }
    private val known = LinkedHashMap<String, DeviceUi>()
    private var scanJob: Job? = null
    private var scanning = false

    private val scanner by lazy { BleScanner(requireContext()) }

    private val permissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) {
            startScan()
        } else {
            toast("Без разрешений Bluetooth сканирование невозможно")
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentScanBinding.bind(view)

        binding.deviceList.layoutManager = LinearLayoutManager(requireContext())
        binding.deviceList.adapter = adapter
        binding.namedOnly.isChecked = Prefs.namedOnlyDefault

        binding.rssiSeek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                binding.rssiValue.text = "${minRssi()} dBm"
                rebuild()
            }

            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
        })
        binding.rssiValue.text = "${minRssi()} dBm"

        binding.filterName.doOnTextChanged { _, _, _, _ -> rebuild() }
        binding.namedOnly.setOnCheckedChangeListener { _, checked ->
            Prefs.namedOnlyDefault = checked
            rebuild()
        }

        binding.scanButton.setOnClickListener {
            if (scanning) stopScan() else requestStart()
        }

        AppControl.register("scan") { stopScan() }
        if (savedInstanceState == null && Prefs.autoScan) {
            requestStart()
        } else {
            binding.scanState.text = "Готово к сканированию — нажмите «Старт»"
        }
    }

    private fun minRssi(): Int = -100 + binding.rssiSeek.progress

    private fun requestStart() {
        if (!scanner.isSupported) {
            binding.scanState.text = "BLE не поддерживается этим устройством"
            return
        }
        if (scanner.adapter?.isEnabled != true) {
            binding.scanState.text = "Bluetooth выключен — включите его и повторите"
            return
        }
        val missing = requiredPermissions().filter {
            ContextCompat.checkSelfPermission(requireContext(), it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            startScan()
        } else {
            permissions.launch(missing.toTypedArray())
        }
    }

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun startScan() {
        if (scanJob?.isActive == true) return
        known.clear()
        adapter.clear()
        scanning = true
        binding.scanButton.text = getString(R.string.scan_stop)
        binding.scanState.text = "Сканирование…"
        EventLog.add("SCAN", "старт сканирования, RSSI ≥ ${minRssi()} dBm")

        scanJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                scanner.scan()
                    .catch { error ->
                        binding.scanState.text = error.message ?: "Ошибка сканирования"
                        EventLog.add("SCAN", "ошибка: ${error.message}")
                    }
                    .collect { result -> onResult(result) }
            } finally {
                scanning = false
                _binding?.let {
                    it.scanButton.setText(R.string.scan_start)
                    it.scanState.text = "Остановлено · устройств: ${known.size}"
                }
            }
        }
    }

    private fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        scanning = false
        binding.scanButton.setText(R.string.scan_start)
        binding.scanState.text = "Остановлено · устройств: ${known.size}"
    }

    private fun onResult(result: android.bluetooth.le.ScanResult) {
        val fresh = DeviceUi.from(result)
        val existing = known[fresh.address]
        if (existing == null) {
            known[fresh.address] = fresh
            if (matches(fresh)) adapter.refresh(fresh, true)
        } else {
            existing.mergeFrom(fresh)
            adapter.refresh(existing, matches(existing))
        }
    }

    private fun matches(device: DeviceUi): Boolean {
        if (device.rssi < minRssi()) return false
        if (binding.namedOnly.isChecked && device.name.isNullOrBlank()) return false
        val query = binding.filterName.text?.toString()?.trim().orEmpty()
        if (query.isEmpty()) return true
        val inName = device.name?.contains(query, ignoreCase = true) == true
        val inAddress = device.address.contains(query, ignoreCase = true)
        val inSummary = device.entries.any { it.decoded.contains(query, ignoreCase = true) }
        return inName || inAddress || inSummary
    }

    private fun rebuild() {
        val visible = known.values.filter { matches(it) }
        adapter.submitAll(visible)
        binding.scanState.text = if (scanning) {
            "Сканирование… · показано: ${visible.size} из ${known.size}"
        } else {
            "Показано: ${visible.size} из ${known.size}"
        }
    }

    private fun openDevice(device: DeviceUi) {
        val intent = Intent(requireContext(), DeviceActivity::class.java)
            .putExtra(DeviceActivity.EXTRA_ADDRESS, device.address)
            .putExtra(DeviceActivity.EXTRA_NAME, device.name)
            .putExtra(DeviceActivity.EXTRA_RAW, device.raw?.let { Hex.compact(it) })
        startActivity(intent)
    }

    private fun toast(text: String) {
        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        AppControl.unregister("scan")
        scanJob?.cancel()
        scanJob = null
        _binding = null
        super.onDestroyView()
    }
}
