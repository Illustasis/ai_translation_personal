package io.github.jpzh.mt

import io.github.jpzh.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * 用 OpenAI 兼容的 /chat/completions 做字幕翻译。
 * DeepSeek、硅基流动、通义、OpenAI 都能直接换 URL + model 用。
 */
class LlmTranslator(
    private val url: String,
    private val apiKey: String,
    private val model: String
) : Translator {

    override val label = "云端翻译 · $model"

    override suspend fun translate(jp: String, prev: List<String>): String? =
        withContext(Dispatchers.IO) {
            if (url.isBlank()) throw IOException("翻译接口地址是空的")

            val user = buildString {
                if (prev.isNotEmpty()) {
                    append("【上文，仅供理解，不要翻译】\n")
                    prev.takeLast(3).forEach { append(it).append('\n') }
                    append('\n')
                }
                append("【待翻译】\n").append(jp)
            }

            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
                .put(JSONObject().put("role", "user").put("content", user))

            val payload = JSONObject()
                .put("model", model)
                .put("temperature", 0)
                .put("stream", false)
                // 字幕译文就一两行，卡住上限既省 token 又压低延迟
                .put("max_tokens", 220)
                .put("messages", messages)

            val request = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey") }
                .build()

            Http.client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw IOException("翻译 ${resp.code}：${body.take(240)}")
                val obj = JSONObject(body)
                val content = obj.getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .optString("content", "")
                clean(content)
            }
        }

    private fun clean(raw: String): String? {
        var t = raw.trim()
        listOf("译文：", "翻译：", "中文：").forEach { t = t.removePrefix(it) }
        t = t.trim().removePrefix("\"").removeSuffix("\"").trim()
        t = t.removePrefix("「").removeSuffix("」").trim()
        return t.ifEmpty { null }
    }

    companion object {
        private const val SYSTEM_PROMPT =
            "你是日语影视/直播的实时字幕翻译。用户会给【上文】和【待翻译】，你只翻译【待翻译】那一句。\n" +
                "要求：\n" +
                "1. 输出简体中文，口语自然，符合字幕语感，一屏能读完，不要长句堆砌；\n" +
                "2. 只输出译文本身，不要解释、不要加引号、不要重复日文原文、不要加\"译文：\"这类前缀；\n" +
                "3. 人名、地名、招式名跟上文保持一致；\n" +
                "4. 语气词（ね、よ、かよ、ってば）翻成中文相应的语感即可；\n" +
                "5. 句子不完整时也照原意译，不要自行补全剧情。"
    }
}
