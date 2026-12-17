package dev.trinity

import java.util.Locale

/** Shared, local help. Exact intents keep requests such as "help me with maths" with the assistant. */
object SetupGuide {
    const val DEFAULT_NAME = "Luna"
    const val DEFAULT_WAKE = "hey_luna"

    enum class Language(val code: String, val locale: Locale) {
        GERMAN("de", Locale.GERMANY), ENGLISH("en", Locale.US);

        fun text(de: String, en: String): String = if (this == ENGLISH) en else de

        companion object {
            fun from(code: String): Language = if (code == "en") ENGLISH else GERMAN
        }
    }

    private val punctuation = Regex("[^\\p{L}\\p{N}]+")
    private val helpCommands = setOf("hilfe", "help", "zeige mir die hilfe", "show me help", "was kannst du", "what can you do")

    fun isHelp(utterance: String): Boolean {
        val command = utterance.lowercase(Locale.ROOT).replace(punctuation, " ").trim()
        return command.removePrefix("hey luna ") in helpCommands
    }

    fun helpAnswer(language: Language): String = language.text(
        "Ich kann dir die Uhrzeit sagen, Fragen beantworten und Timer stellen. Sag zum Beispiel: Stell einen Timer für fünf Minuten. " +
            "Drücke länger neben meine Augen, um Einstellungen zu öffnen oder ein Gerät hinzuzufügen. " +
            "In den Einstellungen kannst du die Einführung jederzeit wiederholen.",
        "I can tell you the time, answer questions, and set timers. For example, say: Set a timer for five minutes. " +
            "Press and hold beside my eyes to open settings or add a device. You can replay this guide in Settings.",
    )

    enum class Topic { WELCOME, NETWORK, SYSTEM, PERSONALITY, MODEL, ACCESS, READY, FIRST_REPLY, EXAMPLE, HELP }

    data class Card(val title: String, val line: String, val example: String? = null)

    /** Examples are separate from narration: Luna never speaks her wake phrase into an active mic. */
    fun card(topic: Topic, language: Language, wakePhrase: String, name: String = DEFAULT_NAME, localStt: Boolean = false): Card = with(language) {
        when (topic) {
            Topic.WELCOME -> Card(text("Hallo, ich bin $name", "Hi, I'm $name"), text(
                // Replay can run while bare-name listening is enabled; put the name in the heading only.
                "Hallo! Ich führe dich durch die Einrichtung von Trinity. Du kannst jederzeit ohne Einführung weitermachen.",
                "Hello! I'll guide you through setting up Trinity. You can continue without the guide at any time.",
            ))
            Topic.NETWORK -> Card(text("WLAN verbinden", "Connect to Wi-Fi"), text(
                "Verbinde dieses Handy mit deinem WLAN. Einmalig lädt Trinity Modelle aus dem Internet. Für die Kopplung gehören deine Handys ins gleiche WLAN.",
                "Connect this phone to Wi-Fi. Trinity downloads its models once. To pair phones, put them on the same Wi-Fi network.",
            ))
            Topic.SYSTEM -> Card(text("Ein System für deine Geräte", "One system for your phones"), text(
                "Gib diesem Handy einen Namen und einen Raum. Erstelle ein System oder öffne auf einem gekoppelten Handy Gerät hinzufügen und verwende den QR-Code oder die sechsstellige Nummer.",
                "Give this phone a name and a room. Create a system, or open Add Device on an existing Trinity phone and use its QR or six-digit code.",
            ))
            Topic.PERSONALITY -> Card(text("Name und Stimme", "Name and voice"), text(
                "Wähle meinen Namen, meine Sprache und meine Stimme. Die Weckphrase ist ein eigenes Sprachmodell und kann anders lauten als mein Name.",
                "Choose my name, language, and voice. The wake phrase has its own speech model and can be different from my name.",
            ))
            Topic.MODEL -> Card(text("Antworten berechnen", "Choose where answers run"), text(
                "Dieses Handy kann Antworten selbst berechnen oder als Sprachgerät ein anderes Trinity-Handy dafür nutzen.",
                "This phone can compute answers itself, or act as a voice satellite and let another Trinity phone do the work.",
            ))
            Topic.ACCESS -> Card(text("Mikrofon und Ton", "Microphone and sound"), if (localStt) text(
                "Die Weckphrase erkenne ich auf diesem Handy. Whisper schreibt deine Sprache nach dem Modell-Download hier in Text um. Für Sprachbefehle brauche ich das Mikrofon.",
                "I detect the wake phrase on this phone. Once downloaded, Whisper transcribes your speech here too. Voice commands need microphone access.",
            ) else text(
                "Die Weckphrase erkenne ich auf diesem Handy. Für Sprachbefehle nutzt Trinity standardmäßig den Android-Sprachdienst, oft von Google. Er kann Sprachaufnahmen an seine Server senden. Mit Whisper bleibt die Erkennung auf dem Handy.",
                "I detect the wake phrase on this phone. By default, Android’s speech service, often Google, handles voice commands. It may send audio to its servers. Choose Whisper for on-device transcription.",
            ))
            Topic.READY -> Card(text("Sprachmodelle vorbereiten", "Prepare speech models"), text(
                "Hier siehst du die Downloads und die Webadresse deines Systems. Ist die Stimme noch nicht bereit, kannst du meine Antwort lesen.",
                "Here you can see your downloads and your system's web address. If my voice isn't ready, you can still read my reply.",
            ))
            Topic.FIRST_REPLY -> Card(text("Probier deine erste Frage", "Try your first question"), text(
                "Sag die Weckphrase oder nutze die Taste unten. Warte auf den Ton und frag nach der Uhrzeit. Dafür brauchst du kein großes Sprachmodell.",
                "Say the wake phrase or use the button below. Wait for the cue, then ask for the time. This works without a language model.",
            ), text("„$wakePhrase“ → „Wie spät ist es?“", "“$wakePhrase” → “What time is it?”"))
            Topic.EXAMPLE -> Card(text("Ein nützlicher Befehl", "One useful command"), text(
                "Du kannst beim Kochen per Sprache einen Timer stellen. Das hier ist nur ein Beispiel: Die Einführung startet keinen Timer.",
                "You can set a hands-free timer while cooking. This is only an example: the guide does not start a timer.",
            ), text("„$wakePhrase“ → „Stell einen Timer für fünf Minuten.“", "“$wakePhrase” → “Set a timer for five minutes.”"))
            Topic.HELP -> Card(text("Frag mich nach Hilfe", "Ask me for help"), text(
                "Bitte mich nach der Weckphrase um Hilfe. In den Einstellungen kannst du diese Einführung wiederholen oder optional meinen Rufnamen trainieren.",
                "Ask me for help after the wake phrase. In Settings you can replay this guide or optionally train me to respond to my name on its own.",
            ), text("„$wakePhrase, Hilfe“", "“$wakePhrase, help”"))
        }
    }
}
