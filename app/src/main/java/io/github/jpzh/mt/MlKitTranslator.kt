package io.github.jpzh.mt

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.tasks.await

/**
 * Google ML Kit 端侧翻译（日 -> 中）。完全离线、免费、延迟 30~80ms。
 * 首次使用要联网下载约 30MB 语言包，国内网络可能下载失败，失败就切云端。
 */
class MlKitTranslator : Translator {

    override val label = "本地 ML Kit（离线）"

    private val client = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.JAPANESE)
            .setTargetLanguage(TranslateLanguage.CHINESE)
            .build()
    )

    @Volatile
    private var ready = false

    override suspend fun prepare() {
        if (ready) return
        client.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
        ready = true
    }

    override suspend fun translate(jp: String, prev: List<String>): String? {
        prepare()
        val r = client.translate(jp).await()
        return r.trim().ifEmpty { null }
    }

    override fun close() {
        runCatching { client.close() }
    }
}
