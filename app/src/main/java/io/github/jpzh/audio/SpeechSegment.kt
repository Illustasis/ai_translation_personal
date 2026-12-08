package io.github.jpzh.audio

/**
 * 一句话：PCM 数据 + 它在整段音频里的起止时间（毫秒）。
 * 实时字幕不用时间戳，批量出 SRT 时必须靠它。
 */
data class SpeechSegment(
    val startMs: Long,
    val endMs: Long,
    val pcm: ShortArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SpeechSegment) return false
        return startMs == other.startMs && endMs == other.endMs && pcm.contentEquals(other.pcm)
    }

    override fun hashCode(): Int {
        var result = startMs.hashCode()
        result = 31 * result + endMs.hashCode()
        result = 31 * result + pcm.contentHashCode()
        return result
    }
}
