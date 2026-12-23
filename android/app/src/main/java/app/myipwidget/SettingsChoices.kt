package app.myipwidget

import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The choice dialogs of the settings page (layout, background, language, beep
 * sound and times, ...), split out of MainActivity.
 */
class SettingsChoices(private val activity: Activity) {
    private var soundButton: Button? = null

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    /**
     * The global layout/background only seed a newly added widget; a widget that is
     * already placed keeps its own (long-press it to reconfigure). Said on the
     * button itself, so the setting never looks broken.
     */
    fun newWidgetOnlySuffix(): String =
        if (Prefs.language(activity) == "en") " (new widgets only)" else " (فقط ویجت جدید)"

    /** The sound-file picker came back: remember the chosen file. */
    fun onSoundPicked(data: Intent?) {
        val uri = data?.data ?: return
        try {
            activity.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) { }
        var name = uri.lastPathSegment ?: ""
        try {
            activity.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) name = it.getString(0) ?: name
            }
        } catch (e: Exception) { }
        Prefs.setBeepCustom(activity, uri.toString(), name)
        Prefs.setBeepSound(activity, 20)
        soundButton?.text = activity.getString(R.string.beep_sound_button, soundName(20))
        Thread { Beeper.play(activity.applicationContext, 20) }.start()
    }

    fun soundName(index: Int): String =
        if (index >= 20) activity.getString(R.string.sound_custom, Prefs.beepCustomName(activity).ifEmpty { "-" })
        else activity.resources.getStringArray(R.array.beep_sound_names)[index]

    fun askSound(button: Button) {
        soundButton = button
        var chosen = Prefs.beepSound(activity)
        val items = activity.resources.getStringArray(R.array.beep_sound_names) + activity.getString(R.string.sound_from_phone)
        AlertDialog.Builder(activity)
            .setTitle(R.string.beep_sound_title)
            .setSingleChoiceItems(items, chosen) { dialog, which ->
                if (which >= 20) {
                    // a sound file from the phone
                    dialog.dismiss()
                    val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "audio/*"
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    }
                    try { activity.startActivityForResult(pick, 7) } catch (e: Exception) { }
                } else {
                    chosen = which
                    Thread { Beeper.play(activity.applicationContext, which) }.start()
                }
            }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (chosen < 20) {
                    Prefs.setBeepSound(activity, chosen)
                    button.text = activity.getString(R.string.beep_sound_button, soundName(chosen))
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun languageName(code: String): String = if (code == "en") "English" else "فارسی"

    fun askLanguage() {
        val codes = arrayOf("fa", "en")
        val current = codes.indexOf(Prefs.language(activity)).coerceAtLeast(0)
        AlertDialog.Builder(activity)
            .setTitle(R.string.language_title)
            .setSingleChoiceItems(arrayOf("فارسی", "English"), current) { dialog, which ->
                dialog.dismiss()
                if (codes[which] != Prefs.language(activity)) {
                    Prefs.setLanguage(activity, codes[which])
                    activity.recreate()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun buildBeepSlots() {
        val box = activity.findViewById<LinearLayout>(R.id.beep_container)
        box.removeAllViews()
        val dayNames = activity.resources.getStringArray(R.array.day_short)
        // Calendar-style bit (0 = Sunday ... 6 = Saturday) for the chips in the order Saturday .. Friday
        val bits = intArrayOf(6, 0, 1, 2, 3, 4, 5)
        for (slot in 0 until Beeper.SLOTS) {
            val top = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val on = CheckBox(activity).apply {
                text = activity.getString(R.string.beep_slot, slot + 1)
                isChecked = Prefs.beepOn(activity, slot)
            }
            var paintWarning: () -> Unit = {}
            val time = Button(activity)
            fun showTime() {
                time.text = "%02d:%02d".format(java.util.Locale.US, Prefs.beepHour(activity, slot), Prefs.beepMinute(activity, slot))
            }
            showTime()
            on.setOnCheckedChangeListener { _, checked ->
                Prefs.setBeepOn(activity, slot, checked)
                paintWarning()
                Beeper.schedule(activity)
            }
            time.setOnClickListener {
                TimePickerDialog(activity, { _, h, m ->
                    Prefs.setBeepTime(activity, slot, h, m)
                    showTime()
                    Beeper.schedule(activity)
                }, Prefs.beepHour(activity, slot), Prefs.beepMinute(activity, slot), true).show()
            }
            top.addView(on, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            top.addView(time)
            box.addView(top, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
            // a beep that is on but has no day ticked never sounds: say so
            val warning = TextView(activity).apply {
                text = if (Prefs.language(activity) == "en")
                    "⚠ No day is ticked, so this beep will never sound."
                else
                    "⚠ هیچ روزی تیک نخورده؛ این بیپ هیچ‌وقت صدا نمی‌دهد."
                textSize = 13f
                setTextColor(0xFFE5484D.toInt())
                setPadding(0, dp(4), 0, 0)
            }
            paintWarning = {
                warning.visibility =
                    if (Prefs.beepOn(activity, slot) && Prefs.beepDays(activity, slot) == 0) View.VISIBLE else View.GONE
            }
            paintWarning()
            box.addView(warning)

            val days = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            for (i in 0 until 7) {
                val bit = 1 shl bits[i]
                val chip = TextView(activity).apply {
                    text = dayNames[i]
                    gravity = Gravity.CENTER
                    textSize = 13f
                    setPadding(0, dp(8), 0, dp(8))
                }
                fun paint() {
                    val selected = Prefs.beepDays(activity, slot) and bit != 0
                    chip.background = GradientDrawable().apply {
                        cornerRadius = dp(10).toFloat()
                        setColor(if (selected) Color.parseColor("#3D6FE0") else Color.parseColor("#33888888"))
                    }
                    chip.setTextColor(if (selected) Color.WHITE else Color.GRAY)
                }
                paint()
                chip.setOnClickListener {
                    Prefs.setBeepDays(activity, slot, Prefs.beepDays(activity, slot) xor bit)
                    paint()
                    paintWarning()
                    Beeper.schedule(activity)
                }
                days.addView(chip, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(2); marginEnd = dp(2)
                })
            }
            box.addView(days, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }
    }

    fun layoutName(index: Int): String = activity.resources.getStringArray(R.array.layout_names)[index]

    fun askLayout(button: Button) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.layout_title)
            .setSingleChoiceItems(activity.resources.getStringArray(R.array.layout_names), Prefs.layout(activity)) { dialog, which ->
                Prefs.setLayout(activity, which)
                button.text = activity.getString(R.string.layout_button, layoutName(which)) + newWidgetOnlySuffix()
                IpWidget.redrawFromCache(activity.applicationContext)
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun themeName(index: Int): String = activity.resources.getStringArray(R.array.theme_names)[index]

    fun iconStyleName(index: Int): String = activity.resources.getStringArray(R.array.icon_style_names)[index]

    fun askIconStyle(button: Button) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.icon_style_title)
            .setSingleChoiceItems(activity.resources.getStringArray(R.array.icon_style_names), Prefs.iconStyle(activity)) { dialog, which ->
                Prefs.setIconStyle(activity, which)
                button.text = activity.getString(R.string.icon_style_button, iconStyleName(which))
                SpeedService.sync(activity)
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun hijriShiftName(shift: Int): String = activity.resources.getStringArray(R.array.hijri_shift_names)[shift + 2]

    fun askHijriShift(button: Button) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.hijri_shift_title)
            .setSingleChoiceItems(activity.resources.getStringArray(R.array.hijri_shift_names), Prefs.hijriShift(activity) + 2) { dialog, which ->
                val shift = which - 2
                Prefs.setHijriShift(activity, shift)
                PersianDate.hijriShift = shift
                button.text = activity.getString(R.string.hijri_shift_button, hijriShiftName(shift))
                IpWidget.redrawFromCache(activity.applicationContext)
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun askTheme(button: Button) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.theme_title)
            .setSingleChoiceItems(activity.resources.getStringArray(R.array.theme_names), Prefs.theme(activity)) { dialog, which ->
                Prefs.setTheme(activity, which)
                button.text = activity.getString(R.string.theme_button, themeName(which)) + newWidgetOnlySuffix()
                IpWidget.redrawFromCache(activity.applicationContext)
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
