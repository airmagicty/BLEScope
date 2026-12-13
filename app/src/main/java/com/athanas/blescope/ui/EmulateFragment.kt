package com.athanas.blescope.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.athanas.blescope.R
import com.athanas.blescope.ble.BleUuids
import com.athanas.blescope.ble.Hex
import com.athanas.blescope.ble.NusServer
import com.athanas.blescope.ble.Peripheral
import com.athanas.blescope.databinding.FragmentEmulateBinding
import com.athanas.blescope.log.EventLog
import com.athanas.blescope.settings.AppControl
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class EmulateFragment : Fragment(R.layout.fragment_emulate) {

    private var _binding: FragmentEmulateBinding? = null
    private val binding get() = _binding!!

    private val peripheral by lazy { Peripheral(requireContext()) }
    private val nus by lazy { NusServer(requireContext()) }
    private var advStopJob: Job? = null
    private var pendingAction: (() -> Unit)? = null

    private val permissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val action = pendingAction
        pendingAction = null
        if (result.values.all { it }) action?.invoke() else toast("Нужны разрешения Bluetooth")
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentEmulateBinding.bind(view)

        binding.emulateMfg.setText("4C 00 07 19 01 02 03 04 05 06 07 08 09")

        binding.emulateStart.setOnClickListener { withPermissions { startAdvertising() } }
        binding.emulateStop.setOnClickListener { stopAdvertising() }
        binding.nusStart.setOnClickListener { withPermissions { startNus() } }
        binding.nusStop.setOnClickListener { stopNus() }
        binding.nusSend.setOnClickListener { sendNus() }
        AppControl.register("emulate") {
            peripheral.stop()
            nus.stop()
        }

        peripheral.onState = { state ->
            view.post {
                _binding?.let {
                    it.emulateStatus.text = if (state == "OK") "Пакет передаётся" else state
                    EventLog.add("ADV", state)
                }
            }
        }
        nus.onState = { state ->
            view.post { _binding?.let { it.nusStatus.text = state } }
        }
        nus.onWrite = { text ->
            view.post {
                _binding?.let { it.nusStatus.text = "RX: $text" }
                EventLog.add("NUS", "RX: $text")
            }
        }
    }

    private fun withPermissions(action: () -> Unit) {
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            emptyArray()
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(requireContext(), it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            action()
        } else {
            pendingAction = action
            permissions.launch(missing.toTypedArray())
        }
    }

    private fun startAdvertising() {
        val manufacturer = Hex.parse(binding.emulateMfg.text.toString())
        if (manufacturer == null || manufacturer.size < 3) {
            binding.emulateStatus.text = "Нужно минимум 3 байта HEX: company ID (2 байта) + данные"
            return
        }
        val serviceText = binding.emulateService.text.toString().trim()
        val serviceUuid = if (serviceText.isEmpty()) null else BleUuids.parse(serviceText)
        if (serviceText.isNotEmpty() && serviceUuid == null) {
            binding.emulateStatus.text = "UUID не распознан"
            return
        }
        if (!peripheral.start(manufacturer, serviceUuid)) {
            binding.emulateStart.isEnabled = true
            binding.emulateStop.isEnabled = false
            return
        }
        binding.emulateStart.isEnabled = false
        binding.emulateStop.isEnabled = true
        binding.emulateStatus.text = "Реклама запущена, автостоп через 30 с"

        advStopJob?.cancel()
        advStopJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(30_000)
            stopAdvertising()
        }
    }

    private fun stopAdvertising() {
        advStopJob?.cancel()
        advStopJob = null
        peripheral.stop()
        _binding?.let {
            it.emulateStart.isEnabled = true
            it.emulateStop.isEnabled = false
            it.emulateStatus.text = "Реклама остановлена"
        }
        EventLog.add("ADV", "остановлено")
    }

    private fun startNus() {
        if (nus.start()) {
            binding.nusStart.isEnabled = false
            binding.nusStop.isEnabled = true
            binding.nusStatus.text = "GATT-сервер запущен, идёт реклама NUS"
        } else {
            binding.nusStatus.text = "Не удалось запустить GATT-сервер"
        }
    }

    private fun stopNus() {
        nus.stop()
        _binding?.let {
            it.nusStart.isEnabled = true
            it.nusStop.isEnabled = false
            it.nusStatus.text = "Сервер остановлен"
        }
        EventLog.add("NUS", "сервер остановлен")
    }

    private fun sendNus() {
        val text = binding.nusText.text.toString()
        if (text.isEmpty()) {
            toast("Введите текст уведомления")
            return
        }
        val sent = nus.notifyAll(text)
        binding.nusStatus.text = if (sent) "TX отправлен" else "Нет подключённых клиентов"
    }

    private fun toast(text: String) {
        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        AppControl.unregister("emulate")
        advStopJob?.cancel()
        advStopJob = null
        peripheral.stop()
        nus.stop()
        _binding = null
        super.onDestroyView()
    }
}
