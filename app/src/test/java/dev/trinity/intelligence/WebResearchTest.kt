package dev.trinity.intelligence

import dev.trinity.intelligence.WebResearch.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class WebResearchTest {
    @Test fun classifiesTimeAndDate() {
        assertEquals(Kind.TIME, WebResearch.classify("Wie spät ist es?"))
        assertEquals(Kind.TIME, WebResearch.classify("what time is it"))
        assertEquals(Kind.DATE, WebResearch.classify("Welches Datum haben wir heute?"))
        assertEquals(Kind.DATE, WebResearch.classify("Der Wievielte ist heute?"))
    }

    @Test fun classifiesWeatherNewsSearch() {
        assertEquals(Kind.WEATHER, WebResearch.classify("Wie wird das Wetter morgen in Salzburg?"))
        assertEquals(Kind.WEATHER, WebResearch.classify("Regnet es heute?"))
        assertEquals(Kind.NEWS, WebResearch.classify("Was gibt es für Nachrichten?"))
        assertEquals(Kind.SEARCH, WebResearch.classify("Nachrichten über Tesla"))
        assertEquals(Kind.SEARCH, WebResearch.classify("Wer ist der Bürgermeister von Salzburg?"))
        assertEquals(Kind.SEARCH, WebResearch.classify("Recherchiere, wie viel ein Raspberry Pi 5 kostet"))
    }

    @Test fun plainQuestionsStayOffline() {
        assertNull(WebResearch.classify("Was ist drei mal vier?"))
        assertNull(WebResearch.classify("Erzähl mir einen Witz"))
        assertNull(WebResearch.classify("Guten Morgen Luna"))
    }

    @Test fun weatherPlaceAndDay() {
        assertEquals("Salzburg", WebResearch.weatherPlace("Wie wird das Wetter morgen in Salzburg?"))
        assertEquals("Wien", WebResearch.weatherPlace("Wetter für Wien"))
        assertEquals("", WebResearch.weatherPlace("wie ist das wetter"))
        assertEquals(1, WebResearch.weatherDay("Wetter morgen"))
        assertEquals(2, WebResearch.weatherDay("Wetter übermorgen"))
        assertEquals(0, WebResearch.weatherDay("Wetter jetzt"))
    }

    @Test fun queryDropsFiller() {
        assertEquals("wie viel ein Raspberry Pi 5 kostet", WebResearch.query("Hey Luna, recherchiere bitte, wie viel ein Raspberry Pi 5 kostet?"))
    }

    @Test fun clockAnswers() {
        val cal = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 5, 21, 7) }
        assertEquals("Es ist 21:07 Uhr.", WebResearch.clockAnswer(Kind.TIME, "de", cal.time))
        assertTrue(WebResearch.clockAnswer(Kind.DATE, "de", cal.time).contains("5. Dezember 2026"))
    }

    @Test fun cleanStripsHtml() {
        assertEquals("A & B 'c'", WebResearch.clean("<b>A</b> &amp; B &#39;c&#39;"))
    }
}
