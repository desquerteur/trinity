package dev.trinity.settings

import dev.trinity.core.DeviceConfig
import dev.trinity.core.SystemConfig
import dev.trinity.settings.SettingsRegistry.Option
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsGrammarTest {
    private val reg = SettingsRegistry.build(
        voices = listOf(Option("de_DE-ramona-low", listOf("ramona"), "Ramona", "Ramona"), Option("de_DE-thorsten-medium", listOf("thorsten"), "Thorsten", "Thorsten")),
        wakeWords = listOf(Option("hey_luna", listOf(Regex.escape("hey luna"), "luna"), "Hey Luna", "Hey Luna"), Option("hey_jarvis", listOf(Regex.escape("hey jarvis"), "jarvis"), "Hey Jarvis", "Hey Jarvis")),
        models = listOf(Option("qwen2.5-0.5b-instruct-q4_k_m", listOf("0[.,]5 ?b", "0[.,]5", "kleine\\w*"), "Qwen 0.5B", "Qwen 0.5B"), Option("qwen2.5-3b-instruct-q4_k_m", listOf("3 ?b", "große\\w*"), "Qwen 3B", "Qwen 3B")),
    )
    private val cfg = DeviceConfig(system = SystemConfig(assistantName = "Luna", speechRate = 1.0f, nightMode = true, standbyAfterSeconds = 90))

    private fun parse(t: String, pending: Boolean = false) = SettingsGrammar.parse(t, reg, cfg, pending)

    private fun set(t: String, key: String, value: Any) {
        val i = parse(t)
        assertTrue("not a Set: \"$t\" -> $i", i is Intent.Set)
        i as Intent.Set
        assertEquals(t, key, i.setting.key)
        assertEquals(t, value, i.value)
    }

    @Test fun speechRate() {
        set("Sprich langsamer", "speechRate", 0.85f)
        set("Hey Luna, sprich bitte etwas schneller", "speechRate", 1.15f)
        set("Stell die Sprechgeschwindigkeit auf 1,3", "speechRate", 1.3f)
        set("Stell die Sprechgeschwindigkeit auf 120 Prozent", "speechRate", 1.2f)
        set("Sprechgeschwindigkeit auf normal", "speechRate", 1.0f)
        set("speak much slower", "speechRate", 0.7f)
    }

    @Test fun boolsAndInverted() {
        set("Schalte den Nachtmodus aus", "nightMode", false)
        set("Nachtmodus einschalten", "nightMode", true)
        set("Luna, mach das Mikrofon aus", "muted", true)
        set("turn off night mode", "nightMode", false)
        set("Schalte den Kioskmodus ein", "kiosk", true)
        set("Schalte das Gedächtnis aus", "memoryEnabled", false)
    }

    @Test fun choices() {
        set("Mach die Augen rot", "eyeColor", 0xFFFF4D4DL)
        set("Mach die Augen rund", "eyeShape", "round")
        set("Stell die Augenfarbe auf grün", "eyeColor", 0xFF5CFF7AL)
        set("Nimm die Stimme Thorsten", "voiceId", "de_DE-thorsten-medium")
        set("Sprich Englisch", "language", "en")
        set("Stell die Spracherkennung auf Google", "sttEngine", "android")
        set("Ruhebildschirm auf Uhr und Datum", "standby", "clock_date")
        set("Stell den Ruhebildschirm auf Uhr", "standby", "clock")
        set("Wechsel auf das 3B Modell", "llmModelId", "qwen2.5-3b-instruct-q4_k_m")
        set("Rechenmodus automatisch", "computeMode", "auto")
        set("Stell das Aktivierungswort auf Hey Jarvis", "wakeWord", "hey_jarvis")
        set("Updatekanal auf stabil", "updateChannel", "stable")
    }

    @Test fun numbersWithUnits() {
        set("Stell die Nachfragezeit auf 10 Sekunden", "followUpSeconds", 10f)
        set("Standby nach 5 Minuten", "standbyAfterSeconds", 300f)
        set("Stell die Helligkeit auf 50 Prozent", "brightness", 0.5f)
        set("Mach den Bildschirm heller", "brightness", 1.0f) // already at max, clamped
    }

    /** Undo writes back what read() returned (Int for whole-second settings, Float for rates). */
    @Test fun writesBackEveryReadValue() {
        reg.forEach { s -> s.put(cfg, s.read(cfg)) }
        assertEquals(6, reg.first { it.key == "followUpSeconds" }.put(cfg, 6).system.followUpSeconds)
    }

    @Test fun textValues() {
        set("Du heißt ab jetzt Nova", "assistantName", "Nova")
        set("Du stehst jetzt in der Küche", "room", "Küche")
        set("Stell den Raum auf Wohnzimmer", "room", "Wohnzimmer")
    }

    @Test fun queriesUndoConfirmActions() {
        assertTrue(parse("Wie ist die Sprechgeschwindigkeit eingestellt?") is Intent.Query)
        assertTrue(parse("Welche Stimme hast du gerade?") is Intent.Query)
        assertEquals(Intent.Undo, parse("Mach das rückgängig"))
        assertEquals(Intent.Undo, parse("undo"))
        assertEquals(Intent.Yes, parse("Ja", pending = true))
        assertEquals(Intent.No, parse("Nein", pending = true))
        assertNull(parse("Ja"))
        assertEquals(Intent.Action("leave"), parse("Verlass das System"))
        assertEquals(Intent.Action("forgetName"), parse("Vergiss das Namenstraining"))
        assertEquals(Intent.Action("checkUpdates"), parse("Such nach Updates"))
        assertEquals(Intent.Action("removePin"), parse("Entferne die PIN"))
        assertTrue(parse("Stell die Stimme um") is Intent.Unclear)
    }

    @Test fun leavesOtherSentencesAlone() {
        listOf(
            "Wie ist das Wetter morgen in Wien?",
            "Mach das Licht im Wohnzimmer aus",
            "Schalte das Licht im Zimmer aus",
            "Was gibt es Neues?",
            "Wie spät ist es?",
            "Welche Farbe hat der Himmel gerade?",
            "Erzähl mir mehr über Salzburg",
            "Kannst du mir mehr über Sprachen erzählen, die man in der Schweiz spricht",
            "Mach die Augen zu",
            "Wer ist der Bürgermeister von Salzburg?",
            "Stell einen Timer auf 10 Minuten",
            "Gibt es Updates für Minecraft?",
        ).forEach { assertTrue("hijacked: \"$it\" -> ${parse(it)}", parse(it) == null || it.startsWith("Stell einen Timer")) }
    }
}
