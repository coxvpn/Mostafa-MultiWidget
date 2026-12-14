package app.myipwidget

import android.app.Activity
import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/** The two pop-ups behind the cards of the first page: the dollar chart and the weather forecast. */
object DetailDialogs {
    private fun dp(activity: Activity, value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private fun text(activity: Activity, value: String, size: Float, bold: Boolean = false, alpha: Float = 1f) =
        TextView(activity).apply {
            text = value
            textSize = size
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            this.alpha = alpha
        }

    private fun page(activity: Activity): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(activity, 20), dp(activity, 8), dp(activity, 20), dp(activity, 4))
    }

    private fun open(
        activity: Activity, title: String, body: LinearLayout,
        neutralText: String? = null, onNeutral: (() -> Unit)? = null,
    ): AlertDialog {
        val builder = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(ScrollView(activity).apply { addView(body) })
            .setPositiveButton(R.string.detail_close, null)
        if (neutralText != null && onNeutral != null) builder.setNeutralButton(neutralText) { _, _ -> onNeutral() }
        return builder.show()
    }

    // ------------------------------------------------------------ prices of currencies and gold
    fun showPrices(activity: Activity) {
        val body = page(activity)
        val dialog = open(activity, activity.getString(R.string.prices_title), body, activity.getString(R.string.prices_chart_button)) { showRate(activity) }
        loadPrices(activity, body) { dialog.isShowing }
    }

    /** The prices list is put into [body] (a dialog or a tab) and refreshed from the net while [alive] is true. */
    fun loadPrices(activity: Activity, body: LinearLayout, alive: () -> Boolean) {
        fun render(p: Prices) {
            body.removeAllViews()
            if (p.isEmpty()) { body.addView(text(activity, activity.getString(R.string.prices_none), 14f)); return }
            p.updated?.let { body.addView(text(activity, activity.getString(R.string.prices_updated, it), 12f, alpha = 0.7f)) }
            for (group in p.groups) {
                if (group.lines.isEmpty()) continue
                body.addView(text(activity, activity.getString(group.titleRes), 15f, true).apply { setPadding(0, dp(activity, 14), 0, dp(activity, 4)) })
                for (line in group.lines) {
                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, dp(activity, 5), 0, dp(activity, 5))
                    }
                    row.addView(text(activity, line.label, 14f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f))
                    row.addView(
                        text(activity, line.value + (if (line.unit.isEmpty()) "" else " " + line.unit), 14f, true).apply { gravity = Gravity.END },
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                    )
                    body.addView(row)
                }
            }
        }
        render(Rate.savedPrices(activity))
        Thread {
            val fresh = IpLookup.httpGet(Rate.URL, 600_000)?.let { Rate.prices(it) }
            if (fresh != null && !fresh.isEmpty()) Rate.savePrices(activity.applicationContext, fresh)
            activity.runOnUiThread {
                if (activity.isFinishing || !alive()) return@runOnUiThread
                if (fresh != null && !fresh.isEmpty()) render(fresh)
            }
        }.start()
    }

    // ------------------------------------------------------------ the apps that used the most data today
    fun showTopApps(activity: Activity, onGrant: () -> Unit) {
        val body = page(activity)
        body.addView(text(activity, activity.getString(R.string.forecast_loading), 14f))
        val dialog = open(activity, activity.getString(R.string.section_top_apps), body)
        Thread {
            val list = Usage.topApps(activity.applicationContext, 10)
            val icons = list.map { app ->
                try { app.pkg?.let { activity.packageManager.getApplicationIcon(it) } } catch (e: Exception) { null }
            }
            activity.runOnUiThread {
                if (activity.isFinishing || !dialog.isShowing) return@runOnUiThread
                body.removeAllViews()
                if (list.isEmpty()) {
                    val access = Usage.hasAccess(activity)
                    body.addView(text(activity, activity.getString(if (access) R.string.top_apps_none else R.string.usage_no_access), 14f))
                    if (!access) {
                        body.addView(android.widget.Button(activity).apply {
                            text = activity.getString(R.string.week_grant)
                            setOnClickListener { dialog.dismiss(); onGrant() }
                        })
                    }
                    return@runOnUiThread
                }
                for ((i, app) in list.withIndex()) {
                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        layoutDirection = View.LAYOUT_DIRECTION_LTR
                        setPadding(0, dp(activity, 8), 0, dp(activity, 8))
                    }
                    row.addView(android.widget.ImageView(activity).apply { setImageDrawable(icons[i]) }, LinearLayout.LayoutParams(dp(activity, 32), dp(activity, 32)))
                    row.addView(
                        text(activity, app.name, 14f).apply {
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            setPadding(dp(activity, 12), 0, dp(activity, 8), 0)
                        },
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                    )
                    row.addView(
                        text(activity, android.text.format.Formatter.formatShortFileSize(activity, app.bytes), 13f, true).apply { gravity = Gravity.END },
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT),
                    )
                    body.addView(row)
                }
            }
        }.start()
    }

    // ------------------------------------------------------------ the charging history
    private fun fa(text: String): String = text.map { if (it in '0'..'9') '\u06F0' + (it - '0') else it }.joinToString("")

    private fun clockText(ms: Long): String {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = ms }
        return fa(String.format(Locale.US, "%02d:%02d", cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE)))
    }

    private fun dayText(ms: Long): String {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = ms }
        val j = PersianDate.fromGregorian(cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1, cal.get(java.util.Calendar.DAY_OF_MONTH))
        return fa(j.third.toString()) + " " + PersianDate.monthName(j.second)
    }

    private fun sameDay(a: Long, b: Long): Boolean {
        val x = java.util.Calendar.getInstance().apply { timeInMillis = a }
        val y = java.util.Calendar.getInstance().apply { timeInMillis = b }
        return x.get(java.util.Calendar.YEAR) == y.get(java.util.Calendar.YEAR) && x.get(java.util.Calendar.DAY_OF_YEAR) == y.get(java.util.Calendar.DAY_OF_YEAR)
    }

    private fun durationText(activity: Activity, ms: Long): String {
        val minutes = (ms / 60_000L).toInt()
        return when {
            minutes < 1 -> activity.getString(R.string.duration_under_minute)
            minutes < 60 -> activity.getString(R.string.duration_minutes, fa(minutes.toString()))
            minutes % 60 == 0 -> activity.getString(R.string.duration_hours, fa((minutes / 60).toString()))
            else -> activity.getString(R.string.duration_hours_minutes, fa((minutes / 60).toString()), fa((minutes % 60).toString()))
        }
    }

    private fun sourceText(activity: Activity, plugged: Int): String = when {
        plugged and android.os.BatteryManager.BATTERY_PLUGGED_WIRELESS != 0 -> activity.getString(R.string.charge_type_wireless)
        plugged and android.os.BatteryManager.BATTERY_PLUGGED_USB != 0 -> activity.getString(R.string.charge_type_usb)
        plugged and android.os.BatteryManager.BATTERY_PLUGGED_AC != 0 -> activity.getString(R.string.charge_type_ac)
        else -> activity.getString(R.string.charge_type_other)
    }

    /** For the battery card: the charge that is going on now (if any) and the last finished one, from the history. */
    fun lastChargeLines(activity: Activity): List<String> {
        val sessions = ChargeLog.list(activity)
        val lines = ArrayList<String>()
        sessions.firstOrNull { it.charging }?.let { now ->
            lines.add(activity.getString(R.string.charge_card_now, fa(now.from.toString()), fa(now.to.toString()), clockText(now.start)))
        }
        sessions.firstOrNull { !it.charging }?.let { last ->
            val gained = maxOf(last.to - last.from, 0)
            lines.add(
                activity.getString(
                    R.string.charge_card_last, dayText(last.start) + " " + clockText(last.start),
                    fa(last.from.toString()), fa(last.to.toString()), fa(gained.toString()), durationText(activity, last.end - last.start),
                ),
            )
        }
        return lines
    }

    private fun faNum(value: Double): String = fa(String.format(Locale.US, "%.1f", value)).replace('.', '\u066B')

    private fun section(activity: Activity, title: String): TextView =
        text(activity, title, 15f, true).apply { setTextColor(0xFF8AB4F8.toInt()); setPadding(0, dp(activity, 14), 0, dp(activity, 4)) }

    private fun gapText(activity: Activity, gap: ChargeStats.Gap, ofText: Int): String =
        activity.getString(ofText, fa(gap.fromLevel.toString()), fa(gap.toLevel.toString()), durationText(activity, gap.ms), faNum(gap.perHour))

    /**
     * The charging history: the battery's health, the habit of charging, the use between charges, and the last 10 charges
     * (the newest first; the one that is charging now says "Charging" and is completed when the charger is pulled out).
     */
    fun showChargeLog(activity: Activity) {
        ChargeLog.observe(activity.applicationContext, null, late = true)   // bring the history up to date first
        val body = page(activity)
        val sessions = ChargeLog.list(activity)
        val finished = sessions.filter { !it.charging }
        val now = System.currentTimeMillis()

        // 1) the health of the battery: only what this phone tells
        BatteryHealth.read(activity)?.let { h ->
            val lines = ArrayList<String>()
            val state = when (h.state) {
                android.os.BatteryManager.BATTERY_HEALTH_GOOD -> R.string.bh_good
                android.os.BatteryManager.BATTERY_HEALTH_OVERHEAT -> R.string.bh_overheat
                android.os.BatteryManager.BATTERY_HEALTH_DEAD -> R.string.bh_dead
                android.os.BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> R.string.bh_overvoltage
                android.os.BatteryManager.BATTERY_HEALTH_COLD -> R.string.bh_cold
                android.os.BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> R.string.bh_failure
                else -> 0
            }
            if (state != 0) lines.add(activity.getString(R.string.bh_state, activity.getString(state)))
            h.soh?.let { lines.add(activity.getString(R.string.bh_soh, fa(it.toString()))) }
            h.cycles?.let { lines.add(activity.getString(R.string.bh_cycles, fa(it.toString()))) }
            h.capacityMah?.let { lines.add(activity.getString(R.string.bh_capacity, fa(it.toString()))) }
            h.tempC?.let { lines.add(activity.getString(R.string.bh_temp, faNum(it))) }
            if (lines.isNotEmpty()) {
                body.addView(section(activity, activity.getString(R.string.bh_title)).apply { setPadding(0, dp(activity, 4), 0, dp(activity, 4)) })
                lines.forEach { body.addView(text(activity, it, 13f).apply { setPadding(0, dp(activity, 1), 0, dp(activity, 1)) }) }
                body.addView(text(activity, activity.getString(R.string.bh_note), 11f, alpha = 0.65f).apply { setPadding(0, dp(activity, 4), 0, 0) })
            }
        }

        // 2) the habit of charging (from the finished charges in the history)
        ChargeStats.habit(finished)?.let { habit ->
            body.addView(section(activity, activity.getString(R.string.habit_title)))
            body.addView(text(activity, activity.getString(R.string.habit_line, fa(habit.start.toString()), fa(habit.end.toString()), fa(habit.count.toString())), 13f))
            if (habit.tips and 1 != 0) body.addView(text(activity, activity.getString(R.string.habit_tip_high), 13f).apply { setTextColor(0xFFE0A100.toInt()); setPadding(0, dp(activity, 4), 0, 0) })
            if (habit.tips and 2 != 0) body.addView(text(activity, activity.getString(R.string.habit_tip_low), 13f).apply { setTextColor(0xFFE0A100.toInt()); setPadding(0, dp(activity, 4), 0, 0) })
            if (habit.tips == 0) body.addView(text(activity, activity.getString(R.string.habit_tip_ok), 13f).apply { setTextColor(0xFF27AE60.toInt()); setPadding(0, dp(activity, 4), 0, 0) })
            body.addView(text(activity, activity.getString(R.string.habit_general), 11f, alpha = 0.65f).apply { setPadding(0, dp(activity, 4), 0, 0) })
        }

        // 3) the use between charges: how fast the battery went down, and how long it lasts at that speed
        val gaps = (0 until sessions.size).mapNotNull { ChargeStats.gapBefore(sessions, it) }
        val levelNow = ChargeInfo.read(activity)?.level
        val sinceLast = if (levelNow != null) ChargeStats.gapNow(sessions, levelNow, now) else null
        val average = ChargeStats.averagePerHour(gaps)
        if (average != null || sinceLast != null) {
            body.addView(section(activity, activity.getString(R.string.drain_title)))
            if (sinceLast != null) body.addView(text(activity, gapText(activity, sinceLast, R.string.drain_since), 13f))
            if (average != null) {
                body.addView(text(activity, activity.getString(R.string.drain_average, faNum(average), fa(Math.round(100.0 / average).toString())), 13f).apply { setPadding(0, dp(activity, 3), 0, 0) })
            }
        }

        // 4) the last 10 charges
        body.addView(section(activity, activity.getString(R.string.charge_log_title)))
        if (sessions.isEmpty()) body.addView(text(activity, activity.getString(R.string.charge_log_none), 14f))
        for ((index, session) in sessions.withIndex()) {
            val gained = maxOf(session.to - session.from, 0)
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(activity, 8), 0, dp(activity, 8))
            }
            if (session.charging) {
                row.addView(text(activity, activity.getString(R.string.charge_log_charging), 14f, true).apply { setTextColor(0xFF27AE60.toInt()) })
                row.addView(text(activity, dayText(session.start) + "  " + clockText(session.start), 14f, true).apply { setPadding(0, dp(activity, 2), 0, 0) })
                row.addView(text(activity, activity.getString(R.string.charge_log_line_now, fa(session.from.toString()), fa(session.to.toString()), fa(gained.toString())), 13f).apply { setPadding(0, dp(activity, 2), 0, 0) })
                row.addView(text(activity, durationText(activity, now - session.start) + "  \u2022  " + sourceText(activity, session.source), 12f, alpha = 0.7f).apply { setPadding(0, dp(activity, 2), 0, 0) })
            } else {
                val range = dayText(session.start) + "  " + clockText(session.start) + "  \u2192  " +
                    (if (sameDay(session.start, session.end)) "" else dayText(session.end) + "  ") + clockText(session.end)
                row.addView(text(activity, range, 14f, true))
                row.addView(text(activity, activity.getString(R.string.charge_log_line, fa(session.from.toString()), fa(session.to.toString()), fa(gained.toString())), 13f).apply { setPadding(0, dp(activity, 2), 0, 0) })
                row.addView(text(activity, durationText(activity, session.end - session.start) + "  \u2022  " + sourceText(activity, session.source), 12f, alpha = 0.7f).apply { setPadding(0, dp(activity, 2), 0, 0) })
            }
            ChargeStats.gapBefore(sessions, index)?.let { gap ->
                row.addView(text(activity, gapText(activity, gap, R.string.drain_gap), 12f, alpha = 0.7f).apply { setPadding(0, dp(activity, 2), 0, 0) })
            }
            body.addView(row)
            body.addView(View(activity).apply { setBackgroundColor(0x22808080) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
        }
        if (finished.isNotEmpty()) {
            val averageGain = finished.map { maxOf(it.to - it.from, 0) }.average()
            body.addView(text(activity, activity.getString(R.string.charge_log_summary, fa(finished.size.toString()), fa(Math.round(averageGain).toString())), 12f, alpha = 0.7f).apply {
                setPadding(0, dp(activity, 10), 0, 0)
            })
        }
        open(activity, activity.getString(R.string.charge_log_title), body, activity.getString(R.string.charge_log_clear)) {
            AlertDialog.Builder(activity)
                .setMessage(R.string.charge_log_clear_ask)
                .setPositiveButton(R.string.charge_log_clear) { _, _ ->
                    ChargeLog.clear(activity)
                    android.widget.Toast.makeText(activity, R.string.charge_log_cleared, android.widget.Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    // ------------------------------------------------------------ the last 7 days of data use
    fun showWeek(activity: Activity, onGrant: () -> Unit) {
        val body = page(activity)
        body.addView(text(activity, activity.getString(R.string.forecast_loading), 14f))
        val dialog = open(activity, activity.getString(R.string.week_title), body)
        Thread {
            val days = Usage.history(activity.applicationContext, 7)
            activity.runOnUiThread {
                if (activity.isFinishing || !dialog.isShowing) return@runOnUiThread
                body.removeAllViews()
                if (days.isEmpty()) {
                    body.addView(text(activity, activity.getString(R.string.usage_no_access), 14f))
                    body.addView(android.widget.Button(activity).apply {
                        text = activity.getString(R.string.week_grant)
                        setOnClickListener { dialog.dismiss(); onGrant() }
                    })
                    return@runOnUiThread
                }
                fun size(bytes: Long) = if (bytes < 0L) "-" else android.text.format.Formatter.formatShortFileSize(activity, bytes)
                fun cell(value: String, bold: Boolean = false, weight: Float = 1f) =
                    text(activity, value, 12f, bold).apply { gravity = Gravity.END; layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight) }
                val names = activity.resources.getStringArray(R.array.day_short)
                val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_LTR }
                head.addView(text(activity, "", 12f), LinearLayout.LayoutParams(dp(activity, 96), LinearLayout.LayoutParams.WRAP_CONTENT))
                head.addView(cell("Wi-Fi", true)); head.addView(cell("SIM", true)); head.addView(cell(activity.getString(R.string.week_total), true))
                body.addView(head)
                var wifiSum = 0L
                var simSum = 0L
                for (i in days.indices.reversed()) {           // today first
                    val day = days[i]
                    val cal = java.util.Calendar.getInstance().apply { add(java.util.Calendar.DAY_OF_YEAR, -(days.size - 1 - i)) }
                    val wifi = maxOf(0L, day.wifi)
                    val sim = maxOf(0L, day.mobile)
                    wifiSum += wifi
                    simSum += sim
                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        layoutDirection = View.LAYOUT_DIRECTION_LTR
                        setPadding(0, dp(activity, 6), 0, dp(activity, 6))
                    }
                    val label = names[cal.get(java.util.Calendar.DAY_OF_WEEK) % 7] + "  " +
                        String.format(Locale.US, "%02d/%02d", cal.get(java.util.Calendar.MONTH) + 1, cal.get(java.util.Calendar.DAY_OF_MONTH))
                    row.addView(text(activity, label, 12f, true), LinearLayout.LayoutParams(dp(activity, 96), LinearLayout.LayoutParams.WRAP_CONTENT))
                    row.addView(cell(size(wifi))); row.addView(cell(size(sim))); row.addView(cell(size(wifi + sim), true))
                    body.addView(row)
                }
                val sum = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutDirection = View.LAYOUT_DIRECTION_LTR
                    setPadding(0, dp(activity, 10), 0, dp(activity, 4))
                }
                sum.addView(text(activity, activity.getString(R.string.week_total), 13f, true), LinearLayout.LayoutParams(dp(activity, 96), LinearLayout.LayoutParams.WRAP_CONTENT))
                sum.addView(cell(size(wifiSum), true)); sum.addView(cell(size(simSum), true)); sum.addView(cell(size(wifiSum + simSum), true))
                body.addView(sum)
            }
        }.start()
    }

    // ------------------------------------------------------------ dollar
    fun showRate(activity: Activity) {
        val body = page(activity)
        val dialog = open(activity, activity.getString(R.string.rate_dialog_title), body)
        loadRateChart(activity, body) { dialog.isShowing }
    }

    /** The dollar chart is put into [body] (a dialog or a tab) and refreshed from the net while [alive] is true. */
    fun loadRateChart(activity: Activity, body: LinearLayout, alive: () -> Boolean) {
        val chart = LineChart(activity).apply { textColor = 0xFF888888.toInt() }
        val stats = text(activity, "", 14f, true)
        val note = text(activity, activity.getString(R.string.rate_dialog_note), 12f, alpha = 0.7f)
        body.addView(chart, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(activity, 170)))
        stats.layoutDirection = View.LAYOUT_DIRECTION_LTR
        stats.gravity = Gravity.CENTER
        stats.setPadding(0, dp(activity, 10), 0, dp(activity, 6))
        body.addView(stats)
        note.gravity = Gravity.CENTER
        body.addView(note)

        fun render(list: List<Long>) {
            val values = list.takeLast(30)
            if (values.size < 2) {
                chart.visibility = View.GONE
                stats.text = activity.getString(R.string.rate_none)
                return
            }
            chart.visibility = View.VISIBLE
            chart.values = values.map { it.toDouble() }
            stats.text = String.format(Locale.US, "\u25BC %,d    \u25B2 %,d    $ %,d", values.min(), values.max(), values.last())
        }
        render(Rate.savedHistory(activity))
        Thread {
            val fresh = IpLookup.httpGet(Rate.URL, 600_000)?.let { Rate.history(it) }.orEmpty()
            if (fresh.isNotEmpty()) Rate.saveHistory(activity.applicationContext, fresh)
            activity.runOnUiThread {
                if (activity.isFinishing || !alive()) return@runOnUiThread
                if (fresh.isNotEmpty()) render(fresh.mapNotNull { it.toLongOrNull() })
            }
        }.start()
    }

    // ------------------------------------------------------------ weather
    fun showForecast(activity: Activity) {
        val body = page(activity)
        val dialog = open(activity, activity.getString(R.string.forecast_title) + " \u00B7 " + Prefs.cityName(activity), body)
        loadForecast(activity, body) { dialog.isShowing }
    }

    /** The forecast (next hours and next 7 days) is put into [body] (a dialog or a tab) while [alive] is true. */
    fun loadForecast(activity: Activity, body: LinearLayout, alive: () -> Boolean) {
        val status = text(activity, activity.getString(R.string.forecast_loading), 14f)
        body.addView(status)
        val lat = Prefs.cityLat(activity)
        val lon = Prefs.cityLon(activity)
        if (lat == null || lon == null) { status.text = activity.getString(R.string.forecast_failed); return }
        Thread {
            val forecast = Weather.fetchForecast(lat, lon)
            activity.runOnUiThread {
                if (activity.isFinishing || !alive()) return@runOnUiThread
                if (forecast == null) { status.text = activity.getString(R.string.forecast_failed); return@runOnUiThread }
                body.removeView(status)
                fillForecast(activity, body, forecast)
            }
        }.start()
    }

    private fun fillForecast(activity: Activity, body: LinearLayout, forecast: Forecast) {
        if (forecast.hours.isNotEmpty()) {
            body.addView(text(activity, activity.getString(R.string.forecast_hourly), 14f, true))
            val strip = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                setPadding(0, dp(activity, 6), 0, dp(activity, 10))
            }
            for (hour in forecast.hours) {
                val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                column.addView(text(activity, hour.label, 11f, alpha = 0.7f).apply { gravity = Gravity.CENTER })
                column.addView(text(activity, Weather.symbol(hour.code), 22f).apply { gravity = Gravity.CENTER })
                column.addView(text(activity, hour.temp.toString() + "\u00B0", 14f, true).apply { gravity = Gravity.CENTER })
                strip.addView(column, LinearLayout.LayoutParams(dp(activity, 54), LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            // left to right, opening at the current hour (in the Persian layout a scroll view starts at its right end, i.e. tomorrow)
            body.addView(HorizontalScrollView(activity).apply {
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                isHorizontalScrollBarEnabled = false
                addView(strip)
                post { scrollTo(0, 0) }
            })
        }
        if (forecast.days.isNotEmpty()) {
            body.addView(text(activity, activity.getString(R.string.forecast_daily), 14f, true))
            val names = activity.resources.getStringArray(R.array.day_short)
            for (day in forecast.days) {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutDirection = View.LAYOUT_DIRECTION_LTR
                    setPadding(0, dp(activity, 6), 0, dp(activity, 6))
                }
                row.addView(text(activity, names[day.weekday % 7], 14f, true), LinearLayout.LayoutParams(dp(activity, 56), LinearLayout.LayoutParams.WRAP_CONTENT))
                row.addView(text(activity, day.label, 13f, alpha = 0.7f), LinearLayout.LayoutParams(dp(activity, 56), LinearLayout.LayoutParams.WRAP_CONTENT))
                row.addView(text(activity, Weather.symbol(day.code), 20f), LinearLayout.LayoutParams(dp(activity, 40), LinearLayout.LayoutParams.WRAP_CONTENT))
                row.addView(
                    text(activity, "\u25B2" + day.max + "\u00B0   \u25BC" + day.min + "\u00B0", 14f, true).apply { gravity = Gravity.END },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                body.addView(row)
            }
        }
    }
}
