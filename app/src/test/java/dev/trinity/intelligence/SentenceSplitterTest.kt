package dev.trinity.intelligence

import org.junit.Assert.assertEquals
import org.junit.Test

class SentenceSplitterTest {
    private fun feed(text: String): List<String> {
        val s = SentenceSplitter()
        val out = mutableListOf<String>()
        // token-like pieces of 3 characters, as a model streams them
        text.chunked(3).forEach { out += s.push(it) }
        s.flush()?.let { out += it }
        return out
    }

    @Test fun shortSentencesAreEmittedBeforeTheStreamEnds() {
        val s = SentenceSplitter()
        assertEquals(emptyList<String>(), s.push("Ja!"))
        assertEquals(listOf("Ja!", "Das geht."), s.push(" Das geht. N"))
        assertEquals("N", s.flush())
    }

    @Test fun shortSentenceAndTitleKeepFifoOrder() {
        assertEquals(
            listOf("Ja.", "Dr. Meyer ist da.", "Soll ich warten?"),
            feed("Ja. Dr. Meyer ist da. Soll ich warten?"),
        )
    }

    @Test fun firstClauseSplitsEarlyAtComma() {
        val out = feed("Morgen wird es in Wien kalt, mit Temperaturen um null Grad und leichtem Schneefall am Nachmittag.")
        assertEquals("Morgen wird es in Wien kalt,", out.first())
        assertEquals(2, out.size)
    }

    @Test fun shortCommaClausesStayTogetherAfterTheFirst() {
        val out = feed("Das ist der erste Satz hier. Ja, gut, danke dir sehr für die Frage heute.")
        assertEquals(listOf("Das ist der erste Satz hier.", "Ja, gut, danke dir sehr für die Frage heute."), out)
    }

    @Test fun numbersAndAbbreviationsDoNotSplit() {
        val out = feed("Es hat heute 3,5 Grad und z.B. etwas Wind aus Westen. Danach wird es wärmer am Abend.")
        assertEquals(2, out.size)
        assertEquals("Es hat heute 3,5 Grad und z.B. etwas Wind aus Westen.", out[0])
    }

    @Test fun longRunWithoutPunctuationIsCut() {
        val words = (1..30).joinToString(" ") { "wort$it" }
        val out = feed(words)
        assertEquals(2, out.size)
        assertEquals(22, out[0].split(" ").size)
    }
}
