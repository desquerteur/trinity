package android.media

class AudioAttributes {
    companion object { const val USAGE_ASSISTANT = 1; const val CONTENT_TYPE_SPEECH = 2 }
    class Builder {
        fun setUsage(n: Int) = this
        fun setContentType(n: Int) = this
        fun build() = AudioAttributes()
    }
}
class AudioFormat {
    companion object {
        const val ENCODING_PCM_FLOAT = 4
        const val ENCODING_PCM_16BIT = 2
        const val CHANNEL_OUT_MONO = 4
    }
    class Builder {
        fun setEncoding(n: Int) = this
        fun setSampleRate(n: Int) = this
        fun setChannelMask(n: Int) = this
        fun build() = AudioFormat()
    }
}
class AudioTrack {
    companion object {
        const val MODE_STREAM = 1
        const val WRITE_BLOCKING = 0
        fun getMinBufferSize(rate: Int, mask: Int, encoding: Int) = 8048
        val tracks = java.util.concurrent.CopyOnWriteArrayList<AudioTrack>()
        var onWrite: (AudioTrack, Int) -> Int = { _, count -> count }
    }
    class Builder {
        fun setAudioAttributes(a: AudioAttributes) = this
        fun setAudioFormat(f: AudioFormat) = this
        fun setBufferSizeInBytes(n: Int) = this
        fun setTransferMode(mode: Int) = this
        fun build() = AudioTrack().also { tracks.add(it) }
    }
    @Volatile var paused = false
    @Volatile var flushed = false
    @Volatile var released = false
    val offsets = mutableListOf<Int>()
    var playbackHeadPosition = 0
    fun play() {}
    fun pause() { paused = true }
    fun flush() { flushed = true }
    fun stop() {}
    fun release() { released = true }
    fun write(data: FloatArray, offset: Int, size: Int, mode: Int): Int {
        offsets.add(offset)
        return onWrite(this, size).also { playbackHeadPosition += it.coerceAtLeast(0) }
    }
}
