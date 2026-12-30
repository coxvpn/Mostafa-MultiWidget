// Stand-ins for the app classes the compiled files reference but which are
// not under test (resources, settings, alerts, network state).
package app.myipwidget

import android.content.Context

object R {
    object string {
        const val prices_gold = 1
        const val prices_currency = 2
        const val prices_coin = 3
        const val cond_clear = 4
        const val cond_partly = 5
        const val cond_fog = 6
        const val cond_rain = 7
        const val cond_snow = 8
        const val cond_thunder = 9
        const val cond_cloudy = 10
        const val unknown_location = 11
        const val checking = 12
        const val no_internet = 13
        const val azan_fajr = 14
        const val azan_dhuhr = 15
        const val azan_asr = 16
        const val azan_maghrib = 17
        const val azan_isha = 18
        const val qibla_no_city = 19
        const val qibla_bearing = 20
        const val qibla_hint = 21
        const val qibla_title = 22
        const val qibla_calibrate = 23
        const val qibla_no_sensor = 24
    }
    object drawable { const val card_bg = 100; const val card_c0 = 101; const val line_soft = 102; const val wx_sun = 103; const val wx_moon = 104; const val wx_partly = 105; const val wx_cloud = 106; const val wx_fog = 107; const val wx_rain = 108; const val wx_snow = 109; const val wx_thunder = 110 }
    object color { const val widget_text = 200 }
    object array { const val day_short = 300 }
}

object Prefs {
    var rateShown = true
    var goldShown = true
    var weatherShown = true
    var rainAlertOn = true
    var lat: Double? = 35.6892
    var lon: Double? = 51.3890
    var name = "تهران"

    fun showRate(context: Context) = rateShown
    fun showGold(context: Context) = goldShown
    fun showWeather(context: Context) = weatherShown
    fun rainAlert(context: Context) = rainAlertOn
    fun cityLat(context: Context) = lat
    fun cityLon(context: Context) = lon
    fun cityName(context: Context) = name
    fun cityLabel(context: Context) = name
}

object Alerts {
    fun rain(context: Context, kind: Int, hours: Int) {}
}

object NetWatch {
    var online = true
    fun isOnline(context: Context) = online
}
