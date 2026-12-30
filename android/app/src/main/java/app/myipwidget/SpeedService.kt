package app.myipwidget

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.RemoteViews
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps up to two notifications alive:
 *  - the speed one: the status-bar icon shows the download speed; the text shows both speeds,
 *    the weather and today's volume;
 *  - the flag one: the status-bar icon shows the country code (status-bar icons can only be
 *    one-colour, so a coloured flag is not possible there); the text has the flag, country and IP.
 */
class SpeedService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private val busy = AtomicBoolean(false)
    private var running = false
    private var lastRx = -1L
    private var lastTx = -1L
    private var lastTime = 0L
    private var down = 0.0
    private var up = 0.0
    private var ticks = 0
    private var lastIpCheck = 0L
    private var lastExtrasCheck = 0L
    private var flagShown: String? = null
    private var asForeground = false
    private var lastMainKey: String? = null
    private var lastBuiltKey: String = ""
    private var lastFlagKey: String? = null
    @Volatile private var forceNextRender = false
    private val iconCache = HashMap<String, Icon>()
    // far in the future and fixed: the system lists the newest notification first, so this one stays on top
    private val startTime = System.currentTimeMillis() + 3_000_000_000_000L

    private val netCallback = object : ConnectivityManager.NetworkCallback() {
        private fun changed() {
            val app = applicationContext
            if (NetWatch.networkChanged(app)) {
                // the saved flag is from the old connection (VPN just went off, net just
                // dropped): drop it at once so the next tick does not redraw the old flag
                IpLookup.invalidate(app)
                IpWidget.refresh(app, force = true)
                NetWatch.scheduleLater(app, 8000)
            }
        }

        override fun onAvailable(network: android.net.Network) = changed()
        override fun onLost(network: android.net.Network) = changed()
        override fun onCapabilitiesChanged(network: android.net.Network, caps: NetworkCapabilities) = changed()
        // switching only the VPN server: same network, new tunnel interface / DNS
        override fun onLinkPropertiesChanged(network: android.net.Network, link: android.net.LinkProperties) = changed()
    }

    private val batteryReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            Alerts.checkCharge(applicationContext, intent)
            ChargeLog.observe(applicationContext, intent)
        }
    }
    private var batteryWatched = false

    /**
     * The lock screen can show the notification with the other shade background
     * first (light card on a dark phone or the reverse), so the text colour picked
     * at the last tick read unreadable until the next tick redrew it seconds
     * later. Repost at once when the screen comes on, the phone is unlocked, or
     * the configuration (night mode) changes, so the colour is right immediately.
     * These broadcasts only arrive while the screen is already on or the user is
     * already interacting, so there is no extra wake-up or battery cost.
     */
    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            forceNextRender = true   // shade background may differ: repost even if the text is unchanged
            if (::handler.isInitialized) handler.post { try { render() } catch (e: Exception) { } }
        }
    }
    private var screenWatched = false

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                measure()
                // extras and the IP safety check every ~20 seconds of real time,
                // whatever redraw interval was chosen
                val nowMs = System.currentTimeMillis()
                if (nowMs - lastExtrasCheck >= 20_000L) {
                    lastExtrasCheck = nowMs
                    refreshExtras()
                    checkIp()
                    // rides on this existing check: re-arm the prayer-call alarm if it
                    // was lost (e.g. by an update) — no extra timer or wakeup
                    Beeper.ensureAzanScheduled(applicationContext)
                }
                ticks++
                render()
            } catch (e: Exception) {
                // never let one bad second stop the service
            }
            handler.postDelayed(this, tickDelayMs())
        }
    }

    /**
     * The redraw interval the person chose (1, 2 or 5 seconds). With the screen off nobody
     * sees the speed, so it slows to 15 seconds and saves battery; the flag safety check
     * still runs on those ticks.
     */
    private fun tickDelayMs(): Long {
        val chosen = Prefs.noticeIntervalSec(this) * 1000L
        val interactive = try {
            getSystemService(android.os.PowerManager::class.java)?.isInteractive ?: true
        } catch (e: Exception) { true }
        return if (interactive) chosen else maxOf(chosen, 15_000L)
    }

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        // the old, low-priority channel is removed; the new one has a high importance (stands above the others), still without a sound or vibration
        manager.deleteNotificationChannel("speed")
        manager.deleteNotificationChannel("speed_top")
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notice_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
            },
        )
        thread = HandlerThread("speed").also { it.start() }
        handler = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Prefs.anyNotice(this) || !Alerts.canPost(this, CHANNEL)) {
            // No notification permission: do not tick away invisibly. The
            // foreground call still has to happen first (the system requires
            // it after startForegroundService), then the service stops.
            // Charge/rain alerts do not depend on this service any more.
            try { enterForeground() } catch (e: Exception) { }
            stopSelf()
            return START_NOT_STICKY
        }
        enterForeground()
        NetWatch.start(applicationContext)
        if (!running) {
            running = true
            try {
                val request = android.net.NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()
                getSystemService(ConnectivityManager::class.java).registerNetworkCallback(request, netCallback)
            } catch (e: Exception) {
                // the system wake-up through NetWatch still works
            }
            if (!batteryWatched) {
                try {
                    registerReceiver(batteryReceiver, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    ChargeLog.observe(applicationContext, null, late = true)
                    batteryWatched = true
                } catch (e: Exception) { }
            }
            if (!screenWatched) {
                try {
                    registerReceiver(screenReceiver, android.content.IntentFilter().apply {
                        addAction(Intent.ACTION_SCREEN_ON)
                        addAction(Intent.ACTION_USER_PRESENT)
                        addAction(Intent.ACTION_CONFIGURATION_CHANGED)
                    })
                    screenWatched = true
                } catch (e: Exception) { }
            }
            lastRx = -1L
            handler.post { IpWidget.refresh(applicationContext) }   // make sure the IP / flag are current
            handler.post(tick)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        lastSpeed = 0.0
        lastMainKey = null
        lastFlagKey = null
        try {
            getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(netCallback)
        } catch (e: Exception) {
            // it was not registered
        }
        if (batteryWatched) {
            try { unregisterReceiver(batteryReceiver) } catch (e: Exception) { }
            batteryWatched = false
        }
        if (screenWatched) {
            try { unregisterReceiver(screenReceiver) } catch (e: Exception) { }
            screenWatched = false
        }
        handler.removeCallbacksAndMessages(null)
        thread.quitSafely()
        getSystemService(NotificationManager::class.java).cancel(ID_FLAG)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // night mode flipped: redraw now with the new text colour, not at the next tick
        forceNextRender = true
        if (::handler.isInitialized) handler.post { try { render() } catch (e: Exception) { } }
    }

    // ------------------------------------------------------------------ foreground
    private fun enterForeground() {
        val notification = if (hasMain()) buildMain() else buildFlag()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID_MAIN, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ID_MAIN, notification)
        }
        asForeground = true
    }

    // ------------------------------------------------------------------ measuring
    private fun vpnActive(): Boolean {
        return try {
            val manager = getSystemService(ConnectivityManager::class.java)
            val caps = manager.getNetworkCapabilities(manager.activeNetwork)
            caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        } catch (e: Exception) {
            false
        }
    }

    private fun measure() {
        val rx = TrafficStats.getTotalRxBytes()
        val tx = TrafficStats.getTotalTxBytes()
        val now = System.nanoTime()
        if (rx == TrafficStats.UNSUPPORTED.toLong() || tx == TrafficStats.UNSUPPORTED.toLong()) {
            down = 0.0
            up = 0.0
            return
        }
        if (lastRx >= 0 && now > lastTime) {
            val seconds = (now - lastTime) / 1e9
            // with a VPN every byte passes the phone twice (the real link and the tunnel)
            val factor = if (vpnActive()) 0.5 else 1.0
            down = maxOf(0L, rx - lastRx) / seconds * factor
            up = maxOf(0L, tx - lastTx) / seconds * factor
            lastSpeed = down + up
        }
        lastRx = rx
        lastTx = tx
        lastTime = now
    }

    /** Weather and today's volume change slowly: look them up now and then, off the main loop. */
    private fun refreshExtras() {
        if (!busy.compareAndSet(false, true)) return
        val app = applicationContext
        Thread {
            try {
                // per active consumer (small widgets included), not only the
                // notification's own lines; rain has its own independent check
                // in Alerts too, this is just the opportunistic look
                if (IpWidget.needsWeather(app)) Weather.refreshIfStale(app, Weather.FRESH_MS)
                Weather.checkPrecip(app)
                if (IpWidget.needsRate(app)) Rate.refreshIfStale(app, Weather.FRESH_MS)
                if (IpWidget.needsUsage(app)) Usage.update(app)
            } catch (e: Exception) {
                // optional extras
            } finally {
                busy.set(false)
            }
        }.start()
    }

    /**
     * Safety net for the flag, checked every 20 seconds. The network callback is the fast
     * path, but it can be missed (app killed, event consumed too early, VPN server changed
     * without a network change); without this the notification redrew the saved flag forever.
     */
    private fun checkIp() {
        val app = applicationContext
        val now = System.currentTimeMillis()
        if (NetWatch.networkChanged(app)) {
            IpLookup.invalidate(app)
            lastIpCheck = now
            IpWidget.refresh(app, force = true)
            NetWatch.scheduleLater(app, 8000)
            return
        }
        if (now - lastIpCheck < 60_000L) return
        val offline = IpLookup.isOffline(app)
        val stale = IpLookup.cacheAgeMs(app) > 5 * 60_000L
        // back online after a failure, or the flag is simply old: look again (at most once a minute)
        if ((offline && NetWatch.isOnline(app)) || (!offline && stale)) {
            lastIpCheck = now
            IpWidget.refresh(app, force = true)
        }
    }

    // ------------------------------------------------------------------ showing
    /** True when the main notification has something to show: the speed, or any of the extra lines. */
    private fun hasMain(): Boolean = Prefs.showSpeedNotice(this) || Prefs.noticeTemp(this) || Prefs.noticeDate(this) || Prefs.noticeRate(this) ||
        Prefs.noticeUsage(this) || Prefs.noticePrayer(this)

    private fun render() {
        if (!Prefs.anyNotice(this) || (!hasMain() && !Prefs.showFlagNotice(this)) || !Alerts.canPost(this, CHANNEL)) {
            // alerts keep working without this service (see Alerts.sync);
            // without notification permission there is nothing to show here
            stopSelf()
            return
        }
        val force = forceNextRender
        forceNextRender = false
        val manager = getSystemService(NotificationManager::class.java)
        val flagOn = Prefs.showFlagNotice(this)
        if (hasMain()) {
            val main = buildMain()
            // only repost when something visible actually changed (the speed
            // title/icon, a line, the colours, the stale dot) - not every tick
            if (force || lastBuiltKey != lastMainKey) {
                lastMainKey = lastBuiltKey
                manager.notify(ID_MAIN, main)
            }
            // no separate flag notification while the country is unknown
            // ("Unknown location" in the main notification is enough)
            if (flagOn && !mergeFlag() && countryKnown()) {
                val key = describeCached().let { it.flag + it.title + it.ip + it.detail } + codeCached()
                if (key != flagShown) {
                    flagShown = key
                    manager.notify(ID_FLAG, buildFlag())
                }
            } else {
                flagShown = null
                manager.cancel(ID_FLAG)
            }
        } else {
            // only the flag is wanted: it takes the place of the main notification
            val flag = buildFlag()
            if (force || lastBuiltKey != lastFlagKey) {
                lastFlagKey = lastBuiltKey
                manager.notify(ID_MAIN, flag)
            }
            flagShown = null
            manager.cancel(ID_FLAG)
        }
    }

    /** One status-bar icon instead of two: the country code (US) and the speed share the app's small icon, and the flag lines join the main notification. */
    private fun mergeFlag(): Boolean = Prefs.showFlagNotice(this) && codeCached().isNotEmpty()


    /** True only when a country is actually known; empty while checking or unknown. */
    private fun countryKnown(): Boolean =
        !IpLookup.isOffline(this) && IpLookup.load(this)?.country?.isNotEmpty() == true

    private fun describeCached(): Display = IpLookup.cachedDisplay(this)

    private fun codeCached(): String = IpLookup.cachedCode(this)

    private fun open(): PendingIntent = PendingIntent.getActivity(
        this, 7,
        Intent(this, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
        ),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private val FSI = "\u2068"   // isolate: keeps Persian words from reordering the numbers around them
    private val PDI = "\u2069"
    private val LRM = "\u200E"
    private val DOT = "  \u00B7  "

    /** Weather and city: "14°C · Karaj" (empty when off or unknown). */
    private fun tempPart(withAqi: Boolean): String {
        if (!Prefs.noticeTemp(this) || !Prefs.hasCity(this)) return ""
        val weather = Weather.cached(this) ?: return ""
        return LRM + Weather.format(weather) +
            (if (withAqi && weather.aqi > 0) DOT + "آلودگی هوا " + weather.aqi else "") +
            DOT + FSI + (if (withAqi) Prefs.cityLabel(this) else Prefs.cityName(this)) + PDI + LRM +
            (if (withAqi && !Prefs.noticeDate(this)) (Occasions.today()?.let { DOT + FSI + Occasions.sign(it) + PDI } ?: "") else "")
    }

    /** Transparent vector weather icon for the notification layouts; the emoji
     *  cloud renders as a light square on Samsung dark mode. 0 when no weather. */
    private fun weatherIconRes(): Int {
        val weather = Weather.cached(this) ?: return 0
        val night = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY).let { it < 6 || it >= 18 }
        return Weather.iconRes(weather.code, night)
    }

    private fun setWeatherIcon(view: RemoteViews, iconId: Int, key: String?) {
        val res = if (key == "temp") weatherIconRes() else 0
        view.setViewVisibility(iconId, if (res != 0) View.VISIBLE else View.GONE)
        if (res != 0) view.setImageViewResource(iconId, res)
    }

    /** The Persian part of the date line, made a little bigger in the expanded text. */
    private var datePersian = ""

    private fun datePart(): String {
        if (!Prefs.noticeDate(this)) return ""
        val now = java.util.Calendar.getInstance()
        val persian = PersianDate.full(now).substringBefore("\n")
        datePersian = persian
        return FSI + persian + PDI + DOT + PersianDate.gregorian(now) +
            (Occasions.today()?.let { DOT + FSI + Occasions.sign(it) + PDI } ?: "")
    }

    /** The Persian date alone, for the one-line text. */
    private fun shortDate(): String {
        if (!Prefs.noticePrayer(this) && !Prefs.noticeDate(this)) return ""
        return FSI + PersianDate.full(java.util.Calendar.getInstance()).substringBefore("\n") + PDI
    }

    private fun ratePart(): String {
        if (!Prefs.noticeRate(this)) return ""
        val rate = Rate.cached(this) ?: return ""
        val arrow = when (Rate.trend(this)) { 1 -> "\u25B2 "; -1 -> "\u25BC "; else -> "" }
        return LRM + arrow + Rate.format(rate)
    }

    private fun usagePart(): String {
        if (!Prefs.noticeUsage(this)) return ""
        val used = Usage.cached(this) ?: return ""
        return getString(R.string.today_short) + ": " + Usage.oneLine(this, used)
    }

    /** The prayer call after the speed in the title: short, or with the clock time when [long]. */
    private fun azanPart(long: Boolean): String {
        if (!Prefs.noticePrayer(this)) return ""
        val azan = Prayer.next(this) ?: return ""
        val left = Prayer.remainingText(azan.time - System.currentTimeMillis())
        val name = getString(azan.nameRes)
        val text = if (long) {
            "\uD83D\uDD4C " + getString(R.string.azan_word) + " " + name + " " + Prayer.clockText(azan.time, Prefs.cityLat(this), Prefs.cityLon(this)) + DOT + left + " " + getString(R.string.azan_left)
        } else {
            "\uD83D\uDD4C " + name + " " + left + " " + getString(R.string.azan_left)
        }
        return FSI + text + PDI
    }

    /** The items that stand large and bold in the minimized notification: the Persian
     *  date, the weather with its city, and the prayer call. The rest stay normal size. */
    private fun largeItem(key: String): Boolean = key == "temp" || key == "date" || key == "prayer"

    private fun bold(text: String): CharSequence =
        android.text.SpannableString(text).apply {
            setSpan(
                android.text.style.StyleSpan(Typeface.BOLD),
                0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }

    /**
     * The minimized notification in our own layout (notification_collapsed_compact.xml): One UI
     * ignores the text-size spans of the standard template — at 1.25 and at 1.5 the
     * Persian still read smaller than the digits beside it — so the sizes are fixed
     * here instead: Persian items and the temperature 15sp bold (auto-sizing down
     * to 11sp so a long date fits its half with the year), the speed 14sp, the
     * dollar and the country 13sp — the same sizes whether the speed row
     * stands or not, so the text never jumps small and large. Text colour is set from the system night mode, because the
     * theme attribute resolved against the app theme and read black on a dark shade. Two lines of up to two items, in the same places as before: the
     * first and third items on the left, the second and fourth on the right (in Persian
     * that puts the date and the country on the right, the weather and the dollar on
     * the left). The title row's space is always reserved: while traffic moves it
     * shows the speed, at zero it stays as an empty row of the same height, so the
     * lines below never jump up and down as the speed comes and goes.
     */
    /**
     * Notification text colours from the system night mode, never the app theme.
     * Read fresh from the application context on every build: this service's own
     * resources can lag behind a night-mode or lock-screen change, which left
     * the first lock-screen drawing with the wrong colour until the next tick.
     */
    private fun notifColors(): Pair<Int, Int> {
        val night = applicationContext.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        return if (night) 0xFFFFFFFF.toInt() to 0xFFC9C9C9.toInt()
        else 0xFF111111.toInt() to 0xFF4A4A4A.toInt()
    }

    private fun collapsedView(title: String, titleKey: String, items: List<Pair<String, String>>): RemoteViews {
        // always the compact layout, speed row or not: the text size never
        // jumps between small and large as traffic starts and stops
        val view = RemoteViews(packageName, R.layout.notification_collapsed_compact)
        val (textColor, _) = notifColors()
        setWeatherIcon(view, R.id.notif_title_icon, titleKey)
        if (title.isNotBlank()) {
            view.setViewVisibility(R.id.notif_title, View.VISIBLE)
            view.setTextViewText(R.id.notif_title, bold(title))
            view.setTextColor(R.id.notif_title, textColor)
            // a large title keeps the layout's auto-size; setting a size would switch it off
            if (!largeItem(titleKey)) {
                view.setTextViewTextSize(R.id.notif_title, TypedValue.COMPLEX_UNIT_SP, 14f)
            }
            // the speed reads from the left; a Persian first line from the right
            val right = titleKey != "speed" && Prefs.language(this) == "fa"
            view.setInt(R.id.notif_title, "setGravity", (if (right) Gravity.RIGHT else Gravity.LEFT) or Gravity.CENTER_VERTICAL)
        } else {
            // no speed right now: keep the row's height reserved (invisible, same
            // 14sp) so the lines below stay put instead of jumping up and down
            view.setViewVisibility(R.id.notif_title_icon, View.GONE)
            view.setViewVisibility(R.id.notif_title, View.INVISIBLE)
            view.setTextViewText(R.id.notif_title, "0")
            view.setTextViewTextSize(R.id.notif_title, TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        val cells = listOf(R.id.notif_item_tl, R.id.notif_item_tr, R.id.notif_item_bl, R.id.notif_item_br)
        val wraps = listOf(R.id.notif_item_tl_wrap, R.id.notif_item_tr_wrap, R.id.notif_item_bl_wrap, R.id.notif_item_br_wrap)
        val icons = listOf(R.id.notif_item_tl_icon, R.id.notif_item_tr_icon, R.id.notif_item_bl_icon, R.id.notif_item_br_icon)
        for ((index, cell) in cells.withIndex()) {
            val item = items.getOrNull(index)
            if (item == null) {
                view.setViewVisibility(wraps[index], View.GONE)
                view.setViewVisibility(cell, View.GONE)
            } else {
                view.setViewVisibility(wraps[index], View.VISIBLE)
                setWeatherIcon(view, icons[index], item.first)
                val large = largeItem(item.first)
                view.setTextViewText(cell, if (large) bold(item.second) else item.second)
                view.setTextColor(cell, textColor)
                // large items keep the layout's auto-size so the date fits whole;
                // normal items are always 13sp, with or without the speed row
                if (!large) view.setTextViewTextSize(cell, TypedValue.COMPLEX_UNIT_SP, 13f)
            }
        }
        if (items.size <= 2) view.setViewVisibility(R.id.notif_row2, View.GONE)
        if (items.isEmpty()) view.setViewVisibility(R.id.notif_row1, View.GONE)
        return view
    }

    /**
     * The expanded notification: the same title and lines the BigText style showed.
     * It needs its own layout because a custom collapsed view takes the place of the
     * standard style; the Persian date keeps its larger, bold span, which our own
     * TextView honours even though the standard template did not. Each body line is
     * its own single-line auto-sizing TextView, so the long date line (Persian and
     * Gregorian together) shrinks a little to fit whole instead of wrapping the
     * Gregorian day onto a line of its own.
     */
    private fun bigView(bigTitle: String, bigTitleKey: String, expanded: List<Pair<String, String>>): RemoteViews {
        val view = RemoteViews(packageName, R.layout.notification_big)
        val (textColor, dimColor) = notifColors()
        setWeatherIcon(view, R.id.notif_big_title_icon, bigTitleKey)
        view.setTextColor(R.id.notif_big_title, textColor)
        view.setTextViewText(R.id.notif_big_title, bigTitle)
        val cells = listOf(
            R.id.notif_big_line1, R.id.notif_big_line2, R.id.notif_big_line3, R.id.notif_big_line4,
            R.id.notif_big_line5, R.id.notif_big_line6, R.id.notif_big_line7, R.id.notif_big_line8,
        )
        val wraps = listOf(
            R.id.notif_big_line1_wrap, R.id.notif_big_line2_wrap, R.id.notif_big_line3_wrap, R.id.notif_big_line4_wrap,
            R.id.notif_big_line5_wrap, R.id.notif_big_line6_wrap, R.id.notif_big_line7_wrap, R.id.notif_big_line8_wrap,
        )
        val icons = listOf(
            R.id.notif_big_line1_icon, R.id.notif_big_line2_icon, R.id.notif_big_line3_icon, R.id.notif_big_line4_icon,
            R.id.notif_big_line5_icon, R.id.notif_big_line6_icon, R.id.notif_big_line7_icon, R.id.notif_big_line8_icon,
        )
        for ((index, cell) in cells.withIndex()) {
            val item = expanded.getOrNull(index)
            val line = item?.second
            if (line == null) {
                view.setViewVisibility(wraps[index], View.GONE)
                view.setViewVisibility(cell, View.GONE)
            } else {
                view.setViewVisibility(wraps[index], View.VISIBLE)
                setWeatherIcon(view, icons[index], item.first)
                view.setViewVisibility(cell, View.VISIBLE)
                view.setTextColor(cell, dimColor)
                val styled = android.text.SpannableString(line)
                val at = if (datePersian.isEmpty()) -1 else line.indexOf(datePersian)
                if (at >= 0) {
                    val end = at + datePersian.length
                    styled.setSpan(android.text.style.RelativeSizeSpan(1.25f), at, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    styled.setSpan(android.text.style.StyleSpan(Typeface.BOLD), at, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                view.setTextViewText(cell, styled)
            }
        }
        return view
    }

    /**
     * The main notification. The speed (when on) is alone in the title, so it stays at the left edge;
     * the prayer call, weather and rate are in the text under it. Nothing sits beside a changing number.
     */
    private fun buildMain(): Notification {
        val speedOn = Prefs.showSpeedNotice(this)
        // the lines stand in the order they were ticked in the settings
        val keys = Prefs.noticeOrder(this)
        fun longOf(key: String): String = when (key) {
            "temp" -> tempPart(true)
            "rate" -> ratePart()
            "usage" -> usagePart()
            "date" -> datePart()
            else -> azanPart(true)
        }
        fun shortOf(key: String): String = when (key) {
            "usage" -> ""   // too long for the one-line text
            // the one-line text shows the Persian date where the prayer call would stand (the expanded text keeps the prayer call)
            "prayer" -> if (Prefs.noticePrayer(this)) shortDate() else ""
            "date" -> if (Prefs.noticePrayer(this)) "" else shortDate()
            "temp" -> tempPart(false)
            else -> longOf(key)
        }
        val longs = keys.map { it to longOf(it) }.filter { it.second.isNotEmpty() }
        val shorts = keys.map { it to shortOf(it) }.filter { it.second.isNotEmpty() }

        val title: String
        val titleKey: String
        val bigTitle: String
        val collapsedParts: List<Pair<String, String>>
        val expandedLines: List<Pair<String, String>>
        if (speedOn) {
            // download and upload added together: one number
            // the unit never moves: the number is padded on the left with figure spaces (as wide as a digit)
            val total = if (down + up < MIN_SPEED) 0L else (down + up).toLong()
            // KB/s up to one megabyte, then MB/s with one decimal; the number is padded so the unit does not move
            val number = if (total >= 1000L * 1024L) {
                java.util.Locale.US.let { String.format(it, "%.1f", total / 1048576.0) } + " MB/s"
            } else {
                (total / 1024L).toString() + " KB/s"
            }
            // the speed is written only while something is sent or received; at zero the title row stays, blank
            // (a figure space keeps its height), so nothing moves when the download starts or stops
            title = if (down + up < MIN_SPEED) "\u2007"
            else "\u2193\u2191 " + number.substringBefore(' ').padStart(5, '\u2007') + " " + number.substringAfter(' ')
            titleKey = "speed"
            bigTitle = title
            collapsedParts = shorts
            expandedLines = longs
        } else if (longs.isNotEmpty()) {
            // no speed: the first line takes the title
            val first = longs.first().first
            title = shortOf(first).ifEmpty { longs.first().second }
            titleKey = first
            bigTitle = longs.first().second
            collapsedParts = shorts.drop(if (shortOf(first).isEmpty()) 0 else 1)
            expandedLines = longs.drop(1)
        } else {
            title = getString(R.string.app_name)
            titleKey = "app"
            bigTitle = title
            collapsedParts = emptyList()
            expandedLines = emptyList()
        }
        val merged = mergeFlag()
        val flagLine = if (merged) describeCached().let { it.flag + " " + it.title } else ""
        // The minimized notification has two text lines: four items, two on each line. Each item is cut to a fixed length, so a
        // line never wraps and the fourth item is never pushed out of sight (the old single string wrapped wherever it liked).
        fun fit(text: String, max: Int): String {
            val plain = text.filter { it != '\u2068' && it != '\u2069' && it != '\u200E' }
            return if (plain.length <= max) text else "\u2068" + plain.take(max - 1).trimEnd() + "\u2026\u2069"
        }
        val collapsedItems = (collapsedParts + (if (merged) listOf("flag" to flagLine) else emptyList()))
            .filter { it.second.isNotEmpty() }
            .take(4).map { it.first to fit(it.second, 24) }
        // the same two lines as plain text, for accessibility and anywhere the custom view is not shown
        val collapsed = collapsedItems.map { it.second }
            .chunked(2).joinToString("\n") { it.joinToString("\u2003\u2003") }
        val expandedItems = (expandedLines + (if (merged) listOf("flag" to flagLine) else emptyList())).filter { it.second.isNotEmpty() }
        val expanded = expandedItems.joinToString("\n") { it.second }

        // a small dot when a shown value (dollar/weather/IP) is over an hour old
        val stale = (Prefs.noticeRate(this) && IpWidget.rateStale(this)) ||
            (Prefs.noticeTemp(this) && IpWidget.weatherStale(this)) ||
            (merged && IpWidget.ipStale(this))
        val shownTitle = if (stale && title.isNotBlank()) title + " •" else title
        val collapsedRv = collapsedView(shownTitle, titleKey, collapsedItems)
        // everything visible, for the repost-only-on-change check in render()
        lastBuiltKey = listOf(
            shownTitle, titleKey, bigTitle, collapsed, expanded, codeCached(), weatherIconRes().toString(),
            Prefs.iconStyle(this).toString(),
            if (Prefs.iconStyle(this) == STYLE_ALTERNATE) (System.currentTimeMillis() / 3000L % 2L).toString() else "",
            notifColors().first.toString(),
        ).joinToString("|")

        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(
                if (speedOn && merged) speedIcon(down + up, codeCached(), Prefs.iconStyle(this))
                else if (speedOn) speedIcon(down + up)
                else if (merged) textIcon(codeCached())
                else Icon.createWithResource(this, R.drawable.ic_stat),
            )
            .setContentTitle(shownTitle)
            .setCustomContentView(collapsedRv)
            .setCustomHeadsUpContentView(collapsedRv)
            .setStyle(Notification.DecoratedCustomViewStyle())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setWhen(System.currentTimeMillis())   // the newest one of its kind: Android ranks by this time
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(open())
        if (expanded.isNotEmpty()) {
            builder.setContentText(collapsed)
            builder.setCustomBigContentView(bigView(bigTitle, if (speedOn) "speed" else titleKey, expandedItems))
        }
        return builder.build()
    }

    private fun buildFlag(): Notification {
        val display = describeCached()
        val code = codeCached()
        lastBuiltKey = "flag|" + display.flag + display.title + code +
            (if (IpWidget.ipStale(this)) "•" else "")
        // only the flag and the country name: the IP number and the carrier text are in the app
        val text = ""
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(textIcon(if (code.isEmpty()) "?" else code))
            .setContentTitle(display.flag + " " + display.title + if (IpWidget.ipStale(this)) " •" else "")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setWhen(System.currentTimeMillis())   // the newest one of its kind: Android ranks by this time
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(open())
        if (text.isNotEmpty()) {
            builder.setContentText(text.replace("\n", "  -  "))
            builder.setStyle(Notification.BigTextStyle().bigText(text))
        }
        return builder.build()
    }

    // ------------------------------------------------------------------ icons
    /**
     * Download plus upload as one big number with a small unit under it (K or M). Below
     * [MIN_SPEED] it shows 0, so the icon does not flicker with tiny background traffic.
     */
    private fun speedIcon(bytesPerSecond: Double, code: String = "", style: Int = STYLE_ABROAD): Icon {
        val moving = bytesPerSecond >= MIN_SPEED
        // style 1: at home (Iran, or offline) the code is left out, so the speed alone gets the whole icon
        val shown = if (style == STYLE_ABROAD && code.uppercase().let { it == "IR" || it == "--" }) "" else code
        // style 3: the whole icon is the country code for three seconds, then the speed for three seconds (only the code while idle)
        val alternate = style == STYLE_ALTERNATE && shown.isNotEmpty() && shown != "--"
        val codeTurn = alternate && (!moving || (System.currentTimeMillis() / 3000L) % 2L == 0L)
        if (!moving && shown.isEmpty()) return blankIcon()
        val kb = if (moving) bytesPerSecond / 1024.0 else 0.0
        val number: String
        val unit: String
        if (kb < 1000.0) {   // shown as MB from 1000 KB on; the MB number below is still bytes / 1024 / 1024
            number = if (kb in 0.1..9.99) "%.1f".format(java.util.Locale.US, kb) else kb.toInt().toString()
            unit = if (style == STYLE_BIG) "" else "K"   // style 2 drops the K: "320" is KB, "2.9M" is MB
        } else {
            val mb = kb / 1024.0
            number = if (mb < 10) "%.1f".format(java.util.Locale.US, mb) else mb.toInt().toString()
            unit = "M"
        }
        // the same icon is rebuilt every second while the speed holds:
        // reuse the bitmap instead of redrawing it
        val cacheKey = "s|$style|$shown|$codeTurn|$moving|$number|$unit"
        iconCache[cacheKey]?.let { return it }
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = if (style == STYLE_BIG) Typeface.create("sans-serif-condensed", Typeface.BOLD) else Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
            textSize = 78f
        }
        if (codeTurn) {
            val label = shown.uppercase().take(3)
            while (paint.measureText(label) > size - 2 && paint.textSize > 24f) paint.textSize -= 2f
            canvas.drawText(label, size / 2f, size / 2f - (paint.descent() + paint.ascent()) / 2f, paint)
        } else if (shown.isEmpty() || alternate) {
            // the speed alone, as big as the icon allows
            while (paint.measureText(number) > size - 2 && paint.textSize > 24f) paint.textSize -= 2f
            if (unit.isEmpty()) {
                canvas.drawText(number, size / 2f, size / 2f - (paint.descent() + paint.ascent()) / 2f, paint)
            } else {
                canvas.drawText(number, size / 2f, 64f, paint)
                paint.textSize = 32f
                canvas.drawText(unit, size / 2f, 94f, paint)
            }
        } else {
            // two lines: the country code above, the speed (number and unit) below
            val label = shown.uppercase().take(3)
            val big = style == STYLE_BIG
            paint.textSize = if (big) 34f else 40f
            while (paint.measureText(label) > size - 2 && paint.textSize > 18f) paint.textSize -= 2f
            canvas.drawText(label, size / 2f, if (big) 33f else 38f, paint)
            // the code keeps its place and size; the speed is written under it only while there is some
            if (moving) {
                val speed = number + unit
                paint.textSize = if (big) 68f else 54f
                while (paint.measureText(speed) > size - 2 && paint.textSize > 20f) paint.textSize -= 2f
                canvas.drawText(speed, size / 2f, if (big) 92f else 90f, paint)
            }
        }
        val icon = Icon.createWithBitmap(bitmap)
        if (iconCache.size > 64) iconCache.clear()
        iconCache[cacheKey] = icon
        return icon
    }

    /** White text on a transparent square: the system tints it to match the status bar. */
    /** An icon with nothing drawn: the status bar shows no number while nothing is sent or received. */
    private fun blankIcon(): Icon = iconCache.getOrPut("blank") {
        Icon.createWithBitmap(Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888))
    }

    private fun textIcon(text: String): Icon {
        iconCache["t|$text"]?.let { return it }
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
            textSize = 72f
        }
        while (paint.measureText(text) > size - 4 && paint.textSize > 20f) paint.textSize -= 2f
        val baseline = size / 2f - (paint.descent() + paint.ascent()) / 2f
        canvas.drawText(text, size / 2f, baseline, paint)
        val icon = Icon.createWithBitmap(bitmap)
        iconCache["t|$text"] = icon
        return icon
    }

    companion object {
        /** The latest speed (download plus upload, bytes per second); the quick-settings tile reads it. */
        @Volatile var lastSpeed = 0.0

        const val CHANNEL = "speed_high"
        private const val MIN_SPEED = 20 * 1024.0   // bytes per second: below this the icon shows 0
        private const val ID_MAIN = 41
        private const val STYLE_STACKED = 0
        private const val STYLE_ABROAD = 1
        private const val STYLE_BIG = 2
        private const val STYLE_ALTERNATE = 3
        private const val ID_FLAG = 42

        /** Starts or stops the service to match the choices made in the app. */
        fun sync(context: Context) {
            val app = context.applicationContext
            // charge/rain alerts run on their own checks, with or without
            // the speed notification (they used to die with it, silently)
            try { Alerts.sync(app) } catch (e: Exception) { }
            try {
                val intent = Intent(app, SpeedService::class.java)
                if (Prefs.anyNotice(app) && Alerts.canPost(app, CHANNEL)) {
                    app.startForegroundService(intent)
                } else {
                    // no notice wanted, or no notification permission: never
                    // run an invisible service ticking every second
                    app.stopService(intent)
                }
            } catch (e: Exception) {
                // the system may refuse a start from the background; the next app visit retries
            }
        }
    }
}
