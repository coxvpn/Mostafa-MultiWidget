package app.myipwidget

import android.appwidget.AppWidgetManager
import android.content.Context

/**
 * Settings of one widget instance: its own layout, theme (background) and city.
 * A widget that was never configured (for example one placed before this version)
 * has no saved values and simply follows the app's global settings, exactly as before.
 */
object WidgetPrefs {
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("widgets", Context.MODE_PRIVATE)

    private fun key(id: Int, name: String) = "w_${id}_$name"

    fun has(context: Context, id: Int): Boolean =
        id != AppWidgetManager.INVALID_APPWIDGET_ID && prefs(context).contains(key(id, "layout"))

    fun layout(context: Context, id: Int): Int =
        if (has(context, id)) prefs(context).getInt(key(id, "layout"), Prefs.layout(context)).coerceIn(0, 4)
        else Prefs.layout(context)

    fun theme(context: Context, id: Int): Int =
        if (has(context, id)) prefs(context).getInt(key(id, "theme"), Prefs.theme(context)).coerceIn(0, 5)
        else Prefs.theme(context)

    /** The widget's own city name, or the app's city when it has none. */
    fun cityName(context: Context, id: Int): String =
        if (has(context, id)) prefs(context).getString(key(id, "city_name"), "") ?: "" else Prefs.cityName(context)

    fun cityLat(context: Context, id: Int): Double? =
        if (has(context, id)) prefs(context).getString(key(id, "city_lat"), null)?.toDoubleOrNull()
        else Prefs.cityLat(context)

    fun cityLon(context: Context, id: Int): Double? =
        if (has(context, id)) prefs(context).getString(key(id, "city_lon"), null)?.toDoubleOrNull()
        else Prefs.cityLon(context)

    fun hasCity(context: Context, id: Int): Boolean = cityLat(context, id) != null && cityLon(context, id) != null

    /** True when this widget shows a different place than the app itself. */
    fun ownCity(context: Context, id: Int): Boolean {
        if (!has(context, id)) return false
        val lat = cityLat(context, id) ?: return false
        val lon = cityLon(context, id) ?: return false
        val appLat = Prefs.cityLat(context)
        val appLon = Prefs.cityLon(context)
        return appLat == null || appLon == null ||
            Math.abs(lat - appLat) > 0.01 || Math.abs(lon - appLon) > 0.01
    }

    fun save(context: Context, id: Int, layout: Int, theme: Int, cityName: String, lat: Double?, lon: Double?) {
        val edit = prefs(context).edit()
            .putInt(key(id, "layout"), layout)
            .putInt(key(id, "theme"), theme)
            .putString(key(id, "city_name"), cityName)
        if (lat != null && lon != null) {
            edit.putString(key(id, "city_lat"), lat.toString())
            edit.putString(key(id, "city_lon"), lon.toString())
        } else {
            edit.remove(key(id, "city_lat"))
            edit.remove(key(id, "city_lon"))
        }
        edit.apply()
    }

    /** The widget was removed from the home screen: its settings go with it. */
    fun delete(context: Context, ids: IntArray) {
        val edit = prefs(context).edit()
        for (id in ids) {
            for (name in arrayOf("layout", "theme", "city_name", "city_lat", "city_lon")) {
                edit.remove(key(id, name))
            }
        }
        edit.apply()
    }
}
