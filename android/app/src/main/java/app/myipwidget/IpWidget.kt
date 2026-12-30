package app.myipwidget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import java.util.Calendar
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class IpWidget : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        NetWatch.start(context)
    }

    override fun onDisabled(context: Context) {
        // last main widget gone: stop listening unless a small widget or the notification still needs it
        if (!SmallWidgetProvider.hasAny(context) && !Prefs.anyNotice(context)) NetWatch.stop(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        // each widget had its own settings; they are removed with the widget
        WidgetPrefs.delete(context, appWidgetIds)
        super.onDeleted(context, appWidgetIds)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        NetWatch.start(context)
        val pending = goAsync()
        refresh(context) { pending.finish() }
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            // the button on the widget: also look at the weather again if it is a few minutes old.
            // Token-checked and rate-limited: the receiver is exported for the
            // system, but another app must not be able to spam refreshes.
            ACTION_REFRESH -> {
                if (!validToken(context, intent)) return
                val now = System.currentTimeMillis()
                if (now - lastButtonRefresh.get() < BUTTON_MIN_GAP_MS) {
                    redrawFromCache(context)
                    return
                }
                lastButtonRefresh.set(now)
                val pending = goAsync()
                refresh(context, BUTTON_WEATHER_AGE_MS, force = true) { pending.finish() }
            }
            // a prayer call has come: show the next one
            ACTION_PRAYER -> if (validToken(context, intent)) redrawFromCache(context)
            // the delayed second look after a network change
            NetWatch.ACTION_LATER -> {
                if (!validToken(context, intent)) return
                val pending = goAsync()
                refresh(context, force = true) { pending.finish() }
            }
            // the system says the connection changed
            NetWatch.ACTION_NET -> {
                if (!validToken(context, intent)) return
                if (!hasWidgets(context) && !Prefs.anyNotice(context)) {
                    NetWatch.stop(context)
                    return
                }
                if (NetWatch.networkChanged(context)) {
                    // the saved flag is from the old connection: drop it now, do not
                    // keep showing it while the new lookup is still running
                    IpLookup.invalidate(context)
                    val pending = goAsync()
                    refresh(context, force = true) { pending.finish() }
                    NetWatch.scheduleLater(context, 8000)
                }
            }
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                SpeedService.sync(context)
                Alerts.sync(context, force = true)   // alarms do not survive boot/update
                Beeper.schedule(context)
                Beeper.scheduleAzan(context)
                if (hasWidgets(context)) {
                    NetWatch.start(context)
                    val pending = goAsync()
                    refresh(context) { pending.finish() }
                }
            }
            // clock, time zone or the exact-alarm permission changed: every
            // armed azan/beep moment may now be wrong, so re-arm them all
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            android.app.AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {
                Beeper.schedule(context)
                Beeper.scheduleAzan(context)
                Alerts.sync(context)
                redrawFromCache(context)
            }
            else -> super.onReceive(context, intent)
        }
    }

    companion object {
        const val ACTION_REFRESH = "app.myipwidget.REFRESH"
        const val ACTION_PRAYER = "app.myipwidget.PRAYER"
        const val EXTRA_TOKEN = "app.myipwidget.TOKEN"
        private const val BUTTON_MIN_GAP_MS = 5_000L
        private val lastButtonRefresh = AtomicLong(0L)

        /** Per-install secret in our own refresh/prayer/network broadcasts (receiver is exported). */
        fun token(context: Context): String {
            val prefs = context.applicationContext.getSharedPreferences("widget_token", Context.MODE_PRIVATE)
            var value = prefs.getString("token", null)
            if (value.isNullOrEmpty()) {
                value = java.util.UUID.randomUUID().toString()
                prefs.edit().putString("token", value).apply()
            }
            return value
        }

        private fun validToken(context: Context, intent: Intent): Boolean =
            intent.getStringExtra(EXTRA_TOKEN) == token(context)

        /** The refresh button's pending intent, shared by the main and small widgets. */
        fun refreshPending(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, IpWidget::class.java).setAction(ACTION_REFRESH).putExtra(EXTRA_TOKEN, token(context)),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        private val AQI_BACKGROUNDS = intArrayOf(
            R.drawable.aqi_bg_0, R.drawable.aqi_bg_1, R.drawable.aqi_bg_2, R.drawable.aqi_bg_3, R.drawable.aqi_bg_4, R.drawable.aqi_bg_5,
        )
        private val LAYOUTS = intArrayOf(
            R.layout.widget, R.layout.widget_l1, R.layout.widget_l2, R.layout.widget_l3, R.layout.widget_l4,
        )
        private const val BUTTON_WEATHER_AGE_MS = 2 * 60 * 1000L

        private val latest = AtomicInteger(0)
        private val fetchingSince = AtomicLong(0L)

        fun skyTile(code: Int, night: Boolean): Int = when (code) {
            45, 48 -> R.drawable.tile_sky_fog
            51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82, 95, 96, 99 -> R.drawable.tile_sky_rain
            71, 73, 75, 77, 85, 86 -> R.drawable.tile_sky_snow
            3 -> R.drawable.tile_sky_cloud
            else -> if (night) R.drawable.tile_sky_night else R.drawable.tile_sky
        }

        private fun hasWidgets(context: Context): Boolean {
            val manager = AppWidgetManager.getInstance(context)
            return manager.getAppWidgetIds(ComponentName(context, IpWidget::class.java)).isNotEmpty() ||
                SmallWidgetProvider.hasAny(context)
        }

        fun hasAnyWidget(context: Context): Boolean = hasWidgets(context)

        private fun hasMainWidgets(context: Context): Boolean =
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, IpWidget::class.java)).isNotEmpty()

        /**
         * Who actually shows the weather / the dollar right now. Refreshing is
         * driven by these consumers, not by the main widget's switches alone:
         * turning weather or the rate off on the main widget must not freeze
         * the small weather/dollar widgets or the notification lines.
         */
        fun needsWeather(context: Context): Boolean =
            (hasMainWidgets(context) && Prefs.showWeather(context)) ||
                SmallWidgetProvider.hasKind(context, SmallWidgetProvider.KIND_WEATHER) ||
                (Prefs.anyNotice(context) && Prefs.noticeTemp(context)) ||
                Prefs.rainAlert(context)

        fun needsRate(context: Context): Boolean =
            (hasMainWidgets(context) && (Prefs.showRate(context) || Prefs.showGold(context))) ||
                SmallWidgetProvider.hasKind(context, SmallWidgetProvider.KIND_DOLLAR) ||
                (Prefs.anyNotice(context) && Prefs.noticeRate(context))

        fun needsUsage(context: Context): Boolean =
            (hasMainWidgets(context) && Prefs.showUsage(context)) ||
                (Prefs.anyNotice(context) && Prefs.noticeUsage(context))

        private const val STALE_MS = 60 * 60 * 1000L

        private fun staleAt(at: Long): Boolean =
            at <= 0L || System.currentTimeMillis() - at > STALE_MS

        fun rateStale(context: Context): Boolean =
            Rate.cached(context) != null && staleAt(Rate.cachedAt(context))

        fun weatherStale(context: Context): Boolean =
            Weather.cached(context) != null && staleAt(Weather.cachedAt(context))

        fun ipStale(context: Context): Boolean =
            IpLookup.load(context) != null && !IpLookup.isOffline(context) &&
                IpLookup.cacheAgeMs(context) > STALE_MS

        /** Any shown data (dollar/weather/IP) older than an hour: the widget shows a small dot. */
        fun dataStale(context: Context): Boolean =
            (needsRate(context) && rateStale(context)) ||
                (needsWeather(context) && weatherStale(context)) ||
                ipStale(context)

        fun describeCached(context: Context): Display {
            return IpLookup.cachedDisplay(context)
        }

        /** Draws the widget again from what is saved (after a setting changed). */
        fun redrawFromCache(context: Context) {
            render(context.applicationContext, describeCached(context.applicationContext))
        }

        /**
         * Shows the last known values with a "busy" button at once, then looks up the IP on a
         * background thread and updates every widget on the home screen. The flag is drawn as soon
         * as the IP is known; the weather and today's volume follow.
         */
        fun refresh(
            context: Context,
            weatherMaxAgeMs: Long = Weather.FRESH_MS,
            force: Boolean = false,
            done: () -> Unit = {},
        ) {
            val app = context.applicationContext
            if (!NetWatch.isOnline(app)) IpLookup.invalidate(app)
            render(app, describeCached(app), busy = true)

            // One lookup at a time: when the net is bad, piling up more would only hold more sockets open.
            val now = System.currentTimeMillis()
            val since = fetchingSince.get()
            // A real change (network, VPN, the button) always starts a new lookup: the one in flight may
            // be asking through the old connection, and its answer is thrown away.
            if (!force && since != 0L && now - since < 20_000L) {
                done()
                return
            }
            fetchingSince.set(now)
            val mine = latest.incrementAndGet()

            Thread {
                try {
                    val info = if (NetWatch.isOnline(app)) IpLookup.fetch() else null
                    // a newer refresh may have started meanwhile; only the newest one may save and draw
                    if (mine == latest.get()) { if (info != null) IpLookup.save(app, info) else IpLookup.markFailed(app) }
                    if (mine == latest.get()) {
                        render(app, if (info != null) IpLookup.describe(app, info) else IpLookup.offline(app), busy = true)
                    }
                    try {
                        // Independent of the IP lookup: a failed IP answer must
                        // not freeze the weather/dollar, and each extra is
                        // refreshed for whoever actually shows it (small
                        // widgets and notification included), not only when
                        // the main widget has it switched on.
                        if (NetWatch.isOnline(app)) {
                            if (needsWeather(app)) Weather.refreshIfStale(app, weatherMaxAgeMs)
                            if (needsRate(app)) Rate.refreshIfStale(app, weatherMaxAgeMs)
                        }
                        if (needsUsage(app)) Usage.update(app)
                    } catch (e: Exception) {
                        // the extras are optional
                    }
                    if (mine == latest.get()) {
                        render(app, if (info != null) IpLookup.describe(app, info) else IpLookup.offline(app))
                    }
                } finally {
                    if (mine == latest.get()) fetchingSince.set(0L)
                    done()
                }
            }.start()
        }

        private class Look(val bg: Int, val text: Int, val dim: Int, val up: Int, val down: Int, val prayer: Int, val button: Int, val panel: Int)

        private fun look(theme: Int): Look? = when (theme) {
            1 -> Look(R.drawable.bg_theme_dark, 0xFFF2F2F2.toInt(), 0xFFA8A8A8.toInt(), 0xFFFF8A65.toInt(), 0xFF64B5F6.toInt(), 0xFFFFD27A.toInt(), R.drawable.btn_on_dark, R.drawable.panel_on_dark)
            2 -> Look(R.drawable.bg_theme_light, 0xFF111111.toInt(), 0xFF5C5C5C.toInt(), 0xFFD84315.toInt(), 0xFF1565C0.toInt(), 0xFF8A5A00.toInt(), R.drawable.btn_on_light, R.drawable.panel_on_light)
            3 -> Look(R.drawable.bg_theme_glass, 0xFFFFFFFF.toInt(), 0xFFE8E8E8.toInt(), 0xFFFF8A65.toInt(), 0xFF90CAF9.toInt(), 0xFFFFD27A.toInt(), R.drawable.btn_on_dark, R.drawable.panel_on_dark)
            4 -> Look(R.drawable.bg_theme_blue, 0xFFEAF1FF.toInt(), 0xFF9DB3D9.toInt(), 0xFFFF8A65.toInt(), 0xFF64B5F6.toInt(), 0xFFFFD27A.toInt(), R.drawable.btn_on_dark, R.drawable.panel_on_dark)
            5 -> Look(R.drawable.bg_theme_green, 0xFFEAFFF0.toInt(), 0xFF9FCBB0.toInt(), 0xFFFF8A65.toInt(), 0xFF64B5F6.toInt(), 0xFFFFD27A.toInt(), R.drawable.btn_on_dark, R.drawable.panel_on_dark)
            else -> null   // 0: the layout's own colours, which follow the phone's light / dark mode
        }

        /** The explicit background modes for the main and third layouts (mode 0 follows the phone through the layout's own colours). */
        private fun applyGlassTheme(context: Context, views: RemoteViews, layout: Int, theme: Int = Prefs.theme(context)) {
            val look = look(theme) ?: return
            val light = theme == 2
            views.setInt(R.id.root, "setBackgroundResource", look.bg)
            val texts = arrayListOf(R.id.clock, R.id.date, R.id.country, R.id.wifi, R.id.sim, R.id.rate, R.id.refresh)
            if (layout == 4) texts.addAll(intArrayOf(R.id.sun, R.id.weather, R.id.city_label).toList())   // layout 3 keeps white text on its sky tile
            // layout 3's city sits on the coloured sky tile: always white there,
            // whatever theme was forced (a light theme made it unreadable)
            if (layout == 3) views.setTextColor(R.id.city_label, 0xFFFFFFFF.toInt())
            for (id in texts) views.setTextColor(id, look.text)
            for (id in intArrayOf(R.id.date2, R.id.lbl_rate, R.id.prayer_label)) views.setTextColor(id, look.dim)
            views.setInt(R.id.prayer_time, "setTextColor", look.prayer)
            if (layout == 4) {
                views.setTextColor(R.id.temp_high, look.up)
                views.setTextColor(R.id.temp_low, look.down)
            }
            val line = (look.text and 0x00FFFFFF) or 0x33000000
            for (id in intArrayOf(R.id.divider_a, R.id.divider_b, R.id.divider_c)) views.setInt(id, "setBackgroundColor", line)
            views.setInt(R.id.icon_wifi, "setColorFilter", look.text)
            views.setInt(R.id.icon_sim, "setColorFilter", look.text)
            views.setInt(R.id.refresh, "setBackgroundResource", look.button)
            val chip = if (light) R.drawable.chip_on_light else R.drawable.chip_on_dark
            if (layout == 3) {
                views.setInt(R.id.info, "setBackgroundResource", chip)
                views.setInt(R.id.prayer_row, "setBackgroundResource", chip)
            }
            if (Rate.trend(context) == 0) views.setInt(R.id.cell_rate, "setBackgroundResource", chip)
        }

        private fun applyTheme(context: Context, views: RemoteViews, theme: Int = Prefs.theme(context)) {
            val look = look(theme) ?: return
            views.setInt(R.id.root, "setBackgroundResource", look.bg)
            // city_label included: it used to keep the phone-mode dim colour,
            // unreadable when a forced theme disagreed with the phone mode
            for (id in intArrayOf(R.id.weather, R.id.date, R.id.country, R.id.country2, R.id.city_label, R.id.ip, R.id.wifi, R.id.sim, R.id.refresh, R.id.clock)) {
                views.setTextColor(id, look.text)
            }
            for (id in intArrayOf(R.id.date2, R.id.detail)) views.setTextColor(id, look.dim)
            views.setInt(R.id.icon_wifi, "setColorFilter", look.text)
            views.setInt(R.id.icon_sim, "setColorFilter", look.text)
            views.setTextColor(R.id.temp_high, look.up)
            views.setTextColor(R.id.temp_low, look.down)
            views.setTextColor(R.id.prayer_label, look.prayer)
            views.setInt(R.id.prayer_time, "setTextColor", look.prayer)
            views.setInt(R.id.refresh, "setBackgroundResource", look.button)
            views.setInt(R.id.info, "setBackgroundResource", look.panel)
        }

        /**
         * Layouts 1/2 have their own coloured tiles; the chosen theme used to
         * have no effect there at all. It now sets the root background, the
         * refresh button, and the texts that sit directly on the root (layout
         * 1's country/clock/usage row). Texts on the tiles keep the tiles'
         * own readable colours (white on sky/dollar, dark on the date tile;
         * layout 2's country sits on its blue tile, so it stays white).
         */
        private fun applyTileTheme(views: RemoteViews, layout: Int, theme: Int) {
            val look = look(theme) ?: return
            views.setInt(R.id.root, "setBackgroundResource", look.bg)
            views.setTextColor(R.id.refresh, look.text)
            views.setInt(R.id.refresh, "setBackgroundResource", look.button)
            if (layout == 1) {
                for (id in intArrayOf(R.id.country, R.id.clock, R.id.wifi, R.id.sim)) {
                    views.setTextColor(id, look.text)
                }
                views.setInt(R.id.icon_wifi, "setColorFilter", look.text)
                views.setInt(R.id.icon_sim, "setColorFilter", look.text)
            }
        }

        /** Background and text colours of a small widget, from its own theme choice. */
        fun applySmallTheme(context: Context, views: RemoteViews, theme: Int) {
            val look = look(theme) ?: return
            views.setInt(R.id.root, "setBackgroundResource", look.bg)
            views.setTextColor(R.id.small_value, look.text)
            views.setTextColor(R.id.small_title, look.dim)
            views.setTextColor(R.id.small_sub, look.dim)
            views.setTextColor(R.id.refresh, look.text)
            views.setInt(R.id.refresh, "setBackgroundResource", look.button)
            // the azan countdown only exists on the azan widget; harmless elsewhere
            try { views.setTextColor(R.id.small_count, look.prayer) } catch (e: Exception) { }
        }

        /** An IPv6 address is long: "IPv6 2a01:4f8…1" is enough for the widget. */
        private fun shortIp(ip: String): String {
            if (!ip.contains(':')) return ip
            val groups = ip.split(':').filter { it.isNotEmpty() }
            if (groups.size < 3) return "IPv6 $ip"
            return "IPv6 " + groups[0] + ":" + groups[1] + "\u2026" + groups.last()
        }

        // Every widget (main + small, each possibly with its own city) notes
        // its next call during one render; afterwards ONE alarm is armed for
        // the single nearest call. Before, each widget overwrote the same
        // alarm, so the last widget drawn won and earlier calls were missed.
        private val prayerCandidates = java.util.Collections.synchronizedList(ArrayList<Long>())
        @Volatile private var collectingPrayer = false

        private fun prayerPending(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, 9,
            Intent(context, IpWidget::class.java).setAction(ACTION_PRAYER).putExtra(EXTRA_TOKEN, token(context)),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        /** Wakes the widget up when the prayer call comes, so it can switch to the next one. */
        fun schedulePrayerRedraw(context: Context, at: Long) {
            if (collectingPrayer) {
                if (at > System.currentTimeMillis()) prayerCandidates.add(at)
                return
            }
            armPrayerRedraw(context, at)
        }

        private fun armPrayerRedraw(context: Context, at: Long?) {
            try {
                val alarms = context.getSystemService(AlarmManager::class.java) ?: return
                val pending = prayerPending(context)
                alarms.cancel(pending)
                if (at != null && at > System.currentTimeMillis()) {
                    alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at + 2000L, pending)
                }
            } catch (e: Exception) {
                // the widget is then redrawn at its next normal update
            }
        }

        private fun beginPrayerCollect() {
            synchronized(prayerCandidates) { prayerCandidates.clear() }
            collectingPrayer = true
        }

        private fun finishPrayerCollect(context: Context) {
            collectingPrayer = false
            val nearest = synchronized(prayerCandidates) { prayerCandidates.minOrNull() }
            armPrayerRedraw(context, nearest)
        }

        private val cityRefreshing = java.util.Collections.synchronizedSet(HashSet<Int>())

        private val renderLock = Any()

        fun render(context: Context, display: Display, busy: Boolean = false) {
            // renders arrive from several threads; the prayer-candidate
            // collection must not interleave between two of them
            synchronized(renderLock) { renderLocked(context, display, busy) }
        }

        private fun renderLocked(context: Context, display: Display, busy: Boolean) {
            beginPrayerCollect()
            try {
                // the small single-purpose widgets share this data and refresh cycle
                SmallWidgetProvider.renderAll(context, busy)
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(ComponentName(context, IpWidget::class.java))
                if (ids.isEmpty()) return
                renderMain(context, display, busy, manager, ids)
            } finally {
                finishPrayerCollect(context)
            }
        }

        private fun renderMain(
            context: Context, display: Display, busy: Boolean,
            manager: AppWidgetManager, ids: IntArray,
        ) {
            // every widget instance is drawn with its own layout, theme and city;
            // one that was never configured follows the app settings, as before
            for (id in ids) {
                manager.updateAppWidget(id, build(context, display, busy, WidgetPrefs.layout(context, id), id))
                refreshWidgetCity(context, id)
            }
        }

        /** A widget with its own city: its weather is read for that place, then it is redrawn. */
        fun refreshWidgetCity(context: Context, id: Int) {
            if (!WidgetPrefs.ownCity(context, id)) return
            val lat = WidgetPrefs.cityLat(context, id) ?: return
            val lon = WidgetPrefs.cityLon(context, id) ?: return
            val age = System.currentTimeMillis() - Weather.cachedForAt(context, lat, lon)
            if (Weather.cachedFor(context, lat, lon) != null && age in 0..Weather.FRESH_MS) return
            if (!cityRefreshing.add(id)) return
            val app = context.applicationContext
            Thread {
                try {
                    Weather.refreshForIfStale(app, lat, lon)
                    render(app, describeCached(app))
                } catch (e: Exception) {
                    // the widget keeps its last values
                } finally {
                    cityRefreshing.remove(id)
                }
            }.start()
        }

        /** The widget's views in the given layout; also used for the preview inside the app. */
        fun build(
            context: Context, display: Display, busy: Boolean, layout: Int,
            widgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
        ): RemoteViews {
            val views = RemoteViews(context.packageName, LAYOUTS[layout])
            val styled = layout != 0   // layout 0 is the plain one; the others have their own colours
            val glass = layout == 3 || layout == 4   // the glass layouts: icons and the dollar arrow
            val plainWeather = layout == 4   // the clock-on-top layout has no coloured tile behind the weather
            val clock = Prefs.showClock(context)
            val flag = Prefs.showFlag(context)
            // the IP number and the carrier text are only in the app: the widget has the flag and the country
            views.setViewVisibility(R.id.ip, View.GONE)
            views.setViewVisibility(R.id.detail, View.GONE)
            if (layout == 0) {
                // plain layout: flag/country beside the clock when both are ticked;
                // with neither ticked both rows go and the rest of the widget expands
                views.setViewVisibility(R.id.flag_row, if (flag && !clock) View.VISIBLE else View.GONE)
                views.setViewVisibility(R.id.clock_row, if (clock) View.VISIBLE else View.GONE)
                views.setViewVisibility(R.id.flag2, if (flag) View.VISIBLE else View.GONE)
                views.setViewVisibility(R.id.country2, if (flag) View.VISIBLE else View.GONE)
                views.setTextViewText(R.id.flag2, display.flag)
                views.setTextViewText(R.id.country2, display.title)
            }
            if (layout == 2) views.setViewVisibility(R.id.flag_row, if (flag) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.clock, if (clock) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.flag, if (flag) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.country, if (flag) View.VISIBLE else View.GONE)
            views.setTextViewText(R.id.flag, display.flag)
            views.setTextViewText(R.id.country, display.title)
            views.setTextViewText(R.id.refresh, if (busy) "…" else if (dataStale(context)) "↻•" else "↻")   // • = data over an hour old

            // what to show, as chosen in the app
            val showWeather = Prefs.showWeather(context) && WidgetPrefs.hasCity(context, widgetId)
            val showUsage = Prefs.showUsage(context)
            val showDate = Prefs.showDate(context)
            val showRate = Prefs.showRate(context)
            val weather = if (WidgetPrefs.ownCity(context, widgetId)) {
                val lat = WidgetPrefs.cityLat(context, widgetId)
                val lon = WidgetPrefs.cityLon(context, widgetId)
                if (lat != null && lon != null) Weather.cachedFor(context, lat, lon) else Weather.cached(context)
            } else Weather.cached(context)
            val today = Usage.cached(context)

            // temperature, high / low, air quality
            views.setViewVisibility(R.id.weather_box, if (showWeather) View.VISIBLE else if (styled) View.GONE else View.INVISIBLE)
            if (styled) {
                val night = Calendar.getInstance().get(Calendar.HOUR_OF_DAY).let { it < 6 || it >= 18 }
                val code = weather?.code ?: 0
                views.setViewVisibility(R.id.sun, if (weather == null) View.INVISIBLE else View.VISIBLE)
                if (weather != null) views.setImageViewResource(R.id.sun, Weather.iconRes(code, night))
                // the tile's colour follows the weather
                if (!plainWeather) views.setInt(R.id.weather_box, "setBackgroundResource", skyTile(code, night))
                views.setTextViewText(R.id.weather, if (weather != null) Math.round(weather.temp).toString() + "\u00B0" else "\u2026")
            } else {
                views.setTextViewText(R.id.weather, if (weather != null) Weather.format(weather) else "\u2026")
            }
            // the city name with its province next to the air quality (a very long one is cut to its first part)
            var city = if (WidgetPrefs.has(context, widgetId)) WidgetPrefs.cityName(context, widgetId) else Prefs.cityLabel(context)
            if (city.length > 22) city = city.split("-", "\u060C", ",").first().trim()
            views.setTextViewText(R.id.city_label, if (city.isEmpty()) "" else "\u2068" + city + "\u2069")
            views.setViewVisibility(R.id.minmax, if (weather != null) View.VISIBLE else View.INVISIBLE)
            if (weather != null) {
                views.setTextViewText(R.id.temp_high, Weather.high(weather))
                views.setTextViewText(R.id.temp_low, Weather.low(weather))
            }
            val aqi = weather?.aqi ?: -1
            if (showWeather && Prefs.showAqi(context) && aqi < 0) {
                views.setViewVisibility(R.id.aqi, View.VISIBLE)
                views.setTextViewText(R.id.aqi, if (glass) "آلودگی هوا: —" else "آلودگی هوا —")
                views.setInt(R.id.aqi, "setBackgroundResource", AQI_BACKGROUNDS[1])
                views.setTextColor(R.id.aqi, 0xFF222222.toInt())
            } else if (showWeather && Prefs.showAqi(context) && aqi >= 0) {
                val level = Weather.aqiLevel(aqi)
                views.setViewVisibility(R.id.aqi, View.VISIBLE)
                views.setTextViewText(R.id.aqi, if (glass) "آلودگی هوا: $aqi" else "آلودگی هوا $aqi")
                views.setInt(R.id.aqi, "setBackgroundResource", AQI_BACKGROUNDS[level])
                views.setTextColor(R.id.aqi, if (level == 1 || level == 2) 0xFF222222.toInt() else 0xFFFFFFFF.toInt())
            } else {
                views.setViewVisibility(R.id.aqi, View.GONE)
            }

            // dates and the time left to the next prayer call
            val azan = if (!Prefs.showPrayer(context)) null
                else if (WidgetPrefs.ownCity(context, widgetId)) {
                    val lat = WidgetPrefs.cityLat(context, widgetId)
                    val lon = WidgetPrefs.cityLon(context, widgetId)
                    if (lat != null && lon != null) Prayer.nextAt(lat, lon) else Prayer.next(context)
                } else Prayer.next(context)
            views.setViewVisibility(R.id.date, if (showDate) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.date2, if (showDate) View.VISIBLE else View.GONE)
            views.setTextViewText(R.id.date, PersianDate.short())
            views.setTextViewText(R.id.date2, PersianDate.gregorian())
            if (azan != null) {
                val left = azan.time - System.currentTimeMillis()
                views.setViewVisibility(R.id.prayer_row, View.VISIBLE)
                views.setTextViewText(
                    R.id.prayer_label,
                    context.getString(
                        if (styled && !glass) R.string.widget_azan_full else R.string.widget_azan_prefix,
                        context.getString(azan.nameRes),
                    ),
                )
                views.setChronometerCountDown(R.id.prayer_time, true)
                views.setChronometer(R.id.prayer_time, SystemClock.elapsedRealtime() + left.coerceAtLeast(0L), null, true)
                if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) schedulePrayerRedraw(context, azan.time)
            } else {
                views.setViewVisibility(R.id.prayer_row, View.GONE)
            }
            // keep the space, so the button stays at the right edge
            views.setViewVisibility(R.id.info, if (showDate || azan != null || styled) View.VISIBLE else View.INVISIBLE)
            // the day's occasion, under the dates (the coloured layouts)
            val occasion = if (showDate) Occasions.today() else null
            if (occasion != null) {
                views.setViewVisibility(R.id.occasion, View.VISIBLE)
                views.setTextViewText(R.id.occasion, Occasions.chipText(occasion))
                views.setInt(R.id.occasion, "setBackgroundResource", if (occasion.holiday) R.drawable.chip_red else R.drawable.chip_purple)
            } else {
                views.setViewVisibility(R.id.occasion, View.GONE)
            }

            // bottom row: three cells, each with a small label and a big value
            views.setTextViewText(R.id.lbl_rate, (if (styled && !glass) "\uD83D\uDCB5 " else "") + context.getString(R.string.widget_rate_label))
            // an arrow shows the last change of the rate: up (pale red) or down (pale green); no arrow before the first change
            val trend = Rate.trend(context)
            val arrow = when (trend) { 1 -> "\u25B2 "; -1 -> "\u25BC "; else -> "" }
            views.setTextViewText(R.id.rate, arrow + Rate.format(Rate.cached(context)))
            val cellBackground = when {
                glass -> when (trend) { 1 -> R.drawable.tile_rate_red; -1 -> R.drawable.tile_rate_green; else -> R.drawable.tile_rate_flat }
                layout == 0 -> when (trend) { 1 -> R.drawable.rate_bg_red; -1 -> R.drawable.rate_bg_green; else -> R.drawable.rate_bg }
                else -> 0   // the first and second layouts keep their own dollar tile
            }
            if (cellBackground != 0) views.setInt(R.id.cell_rate, "setBackgroundResource", cellBackground)
            if (layout == 0) {
                // dark trend chips with bright ink: readable on light and dark
                // home screens alike (dark red/green text on the teal chip was not)
                val ink = when (trend) { 1 -> 0xFFFFC9C2.toInt(); -1 -> 0xFFB9F6CF.toInt(); else -> 0xFFFFFFFF.toInt() }
                val labelInk = when (trend) { 1 -> 0xFFFFE3DE.toInt(); -1 -> 0xFFDFFCE9.toInt(); else -> 0xFFD7FFF6.toInt() }
                views.setTextColor(R.id.rate, ink)
                views.setTextColor(R.id.lbl_rate, labelInk)
            }
            views.setTextViewText(R.id.wifi, "Wi-Fi: " + Usage.wifiValue(context, today))
            views.setTextViewText(R.id.sim, "SIM: " + Usage.simValue(context, today))
            views.setViewVisibility(R.id.usage_box, if (showUsage) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.cell_rate, if (showRate) View.VISIBLE else View.GONE)

            // the plain layout also shows the 18-carat gold gram (Tehran), with the same arrow as the dollar
            val showGold = layout == 0 && Prefs.showGold(context)
            val goldTrend = Rate.goldTrend(context)
            views.setTextViewText(R.id.lbl_gold, context.getString(R.string.widget_gold_label))
            views.setTextViewText(R.id.gold, (when (goldTrend) { 1 -> "\u25B2 "; -1 -> "\u25BC "; else -> "" }) + Rate.formatGold(Rate.cachedGold(context)))
            views.setInt(
                R.id.cell_gold, "setBackgroundResource",
                when (goldTrend) { 1 -> R.drawable.rate_bg_red; -1 -> R.drawable.rate_bg_green; else -> R.drawable.rate_bg },
            )
            if (layout == 0) {
                val ink = when (goldTrend) { 1 -> 0xFFFFC9C2.toInt(); -1 -> 0xFFB9F6CF.toInt(); else -> 0xFFFFFFFF.toInt() }
                val labelInk = when (goldTrend) { 1 -> 0xFFFFE3DE.toInt(); -1 -> 0xFFDFFCE9.toInt(); else -> 0xFFD7FFF6.toInt() }
                views.setTextColor(R.id.gold, ink)
                views.setTextColor(R.id.lbl_gold, labelInk)
            }
            views.setViewVisibility(R.id.cell_gold, if (showGold) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.usage_box, if (showUsage) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.extra, if (showRate || showUsage || showGold) View.VISIBLE else View.GONE)

            val widgetTheme = WidgetPrefs.theme(context, widgetId)
            if (!styled) applyTheme(context, views, widgetTheme)
            if (glass) applyGlassTheme(context, views, layout, widgetTheme)
            if (layout == 1 || layout == 2) applyTileTheme(views, layout, widgetTheme)

            views.setOnClickPendingIntent(R.id.refresh, refreshPending(context))

            // tapping the rest of the widget opens the app (never stacks a second copy)
            val openIntent = Intent(context, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
            val openPending = PendingIntent.getActivity(
                context, 3, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.root, openPending)

            // the weather opens its details, the dollar opens its chart
            fun openWith(code: Int, what: String) = PendingIntent.getActivity(
                context, code,
                Intent(context, MainActivity::class.java).putExtra("open", what)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val weatherPending = openWith(4, "weather")
            for (id in intArrayOf(R.id.weather_box, R.id.weather)) views.setOnClickPendingIntent(id, weatherPending)
            val calendarPending = openWith(6, "calendar")
            for (id in intArrayOf(R.id.date, R.id.date2, R.id.info)) views.setOnClickPendingIntent(id, calendarPending)
            val ratePending = openWith(5, "rate")
            for (id in intArrayOf(R.id.cell_rate, R.id.rate, R.id.cell_gold, R.id.gold)) views.setOnClickPendingIntent(id, ratePending)

            return views
        }
    }
}
