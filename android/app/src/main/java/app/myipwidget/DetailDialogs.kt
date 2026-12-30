package app.myipwidget

import android.app.Activity
import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/** The pop-ups behind the cards of the first page and the contents of the rate/weather tabs. */
object DetailDialogs {
    private fun dp(activity: Activity, value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private fun text(activity: Activity, value: String, size: Float, bold: Boolean = false, alpha: Float = 1f) =
        TextView(activity).apply {
            text = value
            textSize = size
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            this.alpha = alpha
        }

    /** A bordered card with a soft shadow, so each section stands apart from the page in both themes. */
    private fun card(activity: Activity): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.card_bg)
        elevation = dp(activity, 3).toFloat()
        setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 12))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(activity, 12) }
    }

    private fun divider(activity: Activity): View = View(activity).apply {
        setBackgroundResource(R.drawable.line_soft)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(activity, 1))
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
                        text(activity, IpLookup.clean(app.name, 60), 14f).apply {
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
                body.addView(text(activity, activity.getString(R.string.bh_note), 11f, alpha = 0.85f).apply { setPadding(0, dp(activity, 4), 0, 0) })
            }
        }

        // 2) the habit of charging (from the finished charges in the history)
        ChargeStats.habit(finished)?.let { habit ->
            body.addView(section(activity, activity.getString(R.string.habit_title)))
            body.addView(text(activity, activity.getString(R.string.habit_line, fa(habit.start.toString()), fa(habit.end.toString()), fa(habit.count.toString())), 13f))
            if (habit.tips and 1 != 0) body.addView(text(activity, activity.getString(R.string.habit_tip_high), 13f).apply { setTextColor(0xFFE0A100.toInt()); setPadding(0, dp(activity, 4), 0, 0) })
            if (habit.tips and 2 != 0) body.addView(text(activity, activity.getString(R.string.habit_tip_low), 13f).apply { setTextColor(0xFFE0A100.toInt()); setPadding(0, dp(activity, 4), 0, 0) })
            if (habit.tips == 0) body.addView(text(activity, activity.getString(R.string.habit_tip_ok), 13f).apply { setTextColor(0xFF27AE60.toInt()); setPadding(0, dp(activity, 4), 0, 0) })
            body.addView(text(activity, activity.getString(R.string.habit_general), 11f, alpha = 0.85f).apply { setPadding(0, dp(activity, 4), 0, 0) })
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
                row.addView(text(activity, durationText(activity, now - session.start) + "  \u2022  " + sourceText(activity, session.source), 12f, alpha = 0.85f).apply { setPadding(0, dp(activity, 2), 0, 0) })
            } else {
                val range = dayText(session.start) + "  " + clockText(session.start) + "  \u2192  " +
                    (if (sameDay(session.start, session.end)) "" else dayText(session.end) + "  ") + clockText(session.end)
                row.addView(text(activity, range, 14f, true))
                row.addView(text(activity, activity.getString(R.string.charge_log_line, fa(session.from.toString()), fa(session.to.toString()), fa(gained.toString())), 13f).apply { setPadding(0, dp(activity, 2), 0, 0) })
                row.addView(text(activity, durationText(activity, session.end - session.start) + "  \u2022  " + sourceText(activity, session.source), 12f, alpha = 0.85f).apply { setPadding(0, dp(activity, 2), 0, 0) })
            }
            ChargeStats.gapBefore(sessions, index)?.let { gap ->
                row.addView(text(activity, gapText(activity, gap, R.string.drain_gap), 12f, alpha = 0.85f).apply { setPadding(0, dp(activity, 2), 0, 0) })
            }
            body.addView(row)
            body.addView(View(activity).apply { setBackgroundColor(0x22808080) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
        }
        if (finished.isNotEmpty()) {
            val averageGain = finished.map { maxOf(it.to - it.from, 0) }.average()
            body.addView(text(activity, activity.getString(R.string.charge_log_summary, fa(finished.size.toString()), fa(Math.round(averageGain).toString())), 12f, alpha = 0.85f).apply {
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

    private fun fillForecast(activity: Activity, body: LinearLayout, forecast: Forecast) {
        if (forecast.hours.isNotEmpty()) {
            val hourlyCard = card(activity)
            hourlyCard.addView(text(activity, activity.getString(R.string.forecast_hourly), 15f, true).apply {
                setTextColor(0xFF3D6FE0.toInt())
            })
            val strip = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                setPadding(0, dp(activity, 6), 0, dp(activity, 10))
            }
            for ((index, hour) in forecast.hours.withIndex()) {
                val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                // the strip runs left to right: "now" first at the left, later hours to the right
                val label = if (index == 0) activity.getString(R.string.weather_now_label) else hour.label
                column.addView(text(activity, label, 11f, index == 0, if (index == 0) 1f else 0.85f).apply { gravity = Gravity.CENTER })
                column.addView(ImageView(activity).apply { setImageResource(Weather.iconRes(hour.code)) }, LinearLayout.LayoutParams(dp(activity, 30), dp(activity, 30)).apply { gravity = Gravity.CENTER_HORIZONTAL })
                column.addView(text(activity, hour.temp.toString() + "\u00B0", 14f, true).apply { gravity = Gravity.CENTER })
                strip.addView(column, LinearLayout.LayoutParams(dp(activity, 54), LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            val scroller = HorizontalScrollView(activity).apply {
                isHorizontalScrollBarEnabled = false
                isHorizontalFadingEdgeEnabled = true
                setFadingEdgeLength(dp(activity, 36))
                // the app is RTL, which would start this strip scrolled to its right end
                // (the latest hour); force LTR so "now" is visible first at the left
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                addView(strip)
                post { scrollTo(0, 0) }
            }
            // swipe hint: future hours sit to the right, so a fading edge and a
            // pulsing «بکش ››» pill say "drag sideways"; gone after the first swipe
            val hintPrefs = activity.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE)
            val hint = text(activity, activity.getString(R.string.weather_swipe_hint), 12f, true).apply {
                setTextColor(0xFFFFFFFF.toInt())
                setPadding(dp(activity, 10), dp(activity, 4), dp(activity, 10), dp(activity, 4))
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = dp(activity, 14).toFloat()
                    setColor(0xCC3D6FE0.toInt())
                }
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            val frame = android.widget.FrameLayout(activity)
            frame.addView(scroller)
            if (!hintPrefs.getBoolean("hourly_hint_seen", false)) {
                frame.addView(hint, android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.END or Gravity.CENTER_VERTICAL,
                ).apply { marginEnd = dp(activity, 2) })
                val pulse = android.animation.ObjectAnimator.ofFloat(hint, "alpha", 1f, 0.45f).apply {
                    duration = 700
                    repeatMode = android.animation.ValueAnimator.REVERSE
                    repeatCount = android.animation.ValueAnimator.INFINITE
                    start()
                }
                scroller.setOnScrollChangeListener { _, scrollX, _, _, _ ->
                    if (scrollX > dp(activity, 8)) {
                        pulse.cancel()
                        hint.visibility = View.GONE
                        hintPrefs.edit().putBoolean("hourly_hint_seen", true).apply()
                    }
                }
            }
            hourlyCard.addView(frame)
            body.addView(hourlyCard)
        }
        if (forecast.days.isNotEmpty()) {
            val dailyCard = card(activity)
            dailyCard.addView(text(activity, activity.getString(R.string.forecast_daily), 15f, true).apply {
                setTextColor(0xFF3D6FE0.toInt())
                setPadding(0, 0, 0, dp(activity, 4))
            })
            val names = activity.resources.getStringArray(R.array.day_short)
            for ((dayIndex, day) in forecast.days.withIndex()) {
                if (dayIndex > 0) dailyCard.addView(divider(activity))
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutDirection = View.LAYOUT_DIRECTION_LTR
                    setPadding(0, dp(activity, 6), 0, dp(activity, 6))
                }
                row.addView(text(activity, names[day.weekday % 7], 14f, true), LinearLayout.LayoutParams(dp(activity, 56), LinearLayout.LayoutParams.WRAP_CONTENT))
                row.addView(text(activity, day.label, 13f, alpha = 0.85f), LinearLayout.LayoutParams(dp(activity, 56), LinearLayout.LayoutParams.WRAP_CONTENT))
                row.addView(ImageView(activity).apply { setImageResource(Weather.iconRes(day.code)) }, LinearLayout.LayoutParams(dp(activity, 32), dp(activity, 32)))
                row.addView(
                    text(activity, "\u25B2" + day.max + "\u00B0   \u25BC" + day.min + "\u00B0", 14f, true).apply { gravity = Gravity.END },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                dailyCard.addView(row)
            }
            body.addView(dailyCard)
        }
    }

    // ------------------------------------------------------------ tab contents (1.21.42)
    /** The rate tab: currency, gold and coin groups; percent change where a previous value is known. */
    fun loadPricesTab(activity: Activity, body: LinearLayout, ageText: () -> String) {
        fun percentText(change: Double?): TextView? {
            if (change == null || change == 0.0) return null
            val up = change > 0
            return text(
                activity,
                (if (up) "\u25B2 " else "\u25BC ") + String.format(Locale.US, "%.2f%%", Math.abs(change)),
                13f, true,
            ).apply { setTextColor(if (up) 0xFF27AE60.toInt() else 0xFFE5484D.toInt()) }
        }
        fun render(p: Prices) {
            body.removeAllViews()
            val age = ageText()
            val updatedLine = listOfNotNull(
                p.updated?.let { activity.getString(R.string.prices_updated, it) },
                age.ifEmpty { null },
            ).joinToString(" \u00B7 ")
            if (updatedLine.isNotEmpty()) {
                body.addView(text(activity, updatedLine, 12f, alpha = 0.85f).apply { setPadding(0, 0, 0, dp(activity, 4)) })
            }
            if (p.isEmpty()) { body.addView(text(activity, activity.getString(R.string.prices_none), 14f)); return }
            val order = listOf(R.string.prices_currency, R.string.prices_gold, R.string.prices_coin)
            for (group in p.groups.sortedBy { order.indexOf(it.titleRes).let { i -> if (i < 0) order.size else i } }) {
                if (group.lines.isEmpty()) continue
                val card = card(activity)
                card.addView(text(activity, activity.getString(group.titleRes), 16f, true).apply {
                    setTextColor(0xFF3D6FE0.toInt())
                })
                for ((lineIndex, line) in group.lines.withIndex()) {
                    if (lineIndex > 0) card.addView(divider(activity))
                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(activity, 7), 0, dp(activity, 7))
                    }
                    row.addView(text(activity, line.label, 15f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f))
                    val change = when (line.label) {
                        "\u062F\u0644\u0627\u0631" -> Rate.changePercent(activity)
                        "\u06AF\u0631\u0645 18 \u062A\u0647\u0631\u0627\u0646" -> Rate.goldChangePercent(activity)
                        else -> null
                    }
                    percentText(change)?.let {
                        it.layoutDirection = View.LAYOUT_DIRECTION_LTR
                        row.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            marginEnd = dp(activity, 10)
                        })
                    }
                    row.addView(
                        text(activity, line.value + (if (line.unit.isEmpty()) "" else " " + line.unit), 15f, true).apply {
                            gravity = Gravity.END
                            layoutDirection = View.LAYOUT_DIRECTION_LTR
                        },
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                    )
                    card.addView(row)
                }
                body.addView(card)
            }
            body.addView(dollarChartCard(activity))
        }
        render(Rate.savedPrices(activity))
        Thread {
            // through Rate's gate: single-flight, failure backoff, and a
            // truncated page never replaces the table with an older post
            val fresh = Rate.fetchChannelPrices(activity.applicationContext)
            activity.runOnUiThread {
                if (activity.isFinishing) return@runOnUiThread
                if (fresh != null && !fresh.isEmpty()) render(fresh)
            }
        }.start()
    }


    /** The dollar chart inside the rate tab: daily (intraday posts), weekly and monthly
     *  (one value recorded per calendar day on this phone, gaps kept, so those
     *  two fill up over time; a stale cached value is never shown as today). */
    private fun dollarChartCard(activity: Activity): LinearLayout {
        val card = card(activity)
        card.addView(text(activity, activity.getString(R.string.prices_chart_button), 16f, true).apply {
            setTextColor(0xFF3D6FE0.toInt())
        })
        val chart = LineChart(activity).apply { textColor = 0xFF888888.toInt() }
        val stats = text(activity, "", 14f, true).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.CENTER
            setPadding(0, dp(activity, 8), 0, dp(activity, 2))
        }
        val note = text(activity, "", 12f, alpha = 0.85f).apply { gravity = Gravity.CENTER }
        var mode = 0   // 0 daily, 1 weekly, 2 monthly
        var freshToday: Long? = null   // the value just read from the channel, used as today's point directly
        val selector = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(activity, 10), 0, dp(activity, 4))
        }
        val modeButtons = ArrayList<android.widget.Button>()
        fun renderChart() {
            val values: List<Long?> = when (mode) {
                1, 2 -> Rate.dailySeriesCalendar(activity, if (mode == 1) 7 else 30).let { days ->
                    val fresh = freshToday
                    if (fresh == null || days.isEmpty()) days else days.dropLast(1) + fresh
                }
                else -> Rate.savedHistory(activity).takeLast(30)
            }
            val present = values.filterNotNull()
            for ((i, b) in modeButtons.withIndex()) {
                // the chosen mode is filled blue with white bold text; the others stay
                // card-coloured with a clear border, in both themes
                if (i == mode) {
                    b.background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                        cornerRadius = dp(activity, 12).toFloat()
                        setColor(0xFF3D6FE0.toInt())
                    }
                    b.setTextColor(0xFFFFFFFF.toInt())
                    b.setTypeface(b.typeface, android.graphics.Typeface.BOLD)
                } else {
                    b.setBackgroundResource(R.drawable.card_bg)
                    b.setTextColor(activity.getColor(R.color.widget_text))
                    b.setTypeface(b.typeface, android.graphics.Typeface.NORMAL)
                }
                b.alpha = 1f
            }
            if (present.size < 2) {
                chart.visibility = View.GONE
                stats.text = if (present.size == 1) String.format(Locale.US, "$ %,d", present.last())
                    else activity.getString(R.string.rate_none)
            } else {
                chart.visibility = View.VISIBLE
                chart.points = values.map { it?.toDouble() }
                stats.text = String.format(
                    Locale.US, "\u25BC %,d    \u25B2 %,d    $ %,d",
                    present.min(), present.max(), present.last(),
                )
            }
            note.text = if (mode == 0) activity.getString(R.string.rate_dialog_note)
                else activity.getString(R.string.chart_fills_note, present.size)
        }
        for ((i, labelRes) in listOf(R.string.chart_daily, R.string.chart_weekly, R.string.chart_monthly).withIndex()) {
            val b = android.widget.Button(activity).apply {
                text = activity.getString(labelRes)
                textSize = 14f
                isAllCaps = false
                maxLines = 1
                setOnClickListener { mode = i; renderChart() }
            }
            modeButtons.add(b)
            selector.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) marginStart = dp(activity, 8)
            })
        }
        card.addView(selector)
        card.addView(chart, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(activity, 170)))
        card.addView(stats)
        card.addView(note)
        renderChart()
        // fresh intraday points for the daily mode, through Rate's gate
        // (single-flight/backoff); the freshest value is today's chart point
        Thread {
            val fresh = Rate.fetchChannelHistory(activity.applicationContext)
            activity.runOnUiThread {
                if (activity.isFinishing || fresh.isEmpty()) return@runOnUiThread
                freshToday = fresh.lastOrNull()?.toLongOrNull()
                renderChart()
            }
        }.start()
        return card
    }


    private fun bar(activity: Activity, fraction: Float, color: Int): LinearLayout {
        val f = fraction.coerceIn(0f, 1f)
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(activity, 3).toFloat()
                setColor(0x33888888)
            }
            addView(View(activity).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = dp(activity, 3).toFloat()
                    setColor(color)
                }
            }, LinearLayout.LayoutParams(0, dp(activity, 5), f))
            addView(View(activity), LinearLayout.LayoutParams(0, dp(activity, 5), 1f - f))
        }
    }

    private fun detailRow(
        activity: Activity, icon: String, labelRes: Int, value: String,
        fraction: Float? = null, barColor: Int = 0xFF3D6FE0.toInt(),
    ): LinearLayout {
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(activity, 5), 0, dp(activity, 5))
        }
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(text(activity, icon, 15f).apply {
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(0x223D6FE0)
            }
            setPadding(dp(activity, 5), dp(activity, 5), dp(activity, 5), dp(activity, 5))
        }, LinearLayout.LayoutParams(dp(activity, 34), dp(activity, 34)))
        row.addView(
            text(activity, activity.getString(labelRes), 14f).apply { setPadding(dp(activity, 8), 0, dp(activity, 4), 0) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        row.addView(text(activity, value, 14f, true).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR })
        column.addView(row)
        if (fraction != null) {
            column.addView(bar(activity, fraction, barColor), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(activity, 5),
            ).apply { topMargin = dp(activity, 5); marginStart = dp(activity, 42) })
        }
        return column
    }

    private fun minutesOf(hhmm: String?): Int? {
        if (hhmm == null || hhmm.length < 5) return null
        val h = hhmm.substring(0, 2).toIntOrNull() ?: return null
        val m = hhmm.substring(3, 5).toIntOrNull() ?: return null
        return h * 60 + m
    }

    /** Details card (design 2): icon rows with bars on one side, sunrise-sunset arc on the other. */
    private fun weatherDetailsCard(activity: Activity, forecast: Forecast): LinearLayout? {
        val rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        var any = false
        fun add(row: LinearLayout) {
            if (any) rows.addView(divider(activity))
            rows.addView(row)
            any = true
        }
        forecast.feels?.let { add(detailRow(activity, "\uD83C\uDF21\uFE0F", R.string.weather_feels_label, "$it\u00B0")) }
        forecast.humidity?.let {
            add(detailRow(activity, "\uD83D\uDCA7", R.string.weather_humidity_label, "$it%", it / 100f, 0xFF2E9BE6.toInt()))
        }
        forecast.windKmh?.let {
            add(detailRow(activity, "\uD83C\uDF2C\uFE0F", R.string.weather_wind_label, "$it km/h", it / 60f, 0xFF1FB6A6.toInt()))
        }
        forecast.uvMax?.let { uv ->
            val word = activity.getString(when {
                uv < 3 -> R.string.weather_uv_low
                uv < 6 -> R.string.weather_uv_moderate
                uv < 8 -> R.string.weather_uv_high
                else -> R.string.weather_uv_very_high
            })
            val shown = if (uv == Math.round(uv).toDouble()) Math.round(uv).toString()
                else String.format(Locale.US, "%.1f", uv)
            add(detailRow(activity, "\u2600\uFE0F", R.string.weather_uv_label, "$shown $word", (uv / 11.0).toFloat(), 0xFFF2A93B.toInt()))
        }
        forecast.sunrise?.let { add(detailRow(activity, "\uD83C\uDF05", R.string.weather_sunrise_label, it)) }
        forecast.sunset?.let { add(detailRow(activity, "\uD83C\uDF07", R.string.weather_sunset_label, it)) }
        if (!any) return null
        val card = card(activity)
        val rise = minutesOf(forecast.sunrise)
        val set = minutesOf(forecast.sunset)
        if (rise == null || set == null || set <= rise) {
            card.addView(rows)
            return card
        }
        val split = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        split.addView(rows, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f))
        val arcColumn = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(activity, 10), 0, 0, 0)
        }
        val nowCal = java.util.Calendar.getInstance()
        val nowMin = nowCal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + nowCal.get(java.util.Calendar.MINUTE)
        val dayFraction = ((nowMin - rise).toFloat() / (set - rise)).coerceIn(0f, 1f)
        arcColumn.addView(SunArcView(activity, dayFraction), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(activity, 110),
        ))
        val times = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        times.addView(
            text(activity, forecast.sunrise + "\n" + activity.getString(R.string.weather_sunrise_label), 11f, alpha = 0.9f)
                .apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        times.addView(
            text(activity, forecast.sunset + "\n" + activity.getString(R.string.weather_sunset_label), 11f, alpha = 0.9f)
                .apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        arcColumn.addView(times)
        val dayLen = set - rise
        arcColumn.addView(text(
            activity,
            activity.getString(R.string.weather_day_length, "${dayLen / 60}:${String.format(Locale.US, "%02d", dayLen % 60)}"),
            12f, alpha = 0.9f,
        ).apply { gravity = Gravity.CENTER; setPadding(0, dp(activity, 6), 0, 0) })
        split.addView(arcColumn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(split)
        return card
    }

    /** The weather tab: current conditions and details, then the hourly (left to right) and daily forecast. */
    fun loadWeatherTab(activity: Activity, body: LinearLayout, ageText: () -> String) {
        body.removeAllViews()
        val cached = Weather.cached(activity)
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.card_c0)
            elevation = dp(activity, 3).toFloat()
            setPadding(dp(activity, 16), dp(activity, 16), dp(activity, 16), dp(activity, 16))
        }
        head.addView(text(activity, IpLookup.clean(Prefs.cityName(activity), 40), 15f, true))
        if (cached != null) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(activity, 6), 0, dp(activity, 2))
            }
            row.addView(ImageView(activity).apply { setImageResource(Weather.iconRes(cached.code)) }, LinearLayout.LayoutParams(dp(activity, 56), dp(activity, 56)))
            row.addView(text(activity, Math.round(cached.temp).toString() + "\u00B0", 52f, true).apply {
                setPadding(dp(activity, 10), 0, dp(activity, 10), 0)
            })
            row.addView(text(activity, activity.getString(Weather.conditionRes(cached.code)), 17f, true))
            head.addView(row)
            // no range line when today's high/low were not in the feed (never invented)
            if (!cached.max.isNaN() && !cached.min.isNaN()) {
                head.addView(text(
                    activity,
                    activity.getString(R.string.weather_range, Math.round(cached.max), Math.round(cached.min)),
                    14f, alpha = 0.9f,
                ))
            }
            // real station AQI from aqms.doe.ir; unknown is «—», never a model number
            head.addView(text(
                activity,
                if (cached.aqi >= 0) activity.getString(R.string.weather_aqi, cached.aqi) else "آلودگی هوا —",
                14f, alpha = 0.85f,
            ).apply { setPadding(0, dp(activity, 3), 0, 0) })
            val age = ageText()
            if (age.isNotEmpty()) {
                head.addView(text(activity, age, 12f, alpha = 0.85f).apply { setPadding(0, dp(activity, 6), 0, 0) })
            }
        }
        body.addView(head)
        val status = text(activity, activity.getString(R.string.forecast_loading), 14f).apply {
            setPadding(0, dp(activity, 14), 0, 0)
        }
        body.addView(status)
        val lat = Prefs.cityLat(activity)
        val lon = Prefs.cityLon(activity)
        if (lat == null || lon == null) { status.text = activity.getString(R.string.forecast_failed); return }
        Thread {
            val forecast = Weather.fetchForecast(activity.applicationContext, lat, lon)
            activity.runOnUiThread {
                if (activity.isFinishing) return@runOnUiThread
                if (forecast == null) { status.text = activity.getString(R.string.forecast_failed); return@runOnUiThread }
                body.removeView(status)
                weatherDetailsCard(activity, forecast)?.let { body.addView(it) }
                val forecastBody = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(activity, 16), 0, 0)
                }
                fillForecast(activity, forecastBody, forecast)
                body.addView(forecastBody)
            }
        }.start()
    }
}

/** Sunrise-sunset arc: horizon line, day arc, sun at [fraction] of the day (0 sunrise, 1 sunset). */
private class SunArcView(context: android.content.Context, private val fraction: Float) : View(context) {
    private val arcPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = android.graphics.Paint.Cap.ROUND
    }
    private val sunPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFC93B.toInt()
    }
    private val glowPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55FFC93B
    }
    private val horizonPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66888888
        strokeWidth = 2f
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        val pad = 18f
        val w = width - pad * 2
        val horizonY = height - 22f
        val topY = 24f
        val rect = android.graphics.RectF(pad, topY, pad + w, horizonY + (horizonY - topY))
        // remaining arc (dim) then travelled arc (warm)
        arcPaint.color = 0x553D6FE0
        canvas.drawArc(rect, 180f, 180f, false, arcPaint)
        arcPaint.color = 0xFFF2A93B.toInt()
        canvas.drawArc(rect, 180f, 180f * fraction, false, arcPaint)
        canvas.drawLine(pad - 6f, horizonY, pad + w + 6f, horizonY, horizonPaint)
        val angle = Math.toRadians(180.0 + 180.0 * fraction)
        val cx = rect.centerX() + (rect.width() / 2f) * Math.cos(angle).toFloat()
        val cy = rect.centerY() + (rect.height() / 2f) * Math.sin(angle).toFloat()
        canvas.drawCircle(cx, cy, 20f, glowPaint)
        canvas.drawCircle(cx, cy, 11f, sunPaint)
    }
}
