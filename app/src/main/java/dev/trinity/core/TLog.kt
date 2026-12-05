package dev.trinity.core

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Logcat plus a small in-memory ring buffer shown in the diagnostics screen. No audio or chat content is logged. */
object TLog {
    private const val MAX = 400
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val buf = ArrayDeque<String>()
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines

    @Synchronized
    private fun add(level: String, tag: String, msg: String) {
        buf.addLast("${fmt.format(Date())} $level/$tag: $msg")
        while (buf.size > MAX) buf.removeFirst()
        _lines.value = buf.toList()
    }

    fun i(tag: String, msg: String) { Log.i("Trinity/$tag", msg); add("I", tag, msg) }
    fun w(tag: String, msg: String, t: Throwable? = null) {
        Log.w("Trinity/$tag", msg, t); add("W", tag, msg + (t?.let { " (${it.javaClass.simpleName}: ${it.message})" } ?: ""))
    }
    fun e(tag: String, msg: String, t: Throwable? = null) {
        Log.e("Trinity/$tag", msg, t); add("E", tag, msg + (t?.let { " (${it.javaClass.simpleName}: ${it.message})" } ?: ""))
    }
    fun d(tag: String, msg: String) { Log.d("Trinity/$tag", msg) }
}
