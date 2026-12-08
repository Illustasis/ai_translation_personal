package io.github.jpzh.api

import io.github.jpzh.Http
import io.github.jpzh.audio.Wav
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * 调试用：拉模型列表、测接口连通性。
 *
 * 全部按 OpenAI 兼容格式来：GET {base}/v1/models、POST {base}/v1/chat/completions、
 * POST {base}/v1/audio/transcriptions。
 */
object ApiTools {

    /**
     * 从完整的接口地址反推模型列表地址，给几个候选（各家路径不一致）：
     *  https://api.x.cn/v1/audio/transcriptions -> https://api.x.cn/v1/models
     *  https://api.deepseek.com/chat/completions -> https://api.deepseek.com/models
     */
    fun modelUrlCandidates(endpoint: String): List<String> {
        val e = endpoint.trim()
        if (e.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()

        val v1 = e.indexOf("/v1")
        if (v1 > 0) out.add(e.substring(0, v1) + "/v1/models")

        val schemeEnd = e.indexOf("://")
        val hostEnd = if (schemeEnd < 0) -1 else e.indexOf('/', schemeEnd + 3)
        if (hostEnd > 0) {
            val root = e.substring(0, hostEnd)
            out.add("$root/v1/models")
            out.add("$root/models")
        }
        return out.toList()
    }

    suspend fun fetchModels(endpoint: String, key: String): List<String> =
        withContext(Dispatchers.IO) {
            val candidates = modelUrlCandidates(endpoint)
            if (candidates.isEmpty()) throw IOException("接口地址是空的")
            var lastError = "没有可用的模型列表地址"
            for (url in candidates) {
                try {
                    return@withContext fetchModelsFrom(url, key)
                } catch (e: Exception) {
                    lastError = "${e.message}"
                }
            }
            throw IOException(lastError)
        }

    private fun fetchModelsFrom(url: String, key: String): List<String> {
        val request = Request.Builder()
            .url(url)
            .get()
            .apply { if (key.isNotBlank()) header("Authorization", "Bearer $key") }
            .build()

        Http.client.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("$url → ${resp.code}：${body.take(160)}")
            val obj = try {
                JSONObject(body)
            } catch (_: Exception) {
                throw IOException("$url → 返回不是 JSON")
            }
            val arr = obj.optJSONArray("data") ?: throw IOException("$url → 没有 data 字段")
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val id = arr.optJSONObject(i)?.optString("id", "") ?: ""
                if (id.isNotBlank()) out.add(id)
            }
            if (out.isEmpty()) throw IOException("$url → 模型列表是空的")
            return out
        }
    }

    /** 发一个极小请求，验证 key / 地址 / 模型名。返回耗时毫秒。 */
    suspend fun testChat(url: String, key: String, model: String): Long =
        withContext(Dispatchers.IO) {
            val payload = JSONObject()
                .put("model", model)
                .put("temperature", 0)
                .put("max_tokens", 4)
                .put(
                    "messages",
                    JSONArray().put(
                        JSONObject().put("role", "user").put("content", "ping")
                    )
                )

            val request = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .apply { if (key.isNotBlank()) header("Authorization", "Bearer $key") }
                .build()

            val t0 = System.currentTimeMillis()
            Http.client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw IOException("${resp.code}：${body.take(200)}")
                if (!body.contains("choices")) throw IOException("返回格式不对：${body.take(160)}")
            }
            System.currentTimeMillis() - t0
        }

    /** 用 1 秒静音打一次识别接口，验证地址 / key / 模型名。返回耗时毫秒。 */
    suspend fun testAsr(url: String, key: String, model: String, sendLang: Boolean): Long =
        withContext(Dispatchers.IO) {
            val wav = Wav.fromPcm16(ShortArray(16000), 16000)

            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("file", "test.wav", wav.toRequestBody("audio/wav".toMediaType()))
                .addFormDataPart("model", model)
                .apply { if (sendLang) addFormDataPart("language", "ja") }
                .build()

            val request = Request.Builder()
                .url(url)
                .post(body)
                .apply { if (key.isNotBlank()) header("Authorization", "Bearer $key") }
                .build()

            val t0 = System.currentTimeMillis()
            Http.client.newCall(request).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw IOException("${resp.code}：${text.take(240)}")
                if (text.contains("\"error\"")) throw IOException("返回错误：${text.take(240)}")
            }
            System.currentTimeMillis() - t0
        }

    /** 粗筛音频/识别类模型，给"选择模型"用 */
    fun looksLikeAsrModel(id: String): Boolean {
        val s = id.lowercase()
        return s.contains("asr") || s.contains("whisper") || s.contains("sensevoice") ||
            s.contains("paraformer") || s.contains("audio") || s.contains("funasr") ||
            s.contains("speech")
    }
}
