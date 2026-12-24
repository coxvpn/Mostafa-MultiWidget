package app.myipwidget

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Calendar

/** Where the calendar stands (shown month + chosen day), kept by the caller so rotation and midnight do not lose it. */
class CalendarState(var year: Int, var month: Int, var selected: Triple<Int, Int, Int>)

/**
 * A column that notices a clear horizontal swipe anywhere on it (even over
 * day cells and buttons) without stealing taps: it only intercepts once the
 * finger has clearly moved sideways, so day taps still select the day.
 * Swipe right reports +1, swipe left reports -1.
 */
class SwipeColumn(activity: Activity) : LinearLayout(activity) {
    var onSwipe: ((Int) -> Unit)? = null
    private var downX = 0f
    private var downY = 0f
    private var swiping = false

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = event.x; downY = event.y; swiping = false }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (kotlin.math.abs(dx) > slop * 2 && kotlin.math.abs(dx) > 1.6f * kotlin.math.abs(dy)) {
                    swiping = true
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP && swiping) {
            val dx = event.x - downX
            val threshold = 56 * resources.displayMetrics.density
            if (kotlin.math.abs(dx) > threshold) onSwipe?.invoke(if (dx > 0) 1 else -1)
            swiping = false
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) swiping = false
        return swiping || super.onTouchEvent(event)
    }
}

/** The Persian (Shamsi) calendar of a month, with the holidays and occasions. */
object CalendarDialog {
    private val HOLIDAY = 0xFFE5484D.toInt()
    private val OCCASION = 0xFFE0A100.toInt()

    private fun dp(activity: Activity, v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    fun show(activity: Activity) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.calendar_title)
            .setView(ScrollView(activity).apply { addView(buildView(activity)) })
            .setPositiveButton(R.string.detail_close, null)
            .show()
    }

    fun buildView(activity: Activity): LinearLayout = buildView(activity, null)

    /**
     * The calendar itself, so it can live in its own tab as well as in the pop-up.
     * With a [state] the shown month and chosen day are restored from it and kept
     * up to date in it (rotation / rebuilding after midnight).
     */
    fun buildView(activity: Activity, state: CalendarState?): LinearLayout {
        val now = Calendar.getInstance()
        val today = PersianDate.fromGregorian(now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH))
        var year = state?.year ?: today.first
        var month = (state?.month ?: today.second).coerceIn(1, 12)
        var selected = (state?.selected ?: today).let { sel ->
            val m = sel.second.coerceIn(1, 12)
            Triple(sel.first, m, sel.third.coerceIn(1, PersianDate.daysInMonth(sel.first, m)))
        }

        // Fit the whole calendar on one screen (no scrolling): every height
        // below is budgeted from the display height. Header + bottom tabs +
        // page padding take roughly 150dp; the rest is the card's budget.
        val screenDp = activity.resources.displayMetrics.heightPixels /
            activity.resources.displayMetrics.density
        val budgetDp = (screenDp - 150).toInt().coerceAtLeast(420)
        val compact = budgetDp < 560
        val body = SwipeColumn(activity).apply {
            orientation = LinearLayout.VERTICAL
            // the whole month sits in one bordered card, apart from the page in both themes
            setBackgroundResource(R.drawable.card_bg)
            elevation = dp(activity, 3).toFloat()
            setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 10), dp(activity, 8))
        }
        val title = TextView(activity).apply { textSize = if (compact) 19f else 22f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; includeFontPadding = false }
        // the guide lives behind a tiny info icon, so it takes no page space
        val guide = TextView(activity).apply {
            text = "\u24D8"
            textSize = 17f
            alpha = 0.8f
            gravity = Gravity.CENTER
            includeFontPadding = false
            contentDescription = activity.getString(R.string.cal_legend)
            setOnClickListener {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    AlertDialog.Builder(activity)
                        .setMessage(activity.getString(R.string.cal_legend))
                        .setPositiveButton(R.string.detail_close, null)
                        .show()
                }
            }
        }
        val titleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
            addView(guide, LinearLayout.LayoutParams(dp(activity, 34), dp(activity, 34)))
            addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(View(activity), LinearLayout.LayoutParams(dp(activity, 34), 1))
        }
        val subtitle = TextView(activity).apply {
            textSize = 11f; alpha = 0.9f; gravity = Gravity.CENTER; includeFontPadding = false
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(activity, 2), 0, dp(activity, 4))
        }
        val grid = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val info = TextView(activity).apply {
            textSize = if (compact) 14f else 15.5f
            includeFontPadding = false
        }
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        // selected-day info + month occasions live in their own rounded card,
        // apart from the grid above and the pill buttons below (design 1)
        val infoCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.cal_info_card)
            elevation = dp(activity, 2).toFloat()
            setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10))
            addView(info)
            addView(View(activity).apply {
                setBackgroundResource(R.drawable.line_soft)
                alpha = 0.7f
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(activity, 1)).apply {
                setMargins(0, dp(activity, 8), 0, dp(activity, 2))
            })
            addView(list)
        }
        val buttons = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_RTL }

        var cellDp = 48
        fun cell(text: String, bold: Boolean = false): TextView = TextView(activity).apply {
            this.text = text
            gravity = Gravity.CENTER
            includeFontPadding = false
            textSize = if (cellDp < 42) 16f else 19f
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

        fun dayCell(d: Int, dayCal: Calendar, color: Int?, bold: Boolean): LinearLayout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(cell(PersianDate.digits(d), bold).apply { if (color != null) setTextColor(color) })
            val small = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                setPadding(dp(activity, 4), 0, dp(activity, 4), 0)
            }
            fun tiny(text: String, gravity: Int) = TextView(activity).apply {
                this.text = text
                textSize = if (cellDp < 42) 10.5f else 12f
                includeFontPadding = false
                alpha = 0.85f
                this.gravity = gravity
                if (color != null) setTextColor(color)
            }
            small.addView(tiny(dayCal.get(Calendar.DAY_OF_MONTH).toString(), Gravity.START), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            small.addView(tiny(PersianDate.hijri(dayCal)?.let { PersianDate.digits(it.third) } ?: "", Gravity.END), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(small, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        fun infoText(y: Int, m: Int, d: Int): String {
            val cal = PersianDate.toGregorian(y, m, d)
            val weekday = PersianDate.weekdayName(cal.get(Calendar.DAY_OF_WEEK) % 7)
            val occasion = Occasions.today(cal)
            val lunar = PersianDate.hijri(cal)?.let { PersianDate.digits(it.third) + " " + PersianDate.hijriMonthName(it.second) + " " + PersianDate.digits(it.first) + " (" + activity.getString(R.string.cal_lunar) + ")" }
            return weekday + " " + PersianDate.digits(d) + " " + PersianDate.monthName(m) + " " + PersianDate.digits(y) +
                "  •  " + PersianDate.gregorian(cal) +
                (if (lunar != null) "\n" + lunar else "") +
                (if (occasion != null) (if (lunar != null) "  •  " else "\n") + Occasions.label(occasion) else "")
        }

        fun render() {
            state?.let { it.year = year; it.month = month; it.selected = selected }
            title.text = PersianDate.monthName(month) + " " + PersianDate.digits(year)
            val monthDays = PersianDate.daysInMonth(year, month)
            val firstDay = PersianDate.toGregorian(year, month, 1)
            val lastDay = PersianDate.toGregorian(year, month, monthDays)
            val gMonths = java.text.DateFormatSymbols.getInstance(java.util.Locale.US).shortMonths
            val g1 = firstDay.get(Calendar.MONTH); val g2 = lastDay.get(Calendar.MONTH)
            val gy1 = firstDay.get(Calendar.YEAR); val gy2 = lastDay.get(Calendar.YEAR)
            val gregorianLine = when {
                gy1 != gy2 -> gMonths[g1] + " " + gy1 + " \u2013 " + gMonths[g2] + " " + gy2
                g1 != g2 -> gMonths[g1] + " \u2013 " + gMonths[g2] + " " + gy1
                else -> gMonths[g1] + " " + gy1
            }
            val h1 = PersianDate.hijri(firstDay); val h2 = PersianDate.hijri(lastDay)
            val lunarLine = if (h1 == null || h2 == null) "" else when {
                h1.first != h2.first -> PersianDate.hijriMonthName(h1.second) + " " + PersianDate.digits(h1.first) + " \u2013 " + PersianDate.hijriMonthName(h2.second) + " " + PersianDate.digits(h2.first)
                h1.second != h2.second -> PersianDate.hijriMonthName(h1.second) + " \u2013 " + PersianDate.hijriMonthName(h2.second) + " " + PersianDate.digits(h1.first)
                else -> PersianDate.hijriMonthName(h1.second) + " " + PersianDate.digits(h1.first)
            }
            subtitle.text = gregorianLine + (if (lunarLine.isNotEmpty()) "  •  " + lunarLine else "")
            // occasions are shown two per row below; reserve their height,
            // then give the month grid whatever is left (6 rows at most)
            val monthOccasions = (1..monthDays).mapNotNull { d ->
                Occasions.today(PersianDate.toGregorian(year, month, d))
                    ?.takeIf { it.text != "جمعه" }?.let { d to it }
            }
            val occasionRows = (monthOccasions.size + 1) / 2
            // +26dp for the info card's padding, divider and margins
            val fixedDp = 16 + 30 + 18 + 32 + 44 + 46 + 26 +
                (if (monthOccasions.isEmpty()) 22 else 24 + occasionRows * 22)
            val firstOffset = PersianDate.toGregorian(year, month, 1).get(Calendar.DAY_OF_WEEK) % 7
            val weeks = ((firstOffset + monthDays + 6) / 7).coerceIn(4, 6)
            // -4dp for the 2dp gaps around each day box
            cellDp = ((budgetDp - fixedDp) / weeks - 4).coerceIn(38, 64)
            grid.removeAllViews()
            val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_RTL }
            for (name in listOf("ش", "ی", "د", "س", "چ", "پ", "ج")) {
                // weekday letters (ش چ پ ج) have tall glyphs/dots: smaller
                // text, font padding kept and a taller row, or tops clip
                head.addView(TextView(activity).apply {
                    text = name
                    gravity = Gravity.CENTER
                    includeFontPadding = true
                    textSize = 16f
                    typeface = Typeface.DEFAULT_BOLD
                    alpha = 0.85f
                    setPadding(0, dp(activity, 3), 0, dp(activity, 1))
                }, LinearLayout.LayoutParams(0, dp(activity, 32), 1f))
            }
            grid.addView(head)

            val days = monthDays
            val offset = PersianDate.toGregorian(year, month, 1).get(Calendar.DAY_OF_WEEK) % 7   // Saturday = 0
            var day = 1
            for (week in 0 until 6) {
                if (day > days) break
                val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_RTL }
                for (column in 0..6) {
                    if ((week == 0 && column < offset) || day > days) {
                        row.addView(View(activity), LinearLayout.LayoutParams(0, dp(activity, cellDp), 1f).apply { setMargins(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 2)) })
                        continue
                    }
                    val d = day++
                    val dayCal = PersianDate.toGregorian(year, month, d)
                    val occasion = Occasions.today(dayCal)
                    val isToday = year == today.first && month == today.second && d == today.third
                    val isSelected = Triple(year, month, d) == selected
                    val color = when {
                        occasion != null && occasion.holiday -> HOLIDAY
                        occasion != null -> OCCASION
                        else -> null
                    }
                    row.addView(
                        dayCell(d, dayCal, color, isToday || isSelected).apply {
                            // every day has its own thin rounded box (model A)
                            when {
                                isSelected -> setBackgroundResource(R.drawable.cal_selected)
                                isToday -> setBackgroundResource(R.drawable.cal_today)
                                else -> setBackgroundResource(R.drawable.cal_day)
                            }
                            setOnClickListener {
                                selected = Triple(year, month, d)
                                render()
                            }
                        },
                        LinearLayout.LayoutParams(0, dp(activity, cellDp), 1f).apply { setMargins(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 2)) },
                    )
                }
                grid.addView(row)
            }

            info.text = infoText(selected.first, selected.second, selected.third)

            list.removeAllViews()
            if (monthOccasions.isEmpty()) {
                list.addView(TextView(activity).apply {
                    text = activity.getString(R.string.cal_none)
                    textSize = 13.5f
                    alpha = 0.85f
                    includeFontPadding = false
                    setPadding(0, dp(activity, 6), 0, 0)
                })
            } else {
                list.addView(TextView(activity).apply {
                    text = activity.getString(R.string.cal_month_occasions)
                    textSize = 14.5f
                    typeface = Typeface.DEFAULT_BOLD
                    includeFontPadding = false
                    setPadding(0, dp(activity, 6), 0, dp(activity, 2))
                })
                // two occasions per row so a busy month still fits the screen;
                // tapping the day shows the full text in the info line above
                for (pair in monthOccasions.chunked(2)) {
                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        layoutDirection = View.LAYOUT_DIRECTION_RTL
                    }
                    for ((d, occasion) in pair) {
                        row.addView(TextView(activity).apply {
                            text = PersianDate.digits(d) + " " + PersianDate.monthName(month) + ": " + Occasions.label(occasion)
                            textSize = 13.5f
                            includeFontPadding = false
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            setPadding(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 2))
                            setTextColor(if (occasion.holiday) HOLIDAY else OCCASION)
                        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    }
                    if (pair.size == 1) row.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
                    list.addView(row)
                }
            }
        }

        fun go(step: Int) {
            month += step
            if (month < 1) { month = 12; year-- }
            if (month > 12) { month = 1; year++ }
            render()
        }
        fun button(textRes: Int, todayBtn: Boolean = false, onClick: () -> Unit) = Button(activity).apply {
            setText(textRes)
            textSize = 14.5f
            if (todayBtn) typeface = Typeface.DEFAULT_BOLD
            minHeight = 0
            minimumHeight = 0
            stateListAnimator = null
            setBackgroundResource(if (todayBtn) R.drawable.cal_pill_today else R.drawable.cal_pill)
            setPadding(dp(activity, 4), 0, dp(activity, 4), 0)
            setOnClickListener { onClick() }
        }
        fun pillParams() = LinearLayout.LayoutParams(0, dp(activity, 44), 1f).apply {
            setMargins(dp(activity, 4), dp(activity, 2), dp(activity, 4), dp(activity, 2))
        }
        buttons.addView(button(R.string.cal_prev) { go(-1) }, pillParams())
        buttons.addView(button(R.string.cal_today, todayBtn = true) {
            val n = Calendar.getInstance()
            val t = PersianDate.fromGregorian(n.get(Calendar.YEAR), n.get(Calendar.MONTH) + 1, n.get(Calendar.DAY_OF_MONTH))
            year = t.first; month = t.second; selected = t; render()
        }, pillParams())
        buttons.addView(button(R.string.cal_next) { go(1) }, pillParams())

        body.addView(titleRow)
        body.addView(subtitle)
        body.addView(grid)
        body.addView(infoCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(activity, 2), dp(activity, 8), dp(activity, 2), dp(activity, 6))
        })
        body.addView(buttons)
        // swipe right = next month, swipe left = previous month
        body.onSwipe = { step -> go(step) }
        render()
        return body
    }
}
