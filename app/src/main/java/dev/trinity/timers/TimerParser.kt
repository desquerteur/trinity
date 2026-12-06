package dev.trinity.timers

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** One timer, alarm or reminder on this phone. */
data class TimerItem(
    val id: String,
    /** "timer", "alarm" or "reminder" */
    val kind: String,
    /** Timers: their name ("Nudeltimer", "Timer für die Nudeln", may be empty). Reminders: what to remember. */
    val label: String,
    val fireAt: Long,
    /** Length of a timer or of a relative alarm/reminder ("in 20 Minuten"); 0 when set to a clock time. */
    val durationMs: Long,
    val createdAt: Long,
)

/**
 * Deterministic understanding of timer, alarm and reminder requests in German and English:
 * "Stell einen Timer auf 10 Minuten", "Erinnere mich morgen um 8 an den Müll", "Weck mich um halb 7",
 * "Welche Timer laufen?", "Lösch den Nudeltimer", "Stopp". Small local models are unreliable at tool
 * calls, and a timer must work every time, so none of this goes through the LLM.
 */
object TimerParser {
    sealed class Cmd {
        data class Set(val kind: String, val label: String, val fireAt: Long, val durationMs: Long, val connector: String = "") : Cmd()
        /** A timer/alarm/reminder without a time: Trinity asks, the next utterance completes it. */
        data class NeedTime(val kind: String, val label: String, val connector: String = "") : Cmd()
        data class Cancel(val all: Boolean, val kind: String?, val words: List<String>) : Cmd()
        data class ListAll(val kind: String?) : Cmd()
        data object Stop : Cmd()
    }

    private const val SEC = 1000.0
    private const val MIN = 60_000.0
    private const val HOUR = 3_600_000.0

    // ------------------------------------------------------------------ numbers and durations

    private val NUM_WORDS: Map<String, Double> = buildMap {
        val de = listOf("ein", "zwei", "drei", "vier", "fünf", "sechs", "sieben", "acht", "neun")
        listOf("ein", "eins", "eine", "einen", "einer", "einem").forEach { put(it, 1.0) }
        de.forEachIndexed { i, w -> if (i > 0) put(w, i + 1.0) }
        listOf("zehn", "elf", "zwölf", "dreizehn", "vierzehn", "fünfzehn", "sechzehn", "siebzehn", "achtzehn", "neunzehn")
            .forEachIndexed { i, w -> put(w, 10.0 + i) }
        mapOf("zwanzig" to 20, "dreißig" to 30, "dreissig" to 30, "vierzig" to 40, "fünfzig" to 50, "sechzig" to 60, "neunzig" to 90).forEach { (w, v) ->
            put(w, v.toDouble()); de.forEachIndexed { i, u -> put("${u}und$w", v + i + 1.0) }
        }
        put("anderthalb", 1.5); put("eineinhalb", 1.5)
        de.drop(1).forEachIndexed { i, u -> put("${u}einhalb", i + 2.5) }
        val en = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine")
        en.forEachIndexed { i, w -> put(w, i + 1.0) }
        listOf("ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
            .forEachIndexed { i, w -> put(w, 10.0 + i) }
        mapOf("twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "ninety" to 90).forEach { (w, v) ->
            put(w, v.toDouble()); en.forEachIndexed { i, u -> put("$w $u", v + i + 1.0) }
        }
        put("a", 1.0); put("an", 1.0)
    }
    private val NUM = "(\\d+(?:[.,]\\d+)?|" + NUM_WORDS.keys.sortedByDescending { it.length }.joinToString("|") + ")"
    private val HOURW = "(\\d{1,2}|" + NUM_WORDS.filter { (k, v) -> v % 1.0 == 0.0 && v in 1.0..24.0 && k !in setOf("a", "an", "eine", "einen", "einer", "einem") }
        .keys.sortedByDescending { it.length }.joinToString("|") + ")"
    private const val UNIT = "(sekunden|sekunde|sek|seconds|second|secs|sec|minuten|minute|minutes|mins|min|stunden|stunde|std|hours|hour|hrs|hr)"
    private const val NO_UNIT = "(?!\\s*(?:sekunde|sek|second|sec|minute|min|stunde|std|hour|hr|tag|day|mal|times))"
    private const val PRE1 = "(?:(?:eine[rnm]?|a)\\s+)?"
    private val SEG = Regex(
        "\\b(?:$PRE1(dreiviertel\\s*stunde|three quarters? of an hour)|$PRE1(viertel\\s*stunde|quarter (?:of an )?hour)|" +
            "$PRE1(halbe[nr]?\\s+stunde|half an hour|half hour)|$NUM\\s*$UNIT(\\s+and a half)?)\\b"
    )

    private class Dur(val ms: Long, val range: IntRange)

    private fun num(s: String) = s.replace(',', '.').toDoubleOrNull() ?: NUM_WORDS[s] ?: 0.0

    private fun unitMs(u: String) = when {
        u.startsWith("st") || u.startsWith("h") -> HOUR
        u.startsWith("m") -> MIN
        else -> SEC
    }

    private fun segMs(m: MatchResult): Double {
        val g = m.groupValues
        return when {
            g[1].isNotEmpty() -> 45 * MIN
            g[2].isNotEmpty() -> 15 * MIN
            g[3].isNotEmpty() -> 30 * MIN
            else -> unitMs(g[5]).let { u -> num(g[4]) * u + (if (g[6].isNotEmpty()) u / 2 else 0.0) }
        }
    }

    /** The first run of duration pieces ("1 Stunde und 30 Minuten"), with a leading "in"/"auf"/"für". */
    private fun duration(t: String): Dur? {
        val all = SEG.findAll(t).toList()
        if (all.isEmpty()) return null
        var total = segMs(all[0])
        var first = all[0].range.first
        var last = all[0].range.last
        for (m in all.drop(1)) {
            val gap = t.substring(last + 1, m.range.first).trim()
            if (gap.isEmpty() || gap == "und" || gap == "and") { total += segMs(m); last = m.range.last } else break
        }
        Regex("\\b(?:in|nach|after|für|for|auf|von|of)\\s+$").find(t.substring(0, first))?.let { first = it.range.first }
        return if (total >= SEC) Dur(total.toLong(), first..last) else null
    }

    // ------------------------------------------------------------------ clock times, days, parts of the day

    private class Clock(val h: Int, val m: Int, val ampm: Int, val range: IntRange)

    private fun hourOf(s: String): Int = s.toIntOrNull() ?: NUM_WORDS[s]?.toInt() ?: -1
    private fun prev(h: Int) = if (h - 1 <= 0) 12 else h - 1
    private fun ap(s: String) = when (s) { "am" -> 1; "pm" -> 2; else -> 0 }
    private fun mins(a: String, b: String) = a.ifEmpty { b }.toIntOrNull() ?: 0
    private fun c(h: Int, m: Int, ampm: Int, r: MatchResult): Clock? = if (h in 0..24 && m in 0..59) Clock(h, m, ampm, r.range) else null

    private const val AMPM = "(?:\\s*(am|pm)\\b)?"
    private val CLOCKS: List<Pair<Regex, (MatchResult) -> Clock?>> = listOf(
        Regex("\\b(?:(?:um|gegen|für|auf)\\s+)?halb\\s+$HOURW\\b(?:\\s*uhr)?") to { m: MatchResult -> c(prev(hourOf(m.groupValues[1])), 30, 0, m) },
        Regex("\\b(?:(?:um|gegen|für|auf)\\s+)?(?:dreiviertel|drei viertel)\\s+$HOURW\\b(?:\\s*uhr)?") to { m: MatchResult -> c(prev(hourOf(m.groupValues[1])), 45, 0, m) },
        Regex("\\b(?:(?:um|gegen|für|auf)\\s+)?viertel\\s+vor\\s+$HOURW\\b(?:\\s*uhr)?") to { m: MatchResult -> c(prev(hourOf(m.groupValues[1])), 45, 0, m) },
        Regex("\\b(?:(?:um|gegen|für|auf)\\s+)?viertel\\s+nach\\s+$HOURW\\b(?:\\s*uhr)?") to { m: MatchResult -> c(hourOf(m.groupValues[1]), 15, 0, m) },
        Regex("\\b(?:(?:um|gegen|für|auf)\\s+)?viertel\\s+$HOURW\\b(?:\\s*uhr)?") to { m: MatchResult -> c(prev(hourOf(m.groupValues[1])), 15, 0, m) },
        Regex("\\b(?:at\\s+)?(?:a\\s+)?quarter\\s+past\\s+$HOURW\\b$AMPM") to { m: MatchResult -> c(hourOf(m.groupValues[1]), 15, ap(m.groupValues[2]), m) },
        Regex("\\b(?:at\\s+)?(?:a\\s+)?quarter\\s+to\\s+$HOURW\\b$AMPM") to { m: MatchResult -> c(prev(hourOf(m.groupValues[1])), 45, ap(m.groupValues[2]), m) },
        Regex("\\b(?:at\\s+)?half\\s+past\\s+$HOURW\\b$AMPM") to { m: MatchResult -> c(hourOf(m.groupValues[1]), 30, ap(m.groupValues[2]), m) },
        Regex("\\b(?:(?:um|at|gegen)\\s+)?(mitternacht|midnight)\\b") to { m: MatchResult -> c(24, 0, 0, m) },
        Regex("\\b(?:(?:um|at|gegen)\\s+)?(noon|midday)\\b") to { m: MatchResult -> c(12, 0, 0, m) },
        Regex("\\b(?:um|at|gegen)\\s+$HOURW\\b$NO_UNIT(?::(\\d{2}))?(?:\\s*(?:uhr|o'?clock)(?:\\s+(\\d{1,2})\\b$NO_UNIT)?)?$AMPM") to
            { m: MatchResult -> c(hourOf(m.groupValues[1]), mins(m.groupValues[2], m.groupValues[3]), ap(m.groupValues[4]), m) },
        Regex("\\b(?:für|for|auf)\\s+(\\d{1,2})\\b$NO_UNIT(?::(\\d{2}))?(?:\\s*(?:uhr|o'?clock)(?:\\s+(\\d{1,2})\\b$NO_UNIT)?)?$AMPM") to
            { m: MatchResult -> c(m.groupValues[1].toInt(), mins(m.groupValues[2], m.groupValues[3]), ap(m.groupValues[4]), m) },
        Regex("\\b(\\d{1,2}):(\\d{2})\\b$AMPM") to { m: MatchResult -> c(m.groupValues[1].toInt(), m.groupValues[2].toInt(), ap(m.groupValues[3]), m) },
        Regex("\\b(\\d{1,2})\\s*(?:uhr|o'?clock)(?:\\s+(\\d{1,2})\\b$NO_UNIT)?$AMPM") to
            { m: MatchResult -> c(m.groupValues[1].toInt(), mins("", m.groupValues[2]), ap(m.groupValues[3]), m) },
        Regex("\\b(\\d{1,2})\\s*(am|pm)\\b") to { m: MatchResult -> c(m.groupValues[1].toInt(), 0, ap(m.groupValues[2]), m) },
    )

    private fun clock(t: String): Clock? = CLOCKS.firstNotNullOfOrNull { (re, f) -> re.find(t)?.let(f) }

    private class Day(val offset: Int = -1, val weekday: Int = -1, val month: Int = -1, val dom: Int = -1)

    private val WD_DE = listOf("sonntag", "montag", "dienstag", "mittwoch", "donnerstag", "freitag", "samstag")
    private val WD_EN = listOf("sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday")
    private val MO_DE = listOf("januar", "februar", "märz", "april", "mai", "juni", "juli", "august", "september", "oktober", "november", "dezember")
    private val MO_EN = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december")
    private val D_AFTER = Regex("\\b(?:the\\s+)?(übermorgen|uebermorgen|day after tomorrow)\\b")
    private val D_TOMORROW = Regex("(?<!am |heute )\\bmorgen\\b|\\btomorrow\\b")
    private val D_TODAY = Regex("\\b(heute|today|tonight)\\b")
    private val D_WEEKDAY = Regex("\\b(?:(?:am|nächsten|nächste|kommenden|kommender|on|next|this)\\s+)?(${(WD_DE + WD_EN).joinToString("|")})\\b")
    private val D_DATE = Regex("\\b(?:(?:am|on)\\s+)?(\\d{1,2})\\s+(${(MO_DE + MO_EN + "jänner").joinToString("|")})\\b")
    private val D_DATE_EN = Regex("\\b(?:on\\s+)?(${MO_EN.joinToString("|")})\\s+(\\d{1,2})(?:st|nd|rd|th)?\\b")

    private fun monthOf(s: String) = if (s == "jänner") 0 else MO_DE.indexOf(s).takeIf { it >= 0 } ?: MO_EN.indexOf(s)

    private fun day(t: String, spans: MutableList<IntRange>): Day? {
        D_AFTER.find(t)?.let { spans += it.range; return Day(offset = 2) }
        D_TOMORROW.find(t)?.let { spans += it.range; return Day(offset = 1) }
        D_WEEKDAY.find(t)?.let { m: MatchResult ->
            spans += m.range
            val w = m.groupValues[1]
            return Day(weekday = (WD_DE.indexOf(w).takeIf { it >= 0 } ?: WD_EN.indexOf(w)) + 1) // Calendar.SUNDAY == 1
        }
        D_DATE.find(t)?.let { m: MatchResult -> spans += m.range; return Day(month = monthOf(m.groupValues[2]), dom = m.groupValues[1].toInt()) }
        D_DATE_EN.find(t)?.let { m: MatchResult -> spans += m.range; return Day(month = monthOf(m.groupValues[1]), dom = m.groupValues[2].toInt()) }
        D_TODAY.find(t)?.let { spans += it.range; return Day(offset = 0) }
        return null
    }

    private val AM = Regex("\\b(heute morgen|am morgen|in der früh|morgens|früh|vormittags|am vormittag|vormittag|in the morning|this morning)\\b")
    private val PM = Regex("\\b(heute abend|am abend|abends|am nachmittag|nachmittags|nachmittag|mittags|zu mittag|in the evening|in the afternoon|this evening|this afternoon|tonight|at night)\\b")

    /** Absolute time named in [t] ("morgen um 8", "um halb 7", "am Montag abends"), or null. */
    private fun resolve(t: String, now: Long, kind: String, spans: MutableList<IntRange>): Long? {
        val clock = clock(t)?.also { spans += it.range }
        val day = day(t, spans)
        val am = AM.find(t)?.also { spans += it.range }
        val pm = PM.find(t)?.also { spans += it.range }
        if (clock == null && day == null && am == null && pm == null) return null
        val cal = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        var h: Int
        val m: Int
        if (clock != null) {
            h = clock.h; m = clock.m
            if ((clock.ampm == 2 || (clock.ampm == 0 && pm != null)) && h < 12) h += 12
            if (clock.ampm == 1 && h == 12) h = 0
        } else {
            m = 0
            h = when {
                pm != null -> pm.value.let { v -> when { "nachmittag" in v || "afternoon" in v -> 15; "mittag" in v -> 12; "night" in v -> 21; else -> 19 } }
                am != null -> if ("vormittag" in am.value) 10 else 8
                else -> 9
            }
        }
        var addDays = 0
        if (h >= 24) { h -= 24; addDays = 1 }
        when {
            day == null -> {}
            day.offset >= 0 -> cal.add(Calendar.DAY_OF_MONTH, day.offset)
            day.weekday >= 0 -> cal.add(Calendar.DAY_OF_MONTH, (day.weekday - cal.get(Calendar.DAY_OF_WEEK) + 7) % 7)
            day.month >= 0 -> { cal.set(Calendar.DAY_OF_MONTH, 1); cal.set(Calendar.MONTH, day.month); cal.set(Calendar.DAY_OF_MONTH, day.dom.coerceIn(1, 31)) }
        }
        cal.add(Calendar.DAY_OF_MONTH, addDays)
        cal.set(Calendar.HOUR_OF_DAY, h); cal.set(Calendar.MINUTE, m)
        // "um 8" without am/pm: the next 8 o'clock that is still ahead (20:00 when it is already 10:47)
        val ambiguous = clock != null && clock.ampm == 0 && am == null && pm == null && clock.h in 1..11
        val todayish = day == null || day.offset == 0
        if (todayish && cal.timeInMillis <= now) {
            if (ambiguous && kind != "alarm" && cal.timeInMillis + 12 * HOUR.toLong() > now) cal.add(Calendar.HOUR_OF_DAY, 12)
            else if (day == null) cal.add(Calendar.DAY_OF_MONTH, 1)
        } else if (!todayish && ambiguous && kind == "reminder" && clock!!.h in 1..5) cal.add(Calendar.HOUR_OF_DAY, 12) // "morgen um 3" = 15:00
        if (cal.timeInMillis <= now) when {
            day != null && day.weekday >= 0 -> cal.add(Calendar.DAY_OF_MONTH, 7)
            day != null && day.month >= 0 -> cal.add(Calendar.YEAR, 1)
            else -> cal.add(Calendar.DAY_OF_MONTH, 1)
        }
        return cal.timeInMillis
    }

    // ------------------------------------------------------------------ intents

    private val STOP_RINGING = Regex("\\b(stopp?|halt|aus|ruhe|still|leise|genug|schluss|danke|ok|okay|aufhören|hör auf|wach|stop it|enough|quiet|shut up|thanks|thank you|dismiss|i'?m up|i'?m awake)\\b")
    private val BARE_STOP = setOf("stop", "stopp", "halt", "ruhe", "sei still", "sei ruhig", "aufhören", "hör auf", "stop it", "be quiet", "quiet")
    private val OBJ = Regex("\\b(timers?|[a-zäöüß]+timer|countdown|eieruhr|erinnerung(?:en)?|reminders?|wecker|alarms?)\\b")
    private val LIST = Regex("\\b(welche[rns]?|wie viele|wieviele|wie lange|wie viel zeit|wieviel zeit|wann|läuft|laufen|hab ich|habe ich|gibt es|zeig\\w*|liste|what|which|how long|how much time|any|list|show|when|do i have|is there|are there)\\b")
    private val LIST_Q = Regex("\\b(welche[rns]?|wie lange|wie viel zeit|wieviel zeit|wann|how long|how much time|which|what|when|list|show|zeig\\w*)\\b")
    private val LIST_BARE =Regex("(wie lange (noch|dauert es noch)|wie viel zeit (ist )?noch|wieviel zeit (ist )?noch|how much (time )?(is )?left|how long left|how much longer)")
    private val CANCEL_VERB = Regex("\\b(lösch\\w*|losch\\w*|entfern\\w*|stopp\\w*|stop|beend\\w*|abbrech\\w*|brich\\w*|storn\\w*|cancel\\w*|delete|remove|clear|ausschalten|abschalten|turn off|switch off|dismiss)\\b")
    private val CANCEL_AUS = Regex("\\b(mach|schalt)\\w*\\b.*\\baus$")
    private val ALL = Regex("\\b(alle|sämtliche|all|every)\\b")
    private val QUESTION = Regex("^(was ist|was sind|was bedeutet|wie funktioniert|wie geht|warum|wieso|what is|what's a|what are|how does|how do|why)\\b")
    private val REMIND = Regex(
        "\\b(erinnere|erinner|erinnern)\\s+(?:\\S+\\s+){0,4}?(mich|uns)\\b|\\b(mich|uns)\\s+(?:\\S+\\s+){0,7}?(erinnern|erinnere)\\b|\\bremind\\s+(me|us)\\b"
    )
    private val SET_VERB = Regex("\\b(stell\\w*|setz\\w*|start\\w*|mach\\w*|erstell\\w*|leg\\w*|brauch\\w*|möchte|will|hätte gern|set|create|make|add|need|want)\\b")
    private val WAKE = Regex("\\bweck\\w*\\s+(?:\\S+\\s+){0,3}?(mich|uns)\\b|\\b(mich|uns)\\s+(?:\\S+\\s+){0,5}?(wecken|aufwecken)\\b|\\bwake (?:me|us)\\b|\\bwake up call\\b")
    private val TIMER = Regex("\\b(timer|[a-zäöüß]+timer|countdown|eieruhr)\\b")
    private val BESCHEID = Regex("\\b(sag|gib)\\s+mir\\s+(?:\\S+\\s+){0,6}?bescheid\\b|\\b(let me know|tell me)\\s+in\\b")

    /** Text with punctuation removed but its case kept (labels keep "Müll"); match on a lower-case copy. */
    fun normalize(raw: String): String = raw
        .replace(Regex("(?i)\\b([ap])\\.\\s?m\\.?"), "$1m")
        .replace(Regex("(?<=\\d)\\.(?=\\d{2}\\b)"), ":")
        .replace(Regex("[-–—_/]"), " ")
        .replace(Regex("(?<!\\d):|:(?!\\d)"), " ")
        .replace(Regex("(?<!\\d),|,(?!\\d)"), " ")
        .replace(Regex("(?<!\\d)\\.|\\.(?!\\d)"), " ")
        .replace(Regex("[?!;\"„“”«»()]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    private fun kindOf(word: String) = when {
        "erinner" in word || "remind" in word -> "reminder"
        "wecker" in word || "alarm" in word -> "alarm"
        else -> "timer"
    }

    private val STOPWORDS = setOf(
        "bitte", "please", "alle", "den", "die", "das", "der", "dem", "meinen", "meine", "mein", "deinen", "the", "my", "all", "your",
        "timer", "timers", "luna", "trinity", "hallo", "kannst", "könntest", "noch", "jetzt", "gerade", "laufenden", "aktuellen",
        "erinnerung", "erinnerungen", "wecker", "alarm", "alarms", "reminder", "reminders", "für", "for", "mach", "machen", "schalt",
    )

    private fun words(t: String): List<String> = t.split(' ')
        .map { w -> if (w.length > 6 && w.endsWith("timer")) w.removeSuffix("timer") else w }
        .filter { it.length >= 4 && it !in STOPWORDS && !CANCEL_VERB.matches(it) }

    private fun nameRe(name: String) =
        Regex("^(?:(?:hey|hallo|hi|ok|okay)\\s+)?(?:${Regex.escape(name.lowercase(Locale.ROOT).ifBlank { "luna" })}|luna|trinity)\\b\\s*")

    /**
     * What [raw] asks for, or null if it is not about timers, alarms or reminders (then the LLM
     * answers). [ringing]: a timer is ringing right now, so "Stopp" / "Danke" / "Aus" silences it.
     */
    fun parse(raw: String, now: Long, ringing: Boolean = false, hasItems: Boolean = false, name: String = "Luna"): Cmd? {
        val cased = normalize(raw)
        val t = cased.lowercase(Locale.ROOT)
        val src = if (t.length == cased.length) cased else t
        val bare = t.replace(nameRe(name), "").trim()
        if (bare.isEmpty()) return null
        if (ringing && (STOP_RINGING.containsMatchIn(bare) || CANCEL_VERB.containsMatchIn(bare))) return Cmd.Stop
        if (bare in BARE_STOP) return Cmd.Stop
        val obj = OBJ.find(t)
        val kind = obj?.let { kindOf(it.value) }
        if (obj != null && (CANCEL_VERB.containsMatchIn(t) || CANCEL_AUS.containsMatchIn(t))) return Cmd.Cancel(ALL.containsMatchIn(t), kind, words(t))
        if (obj != null && LIST.containsMatchIn(t) && !SET_VERB.containsMatchIn(t) && !REMIND.containsMatchIn(t) &&
            (duration(t) == null || LIST_Q.containsMatchIn(t))) return Cmd.ListAll(kind)
        if (hasItems && LIST_BARE.matches(bare)) return Cmd.ListAll(null)
        if (QUESTION.containsMatchIn(bare)) return null
        if (REMIND.containsMatchIn(t) || (Regex("\\b(erinnerung|reminder)\\b").containsMatchIn(t) && SET_VERB.containsMatchIn(t))) return reminder(t, src, now, name)
        if (WAKE.containsMatchIn(t) || (Regex("\\b(wecker|alarm)\\b").containsMatchIn(t) && (SET_VERB.containsMatchIn(t) || clock(t) != null))) return alarm(t, now)
        if (TIMER.containsMatchIn(t) || BESCHEID.containsMatchIn(t)) return timer(t, src, now)
        return null
    }

    /** Completes a request that had no time yet with the next utterance ("in 10 Minuten", "morgen um 8"). */
    fun completeTime(raw: String, now: Long, need: Cmd.NeedTime): Cmd.Set? {
        val t = normalize(raw).lowercase(Locale.ROOT)
        val d = duration(t)
        if (need.kind == "timer") return d?.takeIf { it.ms <= 24 * HOUR }?.let { Cmd.Set("timer", need.label, now + it.ms, it.ms) }
        if (d != null && clock(t) == null && day(t, mutableListOf()) == null) return Cmd.Set(need.kind, need.label, now + d.ms, d.ms, need.connector)
        val at = resolve(t, now, need.kind, mutableListOf()) ?: return null
        return Cmd.Set(need.kind, need.label, at, 0, need.connector)
    }

    private fun relative(t: String, d: Dur?) = d != null && Regex("^(in|nach|after)\\s").containsMatchIn(t.substring(d.range.first))

    private fun timer(t: String, src: String, now: Long): Cmd? {
        val d = duration(t)
        val label = timerLabel(t, src, d?.range)
        if (d == null) {
            // "Timer auf 5" means minutes; "Timer auf 7 Uhr" is really an alarm
            Regex("\\b(?:auf|für|for)\\s+(\\d{1,3})\\b(?!\\s*(?::|uhr|o'?clock|am\\b|pm\\b))").find(t)?.let { m: MatchResult ->
                val ms = m.groupValues[1].toLong() * MIN.toLong()
                if (ms in 60_000L..(24 * HOUR).toLong()) return Cmd.Set("timer", label, now + ms, ms)
            }
            if (clock(t) != null) resolve(t, now, "alarm", mutableListOf())?.let { return Cmd.Set("alarm", "", it, 0) }
            return if (TIMER.containsMatchIn(t) && SET_VERB.containsMatchIn(t)) Cmd.NeedTime("timer", label) else null
        }
        if (d.ms > 24 * HOUR) return null
        return Cmd.Set("timer", label, now + d.ms, d.ms)
    }

    private val COMPOUND = Regex("\\b([a-zäöüß]{3,})timer\\b")
    private val NOT_A_NAME = setOf(
        "a", "an", "the", "my", "one", "this", "that", "new", "minute", "minutes", "second", "seconds", "hour", "hours", "ein", "eine", "einen",
        "einem", "den", "der", "die", "das", "dem", "neuen", "neuer", "meinen", "deinen", "kurzen", "set", "start", "stell", "starte", "mach",
        "setz", "minuten", "sekunden", "stunden", "küchen", "count", "koch", "eier", "kitchen", "egg", "einfachen", "your",
        "stelle", "setze", "mache", "bitte", "noch", "luna", "trinity", "hey", "please", "kurzer", "another", "second", "und", "and",
    )

    /** "Nudeltimer", "Timer für die Nudeln", "pasta timer", "timer for the pasta" - or "" for a plain timer. */
    private fun timerLabel(t: String, src: String, dur: IntRange?): String {
        COMPOUND.find(t)?.let { m: MatchResult ->
            val p = m.groupValues[1]
            if (p !in NOT_A_NAME) return src.substring(m.range).replaceFirstChar { it.uppercase() }
        }
        Regex("\\b([a-z]{3,})\\s+timer\\b").find(t)?.let { m: MatchResult ->
            if (m.groupValues[1] !in NOT_A_NAME && !NUM_WORDS.containsKey(m.groupValues[1]) && !UNIT.contains(m.groupValues[1])) return src.substring(m.range)
        }
        val chars = t.toCharArray()
        val srcChars = src.toCharArray()
        dur?.let { r -> for (i in r) { chars[i] = ' '; srcChars[i] = ' ' } }
        val rest = String(chars)
        val m = Regex("\\b(für|for)\\s+(.+)$").find(rest) ?: return ""
        var label = String(srcChars).substring(m.groups[2]!!.range).let { s ->
            val cut = TIMER.find(s.lowercase(Locale.ROOT))?.range?.first ?: s.length
            s.substring(0, cut)
        }
        label = label.replace(Regex("\\s+"), " ").trim()
            .replace(Regex("(?:\\s+(?:auf|von|mit|ab|an|bitte|stellen|setzen|starten|please|on|please))+$", RegexOption.IGNORE_CASE), "").trim()
        if (label.isBlank() || label.length > 40) return ""
        return if (m.groupValues[1] == "für") "Timer für $label" else "timer for $label"
    }

    private fun alarm(t: String, now: Long): Cmd {
        val d = duration(t)
        if (relative(t, d)) return Cmd.Set("alarm", "", now + d!!.ms, d.ms)
        val at = resolve(t, now, "alarm", mutableListOf()) ?: return Cmd.NeedTime("alarm", "")
        return Cmd.Set("alarm", "", at, 0)
    }

    private val REMIND_WORDS = Regex(
        "\\b(erinnere|erinner|erinnern|remind|bitte|please|kannst du|könntest du|würdest du|can you|could you|would you|will you|" +
            "eine erinnerung|erinnerung|a reminder|reminder|stell\\w*|setz\\w*|erstell\\w*|set|create|add)\\b"
    )

    private fun reminder(t: String, src: String, now: Long, name: String): Cmd {
        val spans = mutableListOf<IntRange>()
        val d = duration(t)
        var durMs = 0L
        val at = if (relative(t, d)) { spans += d!!.range; durMs = d.ms; now + d.ms } else resolve(t, now, "reminder", spans)
        val chars = src.toCharArray()
        fun blank(r: IntRange) { for (i in r) if (i in chars.indices) chars[i] = ' ' }
        spans.forEach(::blank)
        nameRe(name).find(t)?.let { blank(it.range) }
        REMIND_WORDS.findAll(t).forEach { blank(it.range) }
        Regex("\\b(mich|uns|me|us)\\b").find(t)?.let { blank(it.range) }
        var s = String(chars).replace(Regex("\\s+"), " ").trim()
        val conn = Regex("^(an|daran|dran|dass|zu|to|about|that|of)\\b", RegexOption.IGNORE_CASE).find(s)?.value?.lowercase(Locale.ROOT).orEmpty()
        s = s.replace(Regex("^(?:(?:an|daran|dran|dass|zu|to|about|that|of|und|and|um|at|am|on)\\b\\s*)+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("(?:\\s*\\b(?:zu erinnern|erinnern|bitte|please)\\b)+$", RegexOption.IGNORE_CASE), "").trim()
        val label = swap(s).take(120)
        return if (at == null) Cmd.NeedTime("reminder", label, conn) else Cmd.Set("reminder", label, at, durMs, conn)
    }

    /** "an meine Mutter" -> "an deine Mutter", "to call my mom" -> "to call your mom". */
    fun swap(s: String): String = s
        .replace(Regex("\\bmich\\b"), "dich").replace(Regex("\\bMich\\b"), "Dich")
        .replace(Regex("\\bmir\\b"), "dir").replace(Regex("\\bMir\\b"), "Dir")
        .replace(Regex("\\b([Mm])ein(e|en|em|er|es)?\\b")) { m: MatchResult -> (if (m.groupValues[1] == "M") "D" else "d") + "ein" + m.groupValues[2] }
        .replace(Regex("\\bmyself\\b"), "yourself").replace(Regex("\\b[Mm]y\\b"), "your")
        .replace(Regex("\\b[Ii]'m\\b"), "you're").replace(Regex("\\b[Ii] am\\b"), "you are")
        .replace(Regex("\\bme\\b"), "you").replace(Regex("\\bI\\b"), "you")
}

/** Spoken and displayed texts for timers, alarms and reminders. */
object TimerText {
    fun dur(ms: Long, de: Boolean, round: Boolean = false): String {
        var s = (ms + 500) / 1000
        if (round && s >= 600) s = (s + 30) / 60 * 60
        val h = s / 3600
        val m = s % 3600 / 60
        val sec = s % 60
        val parts = buildList {
            if (h > 0) add(unit(h, de, "Stunde", "Stunden", "hour", "hours"))
            if (m > 0) add(unit(m, de, "Minute", "Minuten", "minute", "minutes"))
            if (sec > 0 || (h == 0L && m == 0L)) add(unit(sec, de, "Sekunde", "Sekunden", "second", "seconds"))
        }
        return if (parts.size == 1) parts[0] else parts.dropLast(1).joinToString(", ") + (if (de) " und " else " and ") + parts.last()
    }

    private fun unit(n: Long, de: Boolean, one: String, many: String, oneEn: String, manyEn: String) =
        if (de) (if (n == 1L) "eine $one" else "$n $many") else (if (n == 1L) "one $oneEn" else "$n $manyEn")

    fun clock(at: Long, de: Boolean): String {
        val c = Calendar.getInstance().apply { timeInMillis = at }
        val h = c.get(Calendar.HOUR_OF_DAY)
        val m = c.get(Calendar.MINUTE)
        return if (de) (if (m == 0) "$h Uhr" else "$h Uhr $m") else SimpleDateFormat(if (m == 0) "h a" else "h:mm a", Locale.ENGLISH).format(Date(at))
    }

    fun daysBetween(from: Long, to: Long): Int {
        fun midnight(x: Long) = Calendar.getInstance().apply {
            timeInMillis = x; set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        return Math.round((midnight(to) - midnight(from)) / 86_400_000.0).toInt()
    }

    fun day(at: Long, now: Long, de: Boolean): String {
        val d = daysBetween(now, at)
        val date = Date(at)
        return when {
            d == 0 -> if (de) "heute" else "today"
            d == 1 -> if (de) "morgen" else "tomorrow"
            d == 2 && de -> "übermorgen"
            d in 2..6 -> if (de) "am " + SimpleDateFormat("EEEE", Locale.GERMAN).format(date) else "on " + SimpleDateFormat("EEEE", Locale.ENGLISH).format(date)
            else -> if (de) "am " + SimpleDateFormat("d. MMMM", Locale.GERMAN).format(date) else "on " + SimpleDateFormat("MMMM d", Locale.ENGLISH).format(date)
        }
    }

    fun whenText(at: Long, now: Long, de: Boolean) = day(at, now, de) + (if (de) " um " else " at ") + clock(at, de)

    /** "Dein Nudeltimer", "Dein Timer über 10 Minuten", "Deine Erinnerung", "Your alarm". */
    fun name(it: TimerItem, de: Boolean): String = when (it.kind) {
        "timer" -> if (it.label.isNotBlank()) (if (de) "Dein ${it.label}" else "Your ${it.label}")
        else if (de) "Dein Timer über ${dur(it.durationMs, true)}" else "Your timer for ${dur(it.durationMs, false)}"
        "alarm" -> if (de) "Dein Wecker" else "Your alarm"
        else -> if (de) "Deine Erinnerung" else "Your reminder"
    }

    /** Short title for the web UI and the notification. */
    fun title(it: TimerItem, de: Boolean): String = when (it.kind) {
        "timer" -> it.label.ifBlank { if (de) "Timer ${dur(it.durationMs, true)}" else "Timer ${dur(it.durationMs, false)}" }
        "alarm" -> if (de) "Wecker" else "Alarm"
        else -> it.label.ifBlank { if (de) "Erinnerung" else "Reminder" }
    }

    fun ring(it: TimerItem, de: Boolean): String = when (it.kind) {
        "timer" -> name(it, de) + if (de) " ist abgelaufen." else " is done."
        "alarm" -> {
            val hour = Calendar.getInstance().apply { timeInMillis = it.fireAt }.get(Calendar.HOUR_OF_DAY)
            val now = clock(it.fireAt, de)
            if (hour in 4..10) (if (de) "Guten Morgen! Es ist $now." else "Good morning! It's $now.")
            else (if (de) "Dein Wecker: Es ist $now." else "Your alarm: it's $now.")
        }
        else -> if (it.label.isNotBlank()) (if (de) "Erinnerung: ${it.label}." else "Reminder: ${it.label}.")
        else if (de) "Du wolltest erinnert werden." else "Here is your reminder."
    }

    fun confirm(it: TimerItem, connector: String, now: Long, de: Boolean): String = when (it.kind) {
        "timer" -> if (de) "Okay, ${it.label.ifBlank { "Timer" }} auf ${dur(it.durationMs, true)} gestellt."
        else "Okay, ${it.label.ifBlank { "timer" }} set for ${dur(it.durationMs, false)}."
        "alarm" -> if (it.durationMs > 0) (if (de) "Okay, ich wecke dich in ${dur(it.durationMs, true)}." else "Okay, I'll wake you in ${dur(it.durationMs, false)}.")
        else if (de) "Okay, Wecker für ${whenText(it.fireAt, now, true)} gestellt." else "Okay, alarm set for ${whenText(it.fireAt, now, false)}."
        else -> {
            val w = if (it.durationMs > 0) "in " + dur(it.durationMs, de) else whenText(it.fireAt, now, de)
            val what = when {
                it.label.isBlank() -> ""
                de && connector == "an" -> " an ${it.label}"
                !de && connector in setOf("to", "about", "that", "of") -> " $connector ${it.label}"
                else -> ": ${it.label}"
            }
            if (de) "Okay, ich erinnere dich $w$what." else "Okay, I'll remind you $w$what."
        }
    }

    /** One line for "welche Timer laufen?". */
    fun line(it: TimerItem, now: Long, de: Boolean): String {
        val left = (it.fireAt - now).coerceAtLeast(0)
        return when (it.kind) {
            "timer" -> name(it, de) + if (de) " läuft noch ${dur(left, true, true)}" else " has ${dur(left, false, true)} left"
            "alarm" -> (if (de) "Wecker " else "Alarm ") + whenText(it.fireAt, now, de)
            else -> (if (de) "Erinnerung " else "Reminder ") + (if (it.durationMs > 0 && left < 3_600_000) "in " + dur(left, de, true) else whenText(it.fireAt, now, de)) +
                (if (it.label.isNotBlank()) ": ${it.label}" else "")
        }
    }

    /** Countdown chip on the face screen: "⏱ 9:42 · Nudeltimer", "⏰ 07:00", "🔔 Mo 08:00 · Müll". */
    fun chip(it: TimerItem, now: Long, de: Boolean): String {
        val left = (it.fireAt - now).coerceAtLeast(0)
        val whenShort = SimpleDateFormat(if (daysBetween(now, it.fireAt) == 0) "HH:mm" else "EEE HH:mm", if (de) Locale.GERMAN else Locale.ENGLISH).format(Date(it.fireAt))
        return when (it.kind) {
            "timer" -> "⏱ " + mmss(left) + (if (it.label.isNotBlank()) " · ${it.label}" else "")
            "alarm" -> "⏰ $whenShort"
            else -> "🔔 $whenShort" + (if (it.label.isNotBlank()) " · ${it.label.take(32)}" else "")
        }
    }

    fun mmss(ms: Long): String {
        val s = (ms + 999) / 1000
        val h = s / 3600
        val m = s % 3600 / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }
}
