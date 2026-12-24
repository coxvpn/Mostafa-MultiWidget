package app.myipwidget

import android.content.Context

/** The choices made in the app: what to show on the widget, and the city for the weather. */
object Prefs {
    private fun prefs(context: Context): android.content.SharedPreferences {
        val p = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
        // One-time migration in 1.21.57: existing users who update also get these settings.
        // The marker makes it run exactly once; later manual changes are preserved.
        if (try { !p.getBoolean("defaults_1_21_57_applied", false) } catch (e: Exception) { true }) {
            p.edit()
                .putInt("hijri_shift", -1)
                .putInt("layout", 0)
                .putBoolean("layout_main_plain", true)
                .putBoolean("show_rate", true)
                .putBoolean("show_gold", true)
                .putBoolean("show_usage", true)
                .putBoolean("defaults_1_21_57_applied", true)
                .commit()
        }
        // The 1.21.57 migration only reset the global layout; widgets that had their
        // own saved layout kept the old one, so they never got the main layout (and
        // the gold line that belongs to it). Reset every placed widget's layout
        // once as well — a separate marker, so installs that already ran the first
        // migration are fixed too, and later manual choices are preserved.
        if (try { !p.getBoolean("defaults_widget_layout_applied", false) } catch (e: Exception) { true }) {
            try { WidgetPrefs.resetLayouts(context) } catch (e: Exception) { }
            p.edit().putBoolean("defaults_widget_layout_applied", true).commit()
        }
        return p
    }

    fun showWeather(context: Context) = prefs(context).getBoolean("show_weather", true)

    fun setShowWeather(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("show_weather", value).apply()
    }

    fun showUsage(context: Context) = prefs(context).getBoolean("show_usage", true)

    fun setShowUsage(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("show_usage", value).apply()
    }

    fun showRate(context: Context) = prefs(context).getBoolean("show_rate", true)

    fun setShowRate(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("show_rate", value).apply()
    }

    /** How the status-bar icon looks: 0 code above the speed, 1 country only when not in Iran (default), 2 bigger speed, 3 alternating. */
    fun iconStyle(context: Context): Int = prefs(context).getInt("icon_style2", 1).coerceIn(0, 3)

    fun setIconStyle(context: Context, value: Int) {
        prefs(context).edit().putInt("icon_style2", value.coerceIn(0, 3)).apply()
    }

    fun showGold(context: Context) = prefs(context).getBoolean("show_gold", true)

    fun setShowGold(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("show_gold", value).apply()
    }

    /** Days added to the lunar date (-2..2): the Iranian calendar is often a day behind the Saudi one the phone uses. */
    fun hijriShift(context: Context): Int = prefs(context).getInt("hijri_shift", -1).coerceIn(-2, 2)

    fun setHijriShift(context: Context, value: Int) {
        prefs(context).edit().putInt("hijri_shift", value.coerceIn(-2, 2)).apply()
    }

    fun showDate(context: Context) = prefs(context).getBoolean("show_date", true)

    fun setShowDate(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("show_date", value).apply()
    }

    /** Live speed (and weather / volume) in a notification, with the icon in the status bar. */
    fun showSpeedNotice(context: Context) = prefs(context).getBoolean("show_speed_notice", true)

    fun setShowSpeedNotice(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("show_speed_notice", value).apply()
    }

    /** A second notification whose status-bar icon is the country code. */
    fun showFlagNotice(context: Context) = prefs(context).getBoolean("show_flag_notice", false)

    fun setShowFlagNotice(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("show_flag_notice", value).apply()
    }

    /** One short line only: no weather / volume text under the speed. */

    /** Background style of the widget: 0 follows the phone (light / dark), then dark, light, glass, blue, green. */
    fun theme(context: Context) = prefs(context).getInt("theme", 0).coerceIn(0, 5)

    /** 0 = the original layout, 1..2 = the coloured tile layouts (first, second), 3..4 = the glass layouts (third, fourth). */
    fun layout(context: Context): Int {
        val p = prefs(context)
        if (!p.getBoolean("layout_main_plain", false)) {   // the plain layout is the main one again: start with it once
            p.edit().putInt("layout", 0).putBoolean("layout_main_plain", true).apply()
        }
        return p.getInt("layout", 0).let { if (it in 0..4) it else 0 }
    }

    fun setLayout(context: Context, value: Int) {
        prefs(context).edit().putInt("layout", value.coerceIn(0, 4)).apply()
    }

    /** "fa" (default) or "en": the language of the app's own screens. */
    fun language(context: Context): String = if (prefs(context).getString("language", "fa") == "en") "en" else "fa"

    fun setLanguage(context: Context, value: String) {
        prefs(context).edit().putString("language", value).apply()
    }

    /** App theme: 0 dark (default, as before), 1 light, 2 follow the phone. */
    fun appTheme(context: Context): Int = prefs(context).getInt("app_theme", 0).coerceIn(0, 2)

    fun setAppTheme(context: Context, value: Int) {
        prefs(context).edit().putInt("app_theme", value.coerceIn(0, 2)).apply()
    }

    /** The same context, with the language and the app theme (dark / light / phone) chosen in the app. */
    fun localized(base: Context): Context {
        val config = android.content.res.Configuration(base.resources.configuration)
        val locale = java.util.Locale(language(base))
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        val night = when (appTheme(base)) {
            0 -> android.content.res.Configuration.UI_MODE_NIGHT_YES
            1 -> android.content.res.Configuration.UI_MODE_NIGHT_NO
            else -> config.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        }
        config.uiMode = (config.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        return base.createConfigurationContext(config)
    }

    // ---- beep: five times, each with its own days of the week (bit 0 = Sunday ... bit 6 = Saturday)
    fun beepOn(context: Context, slot: Int) = prefs(context).getBoolean("beep_on_$slot", false)
    fun beepHour(context: Context, slot: Int) = prefs(context).getInt("beep_h_$slot", 8).coerceIn(0, 23)
    fun beepMinute(context: Context, slot: Int) = prefs(context).getInt("beep_m_$slot", 0).coerceIn(0, 59)
    fun beepDays(context: Context, slot: Int) = prefs(context).getInt("beep_d_$slot", 0x7F) and 0x7F

    fun setBeepOn(context: Context, slot: Int, value: Boolean) {
        prefs(context).edit().putBoolean("beep_on_$slot", value).apply()
    }

    fun setBeepTime(context: Context, slot: Int, hour: Int, minute: Int) {
        prefs(context).edit().putInt("beep_h_$slot", hour.coerceIn(0, 23)).putInt("beep_m_$slot", minute.coerceIn(0, 59)).apply()
    }

    fun setBeepDays(context: Context, slot: Int, mask: Int) {
        prefs(context).edit().putInt("beep_d_$slot", mask and 0x7F).apply()
    }

    // ---- the lines in the notification, always in this fixed order
    private val NOTICE_KEYS = listOf("temp", "date", "prayer", "usage", "rate")

    private fun noticeKeyOn(context: Context, key: String) = when (key) {
        "temp" -> noticeTemp(context)
        "date" -> noticeDate(context)
        "rate" -> noticeRate(context)
        "usage" -> noticeUsage(context)
        else -> noticePrayer(context)
    }

    /** The ticked lines, in the fixed order: temperature, date, prayer call, data usage, dollar rate. */
    fun noticeOrder(context: Context): List<String> = NOTICE_KEYS.filter { noticeKeyOn(context, it) }

    /** Which of the beep melodies is chosen (0..19). */
    fun beepSound(context: Context) = prefs(context).getInt("beep_sound", 0).coerceIn(0, 20)

    fun setBeepSound(context: Context, value: Int) {
        prefs(context).edit().putInt("beep_sound", value.coerceIn(0, 20)).apply()
    }

    fun beepEnabled(context: Context) = prefs(context).getBoolean("beep_enabled", false)

    fun setBeepEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("beep_enabled", value).apply()
    }

    /** The prayer-call sound for one call ("azan_fajr", "azan_dhuhr", "azan_maghrib"); off by default. */
    fun azanSound(context: Context, key: String) = prefs(context).getBoolean("azan_sound_$key", false)

    fun setAzanSound(context: Context, key: String, value: Boolean) {
        prefs(context).edit().putBoolean("azan_sound_$key", value).apply()
    }

    /** The prayer-call alarm last handed to Android (moment + call key), so the periodic
     *  check can tell whether the next call is already armed. 0/"" when none is armed. */
    fun azanAlarmTime(context: Context) = prefs(context).getLong("azan_alarm_time", 0L)
    fun azanAlarmKey(context: Context) = prefs(context).getString("azan_alarm_key", "") ?: ""

    fun setAzanAlarm(context: Context, time: Long, key: String) {
        prefs(context).edit().putLong("azan_alarm_time", time).putString("azan_alarm_key", key).apply()
    }

    /** A sound file picked from the phone (sound number 20). */
    fun beepCustomUri(context: Context): String = prefs(context).getString("beep_custom_uri", "") ?: ""
    fun beepCustomName(context: Context): String = prefs(context).getString("beep_custom_name", "") ?: ""

    fun setBeepCustom(context: Context, uri: String, name: String) {
        prefs(context).edit().putString("beep_custom_uri", uri).putString("beep_custom_name", name).apply()
    }

    /** True after the first time the app was opened (the notification is switched on then, once). */
    /** The slim "add widget" row on the home page: once closed there, it never comes back. */
    fun widgetRowDismissed(context: Context) = prefs(context).getBoolean("widget_row_dismissed", false)

    fun setWidgetRowDismissed(context: Context) {
        prefs(context).edit().putBoolean("widget_row_dismissed", true).apply()
    }

    fun firstRunDone(context: Context) = prefs(context).getBoolean("first_run_done", false)

    fun setFirstRunDone(context: Context) {
        prefs(context).edit().putBoolean("first_run_done", true).apply()
    }

    /** Independent widget ticks: the clock and the flag/country, each shown only when ticked. */
    fun showClock(context: Context) = prefs(context).getBoolean("show_clock", false)

    fun setShowClock(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("show_clock", value).apply()
    }

    /** Migrates the old either/or choice: clock chosen meant no flag, and vice versa. */
    fun showFlag(context: Context) = prefs(context).getBoolean("show_flag", !showClock(context))

    fun setShowFlag(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("show_flag", value).apply()
    }

    fun setTheme(context: Context, value: Int) {
        prefs(context).edit().putInt("theme", value.coerceIn(0, 5)).apply()
    }

    // ---- widget: more things to show
    fun showAqi(context: Context) = prefs(context).getBoolean("show_aqi", true)

    fun setShowAqi(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("show_aqi", value).apply()
    }

    fun showPrayer(context: Context) = prefs(context).getBoolean("show_prayer", false)

    fun setShowPrayer(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("show_prayer", value).apply()
    }

    // ---- notification: what the text under the speed holds
    fun noticeTemp(context: Context) = prefs(context).getBoolean("notice_temp", true)

    fun setNoticeTemp(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("notice_temp", value).apply()
    }

    fun noticeDate(context: Context) = prefs(context).getBoolean("notice_date", true)

    fun setNoticeDate(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("notice_date", value).apply()
    }

    fun noticeRate(context: Context) = prefs(context).getBoolean("notice_rate", true)

    fun setNoticeRate(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("notice_rate", value).apply()
    }

    fun noticeUsage(context: Context) = prefs(context).getBoolean("notice_usage", true)

    fun setNoticeUsage(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("notice_usage", value).apply()
    }

    fun noticePrayer(context: Context) = prefs(context).getBoolean("notice_prayer", false)

    fun setNoticePrayer(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("notice_prayer", value).apply()
    }

    /** The master switch for the notification bar. Before it existed: on when speed or flag was on. */
    fun noticeEnabled(context: Context): Boolean {
        val p = prefs(context)
        return if (p.contains("notice_enabled")) p.getBoolean("notice_enabled", false)
        else showSpeedNotice(context) || showFlagNotice(context)
    }

    fun setNoticeEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("notice_enabled", value).apply()
    }

    fun anyNotice(context: Context) = noticeEnabled(context)

    fun cityName(context: Context): String = prefs(context).getString("city_name", "") ?: ""

    fun cityLat(context: Context): Double? = prefs(context).getString("city_lat", null)?.toDoubleOrNull()

    fun cityLon(context: Context): Double? = prefs(context).getString("city_lon", null)?.toDoubleOrNull()

    fun hasCity(context: Context) = cityLat(context) != null && cityLon(context) != null

    fun setCity(context: Context, name: String, lat: Double, lon: Double) {
        prefs(context).edit()
            .putString("city_name", name)
            .putString("city_lat", lat.toString())
            .putString("city_lon", lon.toString())
            .apply()
        Weather.clear(context)  // the old city's temperature must not be shown for the new one
    }


    // ------------------------------------------------------------------ alerts
    /** The alert when the battery is full (on by default). */
    fun chargeAlert(context: Context) = prefs(context).getBoolean("charge_alert", true)

    fun setChargeAlert(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("charge_alert", value).apply()
    }

    /** The alert when rain or snow is coming in the next hours (on by default). */
    fun rainAlert(context: Context) = prefs(context).getBoolean("rain_alert", true)

    fun setRainAlert(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("rain_alert", value).apply()
    }

    // ------------------------------------------------------------------ backup
    // Only these keys may travel in a backup file. Anything else in the file is
    // ignored, and every value is type- and range-checked before it is stored, so
    // a damaged or foreign file can neither crash the app nor put it in a loop.
    // Temporary state (the armed azan alarm, migration markers, first-run flags,
    // the dead notice-order key) is never exported.
    private val BACKUP_BOOLEANS = setOf(
        "show_weather", "show_usage", "show_rate", "show_gold", "show_date",
        "show_speed_notice", "show_flag_notice", "show_clock", "show_flag", "show_aqi", "show_prayer",
        "notice_temp", "notice_date", "notice_rate", "notice_usage", "notice_prayer",
        "notice_enabled", "beep_enabled", "charge_alert", "rain_alert",
        "widget_row_dismissed", "layout_main_plain",
    )
    private val BACKUP_INTS = mapOf(   // key -> allowed range
        "icon_style2" to 0..3, "hijri_shift" to -2..2, "theme" to 0..5, "layout" to 0..4,
        "app_theme" to 0..2, "beep_sound" to 0..20, "azan_volume" to 0..100,
    )
    private val BACKUP_STRINGS = setOf("language", "city_name", "city_lat", "city_lon", "beep_custom_uri", "beep_custom_name")

    private fun backupKeyAllowed(key: String): Boolean =
        key in BACKUP_BOOLEANS || key in BACKUP_INTS || key in BACKUP_STRINGS ||
            key == "notice_interval" ||
            Regex("beep_(on|h|m|d)_[0-4]").matches(key) ||
            Regex("azan_sound_azan_(fajr|dhuhr|maghrib)").matches(key)

    /** One validated value from a backup item, or null when it must be skipped. Types must match exactly. */
    private fun validatedBackupValue(key: String, item: org.json.JSONObject): Any? {
        if (!backupKeyAllowed(key)) return null
        val bool = item.opt("b") as? Boolean
        val int = (item.opt("i") as? Number)?.let {
            val d = it.toDouble()
            if (d == Math.floor(d) && d >= Int.MIN_VALUE && d <= Int.MAX_VALUE) d.toInt() else null
        }
        val string = item.opt("s") as? String
        return when {
            key in BACKUP_BOOLEANS || key.startsWith("beep_on_") || key.startsWith("azan_sound_") -> bool
            key == "notice_interval" -> int?.takeIf { it == 1 || it == 2 || it == 5 }
            key in BACKUP_INTS -> int?.takeIf { it in BACKUP_INTS.getValue(key) }
            key.startsWith("beep_h_") -> int?.takeIf { it in 0..23 }
            key.startsWith("beep_m_") -> int?.takeIf { it in 0..59 }
            key.startsWith("beep_d_") -> int?.takeIf { it in 0..0x7F }
            key == "language" -> string?.takeIf { it == "fa" || it == "en" }
            key == "city_lat" -> string?.toDoubleOrNull()?.takeIf { it in -90.0..90.0 }?.toString()
            key == "city_lon" -> string?.toDoubleOrNull()?.takeIf { it in -180.0..180.0 }?.toString()
            key == "city_name" -> string?.takeIf { it.length <= 100 }
            key == "beep_custom_uri" -> string?.takeIf { it.length <= 1000 }
            key == "beep_custom_name" -> string?.takeIf { it.length <= 200 }
            else -> null
        }
    }

    private fun encodeValue(value: Any): org.json.JSONObject? {
        val item = org.json.JSONObject()
        when (value) {
            is Boolean -> item.put("b", value)
            is Int -> item.put("i", value)
            is Long -> item.put("l", value)
            is Float -> item.put("f", value.toDouble())
            is String -> item.put("s", value)
            else -> return null
        }
        return item
    }

    /** All the choices as one text (for the backup file), per-widget settings included. */
    fun exportJson(context: Context): String {
        val out = org.json.JSONObject()
        for ((key, value) in prefs(context).all) {
            if (value == null || !backupKeyAllowed(key)) continue
            encodeValue(value)?.let { out.put(key, it) }
        }
        val widgets = org.json.JSONObject()
        for ((key, value) in WidgetPrefs.allEntries(context)) {
            if (value == null || validatedWidgetValue(key, value) == null) continue
            encodeValue(value)?.let { widgets.put(key, it) }
        }
        if (widgets.length() > 0) out.put("__widgets__", widgets)
        return out.toString()
    }

    /** A per-widget entry from a backup, checked; null when it must be skipped. */
    private fun validatedWidgetValue(key: String, value: Any): Any? {
        val match = Regex("w_(\\d+)_(layout|theme|city_name|city_lat|city_lon|city_follow)").matchEntire(key)
            ?: return null
        return when (match.groupValues[2]) {
            "layout" -> (value as? Int)?.takeIf { it in 0..4 }
            "theme" -> (value as? Int)?.takeIf { it in 0..5 }
            "city_follow" -> value as? Boolean
            "city_name" -> (value as? String)?.takeIf { it.length <= 100 }
            "city_lat" -> (value as? String)?.toDoubleOrNull()?.takeIf { it in -90.0..90.0 }?.toString()
            "city_lon" -> (value as? String)?.toDoubleOrNull()?.takeIf { it in -180.0..180.0 }?.toString()
            else -> null
        }
    }

    private fun decodeWidgetValue(key: String, item: org.json.JSONObject): Any? {
        val raw: Any = (item.opt("b") as? Boolean)
            ?: (item.opt("i") as? Number)?.let {
                val d = it.toDouble()
                if (d == Math.floor(d) && d >= Int.MIN_VALUE && d <= Int.MAX_VALUE) d.toInt() else null
            }
            ?: (item.opt("s") as? String)
            ?: return null
        return validatedWidgetValue(key, raw)
    }

    /**
     * Puts the choices of a backup file back. False when the text is not a usable
     * backup (nothing is changed then). Unknown or out-of-range values are skipped,
     * never stored. Call from a background thread.
     */
    fun importJson(context: Context, text: String): Boolean {
        return try {
            if (text.length > 1_000_000) return false
            val json = org.json.JSONObject(text)
            // validate everything first; only then touch the saved choices
            val values = LinkedHashMap<String, Any>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key == "__widgets__") continue
                val item = json.optJSONObject(key) ?: continue
                validatedBackupValue(key, item)?.let { values[key] = it }
            }
            // a city is only restored whole: half a coordinate pair is dropped
            if ((values.containsKey("city_lat")) != (values.containsKey("city_lon"))) {
                values.remove("city_lat"); values.remove("city_lon"); values.remove("city_name")
            }
            var widgetValues: Map<String, Any>? = null
            json.optJSONObject("__widgets__")?.let { widgets ->
                val map = LinkedHashMap<String, Any>()
                val widgetKeys = widgets.keys()
                while (widgetKeys.hasNext()) {
                    val key = widgetKeys.next()
                    val item = widgets.optJSONObject(key) ?: continue
                    decodeWidgetValue(key, item)?.let { map[key] = it }
                }
                widgetValues = map
            }
            if (values.isEmpty() && widgetValues.isNullOrEmpty()) return false
            val edit = prefs(context).edit()
            edit.clear()
            for ((key, value) in values) {
                when (value) {
                    is Boolean -> edit.putBoolean(key, value)
                    is Int -> edit.putInt(key, value)
                    is String -> edit.putString(key, value)
                }
            }
            // restoring a backup must not re-run the forced-defaults migrations,
            // and the armed-alarm record of the old settings must not survive
            edit.putBoolean("first_run_done", true)   // restoring must not replay the first-run defaults
            edit.putBoolean("defaults_1_21_57_applied", true)
            edit.putBoolean("defaults_widget_layout_applied", true)
            edit.remove("azan_alarm_time")
            edit.remove("azan_alarm_key")
            edit.remove("notice_order")
            if (!edit.commit()) return false
            widgetValues?.let { WidgetPrefs.replaceAll(context, it) }
            // the restored city/shift take effect at once: no stale weather, and the
            // lunar-date shift is reloaded instead of keeping the old one in memory
            try { Weather.clear(context) } catch (e: Exception) { }
            PersianDate.hijriShift = hijriShift(context)
            true
        } catch (e: Exception) {
            false
        }
    }

    /** How loud the "Allahu Akbar" is, 0..100 (a share of the alarm volume of the phone). */
    /** How often the notification redraws, in seconds (1, 2 or 5): longer means less battery. */
    fun noticeIntervalSec(context: Context): Int =
        prefs(context).getInt("notice_interval", 1).let { if (it == 2 || it == 5) it else 1 }

    fun setNoticeIntervalSec(context: Context, value: Int) {
        prefs(context).edit().putInt("notice_interval", value).apply()
    }

    fun azanVolume(context: Context) = prefs(context).getInt("azan_volume", 100).coerceIn(0, 100)

    fun setAzanVolume(context: Context, value: Int) {
        prefs(context).edit().putInt("azan_volume", value.coerceIn(0, 100)).apply()
    }

    /** The city with its province: "Karaj - Alborz" (just the city when the province is unknown or the same). */
    fun cityLabel(context: Context): String {
        val city = cityName(context)
        if (city.isEmpty()) return ""
        val province = NearCity.province(city, cityLat(context), cityLon(context))
        return if (province.isEmpty() || province == city) city else "$city - $province"
    }
}
