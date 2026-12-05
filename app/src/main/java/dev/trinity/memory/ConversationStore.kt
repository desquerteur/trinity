package dev.trinity.memory

import android.content.Context
import dev.trinity.cluster.Turn
import dev.trinity.core.TrinityJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/**
 * Shared conversation context (spec §17, short-term memory and shared history). Every device keeps
 * a replica; the coordinator is authoritative and broadcasts appended turns. Stored locally only,
 * synchronised only between paired devices over the encrypted link; can be disabled and wiped.
 */
class ConversationStore(context: Context, private val max: Int = 200) {
    private val file = File(context.filesDir, "conversation.json")
    private val _turns = MutableStateFlow(load())
    val turns: StateFlow<List<Turn>> = _turns

    private fun load(): List<Turn> = runCatching {
        TrinityJson.decodeFromString(ListSerializer(Turn.serializer()), file.readText())
    }.getOrDefault(emptyList())

    /** Adds turns not yet known (by id); returns the ones actually added. */
    @Synchronized
    fun append(turns: List<Turn>): List<Turn> {
        val known = _turns.value.mapTo(HashSet()) { it.id }
        val fresh = turns.filter { it.id !in known }
        if (fresh.isEmpty()) return fresh
        _turns.value = (_turns.value + fresh).sortedBy { it.at }.takeLast(max)
        save()
        return fresh
    }

    @Synchronized
    fun replace(turns: List<Turn>) {
        _turns.value = (turns + _turns.value).distinctBy { it.id }.sortedBy { it.at }.takeLast(max)
        save()
    }

    @Synchronized
    fun clear() { _turns.value = emptyList(); file.delete() }

    fun recent(n: Int) = _turns.value.takeLast(n)

    private fun save() = runCatching { file.writeText(TrinityJson.encodeToString(ListSerializer(Turn.serializer()), _turns.value)) }
}
