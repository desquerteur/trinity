package dev.trinity.settings

import dev.trinity.TrinityRuntime
import dev.trinity.core.TLog
import dev.trinity.intelligence.ChatMessage
import dev.trinity.models.ModelCatalog
import dev.trinity.models.ModelKind
import dev.trinity.voice.wakeword.WakeWordCatalog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import dev.trinity.settings.SettingsRegistry.Option
import dev.trinity.settings.SettingsRegistry.Setting
import dev.trinity.settings.SettingsRegistry.Type

/**
 * Settings by voice (0.3.22): "Sprich langsamer", "Mach die Augen rot", "Schalte den Nachtmodus aus",
 * "Mach das rückgängig". The deterministic [SettingsGrammar] goes first; only when a sentence clearly
 * talks about a setting but the grammar finds no value, the language model maps it to a JSON
 * {key, value} that is validated against the same registry. Shared settings go through the cluster
 * sync, so every phone shows the change; risky ones wait for a spoken "ja".
 */
class VoiceSettings(private val rt: TrinityRuntime) {

    private data class Pending(val run: suspend () -> String, val at: Long)
    private data class Undo(val setting: Setting, val old: Any)

    @Volatile private var pending: Pending? = null
    private val undo = ArrayDeque<Undo>()

    /** Built fresh each time: voices, wake words and custom models can change at runtime. */
    fun registry(): List<Setting> = SettingsRegistry.build(voiceOptions(), wakeOptions(), modelOptions())

    private val de get() = rt.store.current.system.language != "en"

    suspend fun handle(text: String): String? {
        val now = System.currentTimeMillis()
        val p = pending?.takeIf { now - it.at < 45_000 }
        if (p == null) pending = null
        val reg = registry()
        val cfg = rt.store.current
        var intent = SettingsGrammar.parse(text, reg, cfg, pendingConfirm = p != null)
        if (p != null && intent != Intent.Yes && intent != Intent.No) pending = null
        if ((intent == null || intent is Intent.Unclear) && SettingsGrammar.looksLikeSettings(text, reg, cfg.system.assistantName)) {
            llmMap(text, reg)?.let { intent = it }
        }
        val i = intent ?: return null
        TLog.i(TAG, "\"${text.take(80)}\" -> ${describe(i)}")
        return when (i) {
            Intent.Yes -> { pending = null; p!!.run() }
            Intent.No -> { pending = null; if (de) "Okay, ich lasse alles, wie es ist." else "Okay, I'll leave it as it is." }
            Intent.Undo -> undoLast()
            is Intent.Query -> {
                val v = i.setting.read(rt.store.current)
                val name = if (de) i.setting.de else i.setting.en
                if (de) cap("$name ist ${phrase(i.setting, v)}.") else cap("$name is ${phrase(i.setting, v)}.")
            }
            is Intent.Unclear -> unclear(i.setting)
            is Intent.Set -> set(i.setting, i.value)
            is Intent.Action -> action(i.id)
        }
    }

    private fun describe(i: Intent) = when (i) {
        is Intent.Set -> "set ${i.setting.key}=${i.value}"
        is Intent.Query -> "query ${i.setting.key}"
        is Intent.Unclear -> "unclear ${i.setting.key}"
        is Intent.Action -> "action ${i.id}"
        else -> i.javaClass.simpleName
    }

    // ------------------------------------------------------------------ set / undo

    private suspend fun set(s: Setting, v: Any): String {
        val de = if (s.key == "language") v == "de" else this.de
        val cur = s.read(rt.store.current)
        val name = if (de) s.de else s.en
        if (cur == v) return if (de) cap("$name ist schon ${phrase(s, v, de)}.") else cap("$name is already ${phrase(s, v, de)}.")
        when (s.key) {
            "kiosk" -> if (v == true && !dev.trinity.admin.DeviceControl.isOwner(rt.context))
                return if (de) "Den Kioskmodus kann ich nur einschalten, wenn Trinity Geräteeigentümer auf diesem Handy ist." else "Kiosk mode needs Trinity as device owner on this phone."
            "nameEnabled" -> if (v == true && rt.store.current.system.nameTemplates.isEmpty())
                return if (de) "Ich kenne meinen Namen noch nicht. Trainiere ihn zuerst in den Einstellungen unter Namenstraining." else "I haven't learned my name yet. Train it first in Settings, Name training."
        }
        val apply: suspend () -> String = {
            write(s, v)
            synchronized(undo) { undo.addLast(Undo(s, cur)); while (undo.size > 10) undo.removeFirst() }
            if (de) cap("Okay, $name ist jetzt ${phrase(s, v, de)}.") else cap("Okay, $name is now ${phrase(s, v, de)}.")
        }
        if (s.risky(v)) {
            pending = Pending(apply, System.currentTimeMillis())
            return if (de) "Soll ich ${s.de} wirklich auf ${phrase(s, v, true)} stellen? Sag ja oder nein." else "Should I really set ${s.en} to ${phrase(s, v, false)}? Say yes or no."
        }
        return apply()
    }

    /** Writes one setting: shared ones through the coordinator (every phone gets them), device ones locally. */
    suspend fun write(s: Setting, v: Any) {
        if (s.shared) rt.cluster.updateSystemConfig { sys -> s.put(rt.store.current.copy(system = sys), v).system }
        else rt.store.update { s.put(it, v) }
        if (s.key == "keepScreenOn") dev.trinity.admin.DeviceControl.applyStayOn(rt.context)
        rt.cluster.nudge()
        TLog.i(TAG, "${s.key} = $v (${if (s.shared) "system" else "device"})")
    }

    private suspend fun undoLast(): String {
        val u = synchronized(undo) { undo.removeLastOrNull() }
            ?: return if (de) "Ich habe gerade nichts geändert, das ich rückgängig machen könnte." else "There's nothing I changed that I could undo."
        runCatching { write(u.setting, u.old) }.onFailure {
            synchronized(undo) { undo.addLast(u) }
            TLog.e(TAG, "undo ${u.setting.key}", it)
            return if (de) "Das konnte ich leider nicht rückgängig machen." else "Sorry, I couldn't undo that."
        }
        val de = this.de
        val name = if (de) u.setting.de else u.setting.en
        return if (de) cap("Rückgängig gemacht: $name ist wieder ${phrase(u.setting, u.old, de)}.") else cap("Undone: $name is ${phrase(u.setting, u.old, de)} again.")
    }

    private fun unclear(s: Setting): String {
        val de = this.de
        val hint = when (val t = s.type) {
            is Type.Choice -> t.options.take(5).joinToString(", ") { if (de) it.de else it.en }
            Type.Bool -> if (de) "an oder aus" else "on or off"
            is Type.Num -> if (de) "zum Beispiel höher, niedriger oder eine Zahl" else "for example higher, lower or a number"
            Type.Text -> if (de) "einen Namen" else "a name"
        }
        return if (de) cap("Worauf soll ich ${s.de} stellen? Möglich ist $hint.") else cap("What should I set ${s.en} to? Possible: $hint.")
    }

    // ------------------------------------------------------------------ actions

    private suspend fun action(id: String): String {
        val de = de
        val run: suspend () -> String = when (id) {
            "leave" -> {
                {
                    rt.scope.launch { delay(5000); runCatching { rt.leaveSystem() }.onFailure { TLog.e(TAG, "leave", it) } }
                    if (de) "Okay. Ich verlasse das System in ein paar Sekunden. Danach richte mich in der App neu ein." else "Okay. I'll leave the system in a few seconds. Set me up again in the app afterwards."
                }
            }
            "forgetName" -> {
                { rt.nameTraining.forget(); if (de) "Okay, ich habe das Namenstraining gelöscht." else "Okay, I deleted the name training." }
            }
            "removePin" -> {
                {
                    rt.cluster.updateSystemConfig { it.copy(webPinHash = "") }
                    if (de) "Okay, die PIN der Weboberfläche ist entfernt." else "Okay, the web interface PIN is removed."
                }
            }
            "checkUpdates" -> {
                { rt.updates.check(manual = true); if (de) "Ich suche nach Updates. Wenn es eins gibt, siehst du es in der App." else "Checking for updates. If there is one, you'll see it in the app." }
            }
            else -> return if (de) "Das kann ich noch nicht." else "I can't do that yet."
        }
        if (id in SettingsGrammar.RISKY_ACTIONS) {
            pending = Pending(run, System.currentTimeMillis())
            return when (id) {
                "leave" -> if (de) "Soll ich dieses Handy wirklich aus dem System nehmen? Sag ja oder nein." else "Should I really take this phone out of the system? Say yes or no."
                "forgetName" -> if (de) "Soll ich das Namenstraining wirklich löschen? Sag ja oder nein." else "Should I really delete the name training? Say yes or no."
                else -> if (de) "Soll ich die PIN der Weboberfläche wirklich entfernen? Sag ja oder nein." else "Should I really remove the web interface PIN? Say yes or no."
            }
        }
        return run()
    }

    // ------------------------------------------------------------------ LLM fallback (JSON)

    /**
     * Maps a sentence the grammar could not resolve to {"key","value"} with the language model. The answer
     * is only used if the key exists and the value parses with the same grammar, so the model can never
     * set anything outside the registry.
     */
    private suspend fun llmMap(text: String, reg: List<Setting>): Intent? {
        val lines = reg.joinToString("\n") { s ->
            val values = when (val t = s.type) {
                Type.Bool -> "on | off"
                is Type.Num -> "number ${t.min}..${t.max}" + (if (t.seconds) " seconds" else "") + (if (t.percent) " (1.0 = 100%)" else "")
                is Type.Choice -> t.options.joinToString(" | ") { it.words.first().replace("\\w*", "").replace("\\", "") }
                Type.Text -> "short text"
            }
            "${s.key}: ${s.en} = $values"
        }
        val sys = "You map a user's sentence to ONE assistant setting. Settings (key: meaning = allowed values):\n$lines\n" +
            "Current values: " + reg.joinToString(", ") { "${it.key}=${it.read(rt.store.current)}" } + "\n" +
            "Reply with JSON only, like {\"key\":\"speechRate\",\"value\":\"1.2\"}. If the sentence is not about one of these settings, reply {\"key\":null}."
        val out = withTimeoutOrNull(25_000) { rt.brain.quick(listOf(ChatMessage("system", sys), ChatMessage("user", text)), 40) } ?: return null
        val json = Regex("\\{[^{}]*\\}").find(out)?.value ?: return null
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val key = o.optString("key").takeIf { it.isNotBlank() && it != "null" } ?: return null
        val s = reg.firstOrNull { it.key == key } ?: return null
        val raw = o.opt("value")?.toString()?.lowercase()?.trim().orEmpty()
        val cfg = rt.store.current
        val v: Any? = when (val t = s.type) {
            Type.Bool -> when (raw) { "on", "true", "an", "1" -> !s.inverted; "off", "false", "aus", "0" -> s.inverted; else -> null }
            is Type.Num -> raw.replace(',', '.').toFloatOrNull()?.coerceIn(t.min, t.max)
            is Type.Choice -> t.options.firstOrNull { it.value.toString().lowercase() == raw } ?: SettingsGrammar.value(s, raw, cfg)?.let { vv -> t.options.firstOrNull { it.value == vv } }
            Type.Text -> raw.takeIf { it.length in 2..30 }?.replaceFirstChar { it.titlecase() }
        }.let { if (it is Option) it.value else it }
        TLog.i(TAG, "llm mapped \"${text.take(60)}\" -> $json (${if (v == null) "rejected" else "ok"})")
        return v?.let { Intent.Set(s, it) }
    }

    // ------------------------------------------------------------------ options from the catalogs

    private fun voiceOptions(): List<Option> = ModelCatalog.of(ModelKind.TTS).map { m ->
        val n = m.id.substringAfter('-').substringBefore('-') // de_DE-ramona-low -> ramona
        Option(m.id, listOf(n), n.replaceFirstChar { it.titlecase() }, n.replaceFirstChar { it.titlecase() })
    }

    private fun wakeOptions(): List<Option> = runCatching { WakeWordCatalog.list(rt.context) }.getOrDefault(emptyList()).map { w ->
        val p = w.phrase.lowercase().trim()
        Option(w.id, listOfNotNull(Regex.escape(p), p.removePrefix("hey ").removePrefix("okay ").removePrefix("ok ").takeIf { it != p }?.let { Regex.escape(it) }), w.phrase, w.phrase)
    }

    private fun modelOptions(): List<Option> = ModelCatalog.of(ModelKind.LLM).map { m ->
        val words = when {
            "0.5b" in m.id -> listOf("0[.,]5 ?b", "0[.,]5", "null komma fünf", "kleinste\\w*", "kleine\\w*", "klein")
            "1.5b" in m.id -> listOf("1[.,]5 ?b", "1[.,]5", "eins komma fünf", "mittlere\\w*", "mittel")
            "3b" in m.id -> listOf("3 ?b", "drei ?b", "größte\\w*", "groesste\\w*", "große\\w*", "grosse\\w*", "groß")
            else -> listOf(Regex.escape(m.title.lowercase().substringBefore(" (").trim()))
        }
        val short = m.title.substringBefore(" (").substringBefore(" -").trim()
        Option(m.id, words, short, short)
    }

    private fun phrase(s: Setting, v: Any, de: Boolean = this.de) = SettingsRegistry.say(s, v, de)

    private fun cap(s: String) = s.replaceFirstChar { it.titlecase() }

    /** The registry as JSON for the web UI / docs: what can be said for each setting. */
    fun registryJson(): JSONArray = JSONArray().apply {
        val cfg = rt.store.current
        registry().forEach { s ->
            put(JSONObject().put("key", s.key).put("shared", s.shared).put("de", s.de).put("en", s.en)
                .put("value", SettingsRegistry.say(s, s.read(cfg), de)).put("names", JSONArray(s.aliases.map { it.replace("\\w*", "").replace("\\", "") }))
                .put("type", when (s.type) { Type.Bool -> "bool"; is Type.Num -> "number"; is Type.Choice -> "choice"; Type.Text -> "text" }))
        }
    }

    companion object { private const val TAG = "VoiceSettings" }
}
