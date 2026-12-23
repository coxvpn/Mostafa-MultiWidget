package app.myipwidget

import android.content.Context
import java.util.Calendar
import java.util.TimeZone

/** One prayer call: its name (a string id) and the moment it happens. */
data class Azan(val nameRes: Int, val time: Long)

/**
 * The three calls to prayer (Shia times, University of Tehran Institute of Geophysics method:
 * dawn 17.7 degrees, sunset 4.5 degrees). Worked out on the phone from the date and the city,
 * so no internet is needed.
 */
object Prayer {
    private const val FAJR_ANGLE = 17.7
    private const val MAGHRIB_ANGLE = 4.5
    private const val ISHA_ANGLE = 14.0

    private fun rad(d: Double) = Math.toRadians(d)
    private fun deg(r: Double) = Math.toDegrees(r)

    private fun fixHour(a: Double): Double {
        val r = a - 24.0 * Math.floor(a / 24.0)
        return r
    }

    private fun fixAngle(a: Double): Double = a - 360.0 * Math.floor(a / 360.0)

    private fun julian(year: Int, month: Int, day: Int): Double {
        var y = year
        var m = month
        if (m <= 2) {
            y -= 1
            m += 12
        }
        val a = Math.floor(y / 100.0)
        val b = 2 - a + Math.floor(a / 4.0)
        return Math.floor(365.25 * (y + 4716)) + Math.floor(30.6001 * (m + 1)) + day + b - 1524.5
    }

    /** Declination (degrees) and equation of time (hours) of the sun at a Julian date. */
    private fun sun(jd: Double): DoubleArray {
        val d = jd - 2451545.0
        val g = fixAngle(357.529 + 0.98560028 * d)
        val q = fixAngle(280.459 + 0.98564736 * d)
        val l = fixAngle(q + 1.915 * Math.sin(rad(g)) + 0.020 * Math.sin(rad(2 * g)))
        val e = 23.439 - 0.00000036 * d
        val ra = deg(Math.atan2(Math.cos(rad(e)) * Math.sin(rad(l)), Math.cos(rad(l)))) / 15.0
        val eqt = q / 15.0 - fixHour(ra)
        val decl = deg(Math.asin(Math.sin(rad(e)) * Math.sin(rad(l))))
        return doubleArrayOf(decl, eqt)
    }

    private fun midDay(jd: Double, t: Double): Double = fixHour(12 - sun(jd + t)[1])

    /** Time (hours, local solar) when the sun is [angle] degrees below the horizon; before noon when [before]. */
    private fun angleTime(jd: Double, lat: Double, angle: Double, t: Double, before: Boolean): Double {
        val decl = sun(jd + t)[0]
        val x = (-Math.sin(rad(angle)) - Math.sin(rad(decl)) * Math.sin(rad(lat))) /
            (Math.cos(rad(decl)) * Math.cos(rad(lat)))
        val noon = midDay(jd, t)
        if (x in -1.0..1.0) {
            val v = deg(Math.acos(x)) / 15.0
            return noon + (if (before) -v else v)
        }
        // High latitude: the sun never sinks [angle] degrees (or never rises that far).
        // Clamping acos here used to pin the call to noon/midnight. Use the usual
        // portion-of-the-night fallback instead: angle/60 of the night from
        // sunset (after) or before sunrise (before).
        val xs = (-Math.sin(rad(0.833)) - Math.sin(rad(decl)) * Math.sin(rad(lat))) /
            (Math.cos(rad(decl)) * Math.cos(rad(lat)))
        if (xs !in -1.0..1.0) {
            // Polar day/night: no sunrise/sunset at all. Work the call out for
            // 60 degrees (a latitude with a clear day/night cycle all year), so
            // the result is a sane clock time instead of noon or midnight.
            val clamped = if (lat >= 0) 60.0 else -60.0
            if (clamped != lat) return angleTime(jd, clamped, angle, t, before)
            return noon + (if (before) -6.0 else 6.0)
        }
        val halfDay = deg(Math.acos(xs)) / 15.0
        val night = 24.0 - 2.0 * halfDay
        val portion = angle / 60.0 * night
        return if (before) noon - halfDay - portion else noon + halfDay + portion
    }

    /** Afternoon (Asr): the sun's height when a shadow is as long as the thing plus its noon shadow. */
    private fun asrTime(jd: Double, lat: Double, t: Double): Double {
        val decl = sun(jd + t)[0]
        val altitude = deg(Math.atan(1.0 / (1.0 + Math.tan(rad(Math.abs(lat - decl))))))
        val x = (Math.sin(rad(altitude)) - Math.sin(rad(decl)) * Math.sin(rad(lat))) /
            (Math.cos(rad(decl)) * Math.cos(rad(lat)))
        return midDay(jd, t) + deg(Math.acos(x.coerceIn(-1.0, 1.0))) / 15.0
    }

    private val NAMES = intArrayOf(R.string.azan_fajr, R.string.azan_dhuhr, R.string.azan_maghrib)
    private val NAMES5 = intArrayOf(
        R.string.azan_fajr, R.string.azan_dhuhr, R.string.azan_asr, R.string.azan_maghrib, R.string.azan_isha,
    )

    /** True for coordinates that can be a real place (guards corrupt/empty city data). */
    fun validCoords(lat: Double, lon: Double): Boolean =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

    /**
     * The time zone the city's prayer times are worked out in. A stored zone id
     * ("city_tz" in the settings, if a future city picker saves one) wins. Cities
     * in Iran use Asia/Tehran exactly (including any DST rule). Elsewhere there
     * is no stored zone to read (Prefs/WidgetPrefs keep only name/lat/lon), so
     * the standard-time offset is estimated from the longitude, nearest hour,
     * with no DST - right for most of the year in most places, and far better
     * than silently using the phone's zone for a city on another continent.
     */
    fun zoneFor(lat: Double, lon: Double, storedId: String? = null): TimeZone {
        if (!storedId.isNullOrBlank()) {
            val zone = TimeZone.getTimeZone(storedId)
            if (zone.id == storedId) return zone
        }
        if (lat in 24.0..40.5 && lon in 43.5..64.5) return TimeZone.getTimeZone("Asia/Tehran")
        val hours = Math.round(lon / 15.0).toInt().coerceIn(-12, 14)
        return java.util.SimpleTimeZone(hours * 3600_000, "UTC" + (if (hours >= 0) "+" else "") + hours)
    }

    private fun storedZoneId(context: Context): String? =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getString("city_tz", null)

    /**
     * The five prayer times of one day in the city's own zone, the one shared
     * calculation behind the home strip, the next-azan line, the widgets and
     * the notification. Times are rounded to the nearest minute here, so the
     * same prayer shows the same minute everywhere. Wall-clock minutes are
     * turned into instants through a Calendar in the city's zone, so a DST
     * transition day keeps the right local time on both sides of the jump.
     */
    private fun five(year: Int, month: Int, day: Int, lat: Double, lon: Double, zone: TimeZone): List<Azan> {
        if (!validCoords(lat, lon)) return emptyList()
        val noon = Calendar.getInstance(zone).apply {
            clear(); set(year, month, day, 12, 0, 0)
        }
        val zoneHours = zone.getOffset(noon.timeInMillis) / 3600000.0
        val jd = julian(year, month + 1, day) - lon / (15.0 * 24.0)
        var fajr = 5.0
        var dhuhr = 12.0
        var asr = 15.0
        var maghrib = 18.0
        var isha = 19.0
        repeat(2) {
            fajr = angleTime(jd, lat, FAJR_ANGLE, fajr / 24.0, true)
            dhuhr = midDay(jd, dhuhr / 24.0)
            asr = asrTime(jd, lat.coerceIn(-66.5, 66.5), asr / 24.0)
            maghrib = angleTime(jd, lat, MAGHRIB_ANGLE, maghrib / 24.0, false)
            isha = angleTime(jd, lat, ISHA_ANGLE, isha / 24.0, false)
        }
        val shift = zoneHours - lon / 15.0
        return listOf(fajr, dhuhr, asr, maghrib, isha).mapIndexed { i, h ->
            val minutes = Math.round((h + shift) * 60.0).toInt()
            val cal = Calendar.getInstance(zone).apply {
                clear(); set(year, month, day, 0, 0, 0)
                add(Calendar.DAY_OF_MONTH, Math.floorDiv(minutes, 1440))
                set(Calendar.HOUR_OF_DAY, Math.floorMod(minutes, 1440) / 60)
                set(Calendar.MINUTE, Math.floorMod(minutes, 1440) % 60)
            }
            Azan(NAMES5[i], cal.timeInMillis)
        }
    }

    /** Today's five prayer times for the chosen city (صبح، ظهر، عصر، مغرب، عشا), or empty without a city. */
    fun today(context: Context): List<Azan> {
        val lat = Prefs.cityLat(context) ?: return emptyList()
        val lon = Prefs.cityLon(context) ?: return emptyList()
        if (!validCoords(lat, lon)) return emptyList()
        val zone = zoneFor(lat, lon, storedZoneId(context))
        val now = Calendar.getInstance(zone)
        return five(now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH), lat, lon, zone)
    }

    /** The three announced calls of one city-local day, in time order. */
    private fun day(year: Int, month: Int, day: Int, lat: Double, lon: Double, zone: TimeZone): List<Azan> =
        five(year, month, day, lat, lon, zone).filter { it.nameRes in NAMES }

    /** The next call after [now], or null when no city is chosen. */
    fun next(context: Context, now: Long = System.currentTimeMillis()): Azan? {
        val lat = Prefs.cityLat(context) ?: return null
        val lon = Prefs.cityLon(context) ?: return null
        return nextAt(lat, lon, now, storedZoneId(context))
    }

    /** The next call for a given place (a widget may have its own city). */
    fun nextAt(lat: Double, lon: Double, now: Long = System.currentTimeMillis(), storedZoneId: String? = null): Azan? {
        if (!validCoords(lat, lon)) return null
        val zone = zoneFor(lat, lon, storedZoneId)
        val today = Calendar.getInstance(zone).apply { timeInMillis = now }
        fun calls(cal: Calendar) = day(
            cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH), lat, lon, zone,
        )
        calls(today).firstOrNull { it.time > now }?.let { return it }
        val tomorrow = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 1) }
        return calls(tomorrow).firstOrNull()
    }

    /** "02:10" style hours and minutes left, rounded up; never negative. */
    fun remainingText(millis: Long): String {
        val minutes = (millis.coerceAtLeast(0L) + 59_999L) / 60_000L
        val h = minutes / 60
        val m = minutes % 60
        return PersianDate.digits(h.toInt()) + ":" + PersianDate.digits(m.toInt()).padStart(2, PersianDate.digits(0)[0])
    }

    /** The clock time of a call, like "17:02", in the phone's zone. */
    fun clockText(time: Long): String = clockText(time, null, null)

    /** The clock time of a call in the city's own zone (when its coordinates are given). */
    fun clockText(time: Long, lat: Double?, lon: Double?): String {
        val zone = if (lat != null && lon != null && validCoords(lat, lon)) zoneFor(lat, lon) else TimeZone.getDefault()
        val c = Calendar.getInstance(zone).apply { timeInMillis = time }
        val h = c.get(Calendar.HOUR_OF_DAY)
        val m = c.get(Calendar.MINUTE)
        return PersianDate.digits(h) + ":" + PersianDate.digits(m).padStart(2, PersianDate.digits(0)[0])
    }
}
