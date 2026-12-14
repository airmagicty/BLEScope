package com.athanas.blescope.ui

import android.os.Bundle
import android.text.Html
import androidx.appcompat.app.AppCompatActivity
import com.athanas.blescope.R
import com.athanas.blescope.databinding.ActivityInfoBinding
import com.athanas.blescope.settings.ThemeManager

class InfoActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyActivityTheme(this)
        super.onCreate(savedInstanceState)
        val binding = ActivityInfoBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.infoText.text = Html.fromHtml(getString(R.string.info_html), Html.FROM_HTML_MODE_COMPACT)
        binding.infoText.setLineSpacing(0f, 1.2f)
    }
}
