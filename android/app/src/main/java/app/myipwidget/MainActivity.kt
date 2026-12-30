package app.myipwidget

import android.Manifest
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.Geocoder
import android.os.Handler
import android.os.Looper
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.format.Formatter
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private companion object {
        const val SOURCE_URL = "https://github.com/coxvpn/Mostafa-MultiWidget"
    }

    private lateinit var flagView: TextView
    private lateinit var countryView: TextView
    private lateinit var ipView: TextView
    private lateinit var detailView: TextView
    private lateinit var refreshButton: Button
    private lateinit var weatherNow: TextView
    private lateinit var usageNow: TextView
    private lateinit var cityName: TextView
    private lateinit var checkWeather: CheckBox
    private lateinit var checkUsage: CheckBox
    private lateinit var grantUsage: Button
    private lateinit var checkSpeedNotice: CheckBox
    private lateinit var checkDate: CheckBox
    private lateinit var dateNow: TextView
    private lateinit var checkFlagNotice: CheckBox
    private var currentIp: String = ""

    // split out of this activity: city choice, update check, settings choice dialogs
    private val choices by lazy { SettingsChoices(this) }
    private val cityPicker by lazy {
        CityPicker(this, onChosen = {
            // picking a city does not switch the weather on by itself; the tick
            // that asked for the city (if any) is already on
            checkWeather.isChecked = Prefs.showWeather(this)
            showExtras()
            updateExtras(0L)
            IpWidget.redrawFromCache(applicationContext)   // following widgets take the new city
        }, onFinished = { cityPickFinished() })
    }

    /**
     * A city pick ended (chosen, cancelled or failed). Without a city the weather,
     * prayer and azan-sound ticks cannot work, so they are switched back off
     * instead of staying ticked and doing nothing.
     */
    private fun cityPickFinished() {
        if (Prefs.hasCity(this)) return
        if (Prefs.showWeather(this)) {
            Prefs.setShowWeather(this, false)
            if (::checkWeather.isInitialized) checkWeather.isChecked = false
        }
        if (Prefs.showPrayer(this)) {
            Prefs.setShowPrayer(this, false)
            findViewById<CheckBox>(R.id.check_prayer)?.isChecked = false
        }
        var azanChanged = false
        for ((id, key) in listOf(R.id.check_azan_fajr to "azan_fajr", R.id.check_azan_dhuhr to "azan_dhuhr", R.id.check_azan_maghrib to "azan_maghrib")) {
            if (Prefs.azanSound(this, key)) {
                Prefs.setAzanSound(this, key, false)
                findViewById<CheckBox>(id)?.isChecked = false
                azanChanged = true
            }
        }
        if (azanChanged) {
            Beeper.scheduleAzan(this)
            refreshAzanSettings()
        }
        showExtras()
    }
    private val updateChecker by lazy {
        UpdateChecker(this) { available ->
            findViewById<View>(R.id.update_dot).visibility = if (available) View.VISIBLE else View.GONE
        }
    }
    private var showSettingsPage: (Boolean) -> Unit = { }
    private var settingsOpen = false
    private var calendarState: CalendarState? = null
    private var calendarColumn: LinearLayout? = null
    private var lastKnownDay = ""

    // the five bottom tabs: home, calendar, weather, stats, rates
    private var currentTab = 0
    private val tabPages = ArrayList<View>()
    private val tabButtons = ArrayList<LinearLayout>()
    private var weatherColumn: LinearLayout? = null
    private var rateColumn: LinearLayout? = null

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(Prefs.localized(base))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        applyWindowInsets()

        flagView = findViewById(R.id.flag)
        countryView = findViewById(R.id.country)
        ipView = findViewById(R.id.ip)
        detailView = findViewById(R.id.detail)
        weatherNow = findViewById(R.id.weather_now)
        usageNow = findViewById(R.id.usage_now)
        cityName = findViewById(R.id.city_name)
        checkWeather = findViewById(R.id.check_weather)
        checkUsage = findViewById(R.id.check_usage)
        grantUsage = findViewById(R.id.grant_usage)

        refreshButton = findViewById(R.id.refresh)
        refreshButton.setOnClickListener { refresh() }
        findViewById<View>(R.id.card_rate).setOnClickListener { showTab(4) }
        findViewById<View>(R.id.card_battery).setOnClickListener { DetailDialogs.showChargeLog(this) }
        findViewById<View>(R.id.card_top_apps).setOnClickListener {
            DetailDialogs.showTopApps(this) { grantUsage.performClick() }
        }
        findViewById<View>(R.id.card_usage).setOnClickListener { DetailDialogs.showWeek(this) { grantUsage.performClick() } }
        findViewById<View>(R.id.tile_weather).setOnClickListener { showTab(2) }
        ipView.setOnClickListener { copyIp() }

        checkWeather.isChecked = Prefs.showWeather(this)
        checkWeather.setOnCheckedChangeListener { _, checked ->
            Prefs.setShowWeather(this, checked)
            if (checked && !Prefs.hasCity(this)) cityPicker.askCity()
            updateExtras()
        }
        checkUsage.isChecked = Prefs.showUsage(this)
        checkUsage.setOnCheckedChangeListener { _, checked ->
            Prefs.setShowUsage(this, checked)
            if (checked && !Usage.hasAccess(this)) grantUsage.performClick()
            updateExtras()
        }
        findViewById<CheckBox>(R.id.check_gold).apply {
            isChecked = Prefs.showGold(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setShowGold(this@MainActivity, checked)
                updateExtras(0L)
            }
        }
        findViewById<CheckBox>(R.id.check_rate).apply {
            isChecked = Prefs.showRate(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setShowRate(this@MainActivity, checked)
                updateExtras(0L)
            }
        }
        dateNow = findViewById(R.id.date_now)
        checkDate = findViewById(R.id.check_date)
        checkDate.isChecked = Prefs.showDate(this)
        checkDate.setOnCheckedChangeListener { _, checked ->
            Prefs.setShowDate(this, checked)
            updateExtras()
        }
        findViewById<CheckBox>(R.id.check_aqi).apply {
            isChecked = Prefs.showAqi(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setShowAqi(this@MainActivity, checked)
                updateExtras(0L)
            }
        }
        findViewById<CheckBox>(R.id.check_prayer).apply {
            isChecked = Prefs.showPrayer(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setShowPrayer(this@MainActivity, checked)
                if (checked && !Prefs.hasCity(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, R.string.no_city_for_azan, Toast.LENGTH_LONG).show()
                    cityPicker.askCity()
                }
                updateExtras()
            }
        }
        // what the notification text holds
        findViewById<CheckBox>(R.id.check_notice_temp).apply {
            isChecked = Prefs.noticeTemp(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setNoticeTemp(this@MainActivity, checked)
                SpeedService.sync(this@MainActivity)
            }
        }
        findViewById<CheckBox>(R.id.check_notice_date).apply {
            isChecked = Prefs.noticeDate(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setNoticeDate(this@MainActivity, checked)
                SpeedService.sync(this@MainActivity)
            }
        }
        findViewById<CheckBox>(R.id.check_notice_rate).apply {
            isChecked = Prefs.noticeRate(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setNoticeRate(this@MainActivity, checked)
                SpeedService.sync(this@MainActivity)
            }
        }
        findViewById<CheckBox>(R.id.check_notice_usage).apply {
            isChecked = Prefs.noticeUsage(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setNoticeUsage(this@MainActivity, checked)
                SpeedService.sync(this@MainActivity)
            }
        }
        findViewById<CheckBox>(R.id.check_notice_prayer).apply {
            isChecked = Prefs.noticePrayer(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setNoticePrayer(this@MainActivity, checked)
                SpeedService.sync(this@MainActivity)
            }
        }
        findViewById<Button>(R.id.choose_theme).apply {
            text = getString(R.string.theme_button, choices.themeName(Prefs.theme(this@MainActivity))) + choices.newWidgetOnlySuffix()
            setOnClickListener { choices.askTheme(this) }
        }
        // app theme: dark (default), light, or follow the phone; widgets keep their own backgrounds
        findViewById<Button>(R.id.choose_app_theme).apply {
            val names = resources.getStringArray(R.array.app_theme_names)
            text = getString(R.string.app_theme_button, names[Prefs.appTheme(this@MainActivity)])
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(R.string.app_theme_title)
                    .setSingleChoiceItems(names, Prefs.appTheme(this@MainActivity)) { dialog, which ->
                        dialog.dismiss()
                        if (which != Prefs.appTheme(this@MainActivity)) {
                            Prefs.setAppTheme(this@MainActivity, which)
                            recreate()
                        }
                    }
                    .show()
            }
        }
        findViewById<Button>(R.id.qibla_button).setOnClickListener { Qibla.show(this) }
        findViewById<Button>(R.id.icon_style).apply {
            text = getString(R.string.icon_style_button, choices.iconStyleName(Prefs.iconStyle(this@MainActivity)))
            setOnClickListener { choices.askIconStyle(this) }
        }
        findViewById<Button>(R.id.hijri_shift).apply {
            text = getString(R.string.hijri_shift_button, choices.hijriShiftName(Prefs.hijriShift(this@MainActivity)))
            setOnClickListener { choices.askHijriShift(this) }
        }
        findViewById<Button>(R.id.choose_layout).apply {
            text = getString(R.string.layout_button, choices.layoutName(Prefs.layout(this@MainActivity))) + choices.newWidgetOnlySuffix()
            setOnClickListener { choices.askLayout(this) }
        }
        findViewById<Button>(R.id.choose_language).apply {
            text = getString(R.string.language_button, choices.languageName(Prefs.language(this@MainActivity)))
            setOnClickListener { choices.askLanguage() }
        }
        // the choices for the notification bar are under a drop-down
        val noticeBody = findViewById<View>(R.id.notice_body)
        val noticeToggle = findViewById<TextView>(R.id.notice_toggle)
        // the choices stand open by default
        noticeBody.visibility = View.VISIBLE
        noticeToggle.text = getString(R.string.notice_toggle_open)
        noticeToggle.setOnClickListener {
            val open = noticeBody.visibility != View.VISIBLE
            noticeBody.visibility = if (open) View.VISIBLE else View.GONE
            noticeToggle.text = getString(if (open) R.string.notice_toggle_open else R.string.notice_toggle_closed)
        }
        findViewById<Button>(R.id.check_update).setOnClickListener { updateChecker.checkUpdate() }
        // only a small red dot on the home screen when a new version waits;
        // tapping it opens the update section in settings
        findViewById<View>(R.id.update_dot).setOnClickListener {
            showSettingsPage(true)
            val page = findViewById<android.widget.ScrollView>(R.id.settings_page)
            page.post { page.fullScroll(View.FOCUS_DOWN) }
        }
        if (savedInstanceState != null && savedInstanceState.containsKey("cal_year")) {
            calendarState = CalendarState(
                savedInstanceState.getInt("cal_year"),
                savedInstanceState.getInt("cal_month", 1).coerceIn(1, 12),
                Triple(
                    savedInstanceState.getInt("cal_sel_y"),
                    savedInstanceState.getInt("cal_sel_m", 1).coerceIn(1, 12),
                    savedInstanceState.getInt("cal_sel_d", 1).coerceIn(1, 31),
                ),
            )
        }
        setupTabs()
        setupNoticeInterval()
        findViewById<View>(R.id.tile_date).setOnClickListener { showTab(1) }
        choices.buildBeepSlots()
        setupAlertsAndTools()
        colorizeCards()
        // two independent ticks for the widget: the clock and the flag/country
        val tickFlag = findViewById<CheckBox>(R.id.check_show_ip)
        val tickClock = findViewById<CheckBox>(R.id.check_show_clock)
        tickFlag.isChecked = Prefs.showFlag(this)
        tickClock.isChecked = Prefs.showClock(this)
        tickFlag.setOnCheckedChangeListener { _, checked ->
            Prefs.setShowFlag(this, checked); showClockMode(); IpWidget.redrawFromCache(applicationContext)
        }
        tickClock.setOnCheckedChangeListener { _, checked ->
            Prefs.setShowClock(this, checked); showClockMode(); IpWidget.redrawFromCache(applicationContext)
        }
        showClockMode()
        val beepTimes = findViewById<View>(R.id.beep_container)
        val beepToggle = findViewById<TextView>(R.id.beep_times_toggle)
        beepToggle.text = getString(R.string.beep_times_closed)
        beepToggle.setOnClickListener {
            val open = beepTimes.visibility != View.VISIBLE
            beepTimes.visibility = if (open) View.VISIBLE else View.GONE
            beepToggle.text = getString(if (open) R.string.beep_times_open else R.string.beep_times_closed)
        }
        // the main page shows the data; the three lines at the top open and close the settings page
        val dataPage = findViewById<View>(R.id.data_page)
        val settingsPage = findViewById<View>(R.id.settings_page)
        val menu = findViewById<TextView>(R.id.menu_button)
        val title = findViewById<TextView>(R.id.page_title)
        val subtitle = findViewById<TextView>(R.id.page_subtitle)
        val updateBox = findViewById<View>(R.id.update_box)
        fun showSettings(on: Boolean) {
            settingsOpen = on
            settingsPage.visibility = if (on) View.VISIBLE else View.GONE
            if (on) {
                for (page in tabPages) page.visibility = View.GONE
            } else {
                showTab(currentTab, reload = false)
            }
            menu.text = if (on) "\u2715" else "\u2630"
            if (on) title.text = getString(R.string.settings_title)
            title.gravity = if (on) android.view.Gravity.END else android.view.Gravity.START
            subtitle.visibility = if (on) View.VISIBLE else View.GONE
            updateBox.visibility = if (on) View.GONE else View.VISIBLE
            findViewById<View>(R.id.update_age).visibility = if (on) View.GONE else View.VISIBLE
            findViewById<View>(R.id.bottom_tiles).visibility = if (on) View.GONE else View.VISIBLE
        }
        showSettingsPage = { showSettings(it) }
        menu.setOnClickListener { showSettings(settingsPage.visibility != View.VISIBLE) }
        backToData = {
            when {
                settingsPage.visibility == View.VISIBLE -> { showSettings(false); true }
                currentTab != 0 -> { showTab(0); true }
                else -> false
            }
        }
        val beepBody = findViewById<View>(R.id.beep_body)
        findViewById<CheckBox>(R.id.check_beep_enabled).apply {
            isChecked = Prefs.beepEnabled(this@MainActivity)
            beepBody.visibility = if (isChecked) View.VISIBLE else View.GONE
            setOnCheckedChangeListener { _, checked ->
                Prefs.setBeepEnabled(this@MainActivity, checked)
                beepBody.visibility = if (checked) View.VISIBLE else View.GONE
                if (checked) askNotificationPermission()
                Beeper.schedule(this@MainActivity)
            }
        }
        for ((id, key) in listOf(R.id.check_azan_fajr to "azan_fajr", R.id.check_azan_dhuhr to "azan_dhuhr", R.id.check_azan_maghrib to "azan_maghrib")) {
            findViewById<CheckBox>(id).apply {
                isChecked = Prefs.azanSound(this@MainActivity, key)
                setOnCheckedChangeListener { _, checked ->
                    Prefs.setAzanSound(this@MainActivity, key, checked)
                    if (checked && !Prefs.hasCity(this@MainActivity)) {
                        Toast.makeText(this@MainActivity, R.string.no_city_for_azan, Toast.LENGTH_LONG).show()
                        cityPicker.askCity()
                    }
                    Beeper.scheduleAzan(this@MainActivity)
                    refreshAzanSettings()
                }
            }
        }
        Beeper.schedule(this)
        Beeper.scheduleAzan(this)
        // the first time: the notification bar is on by default and its permission is
        // asked right away; every other permission is asked when its feature is switched on.
        if (!Prefs.firstRunDone(this)) {
            Prefs.setFirstRunDone(this)
            Prefs.setNoticeEnabled(this, true)
            Prefs.setShowSpeedNotice(this, true)
            askNotificationPermission()
            if (!Prefs.hasCity(this)) {
                // without a city there is no weather and no prayer time: Tehran until another is chosen
                Prefs.setCity(this, "\u062A\u0647\u0631\u0627\u0646", 35.6892, 51.3890)
                Prefs.setShowWeather(this, true)
                checkWeather.isChecked = true
            }
        }
        SpeedService.sync(this)
        findViewById<Button>(R.id.choose_beep_sound).apply {
            text = getString(R.string.beep_sound_button, choices.soundName(Prefs.beepSound(this@MainActivity)))
            setOnClickListener { choices.askSound(this) }
        }
        findViewById<Button>(R.id.about).setOnClickListener { showAbout() }
        findViewById<View>(R.id.add_widget).setOnClickListener { addWidget() }
        findViewById<Button>(R.id.add_widget_settings).setOnClickListener { addWidget() }
        // the slim add-widget row: closing it hides it for good (the action stays in settings)
        val widgetRow = findViewById<View>(R.id.widget_row)
        widgetRow.visibility = if (Prefs.widgetRowDismissed(this)) View.GONE else View.VISIBLE
        findViewById<View>(R.id.widget_row_close).setOnClickListener {
            Prefs.setWidgetRowDismissed(this)
            widgetRow.visibility = View.GONE
        }
        findViewById<View>(R.id.tile_home_usage).setOnClickListener { showTab(3) }
        findViewById<View>(R.id.tile_home_flag).setOnClickListener { refresh() }
        findViewById<Button>(R.id.notice_settings).setOnClickListener { openNoticeSettings() }
        // master switch: when off, the notification bar shows nothing and the other choices are greyed out
        findViewById<CheckBox>(R.id.check_notice_enabled).apply {
            isChecked = Prefs.noticeEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setNoticeEnabled(this@MainActivity, checked)
                noticeDependants(checked)
                noticeChanged(checked)
            }
        }
        noticeDependants(Prefs.noticeEnabled(this))
        checkSpeedNotice = findViewById(R.id.check_speed_notice)
        checkFlagNotice = findViewById(R.id.check_flag_notice)
        checkSpeedNotice.isChecked = Prefs.showSpeedNotice(this)
        checkSpeedNotice.setOnCheckedChangeListener { _, checked ->
            Prefs.setShowSpeedNotice(this, checked)
            noticeChanged(checked)
        }
        checkFlagNotice.isChecked = Prefs.showFlagNotice(this)
        checkFlagNotice.setOnCheckedChangeListener { _, checked ->
            Prefs.setShowFlagNotice(this, checked)
            noticeChanged(checked)
        }
        findViewById<Button>(R.id.choose_city).setOnClickListener { cityPicker.askCity() }
        grantUsage.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            } catch (e: Exception) {
                // no such settings page on this phone
            }
        }

        // rotation: come back to the same tab / settings page / calendar month
        if (savedInstanceState != null) {
            val tab = savedInstanceState.getInt("ui_tab", 0).coerceIn(0, 4)
            if (tab != 0) showTab(tab)   // reload: the tab content is rebuilt after rotation
            if (savedInstanceState.getBoolean("ui_settings", false)) showSettingsPage(true)
            val noticeOpen = savedInstanceState.getBoolean("ui_notice_open", true)
            findViewById<View>(R.id.notice_body).visibility = if (noticeOpen) View.VISIBLE else View.GONE
            findViewById<TextView>(R.id.notice_toggle).text =
                getString(if (noticeOpen) R.string.notice_toggle_open else R.string.notice_toggle_closed)
            val beepOpen = savedInstanceState.getBoolean("ui_beep_open", false)
            findViewById<View>(R.id.beep_container).visibility = if (beepOpen) View.VISIBLE else View.GONE
            findViewById<TextView>(R.id.beep_times_toggle).text =
                getString(if (beepOpen) R.string.beep_times_open else R.string.beep_times_closed)
        }
        show(IpLookup.cachedDisplay(this))
        showExtras()
        refresh()
        findViewById<Button>(R.id.battery).setOnClickListener { requestUnrestricted() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("ui_tab", currentTab)
        outState.putBoolean("ui_settings", settingsOpen)
        outState.putBoolean("ui_notice_open", findViewById<View>(R.id.notice_body)?.visibility == View.VISIBLE)
        outState.putBoolean("ui_beep_open", findViewById<View>(R.id.beep_container)?.visibility == View.VISIBLE)
        calendarState?.let { state ->
            outState.putInt("cal_year", state.year)
            outState.putInt("cal_month", state.month)
            outState.putInt("cal_sel_y", state.selected.first)
            outState.putInt("cal_sel_m", state.selected.second)
            outState.putInt("cal_sel_d", state.selected.third)
        }
    }


    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if ((requestCode == 31 || requestCode == 32) && resultCode == RESULT_OK) { backupResult(requestCode, data?.data); return }
        if (requestCode == 7 && resultCode == RESULT_OK) choices.onSoundPicked(data)
    }



    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()


    /** The lunar date can be moved a day or two to match the official Iranian announcement. */


    private fun isUnrestricted(): Boolean =
        getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) ?: true

    /** The phone's own question "let this app run without battery limits?" (otherwise it may be put to sleep). */
    private fun requestUnrestricted() {
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(android.net.Uri.parse("package:$packageName")),
            )
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (e2: Exception) {
                // no such settings page on this phone
            }
        }
    }


    private var backToData: () -> Boolean = { false }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!backToData()) super.onBackPressed()
    }

    /** The widget opens the app with "open" set: show that pop-up at once. */
    private fun handleOpen(from: Intent?) {
        val what = from?.getStringExtra("open") ?: return
        from.removeExtra("open")
        when (what) {
            "rate" -> showTab(4)
            "weather" -> showTab(2)
            "calendar" -> showTab(1)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpen(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshAzanSettings()
        handleOpen(intent)
        updateChecker.quietUpdateCheck()
        ChargeLog.observe(applicationContext, null, late = true)
        showExtras()
        updateExtras()
        // coming back to the app (e.g. after turning the VPN off in another app) must not
        // keep the old flag: show the current cached/offline state and look the IP up again
        // if the network changed while we were away (VPN server switch included),
        // the saved flag belongs to the old connection: drop it before showing anything
        val netChanged = NetWatch.networkChanged(this)
        if (netChanged) IpLookup.invalidate(this)
        show(IpLookup.cachedDisplay(this))
        if (netChanged || System.currentTimeMillis() - lastRefreshStarted > 20_000L) refresh()
        showClockMode()
        loadChart()
        loadTopApps()
        chargeHandler.removeCallbacks(chargeTick)
        chargeHandler.post(chargeTick)
        if (lastKnownDay.isEmpty()) lastKnownDay = dayStamp() else handleDayChangeIfNeeded()
        minuteHandler.removeCallbacks(minuteTick)
        scheduleMinuteTick()
    }

    override fun onPause() {
        super.onPause()
        chargeHandler.removeCallbacks(chargeTick)
        minuteHandler.removeCallbacks(minuteTick)
    }

    // ---- while the app stays open, the date / prayer line must not go stale:
    // one wake-up on the next minute boundary (or just after the next prayer,
    // whichever is sooner), never a polling loop
    private val minuteHandler = Handler(Looper.getMainLooper())
    private fun dayStamp(): String {
        val n = java.util.Calendar.getInstance()
        return n.get(java.util.Calendar.YEAR).toString() + "-" + n.get(java.util.Calendar.DAY_OF_YEAR)
    }
    private fun scheduleMinuteTick() {
        val now = System.currentTimeMillis()
        var delay = 60_000L - (now % 60_000L) + 250L   // just after the minute turns
        if (Prefs.showPrayer(this)) {
            Prayer.next(this, now)?.let { next ->
                val untilPrayer = next.time - now + 250L
                if (untilPrayer in 1 until delay) delay = untilPrayer
            }
        }
        minuteHandler.postDelayed(minuteTick, delay.coerceIn(250L, 60_250L))
    }
    /** Midnight passed while the app was open (or away): new date, occasion, usage day, calendar. */
    private fun handleDayChangeIfNeeded() {
        val today = dayStamp()
        if (today == lastKnownDay) return
        val wasSelected = calendarState?.selected
        lastKnownDay = today
        val n = java.util.Calendar.getInstance()
        val t = PersianDate.fromGregorian(
            n.get(java.util.Calendar.YEAR), n.get(java.util.Calendar.MONTH) + 1,
            n.get(java.util.Calendar.DAY_OF_MONTH),
        )
        calendarState?.let { state ->
            // if the calendar was standing on the old "today", move it to the new
            // today; a month the person jumped to on purpose stays where it is
            if (wasSelected != null && state.selected == wasSelected &&
                state.year == wasSelected.first && state.month == wasSelected.second &&
                wasSelected != t
            ) {
                // only follow when the selected day was yesterday, not an old jump target
                val yesterday = (n.clone() as java.util.Calendar).apply { add(java.util.Calendar.DAY_OF_YEAR, -1) }
                val y = PersianDate.fromGregorian(
                    yesterday.get(java.util.Calendar.YEAR), yesterday.get(java.util.Calendar.MONTH) + 1,
                    yesterday.get(java.util.Calendar.DAY_OF_MONTH),
                )
                if (wasSelected == y) {
                    state.year = t.first; state.month = t.second; state.selected = t
                }
            }
        }
        calendarColumn?.let { column ->
            column.removeAllViews()
            column.addView(CalendarDialog.buildView(this, calendarState))
        }
        updateExtras()
    }

    private val minuteTick = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            handleDayChangeIfNeeded()
            showExtras()
            updateAge()
            scheduleMinuteTick()
        }
    }

    // ---------------------------------------------------------------- the charging box: refreshed every 2 seconds while the app is open
    private val chargeHandler = Handler(Looper.getMainLooper())
    private val chargeTick = object : Runnable {
        override fun run() {
            showCharge()
            chargeHandler.postDelayed(this, 2000L)
        }
    }

    private fun showCharge() {
        val box = findViewById<TextView>(R.id.charge_now)
        val info = ChargeInfo.read(this)
        findViewById<TextView>(R.id.home_battery_line).text =
            if (info == null) "" else "\uD83D\uDD0B " + PersianDate.digits(info.level) + "\u066A" + (if (info.charging) " \u26A1" else "")
        val card = findViewById<View>(R.id.card_battery)
        if (info == null) { box.visibility = View.GONE; card.visibility = View.GONE; return }
        box.visibility = View.VISIBLE
        card.visibility = View.VISIBLE
        val lines = ArrayList<String>()
        val temp = String.format(java.util.Locale.US, "%.1f", info.tempTenths / 10.0)
        if (info.charging) {
            val source = getString(when (info.source) { 3 -> R.string.charge_wireless; 2 -> R.string.charge_usb; else -> R.string.charge_cable })
            lines.add(getString(R.string.charge_on, source, info.level))
            if (info.milliAmps > 0) {
                lines.add(getString(R.string.charge_power, String.format(java.util.Locale.US, "%.1f", info.watts)))
                lines.add(getString(R.string.charge_current, info.milliAmps))
            } else {
                lines.add(getString(R.string.charge_unknown))
            }
            if (info.millivolts > 0) lines.add(getString(R.string.charge_voltage, String.format(java.util.Locale.US, "%.2f", info.millivolts / 1000.0)))
            if (info.minutesLeft > 0) {
                val h = info.minutesLeft / 60
                val m = info.minutesLeft % 60
                lines.add(when {
                    h == 0 -> getString(R.string.charge_left_min, m)
                    m == 0 -> getString(R.string.charge_left_hours, h)
                    else -> getString(R.string.charge_left, h, m)
                })
            }
        } else if (info.full && info.source != 0) {
            lines.add(getString(R.string.charge_full, info.level))
        } else {
            lines.add(getString(R.string.charge_off, info.level))
        }
        lines.add(getString(R.string.charge_temp, temp))
        BatteryHealth.shortText(this)?.let { lines.add(it) }
        box.text = lines.joinToString("\n")
        val last = DetailDialogs.lastChargeLines(this)
        findViewById<TextView>(R.id.last_charge).apply {
            text = if (last.isEmpty()) getString(R.string.charge_card_none) else last.joinToString("\n")
            alpha = if (last.isEmpty()) 0.85f else 1f
        }
    }

    /** The seven-day chart: the system's numbers are read off the main thread. */
    /** The azan settings lines: which call sounds next, and the exact-alarm warning. */
    private fun refreshAzanSettings() {
        val nextLine = findViewById<TextView>(R.id.azan_next) ?: return
        val warning = findViewById<TextView>(R.id.azan_exact_warning) ?: return
        if (!Beeper.anyAzanSound(this)) {
            nextLine.text = getString(R.string.azan_next_none)
        } else if (!Prefs.hasCity(this)) {
            nextLine.text = getString(R.string.azan_next_no_city)
        } else {
            // the next call that will actually sound (its tick is on)
            var cursor = System.currentTimeMillis()
            var sounding: Azan? = null
            repeat(8) {
                if (sounding == null) {
                    val candidate = Prayer.next(this, cursor)
                    if (candidate == null) return@repeat
                    if (Prefs.azanSound(this, resources.getResourceEntryName(candidate.nameRes))) {
                        sounding = candidate
                    } else {
                        cursor = candidate.time
                    }
                }
            }
            val azan = sounding
            nextLine.text = if (azan == null) getString(R.string.azan_next_no_city)
            else getString(R.string.azan_next_line, getString(azan.nameRes), Prayer.clockText(azan.time))
        }
        val exactOff = Build.VERSION.SDK_INT >= 31 && (Beeper.anyAzanSound(this) || Beeper.exactAlarmWarningNeeded(this)) &&
            !(getSystemService(android.app.AlarmManager::class.java)?.canScheduleExactAlarms() ?: true)
        warning.visibility = if (exactOff) View.VISIBLE else View.GONE
    }

    // ---------------------------------------------------------------- alerts, tools, backup, top apps
    private fun setupAlertsAndTools() {
        val charge = findViewById<CheckBox>(R.id.check_charge_alert)
        val rain = findViewById<CheckBox>(R.id.check_rain_alert)
        charge.isChecked = Prefs.chargeAlert(this)
        rain.isChecked = Prefs.rainAlert(this)
        charge.setOnCheckedChangeListener { _, on ->
            Prefs.setChargeAlert(this, on)
            if (on) askNotificationPermission()
        }
        rain.setOnCheckedChangeListener { _, on ->
            Prefs.setRainAlert(this, on)
            if (on) askNotificationPermission()
        }
        val volume = findViewById<android.widget.SeekBar>(R.id.azan_volume)
        volume.progress = Prefs.azanVolume(this)
        volume.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: android.widget.SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) Prefs.setAzanVolume(this@MainActivity, value)
            }
            override fun onStartTrackingTouch(bar: android.widget.SeekBar) {}
            // let go of the slider: the sound plays once with the new loudness
            override fun onStopTrackingTouch(bar: android.widget.SeekBar) {
                Thread { Beeper.playAzanRecording(applicationContext) }.start()
            }
        })
        // same sound path as the real call: recording, then the phone's voice, then the melody;
        // it does not touch the armed alarm
        findViewById<Button>(R.id.azan_test).setOnClickListener {
            Thread {
                val ok = Beeper.playAzanRecording(applicationContext) ||
                    Beeper.sayAllahuAkbar(applicationContext)
                if (!ok) Beeper.play(applicationContext, Prefs.beepSound(applicationContext))
            }.start()
        }
        findViewById<TextView>(R.id.azan_exact_warning).setOnClickListener {
            val intent = Intent(
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                android.net.Uri.parse("package:$packageName"),
            )
            try {
                startActivity(intent)
            } catch (e: Exception) {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:$packageName"),
                        ),
                    )
                } catch (e2: Exception) { }
            }
        }
        refreshAzanSettings()
        findViewById<Button>(R.id.backup_save).setOnClickListener {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "Mostafa-MultiWidget-backup.json")
            }
            try { startActivityForResult(intent, 31) } catch (e: Exception) { }
        }
        findViewById<Button>(R.id.backup_load).setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            try { startActivityForResult(intent, 32) } catch (e: Exception) { }
        }
    }

    private fun backupResult(requestCode: Int, uri: android.net.Uri?) {
        uri ?: return
        val app = applicationContext
        // file work off the main thread; "saved" is only said when bytes were written
        Thread {
            var saved = false
            var loaded = false
            try {
                if (requestCode == 31) {
                    val bytes = Prefs.exportJson(app).toByteArray(Charsets.UTF_8)
                    val stream = contentResolver.openOutputStream(uri)
                    if (stream != null) {
                        stream.use { it.write(bytes); it.flush() }
                        saved = true
                    }
                } else {
                    val text = contentResolver.openInputStream(uri)?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
                    loaded = text.isNotEmpty() && Prefs.importJson(app, text)
                }
            } catch (e: Exception) {
                saved = false
                loaded = false
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when {
                    requestCode == 31 && saved ->
                        Toast.makeText(this, R.string.backup_saved, Toast.LENGTH_LONG).show()
                    requestCode != 31 && loaded -> {
                        Toast.makeText(this, R.string.backup_loaded, Toast.LENGTH_LONG).show()
                        SpeedService.sync(this)
                        Beeper.schedule(this)
                        Beeper.scheduleAzan(this)
                        IpWidget.redrawFromCache(applicationContext)
                        recreate()
                    }
                    else -> Toast.makeText(this, R.string.backup_bad, Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /** The five apps that used the most data today (needs the usage access): icon, name, a bar and the size. */
    private fun loadTopApps() {
        val box = findViewById<LinearLayout>(R.id.top_apps)
        Thread {
            val list = Usage.topApps(applicationContext, 5)
            val icons = list.map { app ->
                try { app.pkg?.let { packageManager.getApplicationIcon(it) } } catch (e: Exception) { null }
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                box.removeAllViews()
                if (list.isEmpty()) {
                    box.addView(TextView(this).apply { text = getString(R.string.top_apps_none); textSize = 14f })
                    return@runOnUiThread
                }
                val biggest = list.maxOf { it.bytes }.coerceAtLeast(1L)
                val match = LinearLayout.LayoutParams.MATCH_PARENT
                val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
                for ((i, app) in list.withIndex()) {
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        layoutDirection = View.LAYOUT_DIRECTION_LTR
                        setPadding(0, dp(5), 0, dp(5))
                    }
                    row.addView(android.widget.ImageView(this).apply { setImageDrawable(icons[i]) }, LinearLayout.LayoutParams(dp(28), dp(28)))
                    row.addView(
                        TextView(this).apply {
                            text = app.name
                            textSize = 14f
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            setPadding(dp(10), 0, dp(8), 0)
                        },
                        LinearLayout.LayoutParams(0, wrap, 1.1f),
                    )
                    val bar = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setBackgroundResource(R.drawable.bar_track)
                    }
                    val share = (app.bytes * 100 / biggest).toInt().coerceIn(4, 100)
                    bar.addView(View(this).apply { setBackgroundResource(R.drawable.bar_fill) }, LinearLayout.LayoutParams(0, match, share.toFloat()))
                    bar.addView(View(this), LinearLayout.LayoutParams(0, match, (100 - share).toFloat()))
                    row.addView(bar, LinearLayout.LayoutParams(0, dp(8), 1.2f))
                    row.addView(
                        TextView(this).apply {
                            text = Formatter.formatShortFileSize(applicationContext, app.bytes)
                            textSize = 13f
                            gravity = Gravity.END
                            minWidth = dp(60)
                            setPadding(dp(8), 0, 0, 0)
                        },
                        LinearLayout.LayoutParams(wrap, wrap),
                    )
                    box.addView(row)
                    if (i < list.lastIndex) {
                        box.addView(View(this@MainActivity).apply { setBackgroundResource(R.drawable.line_soft) },
                            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))
                    }
                }
            }
        }.start()
    }

    private fun loadChart() {
        val chart = findViewById<UsageChart>(R.id.usage_chart)
        val legend = findViewById<TextView>(R.id.chart_legend)
        chart.textColor = legend.currentTextColor
        val days = resources.getStringArray(R.array.day_short)
        Thread {
            val data = Usage.history(applicationContext, 7)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (data.isEmpty()) {
                    chart.data = emptyList()
                    legend.text = getString(R.string.usage_no_access)
                } else {
                    // Calendar: Saturday = 7 -> index 0 of the day names (Saturday first)
                    val labels = (data.size - 1 downTo 0).map { back ->
                        val c = java.util.Calendar.getInstance().apply { add(java.util.Calendar.DAY_OF_YEAR, -back) }
                        days[c.get(java.util.Calendar.DAY_OF_WEEK) % 7]
                    }
                    chart.labels = labels
                    chart.data = data
                    val sum = data.sumOf { maxOf(0L, it.wifi) + maxOf(0L, it.mobile) }
                    legend.text = getString(R.string.chart_legend, android.text.format.Formatter.formatShortFileSize(applicationContext, sum))
                }
            }
        }.start()
    }

    /** The choices under the master switch can only be changed while it is on. */
    private fun noticeDependants(enabled: Boolean) {
        for (id in intArrayOf(
            R.id.check_speed_notice, R.id.check_flag_notice, R.id.check_notice_temp,
            R.id.check_notice_date, R.id.check_notice_rate, R.id.check_notice_usage, R.id.check_notice_prayer,
            R.id.icon_style, R.id.notice_interval,
        )) {
            findViewById<View>(id)?.apply {
                isEnabled = enabled
                alpha = if (enabled) 1f else 0.45f
            }
        }
    }

    /** Starts / stops the notifications; from Android 13 the notification permission is needed first. */
    private fun noticeChanged(turnedOn: Boolean) {
        if (turnedOn && Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 5)
        }
        SpeedService.sync(this)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 6) {
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) cityPicker.useGps()
            else {
                Toast.makeText(this, R.string.gps_denied, Toast.LENGTH_LONG).show()
                cityPickFinished()
            }
            return
        }
        if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, R.string.notice_denied, Toast.LENGTH_LONG).show()
        }
        SpeedService.sync(this)
    }

    /** Asks the home screen to add the widget (the phone shows its own "add" question). */
    private fun addWidget() {
        val manager = getSystemService(AppWidgetManager::class.java)
        val provider = ComponentName(this, IpWidget::class.java)
        if (manager != null && manager.isRequestPinAppWidgetSupported) {
            manager.requestPinAppWidget(provider, null, null)
        } else {
            Toast.makeText(this, R.string.pin_unsupported, Toast.LENGTH_LONG).show()
        }
    }

    /** The phone's own page for the speed notification: there it can be set to "silent" or collapsed. */
    private fun openNoticeSettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, SpeedService.CHANNEL),
            )
        } catch (e: Exception) {
            try {
                startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
                )
            } catch (e2: Exception) {
                // no such settings page on this phone
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun showAbout() {
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (e: Exception) {
            ""
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.about)
            .setMessage(getString(R.string.about_text, version, SOURCE_URL))
            .setPositiveButton(R.string.source_code) { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(SOURCE_URL)))
                } catch (e: Exception) {
                    // no browser installed
                }
            }
            .setNegativeButton(android.R.string.ok, null)
            .show()
    }

    private fun show(display: Display) {
        currentIp = display.ip
        flagView.text = display.flag
        countryView.text = display.title
        ipView.text = display.ip
        detailView.text = display.detail
        // the small flag tile on the home page shows the same state (offline included)
        findViewById<TextView>(R.id.home_flag).text = display.flag
        findViewById<TextView>(R.id.home_country).text = display.title
        findViewById<TextView>(R.id.home_ip).apply {
            text = display.ip
            visibility = if (display.ip.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    /** Today's five prayer times in one slim row under the azan line; the next one is highlighted. */
    private fun showPrayerStrip() {
        val strip = findViewById<LinearLayout>(R.id.prayer_strip)
        val divider = findViewById<View>(R.id.prayer_divider)
        val times = if (Prefs.showPrayer(this)) Prayer.today(this) else emptyList()
        strip.removeAllViews()
        if (times.isEmpty()) {
            strip.visibility = View.GONE
            divider.visibility = View.GONE
            return
        }
        strip.visibility = View.VISIBLE
        divider.visibility = View.VISIBLE
        val now = System.currentTimeMillis()
        val nextIndex = times.indexOfFirst { it.time > now }
        for ((index, azan) in times.withIndex()) {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(2), dp(6), dp(2), dp(6))
                if (index == nextIndex) setBackgroundResource(R.drawable.tab_active_bg)
            }
            cell.addView(TextView(this).apply {
                text = getString(azan.nameRes)
                textSize = 12f
                gravity = Gravity.CENTER
                alpha = if (index == nextIndex) 1f else 0.85f
                if (index == nextIndex) setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            cell.addView(TextView(this).apply {
                text = Prayer.clockText(azan.time)
                textSize = 14f
                gravity = Gravity.CENTER
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                if (index == nextIndex) setTextColor(0xFF3D6FE0.toInt())
            })
            strip.addView(cell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (index > 0) marginStart = dp(4)
            })
        }
    }

    /** Fills in the weather, today's volume, the city name and the permission button from what is saved. */
    private fun showExtras() {
        val rateView = findViewById<TextView>(R.id.rate_now)
        rateView.text = Rate.format(Rate.cached(this))
        findViewById<View>(R.id.card_rate).visibility = if (Prefs.showRate(this)) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.rate_trend).apply {
            val change = Rate.changePercent(this@MainActivity)
            if (change == null || change == 0.0) {
                visibility = View.GONE
            } else {
                visibility = View.VISIBLE
                // same convention as the prices tab: a rise is green, a fall is red
                text = (if (change > 0) "\u25B2 " else "\u25BC ") + String.format(java.util.Locale.US, "%.2f%%", Math.abs(change))
                setTextColor(if (change > 0) 0xFF27AE60.toInt() else 0xFFE5484D.toInt())
            }
        }
        staleAgeText(findViewById(R.id.rate_age), Rate.cachedAt(this))
        // gold gets its own row (label right, price left) so RTL/LTR mixing cannot scramble it
        val gold = Rate.cachedGold(this)
        val showGold = Prefs.showGold(this) && gold != null
        findViewById<View>(R.id.gold_row).visibility = if (showGold) View.VISIBLE else View.GONE
        findViewById<View>(R.id.gold_divider).visibility = if (showGold) View.VISIBLE else View.GONE
        if (showGold) {
            findViewById<TextView>(R.id.gold_now).text =
                Rate.displayValue("\u06AF\u0631\u0645 18 \u062A\u0647\u0631\u0627\u0646", Rate.formatGold(gold!!))
        }
        showPrayerStrip()
        val now = java.util.Calendar.getInstance()
        dateNow.text = PersianDate.full(now).substringBefore("\n")
        findViewById<TextView>(R.id.greg_now).text = PersianDate.gregorian(now)
        val occasion = Occasions.today()
        findViewById<TextView>(R.id.occasion_bar).apply {
            if (occasion == null || currentTab != 0 || settingsOpen) {
                visibility = View.GONE
            } else {
                visibility = View.VISIBLE
                text = Occasions.label(occasion)
                setBackgroundResource(if (occasion.holiday) R.drawable.chip_red else R.drawable.chip_purple)
            }
        }
        findViewById<View>(R.id.tile_date).visibility = if (Prefs.showDate(this)) View.VISIBLE else View.GONE

        // the prayer call that is next
        val azan = if (Prefs.showPrayer(this)) Prayer.next(this) else null
        findViewById<View>(R.id.azan_divider).visibility = View.VISIBLE
        findViewById<TextView>(R.id.azan_now).apply {
            if (azan == null) {
                visibility = View.GONE
            } else {
                visibility = View.VISIBLE
                text = getString(R.string.azan_word) + " " + getString(azan.nameRes) + " " + Prayer.clockText(azan.time) + " (" +
                    Prayer.remainingText(azan.time - System.currentTimeMillis()) + " " + getString(R.string.azan_left) + ")"
            }
        }

        // the weather tile: big temperature, smaller high / low, air quality and the city
        val weather = Weather.cached(this)
        val tile = findViewById<View>(R.id.tile_weather)
        if (Prefs.hasCity(this) && weather != null) {
            tile.visibility = View.VISIBLE
            val night = now.get(java.util.Calendar.HOUR_OF_DAY).let { it < 6 || it >= 18 }
            findViewById<TextView>(R.id.sun_now).text = if (night && weather.code == 0) "\uD83C\uDF19" else Weather.symbol(weather.code)
            weatherNow.text = Math.round(weather.temp).toString() + "\u00B0"
            findViewById<TextView>(R.id.range_now).text = Weather.range(weather)
            findViewById<TextView>(R.id.aqi_now).apply {
                if (weather.aqi >= 0) {
                    val level = Weather.aqiLevel(weather.aqi)
                    visibility = View.VISIBLE
                    text = "آلودگی هوا " + weather.aqi
                    setBackgroundResource(intArrayOf(R.drawable.aqi_bg_0, R.drawable.aqi_bg_1, R.drawable.aqi_bg_2, R.drawable.aqi_bg_3, R.drawable.aqi_bg_4, R.drawable.aqi_bg_5)[level.coerceIn(0, 5)])
                    setTextColor(if (level == 1 || level == 2) 0xFF222222.toInt() else 0xFFFFFFFF.toInt())
                } else {
                    // سامانه ملی نرسید (مثلاً VPN روشن): «—» به‌جای عدد تقریبی
                    visibility = View.VISIBLE
                    text = "آلودگی هوا —" + if (Weather.aqiDiag.isEmpty()) "" else " (" + Weather.aqiDiag + ")"
                    setBackgroundResource(R.drawable.aqi_bg_1)
                    setTextColor(0xFF222222.toInt())
                }
            }
            findViewById<TextView>(R.id.city_now).text = "\u2068" + Prefs.cityLabel(this) + "\u2069"
            staleAgeText(findViewById(R.id.weather_age), Weather.cachedAt(this))
        } else {
            tile.visibility = View.GONE
        }

        updateAge()
        cityName.text = if (Prefs.hasCity(this)) Prefs.cityName(this) else getString(R.string.no_city)

        // the small usage tile on the home page: today's total (the battery line is kept by showCharge)
        findViewById<TextView>(R.id.home_usage_line).text = when {
            !Usage.hasAccess(this) -> getString(R.string.usage_no_access)
            else -> Usage.cached(this)?.let {
                Formatter.formatShortFileSize(this, maxOf(0L, it.wifi) + maxOf(0L, it.mobile))
            } ?: "\u2026"
        }

        val hasAccess = Usage.hasAccess(this)
        grantUsage.visibility = if (hasAccess) View.GONE else View.VISIBLE
        findViewById<Button>(R.id.battery).visibility = if (isUnrestricted()) View.GONE else View.VISIBLE
        val used = Usage.cached(this)
        usageNow.text = when {
            !hasAccess -> getString(R.string.usage_no_access)
            used != null -> Usage.englishLine(used)
            else -> ""
        }
        usageNow.visibility = if (usageNow.text.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Looks up the weather / volume in the background, then redraws this screen and the widget. */
    private fun updateExtras(weatherMaxAgeMs: Long = 2 * 60 * 1000L) {
        val app = applicationContext
        Thread {
            try {
                Weather.refreshIfStale(app, weatherMaxAgeMs)
                Rate.refreshIfStale(app, weatherMaxAgeMs)
                Usage.update(app)
            } catch (e: Exception) {
                // optional extras
            }
            IpWidget.redrawFromCache(app)
            runOnUiThread { if (!isFinishing) showExtras() }
        }.start()
    }

    private var lastUpdated = 0L
    private var lastRefreshStarted = 0L

    /** "Updated: just now" / "5 min ago" at the top of the first page. */
    private fun updateAge() {
        val view = findViewById<TextView>(R.id.update_age)
        val ageMs = if (lastUpdated != 0L) System.currentTimeMillis() - lastUpdated else IpLookup.cacheAgeMs(this)
        if (ageMs < 0L || ageMs == Long.MAX_VALUE) { view.text = ""; return }
        val minutes = (ageMs / 60000L).toInt()
        val label = when {
            minutes < 1 -> getString(R.string.now_word)
            minutes < 60 -> getString(R.string.min_ago, minutes)
            else -> getString(R.string.hour_ago, minutes / 60)
        }
        view.text = getString(R.string.last_update, label) + if (ageMs > 3_600_000L) " ⚠" else ""
    }

    private val refreshGeneration = java.util.concurrent.atomic.AtomicInteger(0)

    private fun refresh() {
        val app = applicationContext
        lastRefreshStarted = System.currentTimeMillis()
        refreshButton.isEnabled = false
        // only the newest lookup may save and draw: an older one may have asked
        // through the previous connection (for example before a VPN server switch)
        val mine = refreshGeneration.incrementAndGet()
        Thread {
            val info = if (NetWatch.isOnline(app)) IpLookup.fetch() else null
            if (mine != refreshGeneration.get()) return@Thread
            if (info != null) IpLookup.save(app, info) else IpLookup.markFailed(app)
            val display = if (info != null) IpLookup.describe(app, info) else IpLookup.offline(app)
            runOnUiThread {
                if (!isFinishing && mine == refreshGeneration.get()) {
                    show(display)
                    refreshButton.isEnabled = true
                    lastUpdated = System.currentTimeMillis()
                    updateAge()
                }
            }
            IpWidget.render(app, display)
            updateExtras()
        }.start()
    }

    /** Android 15 (targetSdk 35) draws edge to edge: pad the root by the system bars. */
    private fun applyWindowInsets() {
        val root = findViewById<View>(R.id.root)
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                // WindowInsets.Type does not exist before Android 11 (API 30)
                @Suppress("DEPRECATION")
                view.setPadding(
                    insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom,
                )
            }
            insets
        }
    }

    /** The notification permission, asked when a feature that needs it is switched on. */
    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 5)
        }
    }

    /**
     * The five fixed bottom tabs: home, calendar, weather, stats, rates.
     * Each tab is a page inside the main screen; stats (usage chart, battery,
     * top apps) lives only in its tab, not on the home page any more.
     */
    private fun setupTabs() {
        val root = findViewById<LinearLayout>(R.id.root)
        val dataPage = findViewById<View>(R.id.data_page)
        val settingsPage = findViewById<View>(R.id.settings_page)
        val bar = findViewById<LinearLayout>(R.id.bottom_tiles)

        fun tabPage(): Pair<android.widget.ScrollView, LinearLayout> {
            val column = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(16), dp(16), dp(16))
            }
            val page = android.widget.ScrollView(this).apply {
                visibility = View.GONE
                addView(column)
            }
            root.addView(page, root.indexOfChild(settingsPage), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f,
            ))
            return page to column
        }

        val (calendarPage, calendarCol) = tabPage()
        calendarColumn = calendarCol
        if (calendarState == null) {
            val n = java.util.Calendar.getInstance()
            val t = PersianDate.fromGregorian(n.get(java.util.Calendar.YEAR), n.get(java.util.Calendar.MONTH) + 1, n.get(java.util.Calendar.DAY_OF_MONTH))
            calendarState = CalendarState(t.first, t.second, t)
        }
        calendarCol.setPadding(dp(10), dp(8), dp(10), dp(8))
        calendarCol.addView(CalendarDialog.buildView(this, calendarState))
        val (weatherPage, weatherCol) = tabPage()
        weatherColumn = weatherCol
        val (statsPage, statsColumn) = tabPage()
        // move the battery, usage-chart and top-apps cards off the home page into the stats tab
        for (id in intArrayOf(R.id.card_battery, R.id.card_usage, R.id.card_top_apps)) {
            val card = findViewById<View>(id)
            val parent = card.parent as? android.view.ViewGroup
            parent?.removeView(card)
            // drop the small spacer that sat between the battery and rate cards on the home page
            if (id == R.id.card_battery && parent != null) {
                for (i in parent.childCount - 1 downTo 0) {
                    if (parent.getChildAt(i) is android.widget.FrameLayout) parent.removeViewAt(i)
                }
            }
            card.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { if (statsColumn.childCount > 0) topMargin = dp(12) }
            statsColumn.addView(card)
        }
        val (ratePage, rateCol) = tabPage()
        rateColumn = rateCol

        tabPages.clear()
        tabPages.addAll(listOf(dataPage, calendarPage, weatherPage, statsPage, ratePage))

        // the tab bar itself: five equal buttons, one line each, above the system bars
        // (the root already pads for the navigation bar, so the bar is never under it)
        bar.removeAllViews()
        bar.setPadding(dp(8), dp(6), dp(8), dp(8))
        val tabs = listOf(
            "\uD83C\uDFE0" to R.string.tab_home,
            "\uD83D\uDCC5" to R.string.tile_calendar,
            "\uD83C\uDF24\uFE0F" to R.string.tile_weather,
            "\uD83D\uDCCA" to R.string.tile_stats,
            "\uD83D\uDCB1" to R.string.tab_rate,
        )
        tabButtons.clear()
        for ((index, tab) in tabs.withIndex()) {
            val button = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setPadding(dp(2), dp(8), dp(2), dp(6))
                setBackgroundResource(R.drawable.tab_bg)
                contentDescription = getString(tab.second)
                setOnClickListener { showTab(index) }
            }
            button.addView(TextView(this).apply {
                text = tab.first
                textSize = 22f
                gravity = Gravity.CENTER
                includeFontPadding = false
            })
            button.addView(TextView(this).apply {
                text = getString(tab.second)
                textSize = 13f
                maxLines = 1
                gravity = Gravity.CENTER
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, dp(4), 0, 0)
            })
            val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            if (index > 0) params.marginStart = dp(8)
            bar.addView(button, params)
            tabButtons.add(button)
        }
        showTab(0, reload = false)
    }

    /** Shows one bottom tab and marks its button; settings is closed on the way. */
    private fun showTab(index: Int, reload: Boolean = true) {
        if (tabPages.isEmpty()) return
        currentTab = index
        findViewById<View>(R.id.settings_page).visibility = View.GONE
        findViewById<View>(R.id.bottom_tiles).visibility = View.VISIBLE
        findViewById<View>(R.id.update_box).visibility = View.VISIBLE
        findViewById<TextView>(R.id.menu_button).text = "\u2630"
        findViewById<View>(R.id.page_subtitle).visibility = View.GONE
        val title = findViewById<TextView>(R.id.page_title)
        title.gravity = Gravity.START
        title.text = getString(
            when (index) {
                1 -> R.string.tile_calendar
                2 -> R.string.tile_weather
                3 -> R.string.tile_stats
                4 -> R.string.rate_tab_title
                else -> R.string.app_name
            },
        )
        // the occasion bar belongs to the home page
        val occasion = findViewById<View>(R.id.occasion_bar)
        if (index != 0) occasion.visibility = View.GONE else showExtras()
        for ((i, page) in tabPages.withIndex()) {
            page.visibility = if (i == index) View.VISIBLE else View.GONE
        }
        val accent = 0xFF3D6FE0.toInt()
        for ((i, button) in tabButtons.withIndex()) {
            val label = button.getChildAt(1) as TextView
            if (i == index) {
                label.setTextColor(accent)
                button.setBackgroundResource(R.drawable.tab_active_bg)
                button.alpha = 1f
            } else {
                label.setTextColor(title.currentTextColor)
                button.setBackgroundResource(R.drawable.tab_bg)
                button.alpha = 0.85f
            }
        }
        if (!reload) return
        when (index) {
            2 -> weatherColumn?.let { DetailDialogs.loadWeatherTab(this, it) { ageText(Weather.cachedAt(this)) } }
            3 -> { loadChart(); loadTopApps(); showCharge() }
            4 -> rateColumn?.let { DetailDialogs.loadPricesTab(this, it) { ageText(Rate.cachedAt(this)) } }
        }
    }


    /** How often the notification redraws: 1, 2 or 5 seconds (battery). */
    private fun setupNoticeInterval() {
        val button = findViewById<Button>(R.id.notice_interval)
        fun paint() {
            button.text = getString(R.string.notice_interval_button, Prefs.noticeIntervalSec(this))
        }
        paint()
        button.setOnClickListener {
            val options = intArrayOf(1, 2, 5)
            val labels = options.map { getString(R.string.notice_interval_button, it) }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle(R.string.notice_interval_title)
                .setSingleChoiceItems(labels, options.indexOf(Prefs.noticeIntervalSec(this)).coerceAtLeast(0)) { dialog, which ->
                    dialog.dismiss()
                    Prefs.setNoticeIntervalSec(this, options[which])
                    paint()
                    SpeedService.sync(this)
                }
                .show()
        }
    }

    /** Age text with a visible stale mark once a reading is over an hour old. */
    private fun staleAgeText(view: TextView, atMs: Long) {
        val base = ageText(atMs)
        val stale = atMs > 0L && System.currentTimeMillis() - atMs > 3_600_000L
        view.text = if (stale && base.isNotEmpty()) "⚠ $base" else base
        if (stale) view.setTextColor(0xFFE5484D.toInt())
        else view.setTextColor(view.textColors.defaultColor.let { if (it == 0xFFE5484D.toInt()) detailView.currentTextColor else it })
    }

    /** "just now" / "10 min ago" / "2 h ago" for a saved reading, or "" when there is none. */
    private fun ageText(atMs: Long): String {
        if (atMs <= 0L) return ""
        val minutes = ((System.currentTimeMillis() - atMs) / 60000L).toInt()
        return when {
            minutes < 1 -> getString(R.string.now_word)
            minutes < 60 -> getString(R.string.min_ago, minutes)
            else -> getString(R.string.hour_ago, minutes / 60)
        }
    }

    private fun copyIp() {
        if (currentIp.isEmpty()) return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("IP", currentIp))
        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
    }

    /** Every card of the two pages has its own colour: tinted frame (set in the layout), title, check boxes and buttons. */
    private fun colorizeCards() {
        val colours = intArrayOf(
            0xFF3D6FE0.toInt(), 0xFF2E9E6B.toInt(), 0xFFF08A1C.toInt(), 0xFF8E54E9.toInt(),
            0xFFE0508F.toInt(), 0xFF1BA3B8.toInt(), 0xFFC99A00.toInt(), 0xFFE05A3A.toInt(),
        )
        val cards = ArrayList<View>()
        for (pageId in intArrayOf(R.id.data_page, R.id.settings_page)) {
            val column = (findViewById<android.view.ViewGroup>(pageId)).getChildAt(0) as? android.view.ViewGroup ?: continue
            for (i in 0 until column.childCount) cards.add(column.getChildAt(i))
        }
        cards.forEachIndexed { index, card ->
            val colour = colours[index % colours.size]
            val tint = android.content.res.ColorStateList.valueOf(colour)
            fun paint(view: View) {
                when (view) {
                    is CheckBox -> view.buttonTintList = tint
                    is Button -> { view.backgroundTintList = tint; view.setTextColor(0xFFFFFFFF.toInt()) }
                    is android.view.ViewGroup -> for (i in 0 until view.childCount) paint(view.getChildAt(i))
                }
            }
            paint(card)
        }
    }

    /** First page follows the two ticks: flag/IP card, or the small flag tile beside the clock. */
    private fun showClockMode() {
        val clock = Prefs.showClock(this)
        val flag = Prefs.showFlag(this)
        findViewById<View>(R.id.ip_card).visibility = if (flag && !clock) View.VISIBLE else View.GONE
        findViewById<View>(R.id.tile_home_flag).visibility = if (flag && clock) View.VISIBLE else View.GONE
        findViewById<View>(R.id.clock_main).visibility = View.VISIBLE
    }


    /** Downloads the new app file (with a progress bar) and gives it to the installer. */
}
