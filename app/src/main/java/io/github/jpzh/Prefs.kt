package io.github.jpzh

import android.content.Context
import android.content.SharedPreferences

/**
 * 全部配置存在一个 SharedPreferences 里。界面改了立刻写盘，服务下次启动读取。
 * 入口在 [App.onCreate] 和 [MainActivity.onCreate] 各调一次 init（幂等）。
 */
object Prefs {

    @Volatile
    private var sp: SharedPreferences? = null

    fun init(context: Context) {
        if (sp == null) {
            sp = context.applicationContext.getSharedPreferences("jpzh", Context.MODE_PRIVATE)
        }
    }

    private fun s(): SharedPreferences =
        sp ?: throw IllegalStateException("Prefs 还没初始化")

    private fun str(key: String, def: String): String = s().getString(key, def) ?: def

    private fun put(key: String, value: String) {
        s().edit().putString(key, value).apply()
    }

    // ---------- 语音识别 ----------
    /** http = 云端 OpenAI 兼容接口；local = 本机 whisper.cpp（可选编译） */
    var asrEngine: String
        get() = str("asr_engine", "http")
        set(v) = put("asr_engine", v)

    var asrUrl: String
        get() = str("asr_url", "https://api.siliconflow.cn/v1/audio/transcriptions")
        set(v) = put("asr_url", v)

    var asrKey: String
        get() = str("asr_key", "")
        set(v) = put("asr_key", v)

    var asrModel: String
        get() = str("asr_model", "FunAudioLLM/SenseVoiceSmall")
        set(v) = put("asr_model", v)

    /** 是否附带 language=ja / prompt / response_format 这几个 OpenAI 风格表单字段 */
    var asrSendLang: Boolean
        get() = s().getBoolean("asr_send_lang", true)
        set(v) {
            s().edit().putBoolean("asr_send_lang", v).apply()
        }

    var asrPrompt: String
        get() = str(
            "asr_prompt",
            "以下是日语动漫或直播里的对话，请用日文转写，不要翻译成中文。"
        )
        set(v) = put("asr_prompt", v)

    // ---------- 翻译 ----------
    /** llm = 云端大模型；mlkit = 手机本地 ML Kit；off = 只显示日文 */
    var mtEngine: String
        get() = str("mt_engine", "llm")
        set(v) = put("mt_engine", v)

    /** 默认 DeepSeek。注意别填 deepseek-reasoner，那个会先想一大段，字幕等不起。 */
    var mtUrl: String
        get() = str("mt_url", "https://api.deepseek.com/chat/completions")
        set(v) = put("mt_url", v)

    var mtKey: String
        get() = str("mt_key", "")
        set(v) = put("mt_key", v)

    var mtModel: String
        get() = str("mt_model", "deepseek-chat")
        set(v) = put("mt_model", v)

    /** 翻译用的 system prompt，界面可改；空 = 用内置默认 */
    var mtPrompt: String
        get() = str("mt_prompt", "")
        set(v) = put("mt_prompt", v)

    // ---------- 采集 ----------
    /** true = 用麦克风收音；false = 内录 App 播放的声音 */
    var useMic: Boolean
        get() = s().getBoolean("use_mic", false)
        set(v) {
            s().edit().putBoolean("use_mic", v).apply()
        }

    /** VAD 灵敏度 0.5~2.0，越大越容易判定为说话 */
    var vadSensitivity: Float
        get() = s().getFloat("vad_sens", 1.0f)
        set(v) {
            s().edit().putFloat("vad_sens", v).apply()
        }

    // ---------- 字幕外观 ----------
    var bilingual: Boolean
        get() = s().getBoolean("bilingual", true)
        set(v) {
            s().edit().putBoolean("bilingual", v).apply()
        }

    var fontSizeSp: Int
        get() = s().getInt("font_sp", 22)
        set(v) {
            s().edit().putInt("font_sp", v).apply()
        }

    var overlayY: Int
        get() = s().getInt("overlay_y", -1)
        set(v) {
            s().edit().putInt("overlay_y", v).apply()
        }

    // ---------- 配置档案 ----------
    var profilesRaw: String
        get() = str("profiles_v1", "")
        set(v) = put("profiles_v1", v)

    // ---------- 视频批量出字幕 ----------
    var srtBilingual: Boolean
        get() = s().getBoolean("srt_bilingual", false)
        set(v) {
            s().edit().putBoolean("srt_bilingual", v).apply()
        }

    var exportSrt: Boolean
        get() = s().getBoolean("export_srt", true)
        set(v) {
            s().edit().putBoolean("export_srt", v).apply()
        }

    var exportAss: Boolean
        get() = s().getBoolean("export_ass", true)
        set(v) {
            s().edit().putBoolean("export_ass", v).apply()
        }

    /** 输出文件夹（SAF tree uri），空 = Download/JpZhSub */
    var outTreeUri: String
        get() = str("out_tree_uri", "")
        set(v) = put("out_tree_uri", v)

    var outTreeName: String
        get() = str("out_tree_name", "")
        set(v) = put("out_tree_name", v)

    // ---------- ASS 字幕样式 ----------
    var subFont: String
        get() = str("sub_font", "Microsoft YaHei")
        set(v) = put("sub_font", v)

    /** ASS 以 1080p 为基准，默认 52 */
    var subFontSize: Int
        get() = s().getInt("sub_font_size", 52)
        set(v) {
            s().edit().putInt("sub_font_size", v).apply()
        }

    /** 文字颜色 ARGB（默认白色不透明） */
    var subColor: Int
        get() = s().getInt("sub_color", 0xFFFFFFFF.toInt())
        set(v) {
            s().edit().putInt("sub_color", v).apply()
        }

    var subOutlineColor: Int
        get() = s().getInt("sub_outline_color", 0xFF000000.toInt())
        set(v) {
            s().edit().putInt("sub_outline_color", v).apply()
        }

    var subOutline: Int
        get() = s().getInt("sub_outline", 2)
        set(v) {
            s().edit().putInt("sub_outline", v).apply()
        }

    var subShadow: Int
        get() = s().getInt("sub_shadow", 1)
        set(v) {
            s().edit().putInt("sub_shadow", v).apply()
        }

    /** 距底部百分比 5~90 */
    var subMarginV: Int
        get() = s().getInt("sub_margin_v", 12)
        set(v) {
            s().edit().putInt("sub_margin_v", v).apply()
        }
}
