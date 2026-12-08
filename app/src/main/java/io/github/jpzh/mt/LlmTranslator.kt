package io.github.jpzh.mt

import io.github.jpzh.Http
import io.github.jpzh.Prefs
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
 *
 * 三道防线，防止"模型吐槽"混进字幕：
 *  1. 空输入直接返回 null，不发请求；
 *  2. 返回内容像"我在解释/我在提问"就判为失败；
 *  3. 去掉句末标点（字幕惯例）。
 */
class LlmTranslator(
    private val url: String,
    private val apiKey: String,
    private val model: String
) : Translator {

    override val label = "云端翻译 · $model"

    override suspend fun translate(jp: String, prev: List<String>): String? =
        withContext(Dispatchers.IO) {
            val src = jp.trim()
            if (src.isEmpty()) return@withContext null
            if (url.isBlank()) throw IOException("翻译接口地址是空的")

            val user = buildString {
                if (prev.isNotEmpty()) {
                    append("【上文，仅供理解，不要翻译】\n")
                    prev.takeLast(3).forEach { append(it).append('\n') }
                    append('\n')
                }
                append("【待翻译】\n").append(src)
            }

            // 提示词完全由用户填写；留空就只发 user 消息，不带 system
            val system = Prefs.mtPrompt.trim()

            val messages = JSONArray()
            if (system.isNotEmpty()) {
                messages.put(JSONObject().put("role", "system").put("content", system))
            }
            messages.put(JSONObject().put("role", "user").put("content", user))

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
                val out = clean(content) ?: return@use null
                if (isMetaAnswer(out)) null else out
            }
        }

    private fun clean(raw: String): String? {
        var t = raw.trim()
        listOf("译文：", "翻译：", "中文：", "简体中文：").forEach { t = t.removePrefix(it) }
        t = t.trim().removePrefix("\"").removeSuffix("\"").trim()
        t = t.removePrefix("「").removeSuffix("」").trim()
        t = t.removePrefix("『").removeSuffix("』").trim()
        // 字幕惯例：句末不留句号
        while (t.isNotEmpty() && t.last() in "。，、. ") t = t.dropLast(1)
        return t.trim().ifEmpty { null }
    }

    /** 模型没在翻译，而是在解释/提问/复述——这种必须丢掉，绝不能当字幕。 */
    private fun isMetaAnswer(s: String): Boolean {
        val markers = listOf(
            "没有可翻译", "没有实际的日文", "请把要翻译", "待翻译内容",
            "无法翻译", "请提供需要翻译", "作为AI", "作为 AI", "语言模型",
            "这段内容", "您提供", "输入内容", "请发送"
        )
        return markers.any { s.contains(it) }
    }
}
