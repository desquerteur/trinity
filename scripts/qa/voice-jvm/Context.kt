package android.content
import java.io.File

class Context(val filesDir: File) {
    val applicationContext get() = this
    val packageName = "fixture"
}
class Intent(action: String) {
    fun putExtra(key: String, value: Any) = this
}
