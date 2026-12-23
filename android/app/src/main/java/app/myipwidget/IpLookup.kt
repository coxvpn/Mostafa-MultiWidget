package app.myipwidget

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Raw result of a successful check. Empty strings mean "not known". */
data class IpInfo(
    val ip: String,
    val country: String,
    val code: String,
    val city: String,
    val isp: String,
)

/** What the screen / widget actually shows. */
data class Display(
    val flag: String,
    val title: String,
    val ip: String,
    val detail: String,
)

/** A downloaded body; [truncated] is true when the page was longer than the cap, so its tail (often the newest part) is missing. */
class HttpResult(val body: String, val truncated: Boolean)

object IpLookup {
    private const val TIMEOUT_MS = 4000
    private const val PIRATE = "🏴‍☠️"
    private val IP_SHAPE = Regex("^[0-9a-fA-F:.]{2,45}$")

    /** How long a decided IP location is reused without asking any service again.
     *  A network change calls [invalidate], which clears it at once, so a VPN
     *  switch is still picked up immediately; this only stops repeated lookups
     *  (and repeated sharing of the address with geolocation services) while
     *  nothing has changed. */
    const val IP_CACHE_TTL_MS = 10 * 60 * 1000L

    // ------------------------------------------------------------------ network
    fun httpGet(url: String, limit: Int = 20000): String? = httpGetChecked(url, limit)?.body

    /**
     * Like [httpGet], but says whether the body hit the [limit] cap. Callers that
     * parse "the newest entry" of a page must not treat a truncated body as
     * current: the newest entries sit at the end that was cut off, so an older
     * value would be presented as fresh.
     */
    fun httpGetChecked(url: String, limit: Int = 20000): HttpResult? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                useCaches = false
                // no kept-alive connections: a half-closed one would sit in CLOSE_WAIT until it is reused
                setRequestProperty("Connection", "close")
                setRequestProperty("User-Agent", "Mostafa-MultiWidget-Android/1.21.40")
            }
            if (conn.responseCode == 200) {
                conn.inputStream.use { readLimited(it, limit) }
            } else {
                conn.errorStream?.close()
                null
            }
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun readLimited(input: java.io.InputStream, limit: Int): HttpResult {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        var truncated = false
        while (true) {
            // one byte past the cap tells us the body was longer than the cap
            val want = minOf(buffer.size, limit + 1 - total)
            if (want <= 0) { truncated = true; break }
            val n = input.read(buffer, 0, want)
            if (n < 0) break
            total += n
            if (total > limit) {
                truncated = true
                out.write(buffer, 0, n - (total - limit))
                break
            }
            out.write(buffer, 0, n)
        }
        return HttpResult(out.toString("UTF-8"), truncated)
    }

    /**
     * Remote text made safe to show: control characters and bidi/format marks
     * (U+202A..U+202E, U+2066..U+2069, U+200E/U+200F, U+061C, U+FEFF, U+200B)
     * are removed, so a crafted city/ISP/app name cannot reorder or spoof the
     * surrounding Persian text. ZWNJ (U+200C) and ZWJ (U+200D) stay: Persian
     * words and emoji sequences need them.
     */
    fun clean(value: String?, limit: Int = 60): String {
        val text = (value ?: "").filter { c ->
            !c.isISOControl() && c.code !in 0x202A..0x202E && c.code !in 0x2066..0x2069 &&
                c != '\u200E' && c != '\u200F' && c != '\u061C' && c != '\uFEFF' && c != '\u200B'
        }.trim().take(limit)
        return if (text == "null") "" else text
    }

    private fun cleanCode(value: String?): String {
        val code = clean(value, 8).uppercase()
        return if (code.length == 2 && code.all { it in 'A'..'Z' }) code else ""
    }

    private fun fetchIp(): String? {
        val body = httpGet("https://api.ipify.org?format=json")
        if (body != null) {
            try {
                val ip = JSONObject(body).optString("ip").trim()
                if (IP_SHAPE.matches(ip)) return ip
            } catch (e: Exception) {
                // try the next source
            }
        }
        for (url in listOf("https://ipv4.icanhazip.com", "https://ifconfig.me/ip")) {
            val ip = httpGet(url)?.trim() ?: continue
            if (IP_SHAPE.matches(ip)) return ip
        }
        return null
    }

    /** One request that returns both the IP and its location (faster than two). */
    private fun lookupSelf(): IpInfo? {
        val body = httpGet("https://ipwho.is/") ?: return null
        try {
            val d = JSONObject(body)
            if (!d.optBoolean("success", false)) return null
            val ip = d.optString("ip").trim()
            if (!IP_SHAPE.matches(ip)) return null
            val conn = d.optJSONObject("connection")
            val info = IpInfo(
                ip,
                clean(d.optString("country")),
                cleanCode(d.optString("country_code")),
                clean(d.optString("city")),
                clean(conn?.optString("isp")),
            )
            return if (info.country.isNotEmpty() || info.code.isNotEmpty()) info else null
        } catch (e: Exception) {
            return null
        }
    }

    private val IRAN_OPERATOR = Regex(
        "\\b(iran|irancell|rightel|shatel|asiatech|parsonline|pars online|mokhaberat|hamrah|" +
            "mci|tci|mobinnet|hiweb|afranet|respina|pishgaman|datak|sabanet|zitel|fanap|" +
            "nedagostar|telecommunication company|mobile communication|data communication)\\b",
        RegexOption.IGNORE_CASE,
    )

    private fun lookupIpApiCo(ip: String): IpInfo? {
        val body = httpGet("https://ipapi.co/$ip/json/") ?: return null
        return try {
            val d = JSONObject(body)
            if (d.has("error")) return null
            val code = cleanCode(d.optString("country_code"))
            if (code.isEmpty()) return null
            IpInfo(ip, clean(d.optString("country_name")), code, clean(d.optString("city")), clean(d.optString("org")))
        } catch (e: Exception) {
            null
        }
    }

    private fun lookupIpInfo(ip: String): IpInfo? {
        val body = httpGet("https://ipinfo.io/$ip/json") ?: return null
        return try {
            val d = JSONObject(body)
            if (d.has("error") || d.optBoolean("bogon", false)) return null
            val code = cleanCode(d.optString("country"))
            if (code.isEmpty()) return null
            IpInfo(ip, java.util.Locale("", code).getDisplayCountry(java.util.Locale.ENGLISH), code, clean(d.optString("city")), clean(d.optString("org")))
        } catch (e: Exception) {
            null
        }
    }

    private fun lookupGeoJs(ip: String): IpInfo? {
        val body = httpGet("https://get.geojs.io/v1/ip/geo/$ip.json") ?: return null
        return try {
            val d = JSONObject(body)
            val code = cleanCode(d.optString("country_code"))
            if (code.isEmpty()) return null
            IpInfo(ip, clean(d.optString("country")), code, clean(d.optString("city")), clean(d.optString("organization_name")))
        } catch (e: Exception) {
            null
        }
    }

    private fun lookupFreeIpApi(ip: String): IpInfo? {
        val body = httpGet("https://freeipapi.com/api/json/$ip") ?: return null
        return try {
            val d = JSONObject(body)
            val code = cleanCode(d.optString("countryCode"))
            if (code.isEmpty()) return null
            IpInfo(ip, clean(d.optString("countryName")), code, clean(d.optString("cityName")), clean(d.optString("asnOrganization")))
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Location databases are guesses by IP range, and one of them can place an Iranian range abroad. So several are
     * asked: an Iranian operator in the ISP field, or a database saying Iran, normally settles it, because Iranian
     * ranges are often registered abroad (Germany is the usual wrong answer) while a foreign VPN address being
     * placed in Iran is rare.
     *
     * The exception: a strong foreign consensus is not overridden by that rule. When at least three databases
     * agree on the same foreign country and they clearly outnumber the Iran evidence (Iran-coded answers plus
     * Iranian-ISP mentions), the foreign country wins — one stale database must not flip a VPN exit that every
     * other database places abroad.
     */
    internal fun decide(ip: String, opinions: List<IpInfo>): IpInfo? {
        val usable = opinions.filter { it.code.isNotEmpty() }
        if (usable.isEmpty()) return opinions.firstOrNull() ?: IpInfo(ip, "", "", "", "")
        val votes = usable.groupingBy { it.code }.eachCount()
        val iranVotes = votes["IR"] ?: 0
        val iranianIsp = usable.count { IRAN_OPERATOR.containsMatchIn(it.isp) }
        val foreign = votes.entries.filter { it.key != "IR" }.maxByOrNull { it.value }
        if (foreign != null && foreign.value >= 3 && foreign.value > iranVotes + iranianIsp + 1) {
            return usable.first { it.code == foreign.key }
        }
        val iranian = usable.firstOrNull { IRAN_OPERATOR.containsMatchIn(it.isp) }
        if (iranian != null) return if (iranian.code == "IR") iranian else IpInfo(ip, "Iran", "IR", "", iranian.isp)
        usable.firstOrNull { it.code == "IR" }?.let { return it }
        val most = votes.values.maxOrNull() ?: 0
        return usable.first { votes[it.code] == most }   // a tie: the first database asked
    }

    @Volatile private var decided: Triple<String, Long, IpInfo>? = null

    /** Asks [lookups] about [ip] at the same time and collects the answers that came. */
    private fun askAll(ip: String, lookups: List<(String) -> IpInfo?>): List<IpInfo> {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(lookups.size.coerceAtLeast(1))
        try {
            val futures = lookups.map { lookup ->
                pool.submit(java.util.concurrent.Callable<IpInfo?> { lookup(ip) })
            }
            val answers = ArrayList<IpInfo>()
            val deadline = System.currentTimeMillis() + 6000L
            for (future in futures) {
                try {
                    val left = deadline - System.currentTimeMillis()
                    if (left <= 0) break
                    future.get(left, java.util.concurrent.TimeUnit.MILLISECONDS)?.let { answers.add(it) }
                } catch (e: Exception) {
                    // this database did not answer in time
                }
            }
            return answers
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * Current public IP with location, or null when there is no internet.
     * Within [IP_CACHE_TTL_MS] the last decided answer is returned with no
     * network traffic at all ([invalidate] on a network change clears it).
     * Otherwise as few geolocation services as possible are asked: one when it
     * already says Iran / an Iranian operator, two more to confirm a foreign
     * answer, and the last two only when the first answers disagree.
     */
    fun fetch(): IpInfo? {
        val known = decided
        if (known != null && System.currentTimeMillis() - known.second in 0 until IP_CACHE_TTL_MS) return known.third
        val quick = lookupSelf()
        val ip = quick?.ip ?: fetchIp() ?: return null
        if (known != null && known.first == ip && System.currentTimeMillis() - known.second < 3600_000L) {
            // same address as an hour ago: the location cannot have moved
            decided = Triple(ip, System.currentTimeMillis(), known.third)
            return known.third
        }
        val opinions = ArrayList<IpInfo>()
        if (quick != null) opinions.add(quick)
        val settledIran = quick != null && (quick.code == "IR" || IRAN_OPERATOR.containsMatchIn(quick.isp))
        if (!settledIran) {
            opinions.addAll(askAll(ip, listOf(::lookupIpApiCo, ::lookupGeoJs)))
            val codes = opinions.map { it.code }.filter { it.isNotEmpty() }
            // three agreeing answers settle it; fewer (some services failed) ask the rest
            val unanimous = codes.size >= 3 && codes.all { it == codes[0] }
            if (!unanimous) {
                // disagreement (or too few answers): the remaining databases break the tie
                opinions.addAll(askAll(ip, listOf(::lookupIpInfo, ::lookupFreeIpApi)))
            }
        }
        val result = decide(ip, opinions)
        if (result != null && result.code.isNotEmpty()) decided = Triple(ip, System.currentTimeMillis(), result)
        return result
    }

    /**
     * Like [fetch], but the saved answer is also reused across process restarts
     * while it is younger than the TTL. Callers must still call [invalidate]
     * when the network changes, or a restarted process could reuse the old
     * connection's country for up to the TTL.
     */
    fun fetch(context: Context): IpInfo? {
        val p = context.getSharedPreferences("cache", Context.MODE_PRIVATE)
        if (!p.getBoolean("failed", false)) {
            val at = p.getLong("at", 0L)
            if (at != 0L && System.currentTimeMillis() - at in 0 until IP_CACHE_TTL_MS) {
                load(context)?.takeIf { it.code.isNotEmpty() }?.let { return it }
            }
        }
        return fetch()
    }

    // -------------------------------------------------------------------- cache
    fun save(context: Context, info: IpInfo) {
        if (info.code.isNotEmpty()) decided = Triple(info.ip, System.currentTimeMillis(), info)
        context.getSharedPreferences("cache", Context.MODE_PRIVATE).edit()
            .putString("ip", info.ip)
            .putString("country", clean(info.country))
            .putString("code", cleanCode(info.code))
            .putString("city", clean(info.city))
            .putString("isp", clean(info.isp))
            .putBoolean("failed", false)
            .putLong("at", System.currentTimeMillis())
            .apply()
    }

    /** The last lookup found nothing (no connection, or no service answered). */
    fun markFailed(context: Context) {
        decided = null
        context.getSharedPreferences("cache", Context.MODE_PRIVATE).edit().putBoolean("failed", true).apply()
    }

    /**
     * The network changed (VPN on/off, Wi-Fi lost, internet validation lost), so the saved
     * country belongs to the old connection. Hide it at once instead of showing the old flag
     * until the new lookup answers - that lookup can take many seconds when the net is dead.
     * The next successful save() clears this again.
     */
    fun invalidate(context: Context) = markFailed(context)

    /** When the saved IP location was read (epoch ms, 0 = never), for a staleness indicator. */
    fun ipUpdatedAt(context: Context): Long =
        context.getSharedPreferences("cache", Context.MODE_PRIVATE).getLong("at", 0L)

    /** How old the saved country is; Long.MAX_VALUE when there is none. */
    fun cacheAgeMs(context: Context): Long {
        val at = ipUpdatedAt(context)
        return if (at == 0L) Long.MAX_VALUE else System.currentTimeMillis() - at
    }

    /** No connection, or the last lookup failed: the saved country must not be shown as if it were current. */
    fun isOffline(context: Context): Boolean =
        !NetWatch.isOnline(context) || context.getSharedPreferences("cache", Context.MODE_PRIVATE).getBoolean("failed", false)

    /** What the widget, the app and the notification show before a new lookup answers. */
    fun cachedDisplay(context: Context): Display {
        if (isOffline(context)) return offline(context)
        val cached = load(context)
        return if (cached != null) describe(context, cached) else checking(context)
    }

    /** The country code for the status-bar icon; two dashes while offline. */
    fun cachedCode(context: Context): String = if (isOffline(context)) "--" else (load(context)?.code ?: "")

    fun load(context: Context): IpInfo? {
        val p = context.getSharedPreferences("cache", Context.MODE_PRIVATE)
        val ip = p.getString("ip", null) ?: return null
        return IpInfo(
            ip,
            clean(p.getString("country", "")),
            cleanCode(p.getString("code", "")),
            clean(p.getString("city", "")),
            clean(p.getString("isp", "")),
        )
    }

    // ------------------------------------------------------------------ display
    private fun flagEmoji(code: String): String {
        if (code.length != 2) return PIRATE
        val sb = StringBuilder()
        for (c in code) sb.appendCodePoint(0x1F1E6 + (c - 'A'))
        return sb.toString()
    }

    fun describe(context: Context, info: IpInfo): Display {
        val detail = listOf(clean(info.city), clean(info.isp)).filter { it.isNotEmpty() }.joinToString(" - ")
        val country = clean(info.country)
        val title = if (country.isNotEmpty()) country else context.getString(R.string.unknown_location)
        return Display(flagEmoji(cleanCode(info.code)), title, info.ip, detail)
    }

    fun checking(context: Context) = Display(PIRATE, context.getString(R.string.checking), "", "")

    fun offline(context: Context) = Display(PIRATE, context.getString(R.string.no_internet), "", "")
}
