package dev.trinity.models

import android.content.Context
import java.io.File

enum class ModelKind { LLM, STT, TTS }

/**
 * A downloadable model. [sha256] and [sizeBytes] are taken from the upstream hosting
 * (Hugging Face LFS metadata / GitHub release asset digest, checked 5 Dec 2026); every download
 * is verified against them before it is used (spec §11 "Integritätsprüfung").
 */
data class ModelSpec(
    val id: String,
    val kind: ModelKind,
    val title: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
    val license: String,
    /** RAM the runtime needs with this model loaded (estimate for the planner / UI). */
    val ramMb: Int = 0,
    val language: String = "",
    /** For archives: the file inside the extracted folder that marks it complete. */
    val archive: Boolean = false,
    val voiceGender: String = "",
    /** Added by the user (system setting), not part of the built-in catalog. */
    val custom: Boolean = false,
    /** Requires explicit selection; not an automatic substitute for another model. */
    val experimental: Boolean = false,
    /** Voice-oriented chat template option for pinned models that support it. */
    val disableReasoning: Boolean = false,
) {
    /** File name on disk; custom models are prefixed so two URLs with the same name never collide. */
    val fileName: String get() = if (custom) "custom-$id-" + url.substringAfterLast('/').substringBefore('?').ifBlank { "model.bin" } else url.substringAfterLast('/')
    /** Imported on one phone; other phones copy it over the LAN (`trinity-peer://<file>`). */
    val peerFile: String? get() = if (url.startsWith(PEER_SCHEME)) url.removePrefix(PEER_SCHEME) else null

    companion object { const val PEER_SCHEME = "trinity-peer://" }
}

object ModelCatalog {
    /** User-added models of the current system, kept in step with SystemConfig.customModels by the runtime. */
    @Volatile var customModels: List<ModelSpec> = emptyList()

    fun setCustom(list: List<dev.trinity.core.CustomModel>) {
        customModels = list.mapNotNull { c ->
            val kind = runCatching { ModelKind.valueOf(c.kind) }.getOrNull() ?: return@mapNotNull null
            if (kind == ModelKind.TTS) return@mapNotNull null
            ModelSpec(c.id, kind, c.title.ifBlank { c.url.substringAfterLast('/') }, c.url, c.sizeBytes, c.sha256, "user-supplied", custom = true,
                ramMb = ModelMemory.catalogRamMb(ModelMemory.estimatedRamMb(
                    custom = true, llm = kind == ModelKind.LLM, ramMb = 0,
                    declaredSizeBytes = c.sizeBytes, installedSizeBytes = 0,
                )))
        }
    }

    val all: List<ModelSpec> get() = builtin + customModels

    private val builtin = listOf(
        // ---------- LLM (GGUF, llama.cpp) ----------
        ModelSpec(
            "qwen2.5-0.5b-instruct-q4_k_m", ModelKind.LLM, "Qwen2.5 0.5B Instruct (Q4_K_M) - for 2-3 GB phones",
            "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
            491400032, "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db", "Apache-2.0", ramMb = 900,
        ),
        ModelSpec(
            "qwen2.5-1.5b-instruct-q4_k_m", ModelKind.LLM, "Qwen2.5 1.5B Instruct (Q4_K_M) - default, 4 GB+ phones",
            "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
            1117320736, "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e", "Apache-2.0", ramMb = 1700,
        ),
        ModelSpec(
            "qwen2.5-3b-instruct-q4_k_m", ModelKind.LLM, "Qwen2.5 3B Instruct (Q4_K_M) - 6 GB+ phones",
            "https://huggingface.co/Qwen/Qwen2.5-3B-Instruct-GGUF/resolve/main/qwen2.5-3b-instruct-q4_k_m.gguf",
            2104932768, "626b4a6678b86442240e33df819e00132d3ba7dddfe1cdc4fbb18e0a9615c62d", "Qwen Research License", ramMb = 2900,
        ),
        ModelSpec(
            "qwen3.5-2b-q4_k_m", ModelKind.LLM, "Qwen3.5 2B (Q4_K_M) - experimental",
            "https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/resolve/f6d5376be1edb4d416d56da11e5397a961aca8ae/Qwen3.5-2B-Q4_K_M.gguf",
            1280835840, "aaf42c8b7c3cab2bf3d69c355048d4a0ee9973d48f16c731c0520ee914699223", "Apache-2.0",
            ramMb = 2050, experimental = true, disableReasoning = true,
        ),
        // ---------- STT (whisper.cpp ggml) ----------
        ModelSpec(
            "whisper-base-q5_1", ModelKind.STT, "Whisper base, multilingual (q5_1, 60 MB)",
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin",
            59707625, "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898", "MIT", ramMb = 200,
        ),
        ModelSpec(
            "whisper-small-q5_1", ModelKind.STT, "Whisper small, multilingual (q5_1, 190 MB) - better German",
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin",
            190085487, "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb", "MIT", ramMb = 500,
        ),
        // ---------- TTS (Piper voices, packaged by sherpa-onnx) ----------
        voice("de_DE-kerstin-low", "Kerstin (German, female)", 67107768, "4bfe121d5f690a3b87acecd7ae1e70b48f4589ce6ae9f45a1809e6eb19fad97b", "de", "female"),
        voice("de_DE-ramona-low", "Ramona (German, female)", 67084795, "79f985c10f86c4d58205b519abc488aa65eb713d54665ff729880a02e2625a42", "de", "female"),
        voice("de_DE-thorsten-medium", "Thorsten (German, male)", 67214254, "50487d9c95fdf2191f31d2588569381063ba1591dcd4c7d4bdd30f12b2191714", "de", "male"),
        voice("en_US-amy-medium", "Amy (English, female)", 67223746, "9a5d1fc497f85e8022b785bff5f8105203b1e33099ee6265203efc70b0cb0264", "en", "female"),
        voice("en_US-lessac-medium", "Lessac (English, female)", 67230653, "9e3febfacf0abf4270172d2958bcec246032b7e88efc2720840cc80c93de334e", "en", "female"),
        voice("en_US-ryan-medium", "Ryan (English, male)", 67213100, "c546af78b6395b4e7c4ce1ed899438b64426a362f5d4ec5fecd090ded9ad7505", "en", "male"),
    )

    private fun voice(name: String, title: String, size: Long, sha: String, lang: String, gender: String) = ModelSpec(
        id = name, kind = ModelKind.TTS, title = title,
        url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-$name.tar.bz2",
        sizeBytes = size, sha256 = sha, license = "Piper voice (see MODEL_CARD in archive)", ramMb = 150,
        language = lang, archive = true, voiceGender = gender,
    )

    fun byId(id: String) = all.firstOrNull { it.id == id }
    fun of(kind: ModelKind) = all.filter { it.kind == kind }

    fun dir(ctx: Context): File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "models").apply { mkdirs() }

    /** Path of the usable model: the GGUF/bin file, or the extracted voice folder. */
    fun localPath(ctx: Context, spec: ModelSpec): File =
        if (spec.archive) File(dir(ctx), "vits-piper-${spec.id}") else File(dir(ctx), spec.fileName)

    /**
     * Conservative admission heuristic in MiB, not a guarantee of inference memory use.
     * Unknown sizes must not be treated as zero RAM by automatic local fallback.
     */
    fun estimatedRamMb(context: Context, spec: ModelSpec): Long? {
        val installedBytes = if (spec.custom && spec.kind == ModelKind.LLM) {
            runCatching { localPath(context, spec).takeIf { it.isFile }?.length() ?: 0L }
                .getOrDefault(0L)
        } else 0L
        return ModelMemory.estimatedRamMb(
            custom = spec.custom, llm = spec.kind == ModelKind.LLM, ramMb = spec.ramMb,
            declaredSizeBytes = spec.sizeBytes, installedSizeBytes = installedBytes,
        )
    }

    fun isInstalled(ctx: Context, spec: ModelSpec): Boolean {
        val p = localPath(ctx, spec)
        return if (spec.archive) File(p, "${spec.id}.onnx").exists() && File(p, "tokens.txt").exists() && File(p, "espeak-ng-data").isDirectory
        else p.exists() && (spec.sizeBytes <= 0 || p.length() == spec.sizeBytes) && File(p.path + ".verified").exists()
    }

    /** Stable id for a user-added model. */
    fun customId(url: String): String = "c" + dev.trinity.cluster.Crypto.sha256(url.toByteArray()).take(5).joinToString("") { "%02x".format(it) }

    /** Picks a default LLM from the device RAM (leaves room for STT, TTS and Android). */
    fun defaultLlmFor(totalRamMb: Long): String = when {
        totalRamMb >= 7000 -> "qwen2.5-3b-instruct-q4_k_m"
        totalRamMb >= 3500 -> "qwen2.5-1.5b-instruct-q4_k_m"
        else -> "qwen2.5-0.5b-instruct-q4_k_m"
    }

    fun defaultVoice(lang: String) = if (lang == "en") "en_US-amy-medium" else "de_DE-kerstin-low"
}
