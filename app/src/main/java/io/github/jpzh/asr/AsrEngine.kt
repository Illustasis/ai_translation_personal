package io.github.jpzh.asr

/**
 * 语音识别引擎。输入 16 kHz 单声道 PCM16 的一段话，输出日文文本。
 */
interface AsrEngine {
    val label: String

    /** 返回 null 表示这段没识别出内容（静音/噪声），调用方直接丢弃。 */
    suspend fun transcribe(pcm: ShortArray, sampleRate: Int): String?

    fun close() {}
}
