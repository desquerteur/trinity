package dev.trinity.settings

import dev.trinity.core.DeviceConfig
import dev.trinity.core.SystemConfig
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Voice-controllable settings (0.3.22), generated from one registry: every entry knows its spoken
 * names (German + English), its value type, how to read it from the config and how to write it.
 * [SettingsGrammar.parse] turns a sentence into an [Intent] deterministically; it is pure Kotlin so it
 * is unit-tested on the JVM. Executing an intent (cluster sync, undo, confirmation) is [VoiceSettings].
 */
object SettingsRegistry {

    sealed class Type {
        object Bool : Type()
        /** [percent]: "80 Prozent" means 0.8 (values stored as fractions). */
        class Num(val min: Float, val max: Float, val step: Float, val int: Boolean = false, val seconds: Boolean = false, val percent: Boolean = false, val unitDe: String = "", val unitEn: String = "") : Type()
        class Choice(val options: List<Option>) : Type()
        object Text : Type()
    }

    /** [words]: normalized lowercase phrases that select this option; longer phrases win. */
    data class Option(val value: Any, val words: List<String>, val de: String, val en: String)

    class Setting(
        val key: String,
        /** True: part of [SystemConfig] (synced to every phone); false: this device only. */
        val shared: Boolean,
        val de: String,
        val en: String,
        /** Normalized lowercase phrases naming the setting (regex fragments, matched on word boundaries). */
        val aliases: List<String>,
        val type: Type,
        val read: (DeviceConfig) -> Any,
        val put: (DeviceConfig, Any) -> DeviceConfig,
        /** Needs a spoken "ja" before it is applied (for this new value). */
        val risky: (Any) -> Boolean = { false },
        /** Bool settings whose spoken "an"/"aus" is the opposite of the stored value (microphone vs. muted). */
        val inverted: Boolean = false,
    )

    private fun sys(c: DeviceConfig, f: (SystemConfig) -> SystemConfig) = c.copy(system = f(c.system))

    /** Builds the registry; [voices] / [wakeWords] / [models] come from the catalogs at runtime. */
    fun build(voices: List<Option>, wakeWords: List<Option>, models: List<Option>): List<Setting> = listOf(
        // ---------------- voice and language
        Setting("speechRate", true, "die Sprechgeschwindigkeit", "the speaking rate",
            listOf("sprechgeschwindigkeit", "sprechtempo", "geschwindigkeit der stimme", "sprich", "sprichst", "rede", "redest", "speaking rate", "speech rate", "speak", "talk"),
            Type.Num(0.5f, 2.0f, 0.15f, percent = true), { it.system.speechRate }, { c, v -> sys(c) { s -> s.copy(speechRate = (v as Number).toFloat()) } }),
        Setting("voiceId", true, "die Stimme", "the voice",
            listOf("stimme", "voice", "sprecherin", "sprecher"),
            Type.Choice(voices), { it.system.voiceId }, { c, v -> sys(c) { s -> s.copy(voiceId = v as String) } }),
        Setting("language", true, "die Sprache", "the language",
            listOf("sprache", "language", "sprich", "speak", "rede"),
            Type.Choice(listOf(Option("de", listOf("deutsch", "german"), "Deutsch", "German"), Option("en", listOf("englisch", "english"), "Englisch", "English"))),
            { it.system.language }, { c, v -> sys(c) { s -> s.copy(language = v as String) } }),
        Setting("followUpSeconds", true, "die Nachfragezeit", "the follow-up time",
            listOf("nachfragezeit", "nachfrage zeit", "zuhörzeit", "zuhoerzeit", "nachhörzeit", "folgefrage\\w*", "follow ?up( time)?"),
            Type.Num(0f, 30f, 2f, int = true, seconds = true, unitDe = "Sekunden", unitEn = "seconds"), { it.system.followUpSeconds }, { c, v -> sys(c) { s -> s.copy(followUpSeconds = (v as Number).toFloat().roundToInt()) } }),
        Setting("wakeWord", true, "das Aktivierungswort", "the wake word",
            listOf("aktivierungswort", "weckwort", "codewort", "wake ?word", "hotword"),
            Type.Choice(wakeWords), { it.system.wakeWord }, { c, v -> sys(c) { s -> s.copy(wakeWord = v as String) } }),
        Setting("assistantName", true, "dein Name", "your name",
            listOf("dein name", "deinen namen", "your name", "assistentenname"),
            Type.Text, { it.system.assistantName }, { c, v -> sys(c) { s -> s.copy(assistantName = v as String) } }),
        Setting("nameEnabled", true, "die Namenserkennung", "name detection",
            listOf("namenserkennung", "reaktion auf (deinen|den) namen", "name detection", "name spotting"),
            Type.Bool, { it.system.nameEnabled }, { c, v -> sys(c) { s -> s.copy(nameEnabled = (v as Boolean) && s.nameTemplates.isNotEmpty()) } }),
        Setting("nameSensitivity", true, "die Empfindlichkeit der Namenserkennung", "the name detection sensitivity",
            listOf("empfindlichkeit (der |für die )?namenserkennung", "namensempfindlichkeit", "name sensitivity"),
            Type.Num(-0.05f, 0.05f, 0.01f), { it.system.nameSensitivity }, { c, v -> sys(c) { s -> s.copy(nameSensitivity = (v as Number).toFloat()) } }),
        Setting("wakeSensitivity", false, "die Empfindlichkeit", "the wake word sensitivity",
            listOf("empfindlichkeit", "empfindlich", "sensitivity", "sensitive"),
            Type.Num(-0.2f, 0.2f, 0.05f), { it.wakeSensitivity }, { c, v -> c.copy(wakeSensitivity = (v as Number).toFloat()) }),
        Setting("sttEngine", true, "die Spracherkennung", "speech recognition",
            listOf("spracherkennung", "worterkennung", "erkennung", "speech recognition", "recognizer", "recognition"),
            Type.Choice(listOf(Option("android", listOf("google", "android", "system"), "Google", "Google"), Option("whisper", listOf("whisper", "offline", "lokal", "local"), "Whisper", "Whisper"))),
            { it.system.sttEngine }, { c, v -> sys(c) { s -> s.copy(sttEngine = v as String) } }),
        Setting("muted", false, "das Mikrofon", "the microphone",
            listOf("mikrofon", "mikro", "microphone", "mic"),
            Type.Bool, { it.muted }, { c, v -> c.copy(muted = v as Boolean) }, risky = { it == true }, inverted = true),
        // ---------------- intelligence
        Setting("llmModelId", true, "das Sprachmodell", "the language model",
            listOf("sprachmodell", "ki modell", "ki-modell", "modell", "language model", "model"),
            Type.Choice(models), { it.system.llmModelId }, { c, v -> sys(c) { s -> s.copy(llmModelId = v as String) } }),
        Setting("computeMode", true, "der Rechenmodus", "the compute mode",
            listOf("rechenmodus", "rechenleistung", "rechnen", "compute( mode)?"),
            Type.Choice(listOf(
                Option("auto", listOf("automatisch", "auto", "automatic"), "automatisch", "automatic"),
                Option("single", listOf("einzeln", "ein handy", "ein telefon", "alleine", "allein", "single", "one phone"), "ein Handy pro Antwort", "one phone per answer"),
                Option("combined", listOf("zusammen", "gemeinsam", "kombiniert", "alle handys", "combined", "together", "all phones"), "alle Handys zusammen", "all phones together"),
            )), { it.system.computeMode }, { c, v -> sys(c) { s -> s.copy(computeMode = v as String) } }),
        Setting("memoryEnabled", true, "das Gedächtnis", "memory",
            listOf("gedächtnis", "gedaechtnis", "gesprächsverlauf", "memory", "conversation history"),
            Type.Bool, { it.system.memoryEnabled }, { c, v -> sys(c) { s -> s.copy(memoryEnabled = v as Boolean) } }),
        // ---------------- face and display
        Setting("eyeColor", true, "die Augenfarbe", "the eye colour",
            listOf("augenfarbe", "farbe der augen", "farbe deiner augen", "eye colou?r", "augen", "eyes"),
            Type.Choice(COLORS), { it.system.eyeColor }, { c, v -> sys(c) { s -> s.copy(eyeColor = v as Long) } }),
        Setting("eyeShape", true, "die Augenform", "the eye shape",
            listOf("augenform", "form der augen", "form deiner augen", "eye shape", "augen", "eyes"),
            Type.Choice(listOf(
                Option("soft", listOf("weich", "sanft", "soft", "normal"), "weich", "soft"),
                Option("round", listOf("rund", "runde", "round"), "rund", "round"),
                Option("narrow", listOf("schmal", "schmale", "eng", "narrow"), "schmal", "narrow"),
            )), { it.system.eyeShape }, { c, v -> sys(c) { s -> s.copy(eyeShape = v as String) } }),
        Setting("animationSpeed", true, "die Animationsgeschwindigkeit", "the animation speed",
            listOf("animationsgeschwindigkeit", "animationen?", "animation speed"),
            Type.Num(0.3f, 3f, 0.25f, percent = true), { it.system.animationSpeed }, { c, v -> sys(c) { s -> s.copy(animationSpeed = (v as Number).toFloat()) } }),
        Setting("standby", true, "der Ruhebildschirm", "the standby screen",
            listOf("ruhebildschirm", "ruhemodus", "standby( screen)?", "bildschirmschoner", "screensaver"),
            Type.Choice(listOf(
                Option("clock_date", listOf("uhr und datum", "uhrzeit und datum", "datum", "clock and date", "date"), "Uhr und Datum", "clock and date"),
                Option("clock", listOf("uhr", "uhrzeit", "clock"), "Uhr", "clock"),
                Option("eyes_dim", listOf("gedimmte augen", "gedimmt", "dunkle augen", "dimmed eyes", "dim"), "gedimmte Augen", "dimmed eyes"),
                Option("eyes", listOf("augen", "offene augen", "eyes"), "Augen", "eyes"),
                Option("black", listOf("schwarz", "black", "dunkel", "dark"), "schwarz", "black"),
            )), { it.system.standby }, { c, v -> sys(c) { s -> s.copy(standby = v as String) } }),
        Setting("standbyAfterSeconds", true, "die Zeit bis zum Ruhebildschirm", "the time until standby",
            listOf("standby nach", "ruhemodus nach", "ruhebildschirm nach", "standbyzeit", "standby zeit", "standby after", "zeit bis (zum )?(standby|ruhebildschirm|ruhemodus)"),
            Type.Num(10f, 3600f, 30f, int = true, seconds = true, unitDe = "Sekunden", unitEn = "seconds"), { it.system.standbyAfterSeconds }, { c, v -> sys(c) { s -> s.copy(standbyAfterSeconds = (v as Number).toFloat().roundToInt()) } }),
        Setting("nightMode", true, "der Nachtmodus", "night mode",
            listOf("nachtmodus", "nacht modus", "night ?mode"),
            Type.Bool, { it.system.nightMode }, { c, v -> sys(c) { s -> s.copy(nightMode = v as Boolean) } }),
        Setting("brightness", false, "die Helligkeit", "the brightness",
            listOf("helligkeit", "brightness", "heller", "dunkler", "brighter", "darker"),
            Type.Num(0.1f, 1f, 0.15f, percent = true), { it.brightness }, { c, v -> c.copy(brightness = (v as Number).toFloat()) }),
        Setting("keepScreenOn", false, "Bildschirm immer an", "keep screen on",
            listOf("bildschirm immer an", "display immer an", "bildschirm", "display", "keep (the )?screen on", "screen"),
            Type.Bool, { it.keepScreenOn }, { c, v -> c.copy(keepScreenOn = v as Boolean) }),
        Setting("kiosk", false, "der Kioskmodus", "kiosk mode",
            listOf("kioskmodus", "kiosk modus", "kiosk( mode)?"),
            Type.Bool, { it.kiosk }, { c, v -> c.copy(kiosk = v as Boolean) }, risky = { true }),
        // ---------------- device and system
        Setting("room", false, "der Raum", "the room",
            listOf("raum", "zimmer", "room"),
            Type.Text, { it.room }, { c, v -> c.copy(room = v as String) }),
        Setting("deviceName", false, "der Gerätename", "the device name",
            listOf("gerätename", "geraetename", "name (des|dieses) (geräts|handys|telefons)", "device name"),
            Type.Text, { it.deviceName }, { c, v -> c.copy(deviceName = v as String) }),
        Setting("portableMode", false, "der Mobilmodus", "portable mode",
            listOf("mobilmodus", "mobil modus", "portabler modus", "akkumodus", "portable mode"),
            Type.Bool, { it.portableMode }, { c, v -> c.copy(portableMode = v as Boolean) }),
        Setting("updateChannel", true, "der Update-Kanal", "the update channel",
            listOf("update ?kanal", "updatekanal", "update channel", "updates"),
            Type.Choice(listOf(
                Option("stable", listOf("stabil", "stabile", "stable"), "stabil", "stable"),
                Option("prerelease", listOf("vorabversion\\w*", "vorab", "beta", "testversion\\w*", "pre ?release"), "Vorabversionen", "pre-releases"),
            )), { it.system.updateChannel }, { c, v -> sys(c) { s -> s.copy(updateChannel = v as String) } }),
    )

    val COLORS = listOf(
        Option(0xFF5EE7FFL, listOf("türkis", "tuerkis", "cyan", "standard", "turquoise", "default"), "türkis", "turquoise"),
        Option(0xFF4D8BFFL, listOf("blau", "blue"), "blau", "blue"),
        Option(0xFFFF4D4DL, listOf("rot", "red"), "rot", "red"),
        Option(0xFF5CFF7AL, listOf("grün", "gruen", "green"), "grün", "green"),
        Option(0xFFFFE14DL, listOf("gelb", "yellow"), "gelb", "yellow"),
        Option(0xFFFFA13DL, listOf("orange"), "orange", "orange"),
        Option(0xFFB46CFFL, listOf("lila", "violett", "purple", "violet"), "lila", "purple"),
        Option(0xFFFF6EC7L, listOf("pink", "rosa"), "pink", "pink"),
        Option(0xFFFFFFFFL, listOf("weiß", "weiss", "white"), "weiß", "white"),
    )

    /** Spoken form of [v] for [s]. */
    fun say(s: Setting, v: Any, de: Boolean): String = when (val t = s.type) {
        Type.Bool -> { val on = (v as Boolean) != s.inverted; if (de) (if (on) "an" else "aus") else (if (on) "on" else "off") }
        is Type.Num -> {
            val f = (v as Number).toFloat()
            when {
                t.seconds && f >= 120 && f.roundToInt() % 60 == 0 -> "${f.roundToInt() / 60} " + if (de) "Minuten" else "minutes"
                t.int -> "${f.roundToInt()}" + (if (de) t.unitDe else t.unitEn).let { if (it.isEmpty()) "" else " $it" }
                t.percent -> "${(f * 100).roundToInt()} " + if (de) "Prozent" else "percent"
                else -> String.format(if (de) Locale.GERMAN else Locale.ENGLISH, "%.2f", f).trimEnd('0').trimEnd(',', '.')
            }
        }
        is Type.Choice -> t.options.firstOrNull { it.value == v }?.let { if (de) it.de else it.en }
            ?: if (v is Long) (if (de) "eine eigene Farbe" else "a custom colour") else v.toString()
        Type.Text -> v.toString()
    }
}

/** What a sentence asks for. */
sealed class Intent {
    data class Set(val setting: SettingsRegistry.Setting, val value: Any) : Intent()
    data class Query(val setting: SettingsRegistry.Setting) : Intent()
    /** Names a setting with a clear "change it" verb, but the value was not understood. */
    data class Unclear(val setting: SettingsRegistry.Setting) : Intent()
    data class Action(val id: String) : Intent()
    object Undo : Intent()
    object Yes : Intent()
    object No : Intent()
}

object SettingsGrammar {
    /** Actions that are not a single value; all of them change a lot and need a spoken "ja". */
    val ACTIONS = listOf(
        "leave" to Regex("\\b(verlass\\w*|tritt aus)\\b.*\\b(system|verbund)\\b|\\bleave (the )?(trinity )?system\\b"),
        "forgetName" to Regex("\\b(vergiss|lösch\\w*|loesch\\w*|forget|delete)\\b.*\\b(namenstraining|namen ?training|name training|trainierten namen|namenserkennung)\\b"),
        "removePin" to Regex("\\b(entfern\\w*|lösch\\w*|loesch\\w*|remove|delete)\\b.*\\b(pin|passwort|password)\\b|\\b(pin|passwort)\\b.*\\b(entfernen|löschen|aus)\\b"),
        "checkUpdates" to Regex("\\b(such\\w*|prüf\\w*|pruef\\w*|schau)\\b.*\\b(update|updates|aktualisierung\\w*)\\b|\\bcheck (for )?updates?\\b|\\b(aktualisier\\w*|update) dich\\b|\\bupdate yourself\\b"),
    )
    val RISKY_ACTIONS = setOf("leave", "forgetName", "removePin")

    private val YES = Regex("^(ja|jawohl|jo|ja bitte|ja mach|ja mach das|ja genau|genau|mach das|mach es|bestätigt|bestätige|ok|okay|ja okay|yes|yes please|yeah|yep|do it|confirm)( bitte)?$")
    private val NO = Regex("^(nein|nö|noe|nee|nein danke|abbrechen|abbruch|lass es|lieber nicht|stopp|stop|no|nope|cancel|don't)( bitte)?$")
    private val UNDO = Regex("\\b(rückgängig|rueckgaengig|undo|nimm (das|es) zurück|zurücknehmen|mach das wieder (weg|zurück)|stell (das|es) (wieder )?zurück|wie vorher|change it back|revert)\\b")

    /** A clear "change a setting" verb; without one a sentence that merely names a setting is left to the LLM. */
    private val VERB = Regex("\\b(stell\\w*|setz\\w*|änder\\w*|aender\\w*|mach\\w*|schalt\\w*|wechsel\\w*|wechsle|nimm|nehm\\w*|verwend\\w*|benutz\\w*|aktivier\\w*|deaktivier\\w*|dreh\\w*|erhöh\\w*|verringer\\w*|reduzier\\w*|sprich|rede|soll\\w*|set|change|switch|turn|make|use|enable|disable|increase|decrease|speak|talk|put)\\b")
    private val QUERY = Regex("\\b(wie|was|welche\\w*|what|which|how)\\b.*\\b(eingestellt|aktuell|gerade|im moment|momentan|current\\w*|set to|setting)\\b|\\bwie (schnell|hell|lang|empfindlich) (ist|sind|sprichst)\\b")

    private val OFF = Regex("\\b(aus|ausschalten|ausmachen|abschalten|deaktivier\\w*|off|disable\\w*|stumm|stummschalten)\\b")
    private val ON = Regex("\\b(an|anschalten|einschalten|anmachen|aktivier\\w*|on|enable\\w*)\\b|\\bein$")
    private val UP = Regex("\\b(höher|hoeher|mehr|schneller|größer|groesser|länger|laenger|heller|empfindlicher|faster|higher|more|longer|brighter|bigger|increase|erhöh\\w*)\\b")
    private val DOWN = Regex("\\b(niedriger|weniger|langsamer|kleiner|kürzer|kuerzer|dunkler|unempfindlicher|slower|lower|less|shorter|darker|smaller|decrease|verringer\\w*|reduzier\\w*)\\b")
    private val MUCH = Regex("\\b(viel|deutlich|much|a lot)\\b")
    private val DEFAULT = Regex("\\b(standard|normal|default|zurücksetzen|werkseinstellung)\\b")
    private val NUM = Regex("(-?\\d+(?:[.,]\\d+)?)\\s*(prozent|%|percent|minuten?|minutes?|min|sekunden?|seconds?|sek|s)?\\b")

    private val NUMBER_WORDS = mapOf(
        "null" to 0, "eins" to 1, "einer" to 1, "zwei" to 2, "drei" to 3, "vier" to 4, "fünf" to 5, "fuenf" to 5, "sechs" to 6, "sieben" to 7, "acht" to 8,
        "neun" to 9, "zehn" to 10, "elf" to 11, "zwölf" to 12, "fünfzehn" to 15, "zwanzig" to 20, "dreißig" to 30, "dreissig" to 30, "vierzig" to 40,
        "fünfzig" to 50, "sechzig" to 60, "hundert" to 100, "halbe" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6,
        "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "sixty" to 60,
    )

    /** Lowercase, punctuation out, the wake phrase / assistant name in front removed. */
    fun normalize(text: String, assistantName: String): String {
        var t = text.lowercase(Locale.GERMAN).replace(Regex("[!?;:\"„“”'’]"), " ").replace(Regex("(?<!\\d)\\.|\\.(?!\\d)"), " ").replace(Regex("(?<!\\d),|,(?!\\d)"), " ").replace(Regex("\\s+"), " ").trim()
        val name = Regex.escape(assistantName.lowercase(Locale.GERMAN).trim())
        if (name.isNotEmpty()) t = t.replace(Regex("^(hey |hallo |ok |okay )?$name\\b\\s*"), "").replace(Regex("\\s*\\b$name$"), "").trim()
        t = t.replace(Regex("^(bitte |kannst du |könntest du |kannst du bitte |please |can you |could you )+"), "").replace(Regex("\\s+bitte$"), "").trim()
        return t
    }

    private fun has(t: String, alias: String) = Regex("(^|\\b)($alias)(\\b|$)").containsMatchIn(t)

    /**
     * Deterministic parse. [pendingConfirm]: a risky change is waiting, so a plain "ja"/"nein" answers it.
     * Returns null when the sentence is not about settings (the normal assistant answers it).
     */
    fun parse(text: String, registry: List<SettingsRegistry.Setting>, cfg: DeviceConfig, pendingConfirm: Boolean = false): Intent? {
        val t = normalize(text, cfg.system.assistantName)
        if (t.isEmpty()) return null
        if (pendingConfirm) {
            if (YES.matches(t)) return Intent.Yes
            if (NO.matches(t)) return Intent.No
        }
        if (UNDO.containsMatchIn(t) && t.split(' ').size <= 8) return Intent.Undo
        ACTIONS.firstOrNull { it.second.containsMatchIn(t) }?.let { return Intent.Action(it.first) }

        rename(t)?.let { name -> registry.firstOrNull { it.key == "assistantName" }?.let { return Intent.Set(it, name) } }
        room(t)?.let { r -> registry.firstOrNull { it.key == "room" }?.let { return Intent.Set(it, r) } }

        // candidates: settings named in the sentence, the most specific (longest alias) first
        val cands = registry.mapNotNull { s ->
            val m = s.aliases.mapNotNull { a -> Regex("(^|\\b)($a)(\\b|$)").find(t)?.value?.trim() }.maxByOrNull { it.length } ?: return@mapNotNull null
            s to m.length
        }.sortedByDescending { it.second }.map { it.first }
        if (cands.isEmpty()) return null

        if (QUERY.containsMatchIn(t) && !VERB.containsMatchIn(t.substringBefore(" eingestellt"))) return Intent.Query(cands.first())

        if (!VERB.containsMatchIn(t) && !ON.containsMatchIn(t) && !OFF.containsMatchIn(t) && !Regex("\\b(auf|to)\\b").containsMatchIn(t) && t.split(' ').size > 4) return null
        for (s in cands) value(s, t, cfg)?.let { return Intent.Set(s, it) }
        if (QUERY.containsMatchIn(t)) return Intent.Query(cands.first())
        return if (STRONG.containsMatchIn(t)) Intent.Unclear(cands.first()) else null
    }

    /** Unmistakably about changing a setting, even if the value was not understood. */
    private val STRONG = Regex("\\b(einstellung\\w*|stell\\w* .*\\b(auf|um)\\b|umstell\\w*|setz\\w* .*\\bauf\\b|änder\\w*|aender\\w*|wechsel\\w*|wechsle|change|set .*\\bto\\b|switch .*\\bto\\b)\\b")

    /** Words that suggest a settings request although the grammar found no value: then the LLM may map it. */
    fun looksLikeSettings(text: String, registry: List<SettingsRegistry.Setting>, assistantName: String): Boolean {
        val t = normalize(text, assistantName)
        return (STRONG.containsMatchIn(t) || VERB.containsMatchIn(t)) && registry.any { s -> s.aliases.any { has(t, it) } }
    }

    private val RENAME = Regex("^(?:dein name ist|du heißt (?:ab )?(?:jetzt|ab sofort|ab heute)|du heisst (?:ab )?jetzt|heiß(?:e)? (?:ab )?(?:jetzt|ab sofort)|ich nenne dich (?:ab )?(?:jetzt )?|nenn(?:e)? dich (?:ab )?(?:jetzt )?|your name is|call yourself|i will call you)\\s+([\\p{L}-]{2,20})$")
    private fun rename(t: String) = RENAME.find(t)?.groupValues?.get(1)?.let { cap(it) }

    private val ROOM = Regex("^(?:du (?:stehst|bist) (?:jetzt )?(?:in|im) (?:der |dem |den )?|dieses (?:gerät|handy) (?:steht|ist) (?:jetzt )?(?:in|im) (?:der |dem |den )?|you are (?:now )?in the |this (?:phone|device) is in the )([\\p{L} -]{2,30})$")
    private fun room(t: String) = ROOM.find(t)?.groupValues?.get(1)?.trim()?.let { r -> if (r.startsWith("m ")) r.drop(2) else r }?.let { cap(it) }

    private fun cap(s: String) = s.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.titlecase(Locale.GERMAN) } }

    /** The value [t] sets for [s], or null if the sentence does not give one. */
    fun value(s: SettingsRegistry.Setting, t: String, cfg: DeviceConfig): Any? = when (val ty = s.type) {
        SettingsRegistry.Type.Bool -> when {
            OFF.containsMatchIn(t) -> s.inverted
            ON.containsMatchIn(t) -> !s.inverted
            else -> null
        }
        is SettingsRegistry.Type.Choice -> {
            val hits = ty.options.flatMap { o -> o.words.mapNotNull { w -> Regex("(^|\\b)($w)(\\b|$)").find(t)?.let { o to it.value.trim().length } } }
            hits.maxByOrNull { it.second }?.first?.value ?: if (DEFAULT.containsMatchIn(t)) s.read(DeviceConfig()) else null
        }
        is SettingsRegistry.Type.Num -> num(s, ty, t, cfg)
        SettingsRegistry.Type.Text -> Regex("\\b(?:auf|zu|to|in|als)\\s+(?:der |die |das |den |dem |the )?([\\p{L}0-9 -]{2,30})$").find(t)?.groupValues?.get(1)?.trim()
            ?.takeIf { it.isNotEmpty() && !it.startsWith("standard") }?.let { cap(it) }
    }

    private fun num(s: SettingsRegistry.Setting, ty: SettingsRegistry.Type.Num, t: String, cfg: DeviceConfig): Float? {
        val cur = (s.read(cfg) as Number).toFloat()
        fun clamp(v: Float): Float { val c = v.coerceIn(ty.min, ty.max); return if (ty.int) c.roundToInt().toFloat() else (c * 100).roundToInt() / 100f }
        // absolute value: digits, or a number word right before a unit / after "auf"
        val m = NUM.findAll(t).lastOrNull()
        var given: Float? = null
        var unit = ""
        if (m != null) {
            given = m.groupValues[1].replace(',', '.').toFloatOrNull()
            unit = m.groupValues[2]
        } else {
            val w = Regex("\\b(?:auf|to)\\s+(\\p{L}+)(?:\\s+(prozent|percent|minuten?|minutes?|sekunden?|seconds?))?\\b").find(t)
                ?: Regex("\\b(\\p{L}+)\\s+(prozent|percent|minuten?|minutes?|sekunden?|seconds?)\\b").find(t)
            val n = w?.groupValues?.get(1)?.let { NUMBER_WORDS[it] }
            if (n != null) { given = n.toFloat(); unit = w.groupValues[2] }
        }
        if (given != null) {
            var v: Float = given
            if (unit.startsWith("min")) v *= 60f
            if (ty.percent && (unit.startsWith("proz") || unit == "%" || unit.startsWith("perc") || v > ty.max * 1.5f)) v /= 100f
            if (!ty.seconds && unit.startsWith("min")) return null
            return clamp(v)
        }
        if (DEFAULT.containsMatchIn(t)) return (s.read(DeviceConfig()) as Number).toFloat()
        val up = UP.containsMatchIn(t); val down = DOWN.containsMatchIn(t)
        if (up == down) return null
        // speaking more slowly / brightness darker: direction is in the words; "dunkler" on brightness = down
        // the direction word must stand next to the setting ("sprich langsamer"), not anywhere in a long sentence
        if (!near(t, s.aliases, if (up) UP else DOWN)) return null
        val k = if (MUCH.containsMatchIn(t)) 2f else 1f
        val step = if (ty.seconds && cur >= 120) 60f else ty.step
        return clamp(cur + (if (up) 1 else -1) * step * k)
    }

    private fun wordIndex(t: String, at: Int) = t.substring(0, at).count { it == ' ' }

    private fun near(t: String, aliases: List<String>, dir: Regex): Boolean {
        val d = dir.findAll(t).map { wordIndex(t, it.range.first) }.toList()
        val a = aliases.flatMap { al -> Regex("(^|\\b)($al)(\\b|$)").findAll(t).map { wordIndex(t, it.range.first + it.value.indexOfFirst { c -> !c.isWhitespace() }.coerceAtLeast(0)) }.toList() }
        return d.any { x -> a.any { y -> abs(x - y) <= 3 } }
    }
}
