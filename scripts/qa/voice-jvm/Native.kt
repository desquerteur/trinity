package com.k2fsa.sherpa.onnx

class OfflineTtsVitsModelConfig(model: String, tokens: String, dataDir: String)
class OfflineTtsModelConfig(vits: OfflineTtsVitsModelConfig, numThreads: Int)
class OfflineTtsConfig(model: OfflineTtsModelConfig)
class GenerationConfig(sid: Int, speed: Float, phonemeCodepoints: Array<IntArray>)
class OfflineTts(config: OfflineTtsConfig) {
    fun sampleRate() = 22050
    fun lang() = "de"
    fun release() {}
    fun generateWithConfigAndCallback(text: String, config: GenerationConfig, cb: (FloatArray) -> Int) {
        cb(FloatArray(16) { 0.1f })
    }
}
