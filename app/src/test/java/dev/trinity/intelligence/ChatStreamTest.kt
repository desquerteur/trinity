package dev.trinity.intelligence

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import java.io.BufferedReader
import java.io.IOException
import java.io.StringReader

/** Synthetic SSE fixtures, not a claim of multi-phone disconnect testing. */
class ChatStreamTest {
    private val delta = """{"choices":[{"delta":{"content":"partial"},"finish_reason":null}]}"""
    private val finish = """{"choices":[{"delta":{},"finish_reason":"stop"}]}"""
    private fun event(data: String) = "data: $data\n\n"

    private suspend fun consume(
        wire: String,
        strict: Boolean = true,
        onChunk: suspend (JsonObject) -> Unit = {},
    ) = readChatStream(wire.reader().buffered(), strict, onChunk)

    private suspend fun expectFailure(wire: String, onChunk: suspend (JsonObject) -> Unit = {}) {
        try {
            consume(wire, onChunk = onChunk)
            fail("interrupted/error stream must not succeed")
        } catch (_: IOException) { }
    }

    @Test fun emptyEofIsNotLocalSuccess() = runTest { expectFailure("") }

    @Test fun partialEofFailsAfterDeliveringTextOnce() = runTest {
        val chunks = mutableListOf<String>()
        expectFailure(event(delta)) {
            chunks += it.getValue("choices").jsonArray[0].jsonObject
                .getValue("delta").jsonObject.getValue("content").jsonPrimitive.content
        }
        assertEquals(listOf("partial"), chunks) // No replay or retry after emission.
    }

    @Test fun nullOrEmptyFinishReasonDoesNotComplete() = runTest {
        expectFailure(event(delta))
        expectFailure(event(finish.replace("\"stop\"", "\"\"")))
        expectFailure(event(finish.replace("\"stop\"", "null")))
    }

    @Test fun doneCompletesWithOrWithoutText() = runTest {
        consume(event("[DONE]"))
        consume(event(delta) + event("[DONE]"))
    }

    @Test fun finishCompletesWithoutDoneAndKeepsLaterTimings() = runTest {
        val chunks = mutableListOf<JsonObject>()
        consume(event(delta) + event(finish) + event("""{"choices":[],"timings":{"predicted_per_second":12.5}}""")) {
            chunks += it
        }
        assertEquals(3, chunks.size)
        assertTrue(chunks.last().containsKey("timings"))
    }

    @Test fun lengthFinishIsAlsoTerminal() = runTest {
        consume(event(finish.replace("stop", "length")))
    }

    @Test fun topLevelErrorFailsEvenBeforeDone() = runTest {
        expectFailure(event("""{"error":{"message":"worker disconnected"}}""") + event("[DONE]"))
    }

    @Test fun namedErrorEventFailsWithOrWithoutData() = runTest {
        expectFailure("event: error\ndata: {\"message\":\"worker disconnected\"}\n\n" + event("[DONE]"))
        expectFailure("event: error\n\n" + event("[DONE]"))
    }

    @Test fun errorAfterPartialOrFinishStillFails() = runTest {
        expectFailure(event(delta) + event("""{"error":"disconnected"}"""))
        expectFailure(event(finish) + event("""{"error":"disconnected"}"""))
    }

    @Test fun malformedLocalDataFailsEvenWhenFollowedByDone() = runTest {
        expectFailure(event("{broken") + event("[DONE]"))
        expectFailure(event("[]") + event("[DONE]"))
    }

    @Test fun commentsAndMultilineDataAreSupported() = runTest {
        consume(": heartbeat\n\nevent: message\ndata: {\"choices\":\ndata: [{\"finish_reason\":\"stop\"}]}\n\n")
    }

    @Test fun legacyExternalEofAndMalformedToleranceIsPreserved() = runTest {
        consume("", strict = false)
        consume(event(delta), strict = false)
        consume(event("{broken"), strict = false)
        var chunks = 0
        consume("data: $delta\ndata: $delta\ndata: [DONE]\n", strict = false) { chunks++ }
        assertEquals(2, chunks)
    }

    @Test fun explicitExternalErrorIsNotSuccessfulCompletion() = runTest {
        try {
            consume(event("""{"error":"denied"}"""), strict = false)
            fail("explicit errors must fail external streams too")
        } catch (_: IOException) { }
    }

    @Test fun callbackCancellationPropagatesUnchanged() = runTest {
        val cancelled = CancellationException("cancelled by caller")
        try {
            consume(event(delta) + event("[DONE]")) { throw cancelled }
            fail("cancellation must escape the parser")
        } catch (e: CancellationException) {
            assertSame(cancelled, e)
        }
    }
    @Test fun nullErrorAndRoleOnlyChunkDoNotCauseFalseFailure() = runTest {
        consume(event("""{"error":null,"choices":[{"delta":{"role":"assistant","content":null},"finish_reason":null}]}""") + event("[DONE]"))
    }

    @Test fun readFailureAfterPartialTextPropagatesWithoutReplay() = runTest {
        val disconnected = IOException("simulated socket closed")
        val lines = listOf("data: $delta", "")
        var index = 0
        var chunks = 0
        val reader = object : BufferedReader(StringReader("")) {
            override fun readLine(): String? = if (index < lines.size) lines[index++] else throw disconnected
        }
        try {
            readChatStream(reader, requireTerminal = true) { chunks++ }
            fail("read failure must escape")
        } catch (e: IOException) {
            assertSame(disconnected, e)
        }
        assertEquals(1, chunks)
    }

    @Test fun cancelledJobCannotAcceptDone() = runTest {
        var succeeded = false
        val job = launch {
            currentCoroutineContext().cancel()
            consume(event("[DONE]"))
            succeeded = true
        }
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(succeeded)
    }
}