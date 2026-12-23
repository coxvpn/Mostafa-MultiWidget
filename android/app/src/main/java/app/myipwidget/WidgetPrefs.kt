package app.myipwidget

import android.appwidget.AppWidgetManager
import android.content.Context

/**
 * Settings of one widget instance: its own layout, theme (background) and city.
 * A widget that was never configured (for example one placed before this version)
 * has no saved values and simply follows the app's global settings, exactly as before.
 *
 * The city has a real "follow the app city" mode ([followsCity]): a following widget
 * stores no coordinates of its own and resolves the app's city at read time, so
 * changing the app city changes every following widget with it. A widget with its
 * own city keeps that city until it is reconfigured.
 */
object WidgetPrefs {
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("widgets", Context.MODE_PRIVATE)

    private fun key(id: Int, name: String) = "w_${id}_$name"

    private val NAMES = arrayOf("layout", "theme", "city_name", "city_lat", "city_lon", "city_follow")

    fun has(context: Context, id: Int): Boolean =
        id != AppWidgetManager.INVALID_APPWIDGET_ID && prefs(context).contains(key(id, "layout"))

    fun layout(context: Context, id: Int): Int =
        if (has(context, id)) prefs(context).getInt(key(id, "layout"), Prefs.layout(context)).coerceIn(0, 4)
        else Prefs.layout(context)

    fun theme(context: Context, id: Int): Int =
        if (has(context, id)) prefs(context).getInt(key(id, "theme"), Prefs.theme(context)).coerceIn(0, 5)
        else Prefs.theme(context)

    /**
     * True when this widget follows the app's city. Widgets saved before the follow
     * flag existed: missing coordinates mean follow, and coordinates that are (still)
     * the app city's mean the person chose "app city" back when that copied the
     * coordinates in — that choice is frozen into the flag the first time it is read,
     * so a later app-city change cannot turn it into a different own city.
     */
    fun followsCity(context: Context, id: Int): Boolean {
        if (!has(context, id)) return true
        val p = prefs(context)
        if (p.contains(key(id, "city_follow"))) {
            return try { p.getBoolean(key(id, "city_follow"), true) } catch (e: Exception) { true }
        }
        val lat = p.getString(key(id, "city_lat"), null)?.toDoubleOrNull()
        val lon = p.getString(key(id, "city_lon"), null)?.toDoubleOrNull()
        val appLat = Prefs.cityLat(context)
        val appLon = Prefs.cityLon(context)
        val follow = lat == null || lon == null ||
            (appLat != null && appLon != null &&
                Math.abs(lat - appLat) <= 0.01 && Math.abs(lon - appLon) <= 0.01)
        // remember the legacy reading once (best effort; the value above is used now)
        try { p.edit().putBoolean(key(id, "city_follow"), follow).apply() } catch (e: Exception) { }
        return follow
    }

    /** The widget's city name: the app's city while following, its own otherwise. */
    fun cityName(context: Context, id: Int): String =
        if (followsCity(context, id)) Prefs.cityName(context)
        else prefs(context).getString(key(id, "city_name"), "") ?: ""

    fun cityLat(context: Context, id: Int): Double? =
        if (followsCity(context, id)) Prefs.cityLat(context)
        else prefs(context).getString(key(id, "city_lat"), null)?.toDoubleOrNull()
            ?: Prefs.cityLat(context)   // own city but coordinates lost: fall back to the app city

    fun cityLon(context: Context, id: Int): Double? =
        if (followsCity(context, id)) Prefs.cityLon(context)
        else prefs(context).getString(key(id, "city_lon"), null)?.toDoubleOrNull()
            ?: Prefs.cityLon(context)

    fun hasCity(context: Context, id: Int): Boolean = cityLat(context, id) != null && cityLon(context, id) != null

    /** True when this widget shows a different place than the app itself. */
    fun ownCity(context: Context, id: Int): Boolean =
        has(context, id) && !followsCity(context, id) && hasCity(context, id)

    /** [followCity] true: no coordinates are stored; the app city is resolved at read time. */
    fun save(
        context: Context, id: Int, layout: Int, theme: Int,
        cityName: String, lat: Double?, lon: Double?, followCity: Boolean,
    ) {
        val edit = prefs(context).edit()
            .putInt(key(id, "layout"), layout.coerceIn(0, 4))
            .putInt(key(id, "theme"), theme.coerceIn(0, 5))
            .putBoolean(key(id, "city_follow"), followCity)
        if (!followCity && lat != null && lon != null) {
            edit.putString(key(id, "city_name"), cityName)
            edit.putString(key(id, "city_lat"), lat.toString())
            edit.putString(key(id, "city_lon"), lon.toString())
        } else {
            edit.remove(key(id, "city_name"))
            edit.remove(key(id, "city_lat"))
            edit.remove(key(id, "city_lon"))
            edit.putBoolean(key(id, "city_follow"), true)
        }
        edit.apply()
    }

    /** Kept for existing callers: no coordinates means "follow the app city". */
    fun save(context: Context, id: Int, layout: Int, theme: Int, cityName: String, lat: Double?, lon: Double?) {
        save(context, id, layout, theme, cityName, lat, lon, followCity = lat == null || lon == null)
    }

    /** The widget was removed from the home screen: its settings go with it. */
    fun delete(context: Context, ids: IntArray) {
        val edit = prefs(context).edit()
        for (id in ids) {
            for (name in NAMES) {
                edit.remove(key(id, name))
            }
        }
        edit.apply()
    }

    /**
     * The forced-defaults migration: every already-placed widget goes back to the
     * main layout (0), like the global setting. Other per-widget choices (theme,
     * city) are left alone. Committed, so the one-time marker in Prefs can rely on it.
     */
    fun resetLayouts(context: Context) {
        val p = prefs(context)
        val edit = p.edit()
        var changed = false
        for (name in p.all.keys) {
            if (name.startsWith("w_") && name.endsWith("_layout")) {
                edit.putInt(name, 0)
                changed = true
            }
        }
        if (changed) edit.commit()
    }

    /** All per-widget entries (for the backup file). */
    fun allEntries(context: Context): Map<String, Any?> {
        val out = HashMap<String, Any?>()
        for ((name, value) in prefs(context).all) out[name] = value
        return out
    }

    /** Replaces all per-widget entries with [entries] (already validated by the caller). */
    fun replaceAll(context: Context, entries: Map<String, Any>) {
        val edit = prefs(context).edit()
        edit.clear()
        for ((name, value) in entries) {
            when (value) {
                is Boolean -> edit.putBoolean(name, value)
                is Int -> edit.putInt(name, value)
                is Long -> edit.putLong(name, value)
                is Float -> edit.putFloat(name, value)
                is String -> edit.putString(name, value)
            }
        }
        edit.commit()
    }
}
