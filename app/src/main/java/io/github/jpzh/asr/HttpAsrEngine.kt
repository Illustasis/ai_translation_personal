package io.github.jpzh.asr

import io.github.jpzh.Http
import io.github.jpzh.audio.Wav
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

/**
 * 调 OpenAI 兼容的 /audio/transcriptions 接口。
 * 硅基流动 SenseVoice、OpenAI whisper-1 / gpt-4o-transcribe、本地 faster-whisper 服务都能直接用。
 */
class HttpAsrEngine(
    private val url: String,
    private val apiKey: String,
    private val model: String,
    private val sendLang: Boolean,
    private val prompt: String
) : AsrEngine {

    override val label = "云端 ASR · $model"

    override suspend fun transcribe(pcm: ShortArray, sampleRate: Int): String? =
        withContext(Dispatchers.IO) {
            if (url.isBlank()) throw IOException("ASR 接口地址是空的")
            val wav = Wav.fromPcm16(pcm, sampleRate)

            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("file", "chunk.wav", wav.toRequestBody("audio/wav".toMediaType()))
                .addFormDataPart("model", model)
                .apply {
                    if (sendLang) {
                        addFormDataPart("language", "ja")
                        addFormDataPart("response_format", "json")
                        if (prompt.isNotBlank()) addFormDataPart("prompt", prompt)
                    }
                }
                .build()

            val request = Request.Builder()
                .url(url)
                .post(multipart)
                .apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey") }
                .build()

            Http.client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("ASR ${resp.code}：${body.take(240)}")
                }
                parse(body)
            }
        }

    @Throws(IOException::class)
    private fun parse(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null

        // 不是 JSON：说明服务端直接回了纯文本
        if (!text.startsWith("{")) return clean(text)

        val obj = try {
            JSONObject(text)
        } catch (_: Exception) {
            return null
        }

        // 错误响应：有 message/code/error 但没有 text
        if (!obj.has("text") && (obj.has("message") || obj.has("code") || obj.has("error"))) {
            val msg = obj.optString("message", "")
            throw IOException("ASR 返回错误：${if (msg.isNotBlank()) msg else text.take(160)}")
        }

        val t = obj.optString("text", "")
        if (t.isNotBlank()) return clean(t)

        val segs = obj.optJSONArray("segments")
        if (segs != null && segs.length() > 0) {
            val sb = StringBuilder()
            for (i in 0 until segs.length()) {
                sb.append(segs.getJSONObject(i).optString("text", ""))
            }
            return clean(sb.toString())
        }

        // 空结果也正常：这一段没人说话
        return null
    }

    private fun clean(s: String): String? {
        val t = s.trim()
            .removePrefix("\"")
            .removeSuffix("\"")
            .trim()
        if (t.isEmpty()) return null
        // 绝对不能把 JSON / 报错对象当字幕往下传（之前就是这么漏进翻译的）
        if (t.startsWith("{") || t.startsWith("[")) return null
        if (t.contains("\"code\"") || t.contains("\"message\"")) return null
        // 只有标点/符号
        if (t.none { it.isLetterOrDigit() }) return null
        // whisper 在静音上的经典幻觉
        val hallucinations = listOf(
            "ご視聴ありがとうございました",
            "チャンネル登録お願いします",
            "おやすみなさい",
            "ありがとうございました"
        )
        if (t.length <= 24 && hallucinations.any { t.contains(it) }) return null
        return t
    }
}
