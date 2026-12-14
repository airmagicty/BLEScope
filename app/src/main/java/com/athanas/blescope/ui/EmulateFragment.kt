package com.athanas.blescope.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.athanas.blescope.R
import com.athanas.blescope.ble.AdParser
import com.athanas.blescope.ble.AdProfile
import com.athanas.blescope.ble.AdvEngine
import com.athanas.blescope.ble.BleUuids
import com.athanas.blescope.ble.Hex
import com.athanas.blescope.ble.NusServer
import com.athanas.blescope.ble.PacketPreset
import com.athanas.blescope.ble.PacketPresets
import com.athanas.blescope.databinding.FragmentEmulateBinding
import com.athanas.blescope.log.EventLog
import com.athanas.blescope.settings.AppControl
import com.athanas.blescope.settings.Prefs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

class EmulateFragment : Fragment(R.layout.fragment_emulate) {

    private var _binding: FragmentEmulateBinding? = null
    private val binding get() = _binding!!

    private val engine by lazy { AdvEngine(requireContext()) }
    private val nus by lazy { NusServer(requireContext()) }
    private var advJob: Job? = null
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

        setupPresets()
        binding.emulateStart.setOnClickListener { withPermissions { startSend() } }
        binding.emulateStop.setOnClickListener { stopSend() }
        binding.nusStart.setOnClickListener { withPermissions { startNus() } }
        binding.nusStop.setOnClickListener { stopNus() }
        binding.nusSend.setOnClickListener { sendNus() }

        nus.onState = { state -> view.post { _binding?.let { it.nusStatus.text = state } } }
        nus.onWrite = { text ->
            view.post {
                _binding?.let { it.nusStatus.text = "RX: $text" }
                EventLog.info("NUS", "RX: $text")
            }
        }
        AppControl.register("emulate") {
            stopSend()
            nus.stop()
        }
    }

    private fun setupPresets() {
        val names = listOf(
            "Свой пакет",
            "Все шаблоны (ротация 30 с)",
            "Только попапы (30 с)"
        ) + PacketPresets.all.map { it.name }
        binding.presetSpinner.adapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            names
        )
        binding.presetSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                applyPreset(position)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        binding.rotationSpeedMs.setText(Prefs.rotationDwell.toString())
    }

    private fun applyPreset(position: Int) {
        when {
            position == 0 -> binding.presetDescription.text =
                "Ручной ввод: заполните поля ниже и отправьте."
            position == 1 -> binding.presetDescription.text =
                "По очереди отправит все ${PacketPresets.all.size} шаблонов за 30 секунд."
            position == 2 -> binding.presetDescription.text =
                "Только Fast Pair, Apple Proximity и Microsoft Swift Pair — шаблоны, вызывающие попапы."
            else -> {
                val preset = PacketPresets.all[position - 3]
                binding.presetDescription.text = preset.description
                binding.emulateMfg.setText(preset.manufacturerHex.orEmpty())
                binding.emulateService.setText(preset.serviceUuids.joinToString(", "))
                binding.emulateServiceData.setText(
                    preset.serviceData.joinToString("\n") { "${it.uuid}: ${it.dataHex}" }
                )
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

    private fun startSend() {
        val position = binding.presetSpinner.selectedItemPosition
        if (position == 1) {
            rotatePresets(PacketPresets.all, "все")
            return
        }
        if (position == 2) {
            rotatePresets(PacketPresets.all.filter { it.popup }, "попапы")
            return
        }
        val profile = buildProfile(position)
        if (profile == null) {
            binding.emulateStatus.text = "Заполните Manufacturer Data, Service UUID или Service Data"
            return
        }
        binding.emulateStart.isEnabled = false
        binding.emulateStop.isEnabled = true
        EventLog.info("ADV", "отправка пакета: ${profile.name}", details = profile.summary())
        advJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = engine.start(profile, connectable = profile.connectable, timeoutMs = 30_000)
            if (result.ok) {
                EventLog.info("ADV", "пакет «${profile.name}» запущен на 30 с")
            } else {
                EventLog.warn("ADV", "пакет «${profile.name}» не запущен: ${result.message}")
            }
            _binding?.let {
                it.emulateStatus.text = if (result.ok) {
                    "Пакет «${profile.name}» передаётся 30 секунд"
                } else {
                    "Ошибка: ${result.message}"
                }
            }
            if (result.ok) {
                delay(30_000)
                stopSend()
            }
        }
    }

    private fun rotatePresets(presets: List<PacketPreset>, label: String) {
        if (presets.isEmpty()) {
            toast("Нет шаблонов")
            return
        }
        advJob?.cancel()
        val rawDwell = binding.rotationSpeedMs.text.toString().toIntOrNull() ?: 800
        val dwell = rawDwell.coerceIn(120, 5000)
        if (rawDwell < 120) {
            toast("Минимум 120 мс — иначе стек BLE не успевает")
        }
        binding.rotationSpeedMs.setText(dwell.toString())
        Prefs.rotationDwell = dwell
        binding.emulateStart.isEnabled = false
        binding.emulateStop.isEnabled = true
        EventLog.info("ADV", "ротация шаблонов ($label) на 30 секунд, темп ${dwell} мс")
        advJob = viewLifecycleOwner.lifecycleScope.launch {
            val endAt = System.currentTimeMillis() + 30_000
            var count = 0
            try {
                while (isActive && System.currentTimeMillis() < endAt) {
                    val preset = presets[count % presets.size]
                    val result = engine.start(
                        preset.toProfile(),
                        connectable = preset.connectable,
                        timeoutMs = dwell.toInt()
                    )
                    if (result.ok) {
                        count++
                        binding.emulateStatus.text = String.format(
                            Locale.US, "%d: %s (%d мс)", count, preset.name, dwell
                        )
                    } else {
                        binding.emulateStatus.text = "Ошибка: ${result.message}"
                        EventLog.warn("ADV", "шаблон «${preset.name}» не запущен: ${result.message}")
                    }
                    delay(dwell.toLong() + 40)
                    if (result.ok) engine.stopAll()
                }
            } finally {
                engine.stopAll()
                _binding?.let {
                    it.emulateStart.isEnabled = true
                    it.emulateStop.isEnabled = false
                    it.emulateStatus.text =
                        "Ротация завершена: пакетов $count\n" +
                            getString(R.string.ui_fast_pair_rate_hint)
                }
                EventLog.info("ADV", "ротация завершена", details = "пакетов: $count")
            }
        }
    }

    private fun buildProfile(position: Int): AdProfile? {
        if (position >= 3) {
            return PacketPresets.all[position - 3].toProfile()
        }
        val manufacturer = Hex.parse(binding.emulateMfg.text.toString())
        val uuids = binding.emulateService.text.toString()
            .split(',', ' ', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filter { BleUuids.parse(it) != null }
        val serviceData = parseServiceData(binding.emulateServiceData.text.toString())
        if (manufacturer == null && uuids.isEmpty() && serviceData.isEmpty()) return null
        return AdProfile(
            id = "manual",
            name = "свой пакет",
            manufacturerHex = manufacturer?.let { Hex.format(it) },
            serviceUuids = uuids,
            serviceData = serviceData
        )
    }

    private fun parseServiceData(text: String): List<AdParser.ServiceDataRecord> {
        val result = ArrayList<AdParser.ServiceDataRecord>()
        text.split('\n', ';').forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@forEach
            val separator = trimmed.indexOf(':')
            if (separator <= 0) return@forEach
            val uuid = trimmed.substring(0, separator).trim()
            val data = trimmed.substring(separator + 1).trim()
            if (BleUuids.parse(uuid) != null && Hex.parse(data) != null) {
                result += AdParser.ServiceDataRecord(uuid, Hex.format(Hex.parse(data)!!))
            }
        }
        return result
    }

    private fun stopSend() {
        advJob?.cancel()
        advJob = null
        engine.stopAll()
        _binding?.let {
            it.emulateStart.isEnabled = true
            it.emulateStop.isEnabled = false
            it.emulateStatus.text = "Реклама остановлена"
        }
        EventLog.info("ADV", "остановлено")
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
        EventLog.info("NUS", "сервер остановлен")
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
        advJob?.cancel()
        engine.stopAll()
        nus.stop()
        _binding = null
        super.onDestroyView()
    }
}
