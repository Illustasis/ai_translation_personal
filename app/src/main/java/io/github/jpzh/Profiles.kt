package io.github.jpzh

import org.json.JSONArray
import org.json.JSONObject

/**
 * 一套完整的 API 配置档案。可以存多套（比如"硅基流动+DeepSeek""OpenAI 备用"），随时切换。
 */
data class Profile(
    val name: String,
    val asrUrl: String,
    val asrKey: String,
    val asrModel: String,
    val mtUrl: String,
    val mtKey: String,
    val mtModel: String
)

object Profiles {

    private const val KEY = "profiles_v1"

    /** 当前界面上的配置，打包成档案。 */
    fun current(name: String): Profile = Profile(
        name = name,
        asrUrl = Prefs.asrUrl,
        asrKey = Prefs.asrKey,
        asrModel = Prefs.asrModel,
        mtUrl = Prefs.mtUrl,
        mtKey = Prefs.mtKey,
        mtModel = Prefs.mtModel
    )

    fun list(): List<Profile> {
        val raw = Prefs.profilesRaw
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<Profile>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    Profile(
                        name = o.optString("name", "未命名"),
                        asrUrl = o.optString("asrUrl", ""),
                        asrKey = o.optString("asrKey", ""),
                        asrModel = o.optString("asrModel", ""),
                        mtUrl = o.optString("mtUrl", ""),
                        mtKey = o.optString("mtKey", ""),
                        mtModel = o.optString("mtModel", "")
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveAll(items: List<Profile>) {
        val arr = JSONArray()
        items.forEach { p ->
            arr.put(
                JSONObject()
                    .put("name", p.name)
                    .put("asrUrl", p.asrUrl)
                    .put("asrKey", p.asrKey)
                    .put("asrModel", p.asrModel)
                    .put("mtUrl", p.mtUrl)
                    .put("mtKey", p.mtKey)
                    .put("mtModel", p.mtModel)
            )
        }
        Prefs.profilesRaw = arr.toString()
    }

    /** 同名覆盖，其余保留。 */
    fun upsert(p: Profile) {
        val all = list().filter { it.name != p.name }.toMutableList()
        all.add(p)
        saveAll(all)
    }

    fun remove(name: String) {
        saveAll(list().filter { it.name != name })
    }

    /** 把档案写回正在用的配置。 */
    fun apply(p: Profile) {
        Prefs.asrUrl = p.asrUrl
        Prefs.asrKey = p.asrKey
        Prefs.asrModel = p.asrModel
        Prefs.mtUrl = p.mtUrl
        Prefs.mtKey = p.mtKey
        Prefs.mtModel = p.mtModel
    }
}
