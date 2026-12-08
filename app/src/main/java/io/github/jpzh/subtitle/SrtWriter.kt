package io.github.jpzh.subtitle

import java.util.Locale

/**
 * SRT 字幕文件生成。纯字符串拼装，不依赖任何库。
 */
object SrtWriter {

    data class Entry(
        val startMs: Long,
        val endMs: Long,
        val zh: String,
        val jp: String
    )

    /**
     * @param bilingual true = 中文一行、日文一行；false = 只有中文（没译文时退回日文）
     */
    fun build(entries: List<Entry>, bilingual: Boolean): String {
        val sb = StringBuilder(entries.size * 90)
        var index = 0
        var lastEnd = 0L
        entries.forEach { e ->
            val zh = e.zh.trim()
            val jp = e.jp.trim()
            if (zh.isEmpty() && jp.isEmpty()) return@forEach

            // 时间戳修正：不要重叠、不要零长度，否则播放器会跳字
            var start = if (e.startMs > lastEnd) e.startMs else lastEnd + 1
            var end = e.endMs
            if (end < start + 500) end = start + 500
            lastEnd = end

            index++
            sb.append(index).append('\n')
            sb.append(ts(start)).append(" --> ").append(ts(end)).append('\n')
            when {
                zh.isEmpty() -> sb.append(jp).append('\n')
                bilingual && jp.isNotEmpty() -> sb.append(zh).append('\n').append(jp).append('\n')
                else -> sb.append(zh).append('\n')
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    private fun ts(ms: Long): String {
        val total = if (ms < 0) 0L else ms
        val h = total / 3_600_000
        val m = (total % 3_600_000) / 60_000
        val s = (total % 60_000) / 1000
        val milli = total % 1000
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", h, m, s, milli)
    }
}
