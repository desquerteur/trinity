package android.os

import java.io.ByteArrayOutputStream

class Bundle(private val text: String) {
    fun getStringArrayList(key: String) = arrayListOf(text)
}
object Build { object VERSION { const val SDK_INT = 34 } }
object Looper { fun getMainLooper() = this }
class Handler(looper: Looper) {
    fun post(block: () -> Unit) = block()
}
class ParcelFileDescriptor {
    companion object { fun createPipe() = arrayOf(ParcelFileDescriptor(), ParcelFileDescriptor()) }
    class AutoCloseOutputStream(fd: ParcelFileDescriptor) : ByteArrayOutputStream()
    fun close() {}
}
