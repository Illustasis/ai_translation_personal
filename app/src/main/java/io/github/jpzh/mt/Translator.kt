package io.github.jpzh.mt

/** 翻译引擎：输入一句日文（带上文），输出中文。 */
interface Translator {
    val label: String

    /** 本地引擎需要预下载模型，云端可以直接空实现。 */
    suspend fun prepare() {}

    suspend fun translate(jp: String, prev: List<String>): String?

    fun close() {}
}

/** 只显示日文原文时用。 */
object NoopTranslator : Translator {
    override val label = "不翻译"
    override suspend fun translate(jp: String, prev: List<String>): String? = null
}
