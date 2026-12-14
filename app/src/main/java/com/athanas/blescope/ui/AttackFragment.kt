package com.athanas.blescope.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.athanas.blescope.R
import com.athanas.blescope.ble.AdProfile
import com.athanas.blescope.ble.AdvEngine
import com.athanas.blescope.ble.ProfileStore
import com.athanas.blescope.databinding.FragmentAttackBinding
import com.athanas.blescope.log.EventLog
import com.athanas.blescope.settings.AppControl
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class AttackFragment : Fragment(R.layout.fragment_attack) {

    private var _binding: FragmentAttackBinding? = null
    private val binding get() = _binding!!

    private val spamEngine by lazy { AdvEngine(requireContext()) }
    private val cloneEngine by lazy { AdvEngine(requireContext()) }

    private var spamJob: Job? = null
    private var cloneJob: Job? = null
    private var spamIterations = 0
    private var cloneActive = false
    private val selectedIds = linkedSetOf<String>()
    private var cloneId: String? = null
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
        _binding = FragmentAttackBinding.bind(view)
        binding.spamDwell.setText("250")
        binding.spamDuration.setText("30")

        binding.spamPick.setOnClickListener { pickProfiles() }
        binding.spamStart.setOnClickListener { withPermissions { startSpam() } }
        binding.spamStop.setOnClickListener { stopSpam() }
        binding.clonePick.setOnClickListener { pickCloneProfile() }
        binding.cloneStart.setOnClickListener { withPermissions { startClone() } }
        binding.cloneStop.setOnClickListener { stopClone() }
        binding.profileDelete.setOnClickListener { pickForDelete() }
        binding.profileDeleteAll.setOnClickListener { confirmDeleteAllProfiles() }
        AppControl.register("attack") {
            stopSpam()
            stopClone()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            ProfileStore.profiles.collect { list -> refreshProfiles(list) }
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

    private fun refreshProfiles(list: List<AdProfile>) {
        val ids = list.map { it.id }.toSet()
        selectedIds.retainAll(ids)
        if (cloneId != null && cloneId !in ids) cloneId = null
        binding.profilesSummary.text = if (list.isEmpty()) {
            "Профилей нет"
        } else {
            list.joinToString("\n") { "• ${it.name}\n   ${it.summary()}" }
        }
        binding.spamSelection.text = if (selectedIds.isEmpty()) {
            "Профили не выбраны"
        } else {
            "Выбрано: " + list.filter { it.id in selectedIds }.joinToString(", ") { it.name }
        }
        binding.cloneSelection.text = cloneId
            ?.let { id -> list.firstOrNull { it.id == id }?.name }
            ?: "Профиль не выбран"
    }

    private fun pickProfiles() {
        val list = ProfileStore.profiles.value
        if (list.isEmpty()) {
            toast("Сначала сохраните профиль из карточки устройства")
            return
        }
        val checked = BooleanArray(list.size) { list[it].id in selectedIds }
        AlertDialog.Builder(requireContext())
            .setTitle("Профили для ротации")
            .setMultiChoiceItems(list.map { it.name }.toTypedArray(), checked) { _, which, isChecked ->
                if (isChecked) selectedIds += list[which].id else selectedIds -= list[which].id
            }
            .setPositiveButton("Готово") { _, _ -> refreshProfiles(list) }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun pickCloneProfile() {
        val list = ProfileStore.profiles.value
        if (list.isEmpty()) {
            toast("Нет профилей")
            return
        }
        val index = list.indexOfFirst { it.id == cloneId }
        AlertDialog.Builder(requireContext())
            .setTitle("Профиль для клона")
            .setSingleChoiceItems(list.map { it.name }.toTypedArray(), index) { dialog, which ->
                cloneId = list[which].id
                refreshProfiles(ProfileStore.profiles.value)
                dialog.dismiss()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun pickForDelete() {
        val list = ProfileStore.profiles.value
        if (list.isEmpty()) {
            toast("Нет профилей")
            return
        }
        AlertDialog.Builder(requireContext())
            .setTitle("Удалить профиль")
            .setItems(list.map { it.name }.toTypedArray()) { _, which ->
                val profile = list[which]
                AlertDialog.Builder(requireContext())
                    .setMessage("Удалить «${profile.name}»?")
                    .setPositiveButton("Удалить") { _, _ ->
                        ProfileStore.remove(profile.id)
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun confirmDeleteAllProfiles() {
        if (ProfileStore.profiles.value.isEmpty()) {
            toast(getString(R.string.ui_no_profiles))
            return
        }
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.ui_delete_all_profiles))
            .setMessage(getString(R.string.ui_delete_all_profiles_confirm))
            .setPositiveButton(getString(R.string.ui_delete_all_profiles)) { _, _ ->
                selectedIds.clear()
                cloneId = null
                val removed = ProfileStore.removeAll()
                toast(getString(R.string.ui_profiles_deleted, removed))
                refreshProfiles(ProfileStore.profiles.value)
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun startSpam() {
        if (spamJob?.isActive == true) return
        val list = ProfileStore.profiles.value.filter { it.id in selectedIds && it.hasPayload() }
        if (list.isEmpty()) {
            toast("Нет профилей с рекламными данными")
            return
        }
        val dwell = binding.spamDwell.text.toString().toIntOrNull()?.coerceIn(120, 2000) ?: 250
        val seconds = binding.spamDuration.text.toString().toIntOrNull()?.coerceIn(5, 300) ?: 30
        binding.spamStart.isEnabled = false
        binding.spamStop.isEnabled = true
        EventLog.info(
            "SPAM",
            "старт ротации",
            details = "профилей=${list.size}, dwell=${dwell} мс, лимит=${seconds} с, профили=" +
                list.joinToString(",") { it.name }
        )

        spamJob = viewLifecycleOwner.lifecycleScope.launch {
            var iterations = 0
            var failed = 0
            val endAt = System.currentTimeMillis() + seconds * 1000L
            val startedAt = System.currentTimeMillis()
            try {
                while (isActive && System.currentTimeMillis() < endAt) {
                    val profile = list[iterations % list.size]
                    val result = spamEngine.start(profile, connectable = profile.connectable, timeoutMs = dwell)
                    EventLog.debug(
                        "SPAM",
                        "итерация ${iterations + 1}: ${profile.name}",
                        details = if (result.ok) "OK" else result.message
                    )
                    if (result.ok) {
                        binding.spamStatus.text = "итерация ${iterations + 1}: ${profile.name}"
                    } else {
                        failed++
                        binding.spamStatus.text = "ошибка: ${result.message}"
                        EventLog.warn("SPAM", "профиль ${profile.name}: ${result.message}")
                        delay(250)
                    }
                    iterations++
                    spamIterations = iterations
                    delay(dwell.toLong() + 80)
                    spamEngine.stopAll()
                }
            } finally {
                spamEngine.stopAll()
                finishSpamUi(iterations)
                EventLog.info(
                    "SPAM",
                    "ротация остановлена",
                    details = "итераций: $iterations, ошибок: $failed, " +
                        "длительность: ${System.currentTimeMillis() - startedAt} мс"
                )
            }
        }
    }

    private fun finishSpamUi(iterations: Int) {
        _binding?.let {
            it.spamStart.isEnabled = true
            it.spamStop.isEnabled = false
            it.spamStatus.text = "Остановлено, итераций: $iterations"
        }
    }

    private fun stopSpam() {
        val wasActive = spamJob?.isActive == true
        spamJob?.cancel()
        spamJob = null
        spamEngine.stopAll()
        if (!wasActive) finishSpamUi(spamIterations)
    }

    private fun startClone() {
        if (cloneJob?.isActive == true) return
        val profile = cloneId?.let { ProfileStore.byId(it) }
        if (profile == null) {
            toast("Выберите профиль для клона")
            return
        }
        if (!profile.hasPayload()) {
            binding.cloneStatus.text = "У профиля нет рекламных данных"
            toast("У профиля нет рекламных данных")
            return
        }
        binding.cloneStart.isEnabled = false
        EventLog.info("CLONE", "старт рекламы клона", details = profile.name)
        cloneJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = cloneEngine.start(profile, connectable = true)
            if (result.ok) {
                binding.cloneStatus.text = "активен: ${profile.name}"
                binding.cloneStop.isEnabled = true
                cloneActive = true
            } else {
                binding.cloneStatus.text = result.message
                binding.cloneStart.isEnabled = true
                EventLog.warn("CLONE", "клон не запустился: ${result.message}")
            }
        }
    }

    private fun stopClone() {
        val wasActive = cloneActive
        cloneJob?.cancel()
        cloneJob = null
        cloneEngine.stopAll()
        cloneActive = false
        _binding?.let {
            it.cloneStart.isEnabled = true
            it.cloneStop.isEnabled = false
            it.cloneStatus.text = "Клон не запущен"
        }
        if (wasActive) EventLog.info("CLONE", "клон остановлен")
    }

    private fun toast(text: String) {
        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        AppControl.unregister("attack")
        spamJob?.cancel()
        cloneJob?.cancel()
        spamJob = null
        cloneJob = null
        spamEngine.stopAll()
        cloneEngine.stopAll()
        if (cloneActive) EventLog.info("CLONE", "клон остановлен (экран закрыт)")
        cloneActive = false
        _binding = null
        super.onDestroyView()
    }
}
