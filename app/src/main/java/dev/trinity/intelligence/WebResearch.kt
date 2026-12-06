package dev.trinity.intelligence

import dev.trinity.core.TLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Deterministic web research before the LLM runs. Small local models are unreliable at tool calls, so
 * Trinity decides with keywords whether a question needs live data, fetches it itself (no API key
 * needed) and puts the result into the prompt:
 *  - time/date: answered directly from the clock, no LLM at all
 *  - weather: wttr.in (location from the question, otherwise the network's IP location)
 *  - news: ORF (German) or BBC (English) RSS headlines; with a topic, a web search
 *  - everything that looks current or explicitly asks to search: DuckDuckGo HTML (or a SearXNG
 *    instance if one is configured) plus the readable text of the top pages
 */
object WebResearch {
    enum class Kind { TIME, DATE, WEATHER, NEWS, SEARCH }
    data class Source(val title: String, val url: String)
    /**
     * [spoken]: a finished answer built straight from the data (weather, news) - small models garble
     * these, so they skip the LLM. [failed]: nothing could be fetched; the model must say so.
     */
    data class Findings(val kind: Kind, val text: String, val sources: List<Source>, val spoken: String? = null, val failed: Boolean = false)

    private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"

    private val TIME = Regex("""\b(wie spät|wie spaet|uhrzeit|wie ?viel uhr|what time is it|what's the time|what is the time|current time)\b""", RegexOption.IGNORE_CASE)
    private val DATE = Regex("""\b(welcher tag ist|welches datum|der wievielte|den wievielten|welchen tag haben|what day is (it|today)|what's the date|what is the date|today's date|datum heute|heutige datum)\b""", RegexOption.IGNORE_CASE)
    private val WEATHER = Regex("""\b(wetter\w*|weather|regnet|regnen|regen|schneit|schnee|temperatur\w*|wie kalt|wie warm|grad draußen|forecast|vorhersage|rain(ing)?|snow(ing)?|sonnig|gewitter|wind)\b""", RegexOption.IGNORE_CASE)
    private val NEWS = Regex("""\b(nachrichten|news|schlagzeilen|headlines|neuigkeiten|was gibt'?s neues|was ist (heute )?passiert|what happened today)\b""", RegexOption.IGNORE_CASE)
    private val NEWS_TOPIC = Regex("""\b(?:nachrichten|news|neuigkeiten|schlagzeilen|headlines)\s+(?:über|zu|zum|zur|von|aus|about|on|from)\s+(.+)""", RegexOption.IGNORE_CASE)
    private val SEARCH = Regex(
        """\b(recherchier\w*|such\w*|google\w*|im internet|online nach|nachschauen|schau nach|look (it )?up|search\w*|find out|""" +
            """aktuell\w*|heute|gestern|diese woche|dieses jahr|neueste\w*|latest|current\w*|recent\w*|today|yesterday|this (week|year)|""" +
            """wer ist|wer war|wer hat|who is|who was|who won|wer gewinnt|wer hat gewonnen|""" +
            """preis|kostet|kosten|price|cost|kurs|aktie|bitcoin|euro|dollar|""" +
            """ergebnis|spielstand|tabelle|score|result|wann (ist|spielt|kommt|beginnt|öffnet|hat)|when (is|does|will)|öffnungszeit\w*|opening hours|""" +
            """bürgermeister|präsident|kanzler|minister|president|chancellor|prime minister|ceo|""" +
            """20[2-3][0-9])\b""",
        RegexOption.IGNORE_CASE,
    )
    private val FILLER = Regex(
        """\b(hey|hallo|hi|luna|trinity|bitte|please|kannst du|könntest du|can you|could you|mal|doch|für mich|""" +
            """recherchiere|recherchier|such(e)? (mal )?(im internet )?(nach)?|google|im internet|look up|search( for)?|sag mir|tell me)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Which kind of live data [text] needs, or null if the model can answer from its own knowledge. */
    fun classify(text: String): Kind? = when {
        TIME.containsMatchIn(text) -> Kind.TIME
        DATE.containsMatchIn(text) -> Kind.DATE
        WEATHER.containsMatchIn(text) -> Kind.WEATHER
        NEWS.containsMatchIn(text) -> if (NEWS_TOPIC.containsMatchIn(text)) Kind.SEARCH else Kind.NEWS
        SEARCH.containsMatchIn(text) -> Kind.SEARCH
        else -> null
    }

    /** Direct answer for time and date questions, without the LLM. */
    fun clockAnswer(kind: Kind, language: String, now: Date = Date()): String {
        val de = language != "en"
        return when (kind) {
            Kind.TIME -> if (de) "Es ist ${SimpleDateFormat("H:mm", Locale.GERMAN).format(now)} Uhr."
            else "It's ${SimpleDateFormat("h:mm a", Locale.ENGLISH).format(now)}."
            else -> if (de) "Heute ist ${SimpleDateFormat("EEEE, d. MMMM yyyy", Locale.GERMAN).format(now)}."
            else "Today is ${SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.ENGLISH).format(now)}."
        }
    }

    /** Search query: the question without wake words and politeness. */
    fun query(text: String): String =
        text.replace(FILLER, " ").replace(Regex("[?!.,]+"), " ").replace(Regex("\\s+"), " ").trim().ifBlank { text.trim() }

    /** Weather location named in the question ("in Wien", "für Salzburg"), or "" for the IP location. */
    fun weatherPlace(text: String): String {
        val m = Regex("""\b(?:in|für|fuer|for|at|bei)\s+([\p{Lu}][\p{L}.\-]+(?:\s+(?:am|an der|im|bei|ob der)?\s*[\p{Lu}][\p{L}.\-]+)?)""").find(text) ?: return ""
        return m.groupValues[1].trim()
    }

    /** 0 = today, 1 = tomorrow, 2 = the day after. */
    fun weatherDay(text: String): Int = when {
        Regex("""übermorgen|uebermorgen|day after tomorrow""", RegexOption.IGNORE_CASE).containsMatchIn(text) -> 2
        Regex("""\b(morgen|tomorrow)\b""", RegexOption.IGNORE_CASE).containsMatchIn(text) -> 1
        else -> 0
    }

    /**
     * Fetches live data for [text]; null if the question needs none. When the network or every source
     * fails it returns Findings with failed = true, so the model admits it instead of inventing. Never throws.
     */
    suspend fun research(text: String, language: String, searxngUrl: String = ""): Findings? {
        val kind = classify(text) ?: return null
        if (kind == Kind.TIME || kind == Kind.DATE) return null
        return withContext(Dispatchers.IO) {
            withTimeoutOrNull(12_000) {
                runCatching {
                    when (kind) {
                        Kind.WEATHER -> weather(text, language)
                        Kind.NEWS -> news(language)
                        else -> search(query(text), language, searxngUrl)
                    }
                }.onFailure { TLog.w("Web", "research ($kind) failed: ${it.message}") }.getOrNull()
            } ?: Findings(kind, "", emptyList(), failed = true)
        }
    }

    // ---------------------------------------------------------------- weather

    private fun weather(text: String, language: String): Findings {
        val place = weatherPlace(text)
        val day = weatherDay(text)
        val lang = if (language == "en") "en" else "de"
        val url = "https://wttr.in/${URLEncoder.encode(place, "UTF-8").replace("+", "%20")}?format=j1&lang=$lang"
        val j = JSONObject(get(url, ua = "curl/8.5"))
        val area = j.optJSONArray("nearest_area")?.optJSONObject(0)
        val areaName = area?.optJSONArray("areaName")?.optJSONObject(0)?.optString("value").orEmpty()
        val shown = place.ifBlank { areaName }
        fun desc(o: JSONObject): String =
            (o.optJSONArray("lang_$lang") ?: o.optJSONArray("weatherDesc"))?.optJSONObject(0)?.optString("value").orEmpty()
        val de = lang == "de"
        val sb = StringBuilder("Weather for $shown (wttr.in, fetched ${SimpleDateFormat("HH:mm", Locale.US).format(Date())}).\n")
        var nowSpoken = ""
        j.optJSONArray("current_condition")?.optJSONObject(0)?.let { c ->
            sb.append("Now: ${c.optString("temp_C")} °C (feels like ${c.optString("FeelsLikeC")} °C), ${desc(c)}, ")
                .append("wind ${c.optString("windspeedKmph")} km/h, humidity ${c.optString("humidity")} %.\n")
            nowSpoken = if (de) "In $shown hat es jetzt ${c.optString("temp_C")} Grad, ${desc(c).lowercase(Locale.GERMAN)}."
            else "In $shown it's ${c.optString("temp_C")} degrees now, ${desc(c).lowercase(Locale.ENGLISH)}."
        }
        val days = j.optJSONArray("weather")
        val names = listOf("Today", "Tomorrow", "Day after tomorrow")
        val spokenNames = if (de) listOf("Heute", "Morgen", "Übermorgen") else listOf("Today", "Tomorrow", "The day after tomorrow")
        var daySpoken = ""
        for (i in 0 until minOf(3, days?.length() ?: 0)) {
            val d = days!!.getJSONObject(i)
            val hourly = d.optJSONArray("hourly")
            var rain = 0; var snow = 0; var noon = ""
            for (h in 0 until (hourly?.length() ?: 0)) {
                val o = hourly!!.getJSONObject(h)
                rain = maxOf(rain, o.optString("chanceofrain").toIntOrNull() ?: 0)
                snow = maxOf(snow, o.optString("chanceofsnow").toIntOrNull() ?: 0)
                if (o.optString("time") == "1200") noon = desc(o)
            }
            sb.append("${names[i]}${if (i == day) " (asked)" else ""}: ${d.optString("mintempC")} to ${d.optString("maxtempC")} °C, $noon, ")
                .append("chance of rain $rain %, chance of snow $snow %.\n")
            if (i == day) {
                val (lo, hi) = d.optString("mintempC") to d.optString("maxtempC")
                val wet = when {
                    snow >= 30 -> if (de) " Schneewahrscheinlichkeit $snow Prozent." else " $snow percent chance of snow."
                    else -> if (de) " Regenwahrscheinlichkeit $rain Prozent." else " $rain percent chance of rain."
                }
                daySpoken = if (de) "${spokenNames[i]}${if (day > 0) " in $shown" else ""}: $lo bis $hi Grad, ${noon.lowercase(Locale.GERMAN)}.$wet"
                else "${spokenNames[i]}${if (day > 0) " in $shown" else ""}: $lo to $hi degrees, ${noon.lowercase(Locale.ENGLISH)}.$wet"
            }
        }
        val spoken = (if (day == 0) "$nowSpoken $daySpoken" else daySpoken).trim().replace(", .", ".").ifBlank { null }
        return Findings(Kind.WEATHER, sb.toString(), listOf(Source("wttr.in – $shown", "https://wttr.in/${URLEncoder.encode(place, "UTF-8")}")), spoken)
    }

    // ---------------------------------------------------------------- news

    private fun news(language: String): Findings {
        val (feed, home, name) = if (language == "en") Triple("https://feeds.bbci.co.uk/news/rss.xml", "https://www.bbc.com/news", "BBC News")
        else Triple("https://rss.orf.at/news.xml", "https://orf.at", "ORF")
        val xml = get(feed)
        val items = Regex("""<item[\s>].*?</item>""", RegexOption.DOT_MATCHES_ALL).findAll(xml).take(8).mapNotNull { m ->
            val t = Regex("""<title>(.*?)</title>""", RegexOption.DOT_MATCHES_ALL).find(m.value)?.groupValues?.get(1)?.let(::clean) ?: return@mapNotNull null
            val l = Regex("""<link>(.*?)</link>""", RegexOption.DOT_MATCHES_ALL).find(m.value)?.groupValues?.get(1)?.let(::clean).orEmpty()
            Source(t, l)
        }.toList()
        require(items.isNotEmpty()) { "no headlines in $feed" }
        val text = "Current headlines from $name (fetched ${SimpleDateFormat("HH:mm", Locale.US).format(Date())}):\n" +
            items.joinToString("\n") { "- ${it.title}" }
        val spoken = (if (language == "en") "The top headlines from $name: " else "Die wichtigsten Schlagzeilen von $name: ") +
            items.take(4).joinToString(" ") { it.title.trimEnd('.', ' ') + "." }
        return Findings(Kind.NEWS, text, listOf(Source(name, home)) + items.take(3), spoken)
    }

    // ---------------------------------------------------------------- search

    private data class Hit(val title: String, val url: String, val snippet: String)

    private suspend fun search(q: String, language: String, searxngUrl: String): Findings {
        val hits = (if (searxngUrl.isNotBlank()) runCatching { searxng(searxngUrl, q, language) }
            .onFailure { TLog.w("Web", "SearXNG failed, using DuckDuckGo: ${it.message}") }.getOrNull() else null)
            ?.takeIf { it.isNotEmpty() }
            ?: runCatching { duckDuckGo(q, language) }.onFailure { TLog.w("Web", "DuckDuckGo failed: ${it.message}") }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: runCatching { wikipedia(q, language) }.onFailure { TLog.w("Web", "Wikipedia failed: ${it.message}") }.getOrNull()?.also { TLog.i("Web", "search fell back to Wikipedia") }
            ?: emptyList()
        require(hits.isNotEmpty()) { "no search results for \"$q\"" }
        // readable text of the two best pages, fetched in parallel; snippets alone if a page fails
        val pages = coroutineScope {
            hits.take(2).map { h -> async(Dispatchers.IO) { withTimeoutOrNull(5_000) { runCatching { pageText(h.url) }.getOrNull() } } }.awaitAll()
        }
        val sb = StringBuilder("Web search for \"$q\" (fetched ${SimpleDateFormat("HH:mm", Locale.US).format(Date())}).\n")
        hits.take(5).forEachIndexed { i, h ->
            sb.append("[${i + 1}] ${h.title}: ${h.snippet}\n")
            pages.getOrNull(i)?.takeIf { it.length > 80 }?.let { sb.append("    Page text: ${it.take(1200)}\n") }
        }
        return Findings(Kind.SEARCH, sb.toString(), hits.take(3).map { Source(it.title, it.url) })
    }

    private fun duckDuckGo(q: String, language: String): List<Hit> {
        val kl = if (language == "en") "us-en" else "at-de"
        val html = post("https://html.duckduckgo.com/html/", "q=${URLEncoder.encode(q, "UTF-8")}&kl=$kl")
        val blocks = html.split("class=\"result results_links").drop(1)
        return blocks.mapNotNull { b ->
            if ("result--ad" in b.take(200)) return@mapNotNull null
            val a = Regex("""class="result__a"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).find(b) ?: return@mapNotNull null
            var url = a.groupValues[1].replace("&amp;", "&")
            if ("uddg=" in url) url = URLDecoder.decode(url.substringAfter("uddg=").substringBefore("&"), "UTF-8")
            if (url.startsWith("//")) url = "https:$url"
            if ("duckduckgo.com/y.js" in url) return@mapNotNull null
            val snip = Regex("""class="result__snippet"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).find(b)?.groupValues?.get(1).orEmpty()
            Hit(clean(a.groupValues[2]), url, clean(snip))
        }.take(6)
    }

    /** Wikipedia full-text search plus the intro of the best articles; no key, rarely rate-limited. */
    private fun wikipedia(q: String, language: String): List<Hit> {
        val host = "https://${if (language == "en") "en" else "de"}.wikipedia.org"
        val j = JSONObject(get("$host/w/api.php?action=query&list=search&format=json&srlimit=3&srsearch=${URLEncoder.encode(q, "UTF-8")}"))
        val r = j.optJSONObject("query")?.optJSONArray("search") ?: return emptyList()
        return (0 until r.length()).map { i ->
            val title = r.getJSONObject(i).optString("title")
            val enc = URLEncoder.encode(title.replace(' ', '_'), "UTF-8")
            val intro = runCatching { JSONObject(get("$host/api/rest_v1/page/summary/$enc")).optString("extract") }
                .getOrDefault(clean(r.getJSONObject(i).optString("snippet")))
            Hit("$title – Wikipedia", "$host/wiki/$enc", intro.take(600))
        }
    }

    private fun searxng(base: String, q: String, language: String): List<Hit> {
        val j = JSONObject(get("${base.trimEnd('/')}/search?format=json&language=${if (language == "en") "en" else "de"}&q=${URLEncoder.encode(q, "UTF-8")}"))
        val r = j.optJSONArray("results") ?: return emptyList()
        return (0 until minOf(6, r.length())).map { i ->
            val o = r.getJSONObject(i); Hit(o.optString("title"), o.optString("url"), o.optString("content"))
        }
    }

    /** The paragraphs of a page as plain text. */
    private fun pageText(url: String): String {
        val html = get(url, max = 400_000)
        val body = html.replace(Regex("""<(script|style|noscript|svg|nav|header|footer|form)[\s>].*?</\1>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), " ")
        val paras = Regex("""<p[\s>](.*?)</p>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).findAll(body)
            .map { clean(it.groupValues[1]) }.filter { it.length > 40 }.toList()
        return (if (paras.isNotEmpty()) paras.joinToString(" ") else clean(body)).take(2000)
    }

    // ---------------------------------------------------------------- http + text helpers

    fun clean(s: String): String = s
        .replace(Regex("<!\\[CDATA\\[(.*?)]]>", RegexOption.DOT_MATCHES_ALL), "$1")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#x27;", "'").replace("&#39;", "'")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
        .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: "" }
        .replace(Regex("\\s+"), " ").trim()

    private fun open(url: String, ua: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 5_000; readTimeout = 6_000; instanceFollowRedirects = true
        setRequestProperty("User-Agent", ua)
        setRequestProperty("Accept-Language", "de-AT,de;q=0.9,en;q=0.8")
    }

    private fun read(c: HttpURLConnection, max: Int): String {
        val code = c.responseCode
        require(code in 200..299) { "HTTP $code from ${c.url.host}" }
        return c.inputStream.use { ins ->
            val buf = java.io.ByteArrayOutputStream(); val b = ByteArray(16_384)
            while (buf.size() < max) { val n = ins.read(b); if (n < 0) break; buf.write(b, 0, n) }
            buf.toString("UTF-8")
        }.also { c.disconnect() }
    }

    private fun get(url: String, ua: String = UA, max: Int = 1_000_000): String = read(open(url, ua), max)

    private fun post(url: String, form: String): String {
        val c = open(url, UA)
        c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.outputStream.use { it.write(form.toByteArray()) }
        return read(c, 1_000_000)
    }

    /** System message that puts [f] into the prompt. */
    fun contextMessage(f: Findings, language: String): String {
        val de = language != "en"
        if (f.failed) return if (de)
            "WICHTIG: Für diese Frage braucht es aktuelle Informationen aus dem Internet, aber die Suche ist gerade fehlgeschlagen. " +
                "Sag dem Nutzer in einem kurzen Satz auf Deutsch, dass du es gerade nicht nachschauen konntest. Erfinde KEINE Antwort, keine Namen und keine Zahlen."
        else "IMPORTANT: This question needs current information from the internet, but the search just failed. " +
            "Tell the user in one short sentence that you couldn't look it up right now. Do NOT make up an answer, names or numbers."
        return (if (de)
            "Hier sind gerade eben aus dem Internet geholte Informationen. Antworte NUR auf Grundlage dieser Informationen, sie sind aktueller als dein Wissen. " +
                "Antworte auf Deutsch in ein bis zwei kurzen gesprochenen Sätzen. Übernimm Namen und Zahlen genau so, wie sie dastehen. " +
                "Lies keine Webadressen oder Quellennummern vor. Wenn die Informationen die Frage nicht beantworten, sag das ehrlich.\n\n"
        else "Live information fetched from the internet just now. Answer ONLY from it; it is more current than your own knowledge. " +
            "Answer in English in one or two short spoken sentences. Copy names and numbers exactly. " +
            "Do not read out web addresses or source numbers. If the information does not answer the question, say so honestly.\n\n") + f.text.take(5000)
    }
}
