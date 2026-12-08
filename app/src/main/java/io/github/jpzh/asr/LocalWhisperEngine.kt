package io.github.jpzh.asr

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 本机 whisper.cpp 引擎（可选）。只有用 -PlocalWhisper=true + NDK 构建时才有 libjpzh_whisper.so，
 * 否则 [create] 返回 null，界面会提示改用云端。
 */
class LocalWhisperEngine private constructor(private val handle: Long) : AsrEngine {

    override val label = "本机 whisper.cpp"

    override suspend fun transcribe(pcm: ShortArray, sampleRate: Int): String? =
        withContext(Dispatchers.Default) {
            if (sampleRate != 16000) throw IllegalStateException("本地引擎只接受 16k 输入")
            val f = FloatArray(pcm.size) { pcm[it] / 32768.0f }
            WhisperNative.nativeTranscribe(handle, f, "ja")?.trim()?.takeIf { it.isNotEmpty() }
        }

    override fun close() {
        if (handle != 0L) {
            runCatching { WhisperNative.nativeRelease(handle) }
        }
    }

    companion object {
        @Volatile
        private var libReady = false

        fun isSupported(): Boolean {
            if (libReady) return true
            return try {
                System.loadLibrary("jpzh_whisper")
                libReady = true
                true
            } catch (t: Throwable) {
                false
            }
        }

        fun create(model: File): LocalWhisperEngine? {
            if (!isSupported() || !model.exists()) return null
            val h = try {
                WhisperNative.nativeInit(model.absolutePath)
            } catch (t: Throwable) {
                return null
            }
            return if (h == 0L) null else LocalWhisperEngine(h)
        }
    }
}

/**
 * JNI 入口。类名/方法名必须和 cpp 里的 Java_io_github_jpzh_asr_WhisperNative_* 一一对应，
 * 所以这里不能加 internal（Kotlin 会给 internal 成员加名字修饰，JNI 就找不到了）。
 */
object WhisperNative {
    external fun nativeInit(modelPath: String): Long
    external fun nativeTranscribe(handle: Long, samples: FloatArray, lang: String): String?
    external fun nativeRelease(handle: Long)
}
