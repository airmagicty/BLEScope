package com.athanas.blescope.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.athanas.blescope.R
import com.athanas.blescope.databinding.FragmentLogBinding
import com.athanas.blescope.log.EventLog
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LogFragment : Fragment(R.layout.fragment_log) {

    private var _binding: FragmentLogBinding? = null
    private val binding get() = _binding!!

    private val adapter = LogAdapter()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentLogBinding.bind(view)

        binding.logList.layoutManager = LinearLayoutManager(requireContext())
        binding.logList.adapter = adapter
        binding.logClear.setOnClickListener { EventLog.clear() }
        binding.logShare.setOnClickListener { chooseFormat() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                EventLog.entries.collect { entries ->
                    adapter.submit(entries)
                    binding.logCount.text = getString(R.string.ui_entries, entries.size)
                    binding.logEmpty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
                    if (entries.isNotEmpty()) binding.logList.scrollToPosition(entries.size - 1)
                }
            }
        }
    }

    private fun chooseFormat() {
        if (EventLog.entries.value.isEmpty()) {
            toast(getString(R.string.ui_journal_is_empty))
            return
        }
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.ui_export_format))
            .setItems(arrayOf(getString(R.string.ui_txt_plain_text), getString(R.string.ui_jsonl_structured_data))) { _, which ->
                export(if (which == 0) "txt" else "jsonl")
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun export(format: String) {
        EventLog.flush()
        val body = if (format == "jsonl") EventLog.dumpJsonl() else EventLog.dump()
        val context = requireContext()
        val dir = context.getExternalFilesDir("exports") ?: context.cacheDir
        dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val file = File(dir, "blescope-log-$stamp.$format")
        val header = buildString {
            if (format == "txt") {
                appendLine(getString(R.string.ui_blescope_journal))
                appendLine(getString(R.string.ui_device_android_sdk, Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, Build.VERSION.SDK_INT))
                appendLine(getString(R.string.ui_exported, Date()))
                appendLine()
            }
        }
        file.writeText(header + body)
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = if (format == "jsonl") "application/json" else "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "BLEScope log $stamp")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, getString(R.string.ui_export_journal)))
        EventLog.info("LOG", getString(R.string.ui_exported_journal, file.name), details = getString(R.string.ui_characters, body.length))
    }

    private fun toast(text: String) {
        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }
}
