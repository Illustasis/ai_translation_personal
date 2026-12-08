package io.github.jpzh.audio

/** PCM16 -> WAV 容器，给云端 ASR 的 multipart 上传用。 */
object Wav {

    fun fromPcm16(pcm: ShortArray, sampleRate: Int): ByteArray {
        val dataLen = pcm.size * 2
        val out = ByteArray(44 + dataLen)

        fun w32(pos: Int, v: Int) {
            out[pos] = (v and 0xFF).toByte()
            out[pos + 1] = ((v ushr 8) and 0xFF).toByte()
            out[pos + 2] = ((v ushr 16) and 0xFF).toByte()
            out[pos + 3] = ((v ushr 24) and 0xFF).toByte()
        }

        fun w16(pos: Int, v: Int) {
            out[pos] = (v and 0xFF).toByte()
            out[pos + 1] = ((v ushr 8) and 0xFF).toByte()
        }

        fun tag(pos: Int, s: String) {
            for (k in s.indices) out[pos + k] = s[k].code.toByte()
        }

        tag(0, "RIFF"); w32(4, 36 + dataLen); tag(8, "WAVE")
        tag(12, "fmt "); w32(16, 16); w16(20, 1); w16(22, 1)
        w32(24, sampleRate); w32(28, sampleRate * 2); w16(32, 2); w16(34, 16)
        tag(36, "data"); w32(40, dataLen)

        var p = 44
        for (s in pcm) {
            out[p] = (s.toInt() and 0xFF).toByte()
            out[p + 1] = ((s.toInt() ushr 8) and 0xFF).toByte()
            p += 2
        }
        return out
    }
}
