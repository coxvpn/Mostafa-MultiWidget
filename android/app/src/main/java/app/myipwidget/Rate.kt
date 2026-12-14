package app.myipwidget

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.util.Locale

/**
 * The dollar rate, read from the newest post of a public channel page that mentions "دلار"
 * (the page has no fixed layout we can rely on, so the page text is searched, not its tags).
 */
class PriceLine(val label: String, val value: String, val unit: String)
class PriceGroup(val titleRes: Int, val lines: List<PriceLine>)
class Prices(val updated: String?, val groups: List<PriceGroup>) {
    fun isEmpty() = groups.all { it.lines.isEmpty() }
}

object Rate {
    const val URL = "https://eitaa.com/talaclinic1"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("rate", Context.MODE_PRIVATE)

    private fun latinDigits(text: String): String = buildString(text.length) {
        for (c in text) {
            append(
                when (c) {
                    in '۰'..'۹' -> '0' + (c - '۰')
                    in '٠'..'٩' -> '0' + (c - '٠')
                    '٬', '،' -> ','
                    else -> c
                },
            )
        }
    }

    /** Every rate written after the word "دلار" in the page (as digits only), the oldest post first. */
    fun history(html: String): List<String> {
        val text = latinDigits(
            html.replace(Regex("<[^>]*>"), " ").replace("&nbsp;", " ").replace(Regex("&[a-zA-Z#0-9]+;"), " "),
        )
        // the line looks like "دلار: 268,300 تومان"; a number after the word is the fallback
        var found = Regex("دلار\\s*[:：]\\s*([0-9][0-9,.]{3,})").findAll(text).toList()
        if (found.isEmpty()) found = Regex("دلار[^0-9]{0,40}([0-9][0-9,.]{3,})").findAll(text).toList()
        return found.mapNotNull { m -> m.groupValues[1].filter { it.isDigit() }.takeIf { it.length in 4..9 } }
    }

    /** The newest number written after the word "دلار" (as digits only), or null. */
    fun parse(html: String): String? = history(html).lastOrNull()

    fun cached(context: Context): String? = prefs(context).getString("digits", null)

    /** When the saved rate was read (0 = never), for the "10 minutes ago" line. */
    fun cachedAt(context: Context): Long = prefs(context).getLong("time", 0L)

    private const val GOLD_LABEL = "گرم 18 تهران"
    private val TGJU_FEEDS = listOf("https://call1.tgju.org/ajax.json", "https://call3.tgju.org/ajax.json")

    private fun cleanText(html: String): String = latinDigits(
        html.replace(Regex("<[^>]*>"), " ").replace("&nbsp;", " ").replace(Regex("&[a-zA-Z#0-9]+;"), " "),
    )

    /** Every value written for [label] ("label: number") in the page, oldest first, as digits. */
    private fun series(text: String, label: String): List<String> {
        val words = label.split(" ").joinToString("[\\s\\u200c]+") { Regex.escape(it) }
        return Regex(words + "\\s*[:：]\\s*([0-9][0-9,]*)").findAll(text)
            .mapNotNull { m -> m.groupValues[1].filter { it.isDigit() }.takeIf { it.length in 5..11 } }.toList()
    }

    /** Saves a new value; a value that differs from the saved one makes the saved one the "previous" (the arrow compares with it). */
    private fun store(p: SharedPreferences, edit: SharedPreferences.Editor, key: String, prevKey: String, digits: String, olderSeed: String?) {
        val before = p.getString(key, null)
        edit.putString(key, digits)
        if (before != null && before != digits) {
            edit.putString(prevKey, before)
        } else if (p.getString(prevKey, null) == null && olderSeed != null) {
            edit.putString(prevKey, olderSeed)   // first read: the page lists older posts, so the arrow shows at once
        }
    }

    fun cachedGold(context: Context): String? = prefs(context).getString("gold_digits", null)

    fun formatGold(digits: String?): String {
        val value = digits?.toLongOrNull() ?: return "…"
        return "%,d".format(Locale.US, value)
    }

    /** Reads the page again if the saved rate is older than [maxAgeMs]. Call from a background thread. */
    fun refreshIfStale(context: Context, maxAgeMs: Long) {
        if (!Prefs.showRate(context) && !Prefs.showGold(context)) return
        val p = prefs(context)
        val age = System.currentTimeMillis() - p.getLong("time", 0L)
        if (p.contains("digits") && age in 0..maxAgeMs) return
        val body = IpLookup.httpGet(URL, 600_000)
        val gotDollar = body != null && readChannel(p, body)
        if (!gotDollar) readFallback(p)   // the channel page did not answer: the second source
    }

    private fun readChannel(p: SharedPreferences, body: String): Boolean {
        val list = history(body)
        val gold = series(cleanText(body), GOLD_LABEL)
        val digits = list.lastOrNull()
        if (digits == null && gold.isEmpty()) return false
        val edit = p.edit().putLong("time", System.currentTimeMillis())
        if (digits != null) {
            recordDaily(edit, p, digits)
            edit.putString("history", list.takeLast(40).joinToString(","))
            store(p, edit, "digits", "prev", digits, list.dropLast(1).lastOrNull { it != digits })
        }
        if (gold.isNotEmpty()) {
            val g = gold.last()
            store(p, edit, "gold_digits", "gold_prev", g, gold.dropLast(1).lastOrNull { it != g })
        }
        val fresh = prices(body)
        if (!fresh.isEmpty()) edit.putString("prices", encodePrices(fresh))
        edit.apply()
        return digits != null
    }

    /** The dollar and the 18-carat gram (Toman) from the JSON feed of tgju.org (prices there are in Rial). */
    fun parseTgju(json: String): Pair<String?, String?> {
        return try {
            val current = JSONObject(json).getJSONObject("current")
            fun toman(key: String): String? {
                val rial = current.optJSONObject(key)?.optString("p")?.filter { it.isDigit() }?.toLongOrNull() ?: return null
                return (rial / 10).toString().takeIf { it.length in 4..11 }
            }
            Pair(toman("price_dollar_rl"), toman("geram18"))
        } catch (e: Exception) {
            Pair(null, null)
        }
    }

    private fun readFallback(p: SharedPreferences) {
        for (url in TGJU_FEEDS) {
            val body = IpLookup.httpGet(url, 3_000_000) ?: continue
            val (dollar, gold) = parseTgju(body)
            if (dollar == null && gold == null) continue
            val edit = p.edit().putLong("time", System.currentTimeMillis())
            if (dollar != null) { recordDaily(edit, p, dollar); store(p, edit, "digits", "prev", dollar, null) }
            if (gold != null) store(p, edit, "gold_digits", "gold_prev", gold, null)
            edit.apply()
            return
        }
    }

    /** Lines the source writes in thousand Toman (coins and mazneh), scaled to Toman for display. */
    private val THOUSAND_LABELS = setOf(
        "مظنه تهران", "ربع سکه", "نیم سکه", "سکه طرح جدید", "سکه طرح قدیم", "سکه یک گرمی",
    )

    /** Multiplies a thousand-Toman line by 1000; the magnitude guard avoids double-scaling
     *  if the source ever writes full Toman (a coin is then already in the hundreds of millions). */
    fun displayValue(label: String, value: String): String {
        if (label !in THOUSAND_LABELS) return value
        val number = value.replace(",", "").toLongOrNull() ?: return value
        if (number !in 1_000L until 2_000_000L) return value
        return String.format(Locale.US, "%,d", number * 1000)
    }

    private val PRICE_SPEC = listOf(
        R.string.prices_gold to listOf(
            "گرم 18 تهران", "خرید متفرقه", "انس طلا", "یک گرم طلای 24 عیار", "یک گرم طلای 20 عیار",
            "یک گرم طلای 21 عیار", "مظنه تهران", "انس نقره",
        ),
        R.string.prices_currency to listOf("دلار", "یورو", "درهم"),
        R.string.prices_coin to listOf("ربع سکه", "نیم سکه", "سکه طرح جدید", "سکه طرح قدیم", "سکه یک گرمی"),
    )

    /** The gold, currency and coin lines of the newest post ("label: number unit"). */
    fun prices(html: String): Prices {
        val text = latinDigits(
            html.replace(Regex("<[^>]*>"), " ").replace("&nbsp;", " ").replace(Regex("&[a-zA-Z#0-9]+;"), " "),
        )
        val time = Regex("آخرین\\s+بروزرسانی\\s*[:：]\\s*([0-9]{1,2})\\s*[:：]\\s*([0-9]{2})").findAll(text).lastOrNull()
            ?.let { it.groupValues[1] + ":" + it.groupValues[2] }
        val groups = PRICE_SPEC.map { (title, labels) ->
            PriceGroup(
                title,
                labels.mapNotNull { label ->
                    val words = label.split(" ").joinToString("[\\s\\u200c]+") { Regex.escape(it) }
                    val match = Regex(words + "\\s*[:：]\\s*([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*(تومان|دلار|ریال)?")
                        .findAll(text).lastOrNull() ?: return@mapNotNull null
                    val raw = match.groupValues[1].replace(",", "")
                    val shown = if (raw.contains('.')) raw else (raw.toLongOrNull()?.let { String.format(Locale.US, "%,d", it) } ?: return@mapNotNull null)
                    PriceLine(label, displayValue(label, shown), match.groupValues[2])
                },
            )
        }
        return Prices(time, groups)
    }

    private fun encodePrices(p: Prices): String = buildString {
        append("U|").append(p.updated ?: "").append('\n')
        p.groups.forEachIndexed { gi, g ->
            for (l in g.lines) append(gi).append('|').append(l.label).append('|').append(l.value).append('|').append(l.unit).append('\n')
        }
    }

    private fun decodePrices(text: String): Prices {
        var updated: String? = null
        val lists = PRICE_SPEC.map { ArrayList<PriceLine>() }
        for (line in text.lines()) {
            val parts = line.split('|')
            if (parts.size >= 2 && parts[0] == "U") { updated = parts[1].ifEmpty { null }; continue }
            if (parts.size == 4) {
                val gi = parts[0].toIntOrNull() ?: continue
                if (gi in lists.indices) lists[gi].add(PriceLine(parts[1], displayValue(parts[1], parts[2]), parts[3]))
            }
        }
        return Prices(updated, PRICE_SPEC.mapIndexed { i, spec -> PriceGroup(spec.first, lists[i]) })
    }

    fun savedPrices(context: Context): Prices = decodePrices(prefs(context).getString("prices", "") ?: "")

    fun savePrices(context: Context, p: Prices) {
        if (!p.isEmpty()) prefs(context).edit().putString("prices", encodePrices(p)).apply()
    }

    /** One dollar value per calendar day ("yyyyMMdd:value,..."), for the weekly/monthly chart. */
    private fun todayKey(): String =
        java.text.SimpleDateFormat("yyyyMMdd", Locale.US).format(java.util.Date())

    private fun recordDaily(edit: SharedPreferences.Editor, p: SharedPreferences, digits: String) {
        val value = digits.toLongOrNull() ?: return
        val days = LinkedHashMap<String, Long>()
        for (part in (p.getString("daily", "") ?: "").split(',')) {
            val kv = part.split(':')
            if (kv.size == 2) kv[1].toLongOrNull()?.let { days[kv[0]] = it }
        }
        days[todayKey()] = value
        val kept = days.entries.sortedBy { it.key }.takeLast(90)
        edit.putString("daily", kept.joinToString(",") { it.key + ":" + it.value })
    }

    /** Seeds today's daily value from the cached rate (first chart open after an update). */
    fun seedToday(context: Context) {
        val p = prefs(context)
        val digits = p.getString("digits", null) ?: return
        val edit = p.edit()
        recordDaily(edit, p, digits)
        edit.apply()
    }

    /** The recorded daily dollar values of the last [days] recorded days, oldest first. */
    fun dailySeries(context: Context, days: Int): List<Long> =
        (prefs(context).getString("daily", "") ?: "").split(',')
            .mapNotNull { part ->
                val kv = part.split(':')
                if (kv.size == 2) kv[0] to (kv[1].toLongOrNull() ?: return@mapNotNull null) else null
            }
            .sortedBy { it.first }.takeLast(days).map { it.second }

    /** The rates of the last posts the page showed (the oldest first), kept for the chart when there is no network. */
    fun savedHistory(context: Context): List<Long> =
        (prefs(context).getString("history", "") ?: "").split(',').mapNotNull { it.toLongOrNull() }

    fun saveHistory(context: Context, list: List<String>) {
        prefs(context).edit().putString("history", list.takeLast(40).joinToString(",")).apply()
    }

    /** 1 when the last change of the gold price was a rise, -1 a fall, 0 when none is known. */
    fun goldTrend(context: Context): Int {
        val p = prefs(context)
        val now = p.getString("gold_digits", null)?.toLongOrNull() ?: return 0
        val before = p.getString("gold_prev", null)?.toLongOrNull() ?: return 0
        return now.compareTo(before).coerceIn(-1, 1)
    }

    /** How many percent the last change was (positive: a rise), or null when no change is known. */
    fun changePercent(context: Context): Double? {
        val p = prefs(context)
        val now = p.getString("digits", null)?.toDoubleOrNull() ?: return null
        val before = p.getString("prev", null)?.toDoubleOrNull() ?: return null
        return if (before > 0) (now - before) * 100.0 / before else null
    }

    /** How many percent the gold gram last changed (positive: a rise), or null when unknown. */
    fun goldChangePercent(context: Context): Double? {
        val p = prefs(context)
        val now = p.getString("gold_digits", null)?.toDoubleOrNull() ?: return null
        val before = p.getString("gold_prev", null)?.toDoubleOrNull() ?: return null
        return if (before > 0) (now - before) * 100.0 / before else null
    }

    /** 1 when the last change was a rise, -1 a fall, 0 when no change has been seen yet. */
    fun trend(context: Context): Int {
        val p = prefs(context)
        val now = p.getString("digits", null)?.toLongOrNull() ?: return 0
        val before = p.getString("prev", null)?.toLongOrNull() ?: return 0
        return now.compareTo(before).coerceIn(-1, 1)
    }

    /** "$ 98,500" */
    fun format(digits: String?): String {
        val value = digits?.toLongOrNull() ?: return "$ …"
        return "$ " + "%,d".format(Locale.US, value)
    }
}
