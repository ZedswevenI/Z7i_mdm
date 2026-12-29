package com.suguna.mdm.ui

import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.google.android.material.slider.Slider
import com.suguna.mdm.R
import com.suguna.mdm.databinding.ActivityDisplayBinding
import com.suguna.mdm.sync.Mdm

/** Light or dark, reading mode and brightness: the settings a student may change. */
class DisplayActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val views = ActivityDisplayBinding.inflate(layoutInflater)
        setContentView(views.root)
        findViewById<TextView>(R.id.barTitle).setText(R.string.display_title)
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        findViewById<View>(R.id.action).isVisible = false

        // Everything here comes from the stored setting. State restored by Android could be older and would switch it back
        val buttons = mapOf(Display.Theme.LIGHT to R.id.themeLight, Display.Theme.DARK to R.id.themeDark, Display.Theme.TABLET to R.id.themeTablet)
        views.themes.check(buttons.getValue(Display.theme(this)))
        views.themes.addOnButtonCheckedListener { _, id, on -> if (on) Display.setTheme(this, buttons.entries.first { it.value == id }.key) }

        fun showReading() {
            val on = Display.reading(this)
            views.warmthLabel.isVisible = on
            views.warmth.isVisible = on
            views.readingNote.isVisible = on && !Display.coversEveryApp
        }
        views.reading.isChecked = Display.reading(this)
        views.reading.setOnCheckedChangeListener { _, on -> Display.setReading(this, on); showReading() }
        views.warmth.value = Display.warmth(this).toFloat()
        views.warmth.addOnChangeListener { _, value, byUser -> if (byUser) Display.setReading(this, true, value.toInt()) }
        showReading()

        views.brightness.value = (Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) * 100f / 255).coerceIn(5f, 100f)
        views.brightness.addOnChangeListener { _, value, byUser ->
            // Shown at once in this window, stored when the finger is lifted
            if (byUser) window.attributes = window.attributes.apply { screenBrightness = value / 100 }
        }
        views.brightness.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) = Unit
            override fun onStopTrackingTouch(slider: Slider) = Mdm.get(this@DisplayActivity).enforcer.setBrightness(slider.value.toInt())
        })
    }
}
