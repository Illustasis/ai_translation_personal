package io.github.jpzh.asr

import android.content.Context
import io.github.jpzh.Prefs
import java.io.File

object AsrEngines {

    /** 模型文件名固定，放进 app 私有目录 files/ 下即可。 */
    const val MODEL_NAME = "ggml-model.bin"

    @Throws(IllegalStateException::class)
    fun create(context: Context): AsrEngine {
        return if (Prefs.asrEngine == "local") {
            LocalWhisperEngine.create(modelFile(context))
                ?: throw IllegalStateException(
                    "本地 whisper 不可用：当前 APK 没编进 native 库，或 files/$MODEL_NAME 不存在"
                )
        } else {
            HttpAsrEngine(
                url = Prefs.asrUrl.trim(),
                apiKey = Prefs.asrKey.trim(),
                model = Prefs.asrModel.trim(),
                sendLang = Prefs.asrSendLang,
                prompt = Prefs.asrPrompt
            )
        }
    }

    fun modelFile(context: Context): File = File(context.filesDir, MODEL_NAME)
}
