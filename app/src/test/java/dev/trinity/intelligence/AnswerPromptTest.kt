package dev.trinity.intelligence

import dev.trinity.cluster.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerPromptTest {
    private fun turn(role: String, text: String, device: String = "node") =
        Turn("$role-$text", role, text, device, device, 0)
    private fun pair(text: String) = listOf(turn("user", text), turn("assistant", "reply to $text"))

    @Test fun changingClockDoesNotChangeTheSystemOrHistoryPrefix() {
        val history = pair("old question")
        val early = AnswerPrompt.messages("system", history, "new question", "12:01")
        val late = AnswerPrompt.messages("system", history, "new question", "12:03")
        assertEquals(early.dropLast(1), late.dropLast(1))
        assertEquals(history.map { it.text }, late.drop(1).dropLast(1).map { it.content })
        assertTrue(late.last().content.startsWith("new question\n\n"))
        assertTrue(late.last().content.endsWith("12:03."))
        assertFalse(late.any { "12:01" in it.content })
    }

    @Test fun capsHistoryAtThreeCompleteExchangesAndKeepsTheirOrder() {
        val history = (1..6).flatMap { pair("question $it") }
        val messages = AnswerPrompt.messages("system", history, "new", "now")
        assertEquals(history.takeLast(6).map { it.text }, messages.drop(1).dropLast(1).map { it.content })
        assertEquals(listOf("system", "user", "assistant", "user", "assistant", "user", "assistant", "user"),
            messages.map { it.role })
    }

    @Test fun characterBudgetDropsOldExchangesWithoutTruncatingRecentOnes() {
        val newest = listOf(turn("user", "newest"), turn("assistant", "a".repeat(900)))
        val history = pair("b".repeat(200)) + newest
        val messages = AnswerPrompt.messages("system", history, "new", "now")
        assertEquals(newest.map { it.text }, messages.drop(1).dropLast(1).map { it.content })
        val tooLong = pair("c".repeat(1_200))
        assertEquals(2, AnswerPrompt.messages("system", newest + tooLong, "new", "now").size)
    }

    @Test fun incompleteAndCrossDeviceTurnsDoNotBreakRoleAlternation() {
        val valid = pair("complete")
        val history = valid + listOf(turn("user", "interrupted"), turn("assistant", "other", "other-node"),
            turn("user", "pending"))
        val messages = AnswerPrompt.messages("system", history, "new", "now")
        assertEquals(valid.map { it.text }, messages.drop(1).dropLast(1).map { it.content })
    }

    @Test fun liveSearchContextIsNotCarriedIntoTheNextPrompt() {
        val search = AnswerPrompt.messages("system", emptyList(), "latest?", "now", "live sources")
        assertEquals(ChatMessage("system", "system\n\nlive sources"), search.first())
        val normal = AnswerPrompt.messages("system", pair("latest?"), "next", "now")
        assertTrue(normal.none { "live sources" in it.content })
    }
}
