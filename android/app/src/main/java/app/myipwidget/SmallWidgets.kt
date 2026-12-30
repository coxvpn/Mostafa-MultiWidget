package app.myipwidget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import java.util.Calendar

/**
 * The three single-purpose widgets: dollar only, weather only, azan only.
 * They share the main widget's data and refresh cycle (IpWidget.refresh / render),
 * and each instance keeps its own background and city through WidgetPrefs.
 */
abstract class SmallWidgetProvider(private val kind: Int) : AppWidgetProvider() {
    override fun onEnabled(context: Context) {
        NetWatch.start(context)
    }

    override fun onDisabled(context: Context) {
        // last widget of this kind removed: stop listening when no widget
        // (main or small) and no notification needs the network watch any more
        if (!IpWidget.hasAnyWidget(context) && !Prefs.anyNotice(context)) NetWatch.stop(context)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        NetWatch.start(context)
        val pending = goAsync()
        IpWidget.refresh(context) { pending.finish() }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        WidgetPrefs.delete(context, appWidgetIds)
        super.onDeleted(context, appWidgetIds)
    }

    companion object {
        const val KIND_DOLLAR = 0
        const val KIND_WEATHER = 1
        const val KIND_AZAN = 2

        private val PROVIDERS = arrayOf(DollarWidget::class.java, WeatherWidget::class.java, AzanWidget::class.java)
        private val LAYOUTS = intArrayOf(
            R.layout.widget_dollar, R.layout.widget_weather_small, R.layout.widget_azan_small,
        )

        fun hasAny(context: Context): Boolean {
            val manager = AppWidgetManager.getInstance(context)
            return PROVIDERS.any {
                manager.getAppWidgetIds(android.content.ComponentName(context, it)).isNotEmpty()
            }
        }

        fun hasKind(context: Context, kind: Int): Boolean =
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(android.content.ComponentName(context, PROVIDERS[kind])).isNotEmpty()

        /** True when this widget id is one of the small ones; [kindOf] says which. */
        fun kindOf(context: Context, widgetId: Int): Int {
            val info = AppWidgetManager.getInstance(context).getAppWidgetInfo(widgetId) ?: return -1
            return PROVIDERS.indexOfFirst { it.name == info.provider.className }
        }

        /** Draws every small widget instance with its own background and city. */
        fun renderAll(context: Context, busy: Boolean) {
            val manager = AppWidgetManager.getInstance(context)
            for ((kind, provider) in PROVIDERS.withIndex()) {
                val ids = manager.getAppWidgetIds(android.content.ComponentName(context, provider))
                for (id in ids) {
                    manager.updateAppWidget(id, build(context, kind, id, busy))
                    IpWidget.refreshWidgetCity(context, id)
                }
            }
        }

        private fun build(context: Context, kind: Int, widgetId: Int, busy: Boolean): RemoteViews {
            val views = RemoteViews(context.packageName, LAYOUTS[kind])
            views.setTextViewText(R.id.refresh, if (busy) "…" else if (IpWidget.dataStale(context)) "↻•" else "↻")
            views.setOnClickPendingIntent(R.id.refresh, IpWidget.refreshPending(context))
            val open = when (kind) {
                KIND_DOLLAR -> "rate"
                KIND_WEATHER -> "weather"
                else -> null   // azan opens the home page
            }
            val openIntent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (open != null) openIntent.putExtra("open", open)
            views.setOnClickPendingIntent(
                R.id.root,
                PendingIntent.getActivity(
                    context, 20 + kind, openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )

            when (kind) {
                KIND_DOLLAR -> {
                    views.setTextViewText(R.id.small_title, "💵 " + context.getString(R.string.widget_rate_label))
                    val trend = Rate.trend(context)
                    val arrow = when (trend) { 1 -> "▲ "; -1 -> "▼ "; else -> "" }
                    views.setTextViewText(R.id.small_value, arrow + Rate.format(Rate.cached(context)))
                    views.setTextViewText(
                        R.id.small_sub,
                        context.getString(R.string.widget_gold_label) + ": " + Rate.formatGold(Rate.cachedGold(context)) +
                            " " + context.getString(R.string.widget_toman) +
                            (if (IpWidget.rateStale(context)) " •" else ""),
                    )
                }
                KIND_WEATHER -> {
                    val weather = if (WidgetPrefs.ownCity(context, widgetId)) {
                        val lat = WidgetPrefs.cityLat(context, widgetId)
                        val lon = WidgetPrefs.cityLon(context, widgetId)
                        if (lat != null && lon != null) Weather.cachedFor(context, lat, lon) else Weather.cached(context)
                    } else Weather.cached(context)
                    val night = Calendar.getInstance().get(Calendar.HOUR_OF_DAY).let { it < 6 || it >= 18 }
                    var city = if (WidgetPrefs.has(context, widgetId)) WidgetPrefs.cityName(context, widgetId) else Prefs.cityLabel(context)
                    if (city.length > 22) city = city.split("-", "،", ",").first().trim()
                    views.setTextViewText(R.id.small_title, city)
                    // transparent vector icon, never the emoji (light square on Samsung dark mode)
                    views.setViewVisibility(R.id.small_icon, if (weather != null) View.VISIBLE else View.GONE)
                    if (weather != null) views.setImageViewResource(R.id.small_icon, Weather.iconRes(weather.code, night))
                    views.setTextViewText(
                        R.id.small_value,
                        if (weather != null) Math.round(weather.temp).toString() + "°" else "…",
                    )
                    views.setTextViewText(
                        R.id.small_sub,
                        if (weather != null) {
                            Weather.range(weather) + (if (weather.aqi >= 0) "  •  آلودگی هوا " + weather.aqi else "") +
                                (if (IpWidget.weatherStale(context)) " •" else "")
                        } else "",
                    )
                }
                else -> {
                    val cityLat = if (WidgetPrefs.ownCity(context, widgetId)) WidgetPrefs.cityLat(context, widgetId)
                        else Prefs.cityLat(context)
                    val cityLon = if (WidgetPrefs.ownCity(context, widgetId)) WidgetPrefs.cityLon(context, widgetId)
                        else Prefs.cityLon(context)
                    val azan = if (cityLat != null && cityLon != null) Prayer.nextAt(cityLat, cityLon)
                        else Prayer.next(context)
                    var city = if (WidgetPrefs.has(context, widgetId)) WidgetPrefs.cityName(context, widgetId) else Prefs.cityLabel(context)
                    if (city.length > 22) city = city.split("-", "،", ",").first().trim()
                    views.setTextViewText(R.id.small_title, "🕌 " + city)
                    if (azan != null) {
                        views.setTextViewText(
                            R.id.small_value,
                            context.getString(R.string.azan_word) + " " + context.getString(azan.nameRes) +
                                " " + Prayer.clockText(azan.time, cityLat, cityLon),
                        )
                        views.setViewVisibility(R.id.small_count, View.VISIBLE)
                        views.setChronometerCountDown(R.id.small_count, true)
                        views.setChronometer(
                            R.id.small_count,
                            SystemClock.elapsedRealtime() + (azan.time - System.currentTimeMillis()).coerceAtLeast(0L),
                            null, true,
                        )
                        IpWidget.schedulePrayerRedraw(context, azan.time)
                    } else {
                        views.setTextViewText(R.id.small_value, "…")
                        views.setViewVisibility(R.id.small_count, View.GONE)
                    }
                }
            }
            IpWidget.applySmallTheme(context, views, WidgetPrefs.theme(context, widgetId))
            return views
        }
    }
}

class DollarWidget : SmallWidgetProvider(KIND_DOLLAR)
class WeatherWidget : SmallWidgetProvider(KIND_WEATHER)
class AzanWidget : SmallWidgetProvider(KIND_AZAN)
