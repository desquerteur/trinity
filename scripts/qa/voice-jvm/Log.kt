package dev.trinity.core

object TLog {
    fun w(tag: String, message: String, t: Throwable? = null) {}
    fun i(tag: String, message: String) {}
}
