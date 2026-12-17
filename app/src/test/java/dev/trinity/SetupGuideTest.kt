package dev.trinity

import dev.trinity.SetupGuide.Language
import dev.trinity.SetupGuide.Topic
import org.junit.Assert.*
import org.junit.Test

class SetupGuideTest {
    @Test fun accessExplainsTheChosenRecognizerBeforePractice() {
        for (language in Language.entries) {
            val android = SetupGuide.card(Topic.ACCESS, language, "").line
            assertTrue(android.contains("Google") && android.contains("Server", ignoreCase = true))
            val local = SetupGuide.card(Topic.ACCESS, language, "", localStt = true).line
            assertTrue(local.contains("Whisper"))
            assertFalse(local.contains("Google"))
        }
    }

    @Test fun recognizesExactHelpInBothLanguages() {
        listOf("Hilfe", "HELP!", "Hey Luna, Hilfe.", "Hey Luna, help", "Was kannst du?").forEach {
            assertTrue(it, SetupGuide.isHelp(it))
        }
        listOf("Help 123", "Help me with maths", "Kannst du mir Hilfe beim Kochen geben?",
            "Hey Luna, stell einen Timer", "A phone with help").forEach {
            assertFalse(it, SetupGuide.isHelp(it))
        }
    }

    @Test fun examplesRespectTheConfiguredWakePhraseAndAreNotNarrated() {
        for (language in Language.entries) {
            for (topic in listOf(Topic.FIRST_REPLY, Topic.EXAMPLE, Topic.HELP)) {
                val card = SetupGuide.card(topic, language, "Hey Jarvis")
                assertTrue(card.example.orEmpty().contains("Hey Jarvis"))
                assertFalse(card.line.contains("Hey Jarvis"))
            }
        }
        assertEquals("„Hey Luna, Hilfe“", SetupGuide.card(Topic.HELP, Language.GERMAN, "Hey Luna").example)
        assertEquals("“Hey Luna, help”", SetupGuide.card(Topic.HELP, Language.ENGLISH, "Hey Luna").example)
    }

    @Test fun replayWelcomeShowsButDoesNotSpeakThePotentialBareWakeName() {
        for (language in Language.entries) {
            for (name in listOf("Luna", "Nova")) {
                val card = SetupGuide.card(Topic.WELCOME, language, "Hey $name", name)
                assertTrue(card.title.contains(name))
                assertFalse(card.line.contains(name))
            }
        }
    }

    @Test fun helpPointsToSettingsAndDoesNotSpeakTheWakeWord() {
        val de = SetupGuide.helpAnswer(Language.GERMAN)
        val en = SetupGuide.helpAnswer(Language.ENGLISH)
        assertTrue(de.contains("Einstellungen"))
        assertTrue(en.contains("Settings"))
        assertFalse(de.contains("Hey Luna"))
        assertFalse(en.contains("Hey Luna"))
    }
}
