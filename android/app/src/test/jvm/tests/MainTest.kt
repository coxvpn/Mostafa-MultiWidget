package app.myipwidget

import android.content.Context
import android.content.FakeSharedPreferences
import java.util.Calendar
import java.util.TimeZone

// Plain-JVM tests: no JUnit in this project, so a tiny check() harness and a
// main() that exits non-zero on the first failure summary. See TESTS.md.
private var checks = 0
private var failures = 0

private fun check(name: String, condition: Boolean) {
    checks++
    if (!condition) {
        failures++
        println("FAIL: $name")
    }
}

private fun <T> checkEq(name: String, expected: T, actual: T) {
    checks++
    if (expected != actual) {
        failures++
        println("FAIL: $name — expected <$expected> but was <$actual>")
    }
}

private fun resetState() {
    FakeSharedPreferences.resetAll()
    Prefs.rateShown = true; Prefs.goldShown = true; Prefs.weatherShown = true
    Prefs.lat = 35.6892; Prefs.lon = 51.3890; Prefs.name = "تهران"
    NetWatch.online = true
    PersianDate.hijriShift = -1
}

private fun cal(year: Int, month: Int, day: Int, hour: Int = 12): Calendar =
    Calendar.getInstance().apply {
        clear(); set(year, month - 1, day, hour, 0, 0)
    }

private fun testPersianDate() {
    checkEq("Nowruz 1405", Triple(1405, 1, 1), PersianDate.fromGregorian(2026, 3, 21))
    checkEq("Nowruz 1403", Triple(1403, 1, 1), PersianDate.fromGregorian(2024, 3, 20))
    checkEq("Nowruz 1402", Triple(1402, 1, 1), PersianDate.fromGregorian(2023, 3, 21))
    checkEq("2 Dey 1405", Triple(1405, 10, 2), PersianDate.fromGregorian(2026, 12, 23))
    checkEq("last day of leap Esfand 1403", Triple(1403, 12, 30), PersianDate.fromGregorian(2025, 3, 20))
    check("1403 is leap", PersianDate.isLeapYear(1403))
    check("1399 is leap", PersianDate.isLeapYear(1399))
    check("1408 is leap", PersianDate.isLeapYear(1408))
    check("1404 is not leap", !PersianDate.isLeapYear(1404))
    check("1405 is not leap", !PersianDate.isLeapYear(1405))
    checkEq("Esfand 1403 has 30 days", 30, PersianDate.daysInMonth(1403, 12))
    checkEq("Esfand 1404 has 29 days", 29, PersianDate.daysInMonth(1404, 12))
    checkEq("Farvardin has 31 days", 31, PersianDate.daysInMonth(1405, 1))
    checkEq("Mehr has 30 days", 30, PersianDate.daysInMonth(1405, 7))

    // round trip Gregorian <-> Jalali over a span of years, incl. month ends
    var roundTrips = 0
    for (jy in 1390..1420) {
        for (jm in 1..12) {
            for (jd in listOf(1, 15, PersianDate.daysInMonth(jy, jm))) {
                val g = PersianDate.toGregorian(jy, jm, jd)
                val back = PersianDate.fromGregorian(
                    g.get(Calendar.YEAR), g.get(Calendar.MONTH) + 1, g.get(Calendar.DAY_OF_MONTH),
                )
                if (back == Triple(jy, jm, jd)) roundTrips++
                else check("round trip $jy/$jm/$jd", false)
            }
        }
    }
    checkEq("all round trips", 31 * 12 * 3, roundTrips)

    // Hijri shift: -1 shows the previous day's Umm al-Qura date
    val day = cal(2026, 12, 23)
    PersianDate.hijriShift = 0
    val unshifted = PersianDate.hijri(day)
    val previousDay = cal(2026, 12, 22)
    val previous = PersianDate.hijri(previousDay)
    PersianDate.hijriShift = -1
    checkEq("hijriShift -1 = previous day", previous, PersianDate.hijri(day))
    check("hijri date exists", unshifted != null)
    checkEq("month name guard", "", PersianDate.monthName(13))
}

private fun testOccasions() {
    checkEq("Nowruz occasion", "نوروز", Occasions.today(cal(2026, 3, 21))?.text)
    check("Nowruz is a holiday", Occasions.today(cal(2026, 3, 21))?.holiday == true)
    checkEq("Yalda", "شب یلدا", Occasions.today(cal(2026, 12, 21))?.text)
    check("Yalda is not a day off", Occasions.today(cal(2026, 12, 21))?.holiday == false)
    checkEq("22 Bahman", "پیروزی انقلاب", Occasions.today(cal(2027, 2, 11))?.text)
    checkEq("13 Farvardin", "سیزده‌بدر", Occasions.today(cal(2026, 4, 2))?.text)
}

private fun testPrayerAndQibla() {
    // Tehran, 23 Dec 2026: fajr ~05:4x, dhuhr ~12:0x, maghrib ~17:2x
    val midnight = cal(2026, 12, 23, 0).timeInMillis
    fun nextAfter(lat: Double, lon: Double, after: Long): Long =
        Prayer.nextAt(lat, lon, after)?.time ?: -1L
    val fajr = nextAfter(35.6892, 51.3890, midnight)
    val dhuhr = nextAfter(35.6892, 51.3890, fajr + 60_000)
    val maghrib = nextAfter(35.6892, 51.3890, dhuhr + 60_000)
    fun hourOf(ms: Long): Double {
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        return c.get(Calendar.HOUR_OF_DAY) + c.get(Calendar.MINUTE) / 60.0
    }
    check("Tehran fajr in the early morning (${hourOf(fajr)})", hourOf(fajr) in 5.0..6.5)
    check("Tehran dhuhr around noon (${hourOf(dhuhr)})", hourOf(dhuhr) in 11.75..12.5)
    check("Tehran maghrib in the evening (${hourOf(maghrib)})", hourOf(maghrib) in 17.0..18.0)
    check("prayer order", fajr < dhuhr && dhuhr < maghrib)
    // Mashhad is far east of Tehran: its maghrib is clearly earlier
    val mashhadMaghrib = run {
        val f = nextAfter(36.2605, 59.6168, midnight)
        val d = nextAfter(36.2605, 59.6168, f + 60_000)
        nextAfter(36.2605, 59.6168, d + 60_000)
    }
    check("Mashhad maghrib earlier than Tehran", maghrib - mashhadMaghrib > 15 * 60_000L)
    // Karaj is next to Tehran: dhuhr within a few minutes
    val karajFajr = nextAfter(35.8327, 50.9916, midnight)
    val karajDhuhr = nextAfter(35.8327, 50.9916, karajFajr + 60_000)
    check("Karaj dhuhr close to Tehran", Math.abs(karajDhuhr - dhuhr) < 10 * 60_000L)

    check("qibla Tehran ~218 (${Qibla.bearing(35.6892, 51.3890)})", Qibla.bearing(35.6892, 51.3890) in 215.0..221.0)
    check("qibla Karaj ~218 (${Qibla.bearing(35.8327, 50.9916)})", Qibla.bearing(35.8327, 50.9916) in 215.0..221.0)
    check("qibla Mashhad ~232 (${Qibla.bearing(36.2605, 59.6168)})", Qibla.bearing(36.2605, 59.6168) in 228.0..236.0)
    check("qibla London ~119 (${Qibla.bearing(51.5074, -0.1278)})", Qibla.bearing(51.5074, -0.1278) in 116.0..122.0)
    check("qibla New York ~58 (${Qibla.bearing(40.7128, -74.0060)})", Qibla.bearing(40.7128, -74.0060) in 54.0..62.0)
}

private fun testNearCity() {
    checkEq("Karaj by coordinates", "کرج", NearCity.name(35.8327, 50.9916))
    checkEq("nearest Karaj", "کرج", NearCity.nearest(35.84, 51.0))
    checkEq("nothing near 0,0", null, NearCity.nearest(0.0, 0.0))
    checkEq("province of Karaj", "البرز", NearCity.province("کرج", null, null))
}

// A price post in the channel's real format (Persian digits, thousand separators).
private val FULL_POST = """
    💍تابان گوهر نفیس💍
    آخرین بروزرسانی: ۱۶:۳۰ 🕰
    ۲ دی ۱۴۰۵ 🗓
    ⚜️ گرم 18 تهران: ۲۴,۹۱۶,۰۰۰ تومان
    ⚜️ خرید متفرقه: ۲۴,۴۱۷,۰۰۰ تومان
    ⚜️ انس طلا: ۳,۶۰۰ دلار
    ⚜️ یک گرم طلای ۲۴ عیار: ۳۳,۲۲۱,۳۰۰ تومان
    ⚜️ یک گرم طلای ۲۰ عیار: ۲۷,۷۶۳,۰۰۰ تومان
    ⚜️ یک گرم طلای ۲۱ عیار: ۲۹,۰۶۸,۰۰۰ تومان
    ⚜️ مظنه تهران: ۱۰۷,۹۳۰ تومان
    💍 انس نقره: ۴۱.۲۵ دلار
    🇺🇸 دلار: ۲۸۷,۶۰۰ تومان
    🇪🇺 یورو: ۳۰۷,۰۵۰ تومان
    🇦🇪 درهم: ۷۸,۳۰۰ تومان
    🟡 ربع سکه: ۷۲,۷۰۰ تومان
    🟡 نیم سکه: ۱۳۰,۵۰۰ تومان
    🟡 سکه طرح جدید: ۲۵۱,۳۰۰ تومان
    🟡 سکه طرح قدیم: ۲۴۵,۲۰۰ تومان
    🟡 سکه یک گرمی: ۳۶,۰۰۰ تومان
""".trimIndent()

private fun lineOf(prices: Prices, label: String): PriceLine? =
    prices.groups.flatMap { it.lines }.firstOrNull { it.label == label }

private fun testRateParsers() {
    val prices = Rate.prices("<html><body>$FULL_POST</body></html>")
    checkEq("price table complete", 16, prices.lineCount())
    checkEq("updated time", "16:30", prices.updated)
    checkEq("dollar line", "287,600", lineOf(prices, "دلار")?.value)
    checkEq("euro line", "307,050", lineOf(prices, "یورو")?.value)
    checkEq("gold gram line", "24,916,000", lineOf(prices, "گرم 18 تهران")?.value)
    checkEq("coin scaled from thousand Toman", "251,300,000", lineOf(prices, "سکه طرح جدید")?.value)
    checkEq("mazneh scaled from thousand Toman", "107,930,000", lineOf(prices, "مظنه تهران")?.value)
    checkEq("silver ounce decimal kept", "41.25", lineOf(prices, "انس نقره")?.value)
    checkEq("gold ounce", "3,600", lineOf(prices, "انس طلا")?.value)

    // newest post is partial: missing lines must NOT be filled from the older post
    val partial = """
        آخرین بروزرسانی: ۱۷:۳۰ 🕰
        ⚜️ گرم 18 تهران: ۲۴,۹۵۰,۰۰۰ تومان
        🇺🇸 دلار: ۲۸۸,۰۰۰ تومان
    """.trimIndent()
    val mixed = Rate.prices("$FULL_POST\n$partial")
    checkEq("partial newest post: dollar is the new one", "288,000", lineOf(mixed, "دلار")?.value)
    checkEq("partial newest post: gold is the new one", "24,950,000", lineOf(mixed, "گرم 18 تهران")?.value)
    checkEq("partial newest post: no old euro", null, lineOf(mixed, "یورو"))
    checkEq("partial newest post: no old coin", null, lineOf(mixed, "سکه طرح جدید"))
    checkEq("partial newest post: time is the new one", "17:30", mixed.updated)

    // a Rial line is converted to Toman
    val rial = Rate.prices("آخرین بروزرسانی: ۱۰:۰۰\nدلار: ۲,۸۷۶,۰۰۰ ریال")
    checkEq("rial line converted", "287,600", lineOf(rial, "دلار")?.value)
    checkEq("rial line unit relabelled", "تومان", lineOf(rial, "دلار")?.unit)

    // dot as thousand separator, and malformed separators rejected
    checkEq("dot thousand separator", "287600", Rate.parse("دلار: 287.600 تومان"))
    checkEq("comma thousand separator", "287600", Rate.parse("دلار: 287,600 تومان"))
    checkEq("plain digits", "287600", Rate.parse("دلار: 287600 تومان"))
    checkEq("malformed separators rejected", null, Rate.parse("دلار: 28,76,00 تومان"))
    checkEq("grouped number malformed", null, Rate.parseGroupedNumber("26,83,00"))
    checkEq("grouped number ok", "268300", Rate.parseGroupedNumber("268,300"))
    checkEq("decimal kept when allowed", "41.32", Rate.parseGroupedNumber("41.32", allowDecimal = true))
    checkEq("absurd dollar rejected by range", null, Rate.parse("دلار: ۲۸ تومان"))
    checkEq("history oldest first", listOf("287600", "288000"),
        Rate.history("دلار: ۲۸۷,۶۰۰ تومان دلار: ۲۸۸,۰۰۰ تومان"))

    // TGJU: Rial feed divided by 10; a Toman feed is not divided again
    val tgjuRial = """{"current":{"price_dollar_rl":{"p":"2,876,000"},"geram18":{"p":"249,160,000"}}}"""
    checkEq("tgju rial", Pair("287600", "24916000"), Rate.parseTgju(tgjuRial))
    val tgjuToman = """{"current":{"price_dollar_rl":{"p":"287,600"},"geram18":{"p":"24,916,000"}}}"""
    checkEq("tgju toman not divided", Pair("287600", "24916000"), Rate.parseTgju(tgjuToman))
    checkEq("tgju garbage", Pair(null, null), Rate.parseTgju("not json"))

    // jump guard
    val now = System.currentTimeMillis()
    check("small move ok", Rate.plausibleJump(290_000, 287_600, now - 60_000, now))
    check("10x mis-parse rejected", !Rate.plausibleJump(2_876_000, 287_600, now - 60_000, now))
    check("dropped digit rejected", !Rate.plausibleJump(28_760, 287_600, now - 60_000, now))
    check("40% jump rejected while saved is fresh", !Rate.plausibleJump(400_000, 287_600, now - 60_000, now))
    check("40% jump accepted when saved is 3 days old",
        Rate.plausibleJump(400_000, 287_600, now - 3L * 24 * 3600 * 1000, now))
    check("no saved value: accepted", Rate.plausibleJump(287_600, null, 0, now))

    // thousand-Toman display scaling, incl. already-full-Toman guard
    checkEq("coin display", "251,300,000", Rate.displayValue("سکه طرح جدید", "251,300"))
    checkEq("coin already full Toman not rescaled", "251,300,000", Rate.displayValue("سکه طرح جدید", "251,300,000"))
    checkEq("dollar not scaled", "287,600", Rate.displayValue("دلار", "287,600"))
}

private fun testRateCacheRules() {
    resetState()
    val ctx = Context()
    val complete = Rate.prices(FULL_POST)
    val partial = Rate.prices("آخرین بروزرسانی: ۱۷:۳۰\nدلار: ۲۸۸,۰۰۰ تومان")
    Rate.savePrices(ctx, complete)
    checkEq("complete table saved", 16, Rate.savedPrices(ctx).lineCount())
    Rate.savePrices(ctx, partial)
    checkEq("incomplete table does not overwrite complete cache", 16, Rate.savedPrices(ctx).lineCount())

    // calendar series keeps gaps instead of compressing recorded days
    val series = Rate.calendarSeriesFrom("20261220:100,20261223:130", 7, cal(2026, 12, 23))
    checkEq("calendar week with gaps",
        listOf<Long?>(null, null, null, 100L, null, null, 130L), series)
    val month = Rate.calendarSeriesFrom("20261223:130", 30, cal(2026, 12, 23))
    checkEq("calendar month length", 30, month.size)
    checkEq("calendar month last is today", 130L, month.last())
    checkEq("calendar month gaps are null", 29, month.count { it == null })

    // seedToday must not write a stale cached value as today
    resetState()
    val ratePrefs = ctx.getSharedPreferences("rate", Context.MODE_PRIVATE)
    val threeDaysAgo = System.currentTimeMillis() - 3L * 24 * 3600 * 1000
    ratePrefs.edit().putString("digits", "280000").putLong("time", threeDaysAgo).apply()
    Rate.seedToday(ctx)
    checkEq("stale cache not seeded as today", "", ratePrefs.getString("daily", "") ?: "")
    ratePrefs.edit().putLong("time", System.currentTimeMillis()).apply()
    Rate.seedToday(ctx)
    check("today's cache seeded", (ratePrefs.getString("daily", "") ?: "").contains(":280000"))

    // failure backoff: a recent failed attempt blocks an immediate retry
    resetState()
    val attemptAt = System.currentTimeMillis() - 60_000
    ratePrefs.edit().putString("digits", "287600")
        .putLong("time", System.currentTimeMillis() - 3600_000)
        .putLong("attempt", attemptAt).apply()
    Rate.refreshIfStale(ctx, 0)
    checkEq("rate backoff: no new attempt", attemptAt, ratePrefs.getLong("attempt", 0))
    checkEq("rateUpdatedAt", ratePrefs.getLong("time", 0), Rate.rateUpdatedAt(ctx))

    // absurd leftover percent is not shown
    ratePrefs.edit().putString("digits", "287600").putString("prev", "28760").apply()
    checkEq("absurd percent hidden", null, Rate.changePercent(ctx))
    ratePrefs.edit().putString("prev", "286000").apply()
    check("normal percent shown", (Rate.changePercent(ctx) ?: 0.0) in 0.5..0.6)
}

private fun testWeatherRules() {
    resetState()
    val ctx = Context()
    val wp = ctx.getSharedPreferences("weather", Context.MODE_PRIVATE)
    // cached weather carries its coordinates: another city must not see it
    wp.edit().putFloat("temp", 10f).putInt("code", 0).putFloat("max", 15f).putFloat("min", 3f)
        .putInt("aqi", 80).putLong("time", System.currentTimeMillis())
        .putString("lat", "35.69").putString("lon", "51.39").apply()
    check("cached weather for chosen city", Weather.cached(ctx) != null)
    Prefs.lat = 36.2605; Prefs.lon = 59.6168   // Mashhad
    checkEq("old city's weather hidden after city change", null, Weather.cached(ctx))
    Prefs.lat = 35.6892; Prefs.lon = 51.3890
    checkEq("weatherUpdatedAt", wp.getLong("time", 0), Weather.weatherUpdatedAt(ctx))

    // unknown high/low are shown as nothing, not invented from the temperature
    val partial = WeatherInfo(10.0, 0, Double.NaN, Double.NaN, -1)
    checkEq("range unknown is empty", "", Weather.range(partial))
    checkEq("high unknown is empty", "", Weather.high(partial))
    checkEq("range known", "▲15° ▼3°", Weather.range(WeatherInfo(10.0, 0, 15.0, 3.0, -1)))

    // station (METAR) codes: light rain in Karaj must read as rain, not partly cloudy
    checkEq("station -RA is rain", 61, Weather.stationCode("-RA BR", "OVC"))
    checkEq("station +RA is heavy rain", 65, Weather.stationCode("+RA", "OVC"))
    checkEq("station SN is snow", 73, Weather.stationCode("-SN", "OVC"))
    checkEq("station TS is thunder", 95, Weather.stationCode("TSRA", "OVC"))
    checkEq("station FG is fog", 45, Weather.stationCode("FG", "OVC"))
    checkEq("station clear cover", 0, Weather.stationCode("", "CLR"))
    checkEq("station overcast cover", 3, Weather.stationCode("", "OVC"))
    // aqms.doe.ir: nearest real station wins; unknown stays unknown («—»)
    val aqmsBody = """{"T":"x","D":[{"R":"کرج","Lat":35.83,"Lng":50.97,"AQI":163},{"R":"تهران","Lat":35.69,"Lng":51.39,"AQI":120}]}"""
    checkEq("aqms nearest station aqi", 163, Weather.parseAqms(aqmsBody, 35.84, 50.94)?.second)
    checkEq("aqms string fields", 131, Weather.parseAqms(
        """{"D":[{"R":"کرج","Lat":"35.83","Lng":"50.97","AQI":"۱۳۱"}]}""", 35.84, 50.94)?.second)
    checkEq("aqms coord string", 112, Weather.parseAqms(
        """{"Data":[{"Region_Fa":"کرج","Location":"35.83,50.97","Index":112}]}""", 35.84, 50.94)?.second)
    checkEq("aqms bare array", 102, Weather.parseAqms(
        """[{"X":50.97,"Y":35.83,"A":102}]""", 35.84, 50.94)?.second)
    checkEq("aqms empty body", null, Weather.parseAqms("{}", 35.84, 50.94))
    checkEq("aqms garbage body", null, Weather.parseAqms("not json", 35.84, 50.94))
    // a stale AQI is unknown, never current reality (131 sat all day, 9 Dey)
    val nowMs = System.currentTimeMillis()
    check("aqi fresh within two hours", Weather.aqiFresh(131, nowMs - 3600_000, nowMs))
    check("aqi older than two hours hidden", !Weather.aqiFresh(131, nowMs - 3 * 3600_000, nowMs))
    check("legacy aqi without read time hidden", !Weather.aqiFresh(131, 0L, nowMs))
    check("unknown aqi stays unknown", !Weather.aqiFresh(-1, nowMs, nowMs))
    wp.edit().putInt("aqi", 131).putInt("aqi_src", 2)
        .putLong("aqi_time", nowMs - 5 * 3600_000).apply()
    checkEq("cached stale aqi shown as unknown", -1, Weather.cached(ctx)?.aqi)
    wp.edit().putLong("aqi_time", nowMs - 600_000).apply()
    checkEq("cached fresh aqi shown", 131, Weather.cached(ctx)?.aqi)
    // the national system's own data stamp: old data must not pass as now
    check("aqms jalali stamp parsed", Weather.parseAqmsStamp(
        "{\"T\":\"1405/10/09 06:00\",\"D\":[]}") != null)
    check("aqms old stamp is stale", Weather.aqmsStampStale(
        "{\"T\":\"1405/10/09 06:00\",\"D\":[]}",
        Weather.parseAqmsStamp("{\"T\":\"1405/10/09 16:00\",\"D\":[]}")!!))
    check("aqms fresh stamp not stale", !Weather.aqmsStampStale(
        "{\"T\":\"1405/10/09 16:00\",\"D\":[]}",
        Weather.parseAqmsStamp("{\"T\":\"1405/10/09 16:30\",\"D\":[]}")!!))
    checkEq("aqms unparseable stamp ignored", null, Weather.parseAqmsStamp("{\"T\":\"x\",\"D\":[]}"))

    // failure backoff for the main refresh and for the forecast
    resetState()
    val attemptAt = System.currentTimeMillis() - 60_000
    wp.edit().putFloat("temp", 10f).putLong("time", System.currentTimeMillis() - 3600_000)
        .putString("lat", "35.69").putString("lon", "51.39").putLong("attempt", attemptAt)
        .putString("attempt_lat", "35.69").putString("attempt_lon", "51.39").apply()
    Weather.refreshIfStale(ctx, 0)
    checkEq("weather backoff: no new attempt", attemptAt, wp.getLong("attempt", 0))
    wp.edit().putLong("w_35.69_51.39_forecast_attempt", attemptAt)
        .putLong("w_35.69_51.39_forecast_ok", attemptAt - 3600_000).apply()
    checkEq("forecast backoff, no cache: null at once", null, Weather.fetchForecast(ctx, 35.6892, 51.3890))
    // MET Norway fallback (Open-Meteo daily limit / 429 must not blank the tab)
    checkEq("met rain code", 63, Weather.metCode("rain"))
    checkEq("met partly code", 2, Weather.metCode("partlycloudy_day"))
    val metBody = """{"properties":{"timeseries":[
      {"time":"2099-01-01T00:00:00Z","data":{"instant":{"details":{"air_temperature":5.0,"relative_humidity":70.0,"wind_speed":2.0}},"next_1_hours":{"summary":{"symbol_code":"rain"}}}},
      {"time":"2099-01-01T06:00:00Z","data":{"instant":{"details":{"air_temperature":9.0}},"next_6_hours":{"summary":{"symbol_code":"fair_day"}}}}]}}"""
    val met = Weather.parseMetForecast(metBody, 0L)
    check("met forecast parsed", met != null && met.hours.size == 2 && met.days.isNotEmpty())
    checkEq("met garbage body", null, Weather.parseMetForecast("nope", 0L))
}

private fun testIpRules() {
    resetState()
    val ctx = Context()
    // bidi/control stripping keeps Persian ZWNJ
    checkEq("bidi marks stripped", "Tehranx", IpLookup.clean("Teh\u202Eran\u2066x\u200F"))
    checkEq("control chars stripped", "abc", IpLookup.clean("a\u0001b\u0007c"))
    check("ZWNJ preserved", IpLookup.clean("می\u200Cخواهم").contains('\u200C'))
    checkEq("null text", "", IpLookup.clean("null"))

    fun info(code: String, isp: String = "") = IpInfo("1.2.3.4", code, code, "", isp)
    // strong foreign consensus beats one Iranian-ISP mention
    val strongForeign = listOf(info("DE"), info("DE"), info("DE"), info("DE", "Irancell"))
    checkEq("strong foreign consensus wins", "DE", IpLookup.decide("1.2.3.4", strongForeign)?.code)
    val threeForeignOneIran = listOf(info("DE"), info("DE"), info("DE"), info("IR"))
    checkEq("3 foreign vs 1 Iran: foreign wins", "DE", IpLookup.decide("1.2.3.4", threeForeignOneIran)?.code)
    // weak/mixed evidence: the Iran rule still applies
    val mixed = listOf(info("DE"), info("DE"), info("IR", "Irancell"))
    checkEq("mixed evidence: Iran wins", "IR", IpLookup.decide("1.2.3.4", mixed)?.code)
    val iranianIspAbroad = listOf(info("DE", "Mobile Communication Company of Iran"), info("DE"))
    checkEq("Iranian operator registered abroad: Iran", "IR", IpLookup.decide("1.2.3.4", iranianIspAbroad)?.code)
    val unanimous = listOf(info("NL"), info("NL"), info("NL"))
    checkEq("unanimous foreign", "NL", IpLookup.decide("1.2.3.4", unanimous)?.code)
    val singleIran = listOf(info("DE"), info("NL"), info("IR"))
    checkEq("single Iran among split foreign: Iran", "IR", IpLookup.decide("1.2.3.4", singleIran)?.code)

    // ipUpdatedAt accessor + save/load round trip with cleaning
    IpLookup.save(ctx, IpInfo("5.6.7.8", "Iran\u202E", "IR", "Karaj", "Irancell"))
    check("ipUpdatedAt set", IpLookup.ipUpdatedAt(ctx) > 0)
    checkEq("saved country cleaned", "Iran", IpLookup.load(ctx)?.country)
    checkEq("cached code", "IR", IpLookup.cachedCode(ctx))
}

fun main() {
    TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tehran"))
    resetState()
    testPersianDate()
    testOccasions()
    testPrayerAndQibla()
    testNearCity()
    testRateParsers()
    testRateCacheRules()
    testWeatherRules()
    testIpRules()
    println("$checks checks, $failures failures")
    if (failures > 0) kotlin.system.exitProcess(1)
    println("ALL TESTS PASSED")
}
