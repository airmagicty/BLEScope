package com.athanas.blescope.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.athanas.blescope.R
import com.athanas.blescope.ble.BleScanner
import com.athanas.blescope.ble.Distance
import com.athanas.blescope.databinding.ActivityTrilaterationBinding
import com.athanas.blescope.settings.Prefs
import com.athanas.blescope.settings.ThemeManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Экспериментальная трилатерация по 2–3 точкам.
 * A всегда в (0,0); B задаётся смещением и углом от A; C — так же от A.
 * По 2 точкам получаются два зеркальных варианта, по 3 — один (МНК).
 */
@SuppressLint("MissingPermission")
class TrilaterationActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTrilaterationBinding
    private val scanner by lazy { BleScanner(this) }
    private val known = LinkedHashMap<String, DeviceUi>()
    private val addresses = ArrayList<String>()
    private val labels = ArrayList<String>()
    private val captured = arrayOfNulls<Double>(3)
    private val capturedRssi = arrayOfNulls<Int>(3)
    private var selected: String? = null
    private var updatingSpinner = false
    private var spinnerPending = false
    private var scanJob: Job? = null
    private val handler = Handler(Looper.getMainLooper())

    private val permissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) startScan() else
            toast(getString(R.string.ui_bluetooth_permissions_required))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyActivityTheme(this)
        super.onCreate(savedInstanceState)
        binding = ActivityTrilaterationBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }

        binding.editAbDistance.setText("2")
        binding.editAbAngle.setText("0")
        binding.editAcDistance.setText("2")
        binding.editAcAngle.setText("90")

        binding.deviceSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (updatingSpinner) return
                selected = addresses.getOrNull(position)
                updateCurrent()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        binding.btnPointA.setOnClickListener { capturePoint(0) }
        binding.btnPointB.setOnClickListener { capturePoint(1) }
        binding.btnPointC.setOnClickListener { capturePoint(2) }
        binding.btnRecalculate.setOnClickListener { recalc() }
        updateCurrent()
    }

    override fun onResume() {
        super.onResume()
        if (hasPermissions()) startScan() else permissions.launch(
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        )
    }

    override fun onPause() {
        super.onPause()
        stopScan()
    }

    private fun hasPermissions(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    private fun startScan() {
        if (scanJob?.isActive == true) return
        scanJob = lifecycleScope.launch {
            try {
                scanner.scan().collect { result ->
                    val ui = DeviceUi.from(result)
                    known[ui.address] = ui
                    if (ui.address == selected) updateCurrent()
                    scheduleSpinner()
                }
            } catch (e: Exception) {
                toast(e.message ?: getString(R.string.ui_bluetooth_permissions_required))
            }
        }
    }

    private fun stopScan() {
        scanJob?.cancel()
        scanJob = null
    }

    private fun scheduleSpinner() {
        if (spinnerPending) return
        spinnerPending = true
        handler.postDelayed({
            spinnerPending = false
            refreshDevices()
        }, 600)
    }

    private fun refreshDevices() {
        val list = known.values.filter { !it.classic }.sortedByDescending { it.rssi }
        val newAddresses = list.map { it.address }
        val newLabels = list.map { it.label }
        if (newAddresses == addresses && newLabels == labels) return
        addresses.clear()
        addresses.addAll(newAddresses)
        labels.clear()
        labels.addAll(newLabels)
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        updatingSpinner = true
        binding.deviceSpinner.adapter = adapter
        if (selected == null && addresses.isNotEmpty()) selected = addresses[0]
        val index = addresses.indexOf(selected).coerceAtLeast(0)
        binding.deviceSpinner.setSelection(index, false)
        updatingSpinner = false
        updateCurrent()
    }

    private fun updateCurrent() {
        val device = selected?.let { known[it] }
        if (device == null) {
            binding.currentValue.text = getString(R.string.ui_no_device_selected)
            return
        }
        binding.currentValue.text = getString(
            R.string.ui_current_rssi_distance,
            device.rssi,
            Distance.meters(device.rssi, Prefs.txPower)
        )
    }

    private fun capturePoint(index: Int) {
        val device = selected?.let { known[it] }
        if (device == null || device.lastSeen == 0L) {
            toast(getString(R.string.ui_no_device_selected))
            return
        }
        capturedRssi[index] = device.rssi
        captured[index] = Distance.meters(device.rssi, Prefs.txPower)
        recalc()
    }

    private fun recalc() {
        val ab = binding.editAbDistance.text.toString().replace(',', '.').toDoubleOrNull() ?: 0.0
        val abAngle = binding.editAbAngle.text.toString().replace(',', '.').toDoubleOrNull() ?: 0.0
        val ac = binding.editAcDistance.text.toString().replace(',', '.').toDoubleOrNull() ?: 0.0
        val acAngle = binding.editAcAngle.text.toString().replace(',', '.').toDoubleOrNull() ?: 0.0

        val dA = captured[0]
        val dB = captured[1]
        val dC = captured[2]
        val nodes = ArrayList<TriMapView.Node>()
        if (dA != null) nodes.add(TriMapView.Node("A", 0.0, 0.0, dA))
        val xB = ab * cos(Math.toRadians(abAngle))
        val yB = ab * sin(Math.toRadians(abAngle))
        val xC = ac * cos(Math.toRadians(acAngle))
        val yC = ac * sin(Math.toRadians(acAngle))
        val hasB = dB != null && ab > 0.0
        val hasC = dC != null && ac > 0.0
        if (hasB) nodes.add(TriMapView.Node("B", xB, yB, dB!!))
        if (hasC) nodes.add(TriMapView.Node("C", xC, yC, dC!!))

        if (dA == null || !hasB) {
            binding.triMap.setData(nodes, emptyList())
            binding.resultText.text = getString(R.string.ui_need_two_points)
            return
        }

        if (hasC) {
            val a1 = 2.0 * xB
            val a2 = 2.0 * yB
            val a3 = 2.0 * xC
            val a4 = 2.0 * yC
            val b1 = dA * dA - dB!! * dB + xB * xB + yB * yB
            val b2 = dA * dA - dC!! * dC + xC * xC + yC * yC
            val det = a1 * a4 - a2 * a3
            if (abs(det) < 1e-9) {
                binding.triMap.setData(nodes, emptyList())
                binding.resultText.text = getString(R.string.ui_no_solution)
                return
            }
            val x = (b1 * a4 - a2 * b2) / det
            val y = (a1 * b2 - b1 * a3) / det
            val candidates = listOf(x to y)
            binding.triMap.setData(nodes, candidates)
            binding.resultText.text = getString(
                R.string.ui_trilateration_result, x, y, hypot(x, y)
            )
            return
        }

        // Две точки: пересечение окружностей A и B даёт два зеркальных варианта.
        val d = hypot(xB, yB)
        if (d < 1e-6) {
            binding.triMap.setData(nodes, emptyList())
            binding.resultText.text = getString(R.string.ui_no_solution)
            return
        }
        val a = (dA * dA - dB!! * dB + d * d) / (2.0 * d)
        val h2 = dA * dA - a * a
        if (h2 < -0.25) {
            binding.triMap.setData(nodes, emptyList())
            binding.resultText.text = getString(R.string.ui_no_solution)
            return
        }
        val h = sqrt(max(0.0, h2))
        val mx = a * xB / d
        val my = a * yB / d
        val ox = -yB / d * h
        val oy = xB / d * h
        val candidates = listOf(mx + ox to my + oy, mx - ox to my - oy)
        binding.triMap.setData(nodes, candidates)
        binding.resultText.text = buildString {
            appendLine(getString(R.string.ui_trilateration_two, 1, candidates[0].first, candidates[0].second))
            appendLine(getString(R.string.ui_trilateration_two, 2, candidates[1].first, candidates[1].second))
            append(getString(R.string.ui_trilateration_add_c))
        }
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }
}
