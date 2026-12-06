package dev.trinity.intelligence

/** Device-local settings; never overrides an Auto measurement or an RPC worker's cache. */
internal enum class KvCacheProfile(val id: String, private val type: String?) {
    DEFAULT("default", null),
    F16_FLASH("f16-flash", "f16"),
    Q8_FLASH("q8-flash", "q8_0");

    fun args(cpuVariant: String, split: Boolean): List<String> = when {
        split -> emptyList()
        type != null -> listOf("-fa", "on", "-ctk", type, "-ctv", type)
        cpuVariant != "v8" -> listOf("-fa", "on")
        else -> emptyList()
    }

    companion object {
        fun valid(value: String) = entries.any { it.id == value }
        fun effective(value: String, computeMode: String): KvCacheProfile =
            if (computeMode == "single") entries.find { it.id == value } ?: DEFAULT else DEFAULT
    }
}
