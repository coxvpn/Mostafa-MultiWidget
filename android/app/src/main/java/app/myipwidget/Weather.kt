package app.myipwidget

import android.content.Context
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

data class City(val name: String, val region: String, val country: String, val lat: Double, val lon: Double)

class HourPoint(val label: String, val temp: Int, val code: Int)

/** [weekday] is Calendar.DAY_OF_WEEK; [label] is month/day. */
class DayPoint(val weekday: Int, val label: String, val code: Int, val max: Int, val min: Int)

class Forecast(
    val hours: List<HourPoint>, val days: List<DayPoint>,
    val feels: Int? = null, val humidity: Int? = null, val windKmh: Int? = null,
    val sunrise: String? = null, val sunset: String? = null, val uvMax: Double? = null,
)

/**
 * [max] and [min] are today's highest and lowest temperature, or NaN when the
 * feed did not give them (never invented from the current temperature).
 * [aqi] is the real station index from Iran's national system
 * (aqms.doe.ir), nearest station to the city — or -1 when it cannot be
 * read (e.g. VPN on: foreign IPs are blocked). Never a model value:
 * the user wants reality only, «—» instead of an approximate number.
 */
data class WeatherInfo(val temp: Double, val code: Int, val max: Double, val min: Double, val aqi: Int)

/** Temperature for a city the person chose (Open-Meteo: free, no key). */
object Weather {
    const val FRESH_MS = 25 * 60 * 1000L

    /** After a failed fetch, wait this long before trying again (no retry loop while offline). */
    const val FAILURE_BACKOFF_MS = 5 * 60 * 1000L

    /**
     * A known AQI is shown for at most this long after it was read. Older
     * than that it is «—», never a stale number: on 9 Dey the widget sat on
     * 131 from morning to afternoon because the cached value had no expiry
     * and a failed weather fetch never reached the AQI fetch at all.
     */
    const val AQI_MAX_AGE_MS = 2 * 60 * 60 * 1000L

    /** True only for a real AQI read within [AQI_MAX_AGE_MS] (legacy cache has no read time: unknown). */
    internal fun aqiFresh(aqi: Int, aqiAt: Long, now: Long): Boolean =
        aqi >= 0 && aqiAt > 0L && now - aqiAt in 0..AQI_MAX_AGE_MS

    /** Single-flight: one weather fetch at a time, so a slow answer cannot race a newer one. */
    private val lock = Any()
    private val forecastLock = Any()
    private val precipLock = Any()

    /**
     * Coordinates are sent rounded to 2 decimals (about 1 km): the forecast is
     * the same, and the exact position of the phone is not shared.
     */
    private fun coord(value: Double): String = "%.2f".format(Locale.US, value)

    private fun samePlace(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Boolean =
        coord(lat1) == coord(lat2) && coord(lon1) == coord(lon2)

    /** Cities matching a name: a list (maybe empty), or null when the search could not be made. */
    fun search(query: String): List<City>? {
        val text = query.trim()
        if (text.length < 2) return emptyList()
        val url = "https://geocoding-api.open-meteo.com/v1/search?name=" +
            URLEncoder.encode(text, "UTF-8") + "&count=8&language=fa&format=json"
        val body = IpLookup.httpGet(url) ?: return null
        try {
            val array = JSONObject(body).optJSONArray("results") ?: return emptyList()
            val found = ArrayList<City>()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val lat = item.optDouble("latitude", Double.NaN)
                val lon = item.optDouble("longitude", Double.NaN)
                if (lat.isNaN() || lon.isNaN() || lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) continue
                val name = IpLookup.clean(item.optString("name"), 40)
                if (name.isEmpty()) continue
                found.add(
                    City(
                        name,
                        IpLookup.clean(item.optString("admin1"), 40),
                        IpLookup.clean(item.optString("country"), 40),
                        lat,
                        lon,
                    ),
                )
            }
            return found
        } catch (e: Exception) {
            return null
        }
    }

    fun fetch(lat: Double, lon: Double): WeatherInfo? {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=" + coord(lat) +
            "&longitude=" + coord(lon) +
            "&current=temperature_2m,weather_code&daily=temperature_2m_max,temperature_2m_min" +
            "&forecast_days=1&timezone=auto"
        val body = IpLookup.httpGet(url) ?: return null
        return try {
            val json = JSONObject(body)
            val current = json.getJSONObject("current")
            val temp = current.getDouble("temperature_2m")
            if (temp.isNaN() || temp < -90.0 || temp > 65.0) return null
            // today's high/low only when the feed really gives them; a partial
            // answer must not fabricate a range out of the current temperature
            var max = Double.NaN
            var min = Double.NaN
            try {
                val daily = json.getJSONObject("daily")
                val hi = daily.getJSONArray("temperature_2m_max").getDouble(0)
                val lo = daily.getJSONArray("temperature_2m_min").getDouble(0)
                if (!hi.isNaN() && !lo.isNaN() && hi >= lo && hi in -90.0..65.0 && lo in -90.0..65.0) {
                    max = hi
                    min = lo
                }
            } catch (e: Exception) {
                // only the current temperature is known: max/min stay NaN
            }
            // AQI/station failures must never break current weather or forecast
            val aqi = try { fetchAqi(lat, lon) } catch (e: Exception) { -1 }
            val model = WeatherInfo(temp, current.getInt("weather_code"), max, min, aqi)
            // «الان» از ایستگاه واقعی نزدیک شهر؛ مدل پیش‌بینی گاهی بارون
            // همین لحظه رو جا می‌اندازه (کرج، ۹ دی: مدل نیمه‌ابری، ایستگاه پیام بارون)
            val station = try { fetchStation(lat, lon) } catch (e: Exception) { null }
            if (station == null) model else model.copy(temp = station.first, code = station.second)
        } catch (e: Exception) {
            null
        }
    }

    private fun isRain(code: Int) = code in 51..67 || code in 80..82 || code in 95..99

    private fun isSnow(code: Int) = code in 71..77 || code in 85..86

    /** The next 24 hours and the next 7 days. Call from a background thread.
     * Open-Meteo first; when it cannot answer (e.g. its daily limit on a
     * shared carrier IP, HTTP 429) MET Norway is the independent fallback,
     * so the forecast tab never dies with one source. */
    fun fetchForecast(lat: Double, lon: Double): Forecast? =
        try { fetchOpenMeteoForecast(lat, lon) } catch (e: Exception) { null }
            ?: try { fetchMetForecast(lat, lon) } catch (e: Exception) { null }

    private fun fetchOpenMeteoForecast(lat: Double, lon: Double): Forecast? {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=" + coord(lat) +
            "&longitude=" + coord(lon) +
            "&current=apparent_temperature,relative_humidity_2m,wind_speed_10m" +
            "&hourly=temperature_2m,weather_code&daily=weather_code,temperature_2m_max,temperature_2m_min,sunrise,sunset,uv_index_max" +
            "&forecast_days=7&timezone=auto"
        val body = IpLookup.httpGet(url, 100_000) ?: return null
        return try {
            val json = JSONObject(body)
            val offset = json.optLong("utc_offset_seconds", 0L) * 1000L
            val utc = java.util.TimeZone.getTimeZone("UTC")
            val hourly = json.getJSONObject("hourly")
            val times = hourly.getJSONArray("time")
            val temps = hourly.getJSONArray("temperature_2m")
            val codes = hourly.getJSONArray("weather_code")
            val hourFormat = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US).apply { timeZone = utc }
            val nowLocal = System.currentTimeMillis() + offset
            val hours = ArrayList<HourPoint>()
            for (i in 0 until times.length()) {
                val t = times.getString(i)
                val start = hourFormat.parse(t)?.time ?: continue
                if (start + 60 * 60 * 1000L <= nowLocal) continue   // this hour is over
                if (temps.isNull(i) || codes.isNull(i)) continue
                hours.add(HourPoint(t.substring(11, 16), Math.round(temps.getDouble(i)).toInt(), codes.getInt(i)))
                if (hours.size == 24) break
            }
            val daily = json.getJSONObject("daily")
            val dTimes = daily.getJSONArray("time")
            val dCodes = daily.getJSONArray("weather_code")
            val dMax = daily.getJSONArray("temperature_2m_max")
            val dMin = daily.getJSONArray("temperature_2m_min")
            val dayFormat = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = utc }
            val days = ArrayList<DayPoint>()
            for (i in 0 until dTimes.length()) {
                val t = dTimes.getString(i)
                val date = dayFormat.parse(t) ?: continue
                if (dMax.isNull(i) || dMin.isNull(i) || dCodes.isNull(i)) continue
                val cal = java.util.Calendar.getInstance(utc).apply { time = date }
                days.add(
                    DayPoint(
                        cal.get(java.util.Calendar.DAY_OF_WEEK), t.substring(5).replace('-', '/'), dCodes.getInt(i),
                        Math.round(dMax.getDouble(i)).toInt(), Math.round(dMin.getDouble(i)).toInt(),
                    ),
                )
            }
            val current = json.optJSONObject("current")
            fun curInt(key: String): Int? =
                current?.optDouble(key, Double.NaN)?.takeIf { !it.isNaN() }?.let { Math.round(it).toInt() }
            fun sunTime(key: String): String? =
                daily.optJSONArray(key)?.optString(0)?.takeIf { it.length >= 16 }?.substring(11, 16)
            val uvRaw = daily.optJSONArray("uv_index_max")?.optString(0)?.toDoubleOrNull() ?: Double.NaN
            val uv = if (!uvRaw.isNaN() && uvRaw in 0.0..20.0) uvRaw else null
            if (hours.isEmpty() && days.isEmpty()) null else Forecast(
                hours, days, curInt("apparent_temperature"), curInt("relative_humidity_2m"),
                curInt("wind_speed_10m"), sunTime("sunrise"), sunTime("sunset"), uv,
            )
        } catch (e: Exception) {
            null
        }
    }

    /** MET Norway symbol_code to the app's weather code. */
    internal fun metCode(symbol: String): Int {
        val s = symbol.lowercase(Locale.US)
        return when {
            s.contains("thunder") -> 95
            s.contains("snow") || s.contains("sleet") -> 73
            s.contains("heavyrain") -> 65
            s.contains("rain") -> 63
            s.contains("drizzle") -> 51
            s.contains("fog") -> 45
            s.startsWith("clearsky") -> 0
            s.startsWith("fair") -> 1
            s.startsWith("partlycloudy") -> 2
            else -> 3
        }
    }

    private fun fetchMetForecast(lat: Double, lon: Double): Forecast? {
        val url = "https://api.met.no/weatherapi/locationforecast/2.0/compact?lat=" +
            coord(lat) + "&lon=" + coord(lon)
        val body = IpLookup.httpGet(url, 150_000) ?: return null
        return parseMetForecast(body, System.currentTimeMillis())
    }

    /** Parse MET Norway compact timeseries (UTC) into hours/days in device time. */
    internal fun parseMetForecast(body: String, nowMs: Long): Forecast? {
        return try {
            val series = JSONObject(body).getJSONObject("properties").getJSONArray("timeseries")
            val utc = java.util.TimeZone.getTimeZone("UTC")
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = utc }
            val hours = ArrayList<HourPoint>()
            // date label -> [max, min, middayCode, weekday]
            val dayMap = LinkedHashMap<String, IntArray>()
            var humidity: Int? = null
            var wind: Int? = null
            for (i in 0 until series.length()) {
                val item = series.optJSONObject(i) ?: continue
                val t = fmt.parse(item.optString("time"))?.time ?: continue
                val data = item.optJSONObject("data") ?: continue
                val details = data.optJSONObject("instant")?.optJSONObject("details") ?: continue
                val temp = details.optDouble("air_temperature", Double.NaN)
                if (temp.isNaN()) continue
                val symbol = data.optJSONObject("next_1_hours")?.optJSONObject("summary")?.optString("symbol_code")
                    ?: data.optJSONObject("next_6_hours")?.optJSONObject("summary")?.optString("symbol_code")
                    ?: data.optJSONObject("next_12_hours")?.optJSONObject("summary")?.optString("symbol_code")
                    ?: ""
                val code = metCode(symbol)
                val cal = java.util.Calendar.getInstance().apply { timeInMillis = t }
                if (t + 3600_000L > nowMs && hours.size < 24) {
                    if (humidity == null) {
                        humidity = details.optDouble("relative_humidity", Double.NaN)
                            .takeIf { !it.isNaN() }?.let { Math.round(it).toInt() }
                        wind = details.optDouble("wind_speed", Double.NaN)
                            .takeIf { !it.isNaN() }?.let { Math.round(it * 3.6).toInt() }
                    }
                    hours.add(HourPoint(
                        String.format(Locale.US, "%02d:00", cal.get(java.util.Calendar.HOUR_OF_DAY)),
                        Math.round(temp).toInt(), code,
                    ))
                }
                if (t + 3600_000L > nowMs) {
                    val label = String.format(Locale.US, "%02d/%02d",
                        cal.get(java.util.Calendar.MONTH) + 1, cal.get(java.util.Calendar.DAY_OF_MONTH))
                    val r = Math.round(temp).toInt()
                    val entry = dayMap[label]
                    if (entry == null) {
                        dayMap[label] = intArrayOf(r, r, code, cal.get(java.util.Calendar.DAY_OF_WEEK))
                    } else {
                        if (r > entry[0]) entry[0] = r
                        if (r < entry[1]) entry[1] = r
                        if (cal.get(java.util.Calendar.HOUR_OF_DAY) in 11..14) entry[2] = code
                    }
                }
            }
            val days = dayMap.entries.take(7).map { (label, e) -> DayPoint(e[3], label, e[2], e[0], e[1]) }
            if (hours.isEmpty() && days.isEmpty()) null
            else Forecast(hours, days, null, humidity, wind, null, null, null)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * [fetchForecast] with failure backoff: after a failed attempt, calls for
     * the same place within [FAILURE_BACKOFF_MS] return null at once instead of
     * downloading again (reopening the weather tab offline must not retry in a
     * loop). Single-flight. Call from a background thread.
     */
    fun fetchForecast(context: Context, lat: Double, lon: Double): Forecast? = synchronized(forecastLock) {
        val p = prefs(context)
        val attemptKey = coordKey(lat, lon) + "_forecast_attempt"
        val okKey = coordKey(lat, lon) + "_forecast_ok"
        val now = System.currentTimeMillis()
        val attempt = p.getLong(attemptKey, 0L)
        // a failed attempt must not blank the tab: last good forecast wins
        if (attempt > p.getLong(okKey, 0L) && now - attempt in 0 until FAILURE_BACKOFF_MS)
            return cachedForecast(context, lat, lon)
        p.edit().putLong(attemptKey, now).apply()
        val forecast = try { fetchForecast(lat, lon) } catch (e: Exception) { null }
        if (forecast != null) {
            p.edit().putLong(okKey, System.currentTimeMillis()).apply()
            saveForecast(context, lat, lon, forecast)
            forecast
        } else cachedForecast(context, lat, lon)
    }

    private fun saveForecast(context: Context, lat: Double, lon: Double, f: Forecast) {
        val hours = f.hours.joinToString(",") { "${it.label}:${it.temp}:${it.code}" }
        val days = f.days.joinToString(",") { "${it.weekday}:${it.label}:${it.code}:${it.max}:${it.min}" }
        val extra = listOf(f.feels, f.humidity, f.windKmh).joinToString(":") { it?.toString() ?: "" } +
            ":" + (f.sunrise ?: "") + ":" + (f.sunset ?: "") + ":" + (f.uvMax?.toString() ?: "")
        prefs(context).edit()
            .putString(coordKey(lat, lon) + "_forecast", "$hours|$days|$extra")
            .putLong(coordKey(lat, lon) + "_forecast_time", System.currentTimeMillis())
            .apply()
    }

    /** Last good forecast for this place, however old, or null if never read. */
    internal fun cachedForecast(context: Context, lat: Double, lon: Double): Forecast? {
        val raw = prefs(context).getString(coordKey(lat, lon) + "_forecast", null) ?: return null
        return try {
            val parts = raw.split("|")
            val hours = parts[0].split(",").filter { it.isNotEmpty() }.map {
                val a = it.split(":"); HourPoint(a[0] + ":" + a[1], a[2].toInt(), a[3].toInt())
            }
            val days = parts[1].split(",").filter { it.isNotEmpty() }.map {
                val a = it.split(":"); DayPoint(a[0].toInt(), a[1], a[2].toInt(), a[3].toInt(), a[4].toInt())
            }
            val e = parts.getOrNull(2)?.split(":") ?: emptyList()
            Forecast(hours, days,
                e.getOrNull(0)?.toIntOrNull(), e.getOrNull(1)?.toIntOrNull(), e.getOrNull(2)?.toIntOrNull(),
                e.getOrNull(3)?.takeIf { it.isNotEmpty() }?.let { it + ":" + (e.getOrNull(4) ?: "") },
                e.getOrNull(5)?.takeIf { it.isNotEmpty() }?.let { it + ":" + (e.getOrNull(6) ?: "") },
                e.getOrNull(7)?.toDoubleOrNull())
        } catch (e: Exception) { null }
    }

    /** Rain or snow in the next three hours: (1 rain / 2 snow, hours from now), or null for none (or when it cannot be read). */
    fun fetchPrecip(lat: Double, lon: Double): Pair<Int, Int>? {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=" + coord(lat) +
            "&longitude=" + coord(lon) + "&hourly=weather_code&forecast_days=2&timezone=auto"
        val body = IpLookup.httpGet(url) ?: return null
        return try {
            val json = JSONObject(body)
            val offset = json.optLong("utc_offset_seconds", 0L) * 1000L
            val times = json.getJSONObject("hourly").getJSONArray("time")
            val codes = json.getJSONObject("hourly").getJSONArray("weather_code")
            val format = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            val nowLocal = System.currentTimeMillis() + offset
            for (i in 0 until times.length()) {
                val start = format.parse(times.getString(i))?.time ?: continue
                val code = codes.optInt(i, -1)
                // it is already raining or snowing now: nothing to warn about
                if (start <= nowLocal && nowLocal < start + 3600000L && (isRain(code) || isSnow(code))) return null
                val ahead = start - nowLocal
                if (ahead <= 0L || ahead > 3 * 3600000L) continue
                val hours = maxOf(1, Math.round(ahead / 3600000.0).toInt())
                if (isSnow(code)) return Pair(2, hours)
                if (isRain(code)) return Pair(1, hours)
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    /** Looks at the next hours (at most every 25 minutes) and raises the alert. Call from a background thread. */
    fun checkPrecip(context: Context) = synchronized(precipLock) {
        if (!Prefs.rainAlert(context)) return
        val lat = Prefs.cityLat(context) ?: return
        val lon = Prefs.cityLon(context) ?: return
        val p = prefs(context)
        val age = System.currentTimeMillis() - p.getLong("precip_time", 0L)
        if (age in 0..FRESH_MS) return
        // the attempt is recorded before the fetch, so a failure also waits
        // the full interval instead of retrying on every check
        p.edit().putLong("precip_time", System.currentTimeMillis()).apply()
        val found = fetchPrecip(lat, lon) ?: return
        // the city may have changed while fetching: do not alert for the old one
        val nowLat = Prefs.cityLat(context)
        val nowLon = Prefs.cityLon(context)
        if (nowLat == null || nowLon == null || !samePlace(lat, lon, nowLat, nowLon)) return
        Alerts.rain(context, found.first, found.second)
    }

    // ------------------------------------------------- ایستگاه واقعی (METAR)
    /** ایستگاه‌های هواشناسی فرودگاه‌های ایران: کد، عرض، طول. */
    private val stations = listOf(
        Triple("OIIP", 35.776, 50.827), Triple("OIII", 35.689, 51.313),
        Triple("OIIE", 35.416, 51.152), Triple("OIMM", 36.235, 59.641),
        Triple("OIFM", 32.751, 51.861), Triple("OISS", 29.539, 52.589),
        Triple("OITT", 38.133, 46.235), Triple("OIAW", 31.337, 48.762),
        Triple("OIKB", 30.273, 56.952), Triple("OIZH", 29.476, 60.906),
        Triple("OIKQ", 26.755, 56.902), Triple("OIBK", 26.526, 53.980),
        Triple("OIGG", 37.325, 49.605), Triple("OITL", 38.325, 48.424),
        Triple("OITR", 37.668, 45.068), Triple("OICC", 34.346, 47.158),
        Triple("OICS", 35.245, 47.009), Triple("OIYY", 31.905, 54.276),
        Triple("OIKP", 27.218, 56.378), Triple("OIBB", 28.945, 50.835),
        Triple("OING", 36.909, 54.401), Triple("OINZ", 36.635, 53.193),
        Triple("OIMB", 32.898, 59.266), Triple("OIMN", 37.493, 57.308),
        Triple("OIHR", 34.172, 49.849), Triple("OITZ", 36.774, 48.355),
        Triple("OICI", 33.586, 46.404), Triple("OICK", 33.435, 48.283),
        Triple("OISY", 30.704, 51.545), Triple("OIAA", 30.371, 48.228),
        Triple("OIAM", 30.556, 49.152), Triple("OIZC", 25.443, 60.382),
        Triple("OIKM", 29.084, 58.357), Triple("OISL", 27.674, 54.384),
        Triple("OITK", 38.433, 44.926), Triple("OIMJ", 36.426, 54.942),
        Triple("OIMS", 36.168, 57.595), Triple("OIFK", 33.895, 51.577),
        Triple("OIHH", 35.215, 48.653), Triple("OIFS", 32.297, 50.842),
    )

    private fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
            Math.sin(dLon / 2) * Math.sin(dLon / 2)
        return 6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
    }

    /** کد هوای ایستگاه (مثل ‎-RA‎ بارون خفیف) به کد نمایشی برنامه. */
    internal fun stationCode(wx: String, cover: String): Int {
        val w = wx.uppercase(Locale.US)
        return when {
            w.contains("TS") -> 95
            w.contains("SN") || w.contains("SG") || w.contains("PL") -> 73
            w.contains("RA") -> if (w.contains("+RA")) 65 else if (w.contains("-RA")) 61 else 63
            w.contains("DZ") -> 51
            w.contains("FG") || w.contains("BR") || w.contains("HZ") || w.contains("FU") -> 45
            else -> when (cover.uppercase(Locale.US)) {
                "CLR", "SKC", "CAVOK" -> 0
                "FEW" -> 1
                "SCT" -> 2
                else -> 3
            }
        }
    }

    /**
     * دما و وضعیت همین لحظه از نزدیک‌ترین ایستگاه (تا ۸۰ کیلومتر)، فقط وقتی
     * گزارشش تازه‌ست (کمتر از دو ساعت). وگرنه null و مدل پیش‌بینی می‌مونه.
     */
    private fun fetchStation(lat: Double, lon: Double): Pair<Double, Int>? {
        val nearest = stations.minByOrNull { distanceKm(lat, lon, it.second, it.third) } ?: return null
        if (distanceKm(lat, lon, nearest.second, nearest.third) > 80.0) return null
        val url = "https://aviationweather.gov/api/data/metar?ids=" + nearest.first + "&format=json"
        val body = IpLookup.httpGet(url) ?: return null
        return try {
            val array = org.json.JSONArray(body)
            if (array.length() == 0) return null
            val item = array.getJSONObject(0)
            val obs = item.optLong("obsTime", 0L) * 1000L
            val age = System.currentTimeMillis() - obs
            if (obs == 0L || age < -30 * 60 * 1000L || age > 2 * 60 * 60 * 1000L) return null
            val temp = item.optDouble("temp", Double.NaN)
            if (temp.isNaN() || temp < -90.0 || temp > 65.0) return null
            Pair(temp, stationCode(item.optString("wxString"), item.optString("cover")))
        } catch (e: Exception) {
            null
        }
    }

    // ------------------------------------------- آلودگی هوای واقعی (سامانه ملی)
    /**
     * شاخص آلودگی از نزدیک‌ترین ایستگاه سامانه ملی پایش آلودگی هوا
     * (aqms.doe.ir). از خارج ایران جواب نمی‌ده (VPN روشن = قطع)، و طبق
     * خواسته کاربر در اون حالت عدد مدل نشون داده نمی‌شه: -1 یعنی «—».
     */
    // آخرین مرحله خطای آلودگی، برای تشخیص روی گوشی (بدون عدد ساختگی)
    @Volatile var aqiDiag: String = ""

    internal fun fetchAqi(lat: Double, lon: Double): Int {
        // دقیقاً مثل کتابخانه aqms-iran: اول کوکی نشست از LoadAQIMap? ،
        // بعد GET دو بخش کشور. سرور کند است؛ تایم‌اوت ۵ ثانیه‌ای قبلی
        // روی اینترنت ایران قبل از جواب قطع می‌شد.
        val cookie = aqmsCookie()
        var best: Pair<Double, Int>? = null
        var sawBody = false
        var staleStamp = false
        for (id in intArrayOf(1, 2)) {
            // minute cache-buster: an intermediary must not serve this
            // morning's answer all day
            val bust = System.currentTimeMillis() / 60_000L
            val body = aqmsGet("https://aqms.doe.ir/Home/LoadAQIMap?id=$id&_=$bust", cookie) ?: continue
            sawBody = true
            if (aqmsStampStale(body)) { staleStamp = true; continue }
            val found = parseAqms(body, lat, lon) ?: continue
            if (best == null || found.first < best.first) best = found
        }
        if (best == null) {
            // مسیر دوم کتابخانه: POST منطقه‌ها با تاریخ شمسی همین ساعت
            val body = aqmsRegionPost(cookie)
            if (body != null) {
                sawBody = true
                if (aqmsStampStale(body)) staleStamp = true else best = parseAqms(body, lat, lon)
            }
        }
        aqiDiag = when {
            best == null && staleStamp -> "داده سامانه به‌روز نیست"
            best == null && !sawBody -> "سامانه ملی جواب نداد"
            best == null -> "پاسخ سامانه خوانده نشد"
            best.first > 60.0 -> "ایستگاه نزدیک نیست (${best.first.toInt()} کیلومتر)"
            else -> ""
        }
        return if (best != null && best.first <= 60.0) best.second else -1
    }

    private fun aqmsHeaders(conn: java.net.HttpURLConnection, cookie: String) {
        conn.connectTimeout = 15000; conn.readTimeout = 20000; conn.useCaches = false
        conn.setRequestProperty("User-Agent",
            "Mozilla/5.0 (X11; Linux x86_64; rv:147.0) Gecko/20100101 Firefox/147.0")
        conn.setRequestProperty("Accept", "application/json, text/javascript, */*; q=0.01")
        conn.setRequestProperty("Accept-Language", "fa-IR,fa;q=0.9,en;q=0.8")
        conn.setRequestProperty("Referer", "https://aqms.doe.ir/")
        val all = if (cookie.isEmpty()) "AspxAutoDetectCookieSupport=1"
            else "$cookie; AspxAutoDetectCookieSupport=1"
        conn.setRequestProperty("Cookie", all)
    }

    private fun aqmsCookie(): String {
        var conn: java.net.HttpURLConnection? = null
        return try {
            conn = (java.net.URL("https://aqms.doe.ir/Home/LoadAQIMap?")
                .openConnection() as java.net.HttpURLConnection).apply { aqmsHeaders(this, "") }
            conn.responseCode
            // نام هدر ممکن است با حروف کوچک برگردد
            val cookies = conn.headerFields.entries
                .firstOrNull { it.key?.equals("Set-Cookie", true) == true }?.value ?: return ""
            cookies.joinToString("; ") { it.substringBefore(';') }
        } catch (e: Exception) {
            ""
        } finally {
            conn?.disconnect()
        }
    }

    private fun aqmsRead(conn: java.net.HttpURLConnection): String? {
        if (conn.responseCode != 200) return null
        return conn.inputStream.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (out.size() <= 4_000_000) {
                val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n)
            }
            out.toString("UTF-8")
        }
    }

    private fun aqmsGet(url: String, cookie: String): String? {
        var conn: java.net.HttpURLConnection? = null
        return try {
            conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection)
                .apply { aqmsHeaders(this, cookie) }
            aqmsRead(conn)
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** POST /Home/GetAQIDataByRegion/ مثل کتابخانه: Date شمسی + type=2 */
    private fun aqmsRegionPost(cookie: String): String? {
        var conn: java.net.HttpURLConnection? = null
        return try {
            val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Tehran"))
            val date = PersianDate.fromGregorian(
                cal.get(java.util.Calendar.YEAR),
                cal.get(java.util.Calendar.MONTH) + 1,
                cal.get(java.util.Calendar.DAY_OF_MONTH),
            )
            val payload = "Date=" + String.format(
                Locale.US, "%04d/%02d/%02d+%02d:00",
                date.first, date.second, date.third, cal.get(java.util.Calendar.HOUR_OF_DAY),
            ) + "&type=2"
            conn = (java.net.URL("https://aqms.doe.ir/Home/GetAQIDataByRegion/")
                .openConnection() as java.net.HttpURLConnection).apply {
                aqmsHeaders(this, cookie)
                requestMethod = "POST"; doOutput = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                setRequestProperty("X-Requested-With", "XMLHttpRequest")
                setRequestProperty("Origin", "https://aqms.doe.ir")
            }
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            aqmsRead(conn)
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** عدد از مقدار JSON: عددی یا رشته‌ای، با رقم فارسی/عربی هم. */
    private fun aqmsNum(item: JSONObject, key: String): Double {
        val t = item.optString(key).trim()
            .map { c -> when (c) { in '\u06F0'..'\u06F9' -> '0' + (c - '\u06F0'); in '\u0660'..'\u0669' -> '0' + (c - '\u0660'); else -> c } }
            .joinToString("")
        return t.toDoubleOrNull() ?: Double.NaN
    }

    /**
     * زمان داده در پاسخ سامانه (فیلد T و مانند آن)، به میلی‌ثانیه، یا null
     * وقتی خوانده نمی‌شود. تاریخ شمسی و میلادی هر دو پذیرفته می‌شوند؛
     * فقط وقتی زمان با اطمینان خوانده شود مبنای رد داده قدیمی است.
     */
    internal fun parseAqmsStamp(body: String): Long? {
        return try {
            val root = JSONObject(body.trim().trimStart('\uFEFF'))
            var raw = ""
            for (key in arrayOf("T", "Time", "Date", "DateTime", "UpdateTime", "LastUpdate")) {
                val v = root.optString(key).trim()
                if (v.isNotEmpty()) { raw = v; break }
            }
            if (raw.isEmpty()) return null
            val latin = raw.map { c -> when (c) {
                in '\u06F0'..'\u06F9' -> '0' + (c - '\u06F0')
                in '\u0660'..'\u0669' -> '0' + (c - '\u0660')
                else -> c
            } }.joinToString("")
            val nums = Regex("\\d+").findAll(latin).map { it.value.toLong() }.toList()
            if (nums.size == 1 && nums[0] > 1_000_000_000L)
                return if (nums[0] > 100_000_000_000L) nums[0] else nums[0] * 1000L
            if (nums.size < 5) return null   // date alone is too coarse to judge
            val (y, mo, d, h, mi) = nums.take(5).map { it.toInt() }
            if (mo !in 1..12 || d !in 1..31 || h !in 0..23 || mi !in 0..59) return null
            val cal = if (y in 1300..1500) PersianDate.toGregorian(y, mo, d)
                else if (y in 2000..2100) java.util.Calendar.getInstance().apply {
                    clear(); set(y, mo - 1, d, 12, 0, 0)
                } else return null
            cal.timeZone = java.util.TimeZone.getTimeZone("Asia/Tehran")
            cal.set(java.util.Calendar.HOUR_OF_DAY, h)
            cal.set(java.util.Calendar.MINUTE, mi)
            cal.set(java.util.Calendar.SECOND, 0)
            cal.set(java.util.Calendar.MILLISECOND, 0)
            cal.timeInMillis
        } catch (e: Exception) {
            null
        }
    }

    /** True when the response confidently carries data older than [AQI_MAX_AGE_MS]. */
    internal fun aqmsStampStale(body: String, now: Long = System.currentTimeMillis()): Boolean {
        val stamp = parseAqmsStamp(body) ?: return false
        return now - stamp > AQI_MAX_AGE_MS || stamp - now > 60 * 60 * 1000L
    }

    /**
     * نزدیک‌ترین ایستگاه به شهر از پاسخ سامانه: (فاصله کیلومتر، شاخص).
     * نام فیلدها مستند نیست، پس دفاعی خوانده می‌شه: مختصات از فیلدهای
     * lat/lng/X/Y یا هر عدد اعشاری در محدوده ایران، شاخص از فیلد AQI/Index.
     */
    internal fun parseAqms(body: String, lat: Double, lon: Double): Pair<Double, Int>? {
        return try {
            val trimmed = body.trim().trimStart('﻿')
            val data: org.json.JSONArray = if (trimmed.startsWith("[")) {
                org.json.JSONArray(trimmed)
            } else {
                val root = JSONObject(trimmed)
                root.optJSONArray("D") ?: root.optJSONArray("Data")
                    ?: root.optJSONArray("data") ?: return null
            }
            var best: Pair<Double, Int>? = null
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                var sLat = Double.NaN
                var sLon = Double.NaN
                var aqi = -1
                val keys = item.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val lower = key.lowercase(Locale.US)
                    // مختصات گاهی یک رشته «lat,lng» است
                    val raw = item.optString(key)
                    if ((lower.contains("lat") || lower.contains("lng") || lower.contains("lon") ||
                            lower.contains("coord") || lower.contains("loc")) && raw.contains(',')) {
                        val parts = raw.split(',').mapNotNull { it.trim().toDoubleOrNull() }
                        for (v in parts) {
                            if (sLat.isNaN() && v in 24.0..40.0) sLat = v
                            else if (sLon.isNaN() && v in 44.0..64.0) sLon = v
                        }
                        continue
                    }
                    val value = aqmsNum(item, key)
                    if (value.isNaN()) continue
                    when {
                        lower.contains("lat") || key == "Y" -> sLat = value
                        lower.contains("lng") || lower.contains("lon") || key == "X" -> sLon = value
                        lower.contains("aqi") || lower == "index" || lower == "psi" ||
                            key == "A" || key == "I" || key == "V" ->
                            if (value in 1.0..500.0) aqi = Math.round(value).toInt()
                    }
                }
                if (sLat.isNaN() || sLon.isNaN()) {
                    val k2 = item.keys()
                    while (k2.hasNext()) {
                        val v = aqmsNum(item, k2.next())
                        if (v.isNaN() || v == Math.floor(v)) continue
                        if (sLat.isNaN() && v in 24.0..40.0) sLat = v
                        else if (sLon.isNaN() && v in 44.0..64.0) sLon = v
                    }
                }
                if (sLat.isNaN() || sLon.isNaN() || aqi < 0) continue
                val dist = distanceKm(lat, lon, sLat, sLon)
                if (best == null || dist < best.first) best = Pair(dist, aqi)
            }
            best
        } catch (e: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------ cache
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("weather", Context.MODE_PRIVATE)

    /**
     * The saved weather of the chosen city. The cache carries its coordinates:
     * if they no longer match the chosen city (the city changed while a fetch
     * was in flight), the old city's weather is not shown for the new one.
     */
    fun cached(context: Context): WeatherInfo? {
        val p = prefs(context)
        if (!p.contains("temp")) return null
        val savedLat = p.getString("lat", null)?.toDoubleOrNull()
        val savedLon = p.getString("lon", null)?.toDoubleOrNull()
        val cityLat = Prefs.cityLat(context)
        val cityLon = Prefs.cityLon(context)
        if (savedLat != null && savedLon != null && cityLat != null && cityLon != null &&
            !samePlace(savedLat, savedLon, cityLat, cityLon)
        ) return null
        val temp = p.getFloat("temp", 0f).toDouble()
        val aqi = if (p.getInt("aqi_src", 0) == 2) p.getInt("aqi", -1) else -1
        return WeatherInfo(
            temp, p.getInt("code", 0),
            p.getFloat("max", Float.NaN).toDouble(), p.getFloat("min", Float.NaN).toDouble(),
            // a value read hours ago (or by an old version, with no read
            // time saved) is unknown now, not current reality
            if (aqiFresh(aqi, p.getLong("aqi_time", 0L), System.currentTimeMillis())) aqi else -1,
        )
    }

    /** When the saved weather was read (0 = never), for the "10 minutes ago" line. */
    fun cachedAt(context: Context): Long = prefs(context).getLong("time", 0L)

    /** When the saved weather was read (epoch ms, 0 = never), for a staleness indicator. */
    fun weatherUpdatedAt(context: Context): Long = cachedAt(context)

    private fun coordKey(lat: Double, lon: Double) =
        "w_" + String.format(Locale.US, "%.2f_%.2f", lat, lon)

    /** Weather saved for one place (a widget with its own city), or null. */
    fun cachedFor(context: Context, lat: Double, lon: Double): WeatherInfo? {
        val raw = prefs(context).getString(coordKey(lat, lon), null) ?: return null
        val p = raw.split(";")
        if (p.size < 5) return null
        return try {
            val aqi = if (p.size >= 6 && p[5] == "2") p[4].toInt() else -1
            val aqiAt = prefs(context).getLong(coordKey(lat, lon) + "_aqi_time", 0L)
            WeatherInfo(p[0].toDouble(), p[1].toInt(), p[2].toDouble(), p[3].toDouble(),
                if (aqiFresh(aqi, aqiAt, System.currentTimeMillis())) aqi else -1)
        } catch (e: Exception) { null }
    }

    fun cachedForAt(context: Context, lat: Double, lon: Double): Long =
        prefs(context).getLong(coordKey(lat, lon) + "_time", 0L)

    /** True when the last attempt for [attemptKey] failed and the backoff has not run out yet. */
    private fun backingOff(p: android.content.SharedPreferences, attemptKey: String, okAt: Long): Boolean {
        val attempt = p.getLong(attemptKey, 0L)
        return attempt > okAt && System.currentTimeMillis() - attempt in 0 until FAILURE_BACKOFF_MS
    }

    /** Why the AQI is «—», persisted so the app can say it after a restart too. */
    fun aqiDiag(context: Context): String =
        aqiDiag.ifEmpty { prefs(context).getString("aqi_diag", "") ?: "" }

    /**
     * Saves an AQI reading on its own, without touching the temperature:
     * the national system and Open-Meteo fail independently, and one being
     * down (Open-Meteo hit its daily limit on 9 Dey) must not freeze the
     * other one's value on screen all day.
     */
    private fun storeAqiOnly(context: Context, lat: Double, lon: Double, aqi: Int) {
        val p = prefs(context)
        val now = System.currentTimeMillis()
        val editor = p.edit().putString("aqi_diag", aqiDiag)
            .putLong(coordKey(lat, lon) + "_aqi_time", if (aqi >= 0) now else 0L)
        // per-place cache: replace only the AQI fields of the saved weather
        val raw = p.getString(coordKey(lat, lon), null)
        if (raw != null) {
            val parts = raw.split(";").toMutableList()
            if (parts.size >= 5) {
                while (parts.size < 6) parts.add("")
                parts[4] = aqi.toString(); parts[5] = "2"
                editor.putString(coordKey(lat, lon), parts.joinToString(";"))
            }
        }
        // main cache only when it is this place's weather
        val savedLat = p.getString("lat", null)?.toDoubleOrNull()
        val savedLon = p.getString("lon", null)?.toDoubleOrNull()
        if (p.contains("temp") && savedLat != null && savedLon != null && samePlace(savedLat, savedLon, lat, lon)) {
            editor.putInt("aqi", aqi).putInt("aqi_src", 2)
                .putLong("aqi_time", if (aqi >= 0) now else 0L)
        }
        editor.apply()
    }

    /**
     * Writes [info] to the per-place cache, unless a newer reading landed while
     * this fetch was in flight (compare-and-write on the fetch start time).
     */
    private fun writeFor(context: Context, lat: Double, lon: Double, info: WeatherInfo, fetchStartedAt: Long) {
        val p = prefs(context)
        if (cachedForAt(context, lat, lon) > fetchStartedAt) return
        val now = System.currentTimeMillis()
        p.edit()
            .putString(coordKey(lat, lon), "${info.temp};${info.code};${info.max};${info.min};${info.aqi};2")
            .putLong(coordKey(lat, lon) + "_time", now)
            .putLong(coordKey(lat, lon) + "_aqi_time", if (info.aqi >= 0) now else 0L)
            .putString("aqi_diag", aqiDiag)
            .apply()
    }

    /** Reads the weather for one place if the saved copy is old. Background thread only. */
    fun refreshForIfStale(context: Context, lat: Double, lon: Double, maxAgeMs: Long = FRESH_MS) = synchronized(lock) {
        val p = prefs(context)
        val now = System.currentTimeMillis()
        val age = now - cachedForAt(context, lat, lon)
        val aqiAttemptAge = now - p.getLong(coordKey(lat, lon) + "_aqi_attempt", 0L)
        if (cachedFor(context, lat, lon) != null && age in 0..maxAgeMs && aqiAttemptAge in 0..maxAgeMs) return
        if (backingOff(p, coordKey(lat, lon) + "_attempt", cachedForAt(context, lat, lon))) return
        val startedAt = System.currentTimeMillis()
        p.edit().putLong(coordKey(lat, lon) + "_attempt", startedAt)
            .putLong(coordKey(lat, lon) + "_aqi_attempt", startedAt).apply()
        val info = fetch(lat, lon)
        if (info == null) {
            // weather source down: the AQI still gets its own fresh reading
            storeAqiOnly(context, lat, lon, try { fetchAqi(lat, lon) } catch (e: Exception) { -1 })
            return
        }
        writeFor(context, lat, lon, info, startedAt)
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }

    /** Looks the weather up again if the saved one is older than [maxAgeMs]. Call from a background thread. */
    fun refreshIfStale(context: Context, maxAgeMs: Long = FRESH_MS) = synchronized(lock) {
        if (!Prefs.showWeather(context)) return
        val lat = Prefs.cityLat(context) ?: return
        val lon = Prefs.cityLon(context) ?: return
        val p = prefs(context)
        val age = System.currentTimeMillis() - p.getLong("time", 0L)
        // fresh temperature alone is not enough: an AQI not attempted for
        // longer than the same window (or saved by an old version with no
        // attempt/read time) forces a new reading instead of sitting stale
        val aqiAttemptAge = System.currentTimeMillis() - p.getLong("aqi_attempt", 0L)
        if (cached(context) != null && age in 0..maxAgeMs && aqiAttemptAge in 0..maxAgeMs) return
        // the backoff belongs to the place that failed: a newly chosen city
        // is fetched at once instead of waiting out the old city's backoff
        val attemptLat = p.getString("attempt_lat", null)?.toDoubleOrNull()
        val attemptLon = p.getString("attempt_lon", null)?.toDoubleOrNull()
        val sameAttemptPlace = attemptLat != null && attemptLon != null && samePlace(lat, lon, attemptLat, attemptLon)
        if (sameAttemptPlace && backingOff(p, "attempt", p.getLong("time", 0L))) return
        val startedAt = System.currentTimeMillis()
        p.edit().putLong("attempt", startedAt).putLong("aqi_attempt", startedAt)
            .putString("attempt_lat", coord(lat)).putString("attempt_lon", coord(lon)).apply()
        val info = fetch(lat, lon)
        if (info == null) {
            // Open-Meteo down must not freeze the AQI (and the reverse is
            // already true: an AQI failure never blanks the temperature)
            storeAqiOnly(context, lat, lon, try { fetchAqi(lat, lon) } catch (e: Exception) { -1 })
            return
        }
        // the per-place cache is keyed by coordinates, so it is safe either way
        writeFor(context, lat, lon, info, startedAt)
        // the main cache is the chosen city's weather: write it only if the
        // city is still the one this fetch was for, and no newer reading
        // landed meanwhile (a slow answer for the old city must not overwrite)
        val nowLat = Prefs.cityLat(context)
        val nowLon = Prefs.cityLon(context)
        if (nowLat == null || nowLon == null || !samePlace(lat, lon, nowLat, nowLon)) return
        if (p.getLong("time", 0L) > startedAt) return
        p.edit()
            .putFloat("temp", info.temp.toFloat())
            .putInt("code", info.code)
            .putFloat("max", info.max.toFloat())
            .putFloat("min", info.min.toFloat())
            .putInt("aqi", info.aqi)
            .putInt("aqi_src", 2)
            .putLong("aqi_time", if (info.aqi >= 0) System.currentTimeMillis() else 0L)
            .putString("aqi_diag", aqiDiag)
            .putString("lat", coord(lat))
            .putString("lon", coord(lon))
            .putLong("time", System.currentTimeMillis())
            .apply()
    }

    // ---------------------------------------------------------------- display
    /** Transparent vector icon for a weather code; emoji cloud renders as a light square on Samsung dark mode. */
    fun iconRes(code: Int, night: Boolean = false): Int = when {
        night && code == 0 -> R.drawable.wx_moon
        code == 0 -> R.drawable.wx_sun
        code == 1 || code == 2 -> R.drawable.wx_partly
        code == 45 || code == 48 -> R.drawable.wx_fog
        code in intArrayOf(51,53,55,56,57,61,63,65,66,67,80,81,82) -> R.drawable.wx_rain
        code in intArrayOf(71,73,75,77,85,86) -> R.drawable.wx_snow
        code in intArrayOf(95,96,99) -> R.drawable.wx_thunder
        else -> R.drawable.wx_cloud
    }

    /** The words for a weather code, for the weather tab. */
    fun conditionRes(code: Int): Int = when (code) {
        0 -> R.string.cond_clear
        1, 2 -> R.string.cond_partly
        45, 48 -> R.string.cond_fog
        51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82 -> R.string.cond_rain
        71, 73, 75, 77, 85, 86 -> R.string.cond_snow
        95, 96, 99 -> R.string.cond_thunder
        else -> R.string.cond_cloudy
    }

    /** Temperature only: the weather icon is the transparent vector beside it
     *  (notification layouts), never the emoji, which Samsung dark mode draws
     *  as a light square. */
    fun format(info: WeatherInfo): String = Math.round(info.temp).toString() + "°C"

    /** "▲12° ▼3°": today's highest and lowest; empty when they are not known. */
    fun range(info: WeatherInfo): String = listOf(high(info), low(info)).filter { it.isNotEmpty() }.joinToString(" ")

    fun high(info: WeatherInfo): String = if (info.max.isNaN()) "" else "\u25B2" + Math.round(info.max) + "\u00B0"

    fun low(info: WeatherInfo): String = if (info.min.isNaN()) "" else "\u25BC" + Math.round(info.min) + "\u00B0"

    /** 0 good, 1 moderate, 2 unhealthy for sensitive people, 3 unhealthy, 4 very unhealthy or worse. */
    fun aqiLevel(aqi: Int): Int = when {
        aqi <= 50 -> 0
        aqi <= 100 -> 1
        aqi <= 150 -> 2
        aqi <= 200 -> 3
        aqi <= 300 -> 4
        else -> 5
    }
}
