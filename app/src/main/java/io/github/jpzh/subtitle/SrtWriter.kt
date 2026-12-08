package io.github.jpzh.subtitle

import java.util.Locale

/**
 * SRT 字幕文件生成。纯字符串拼装，不依赖任何库。只出中文（没有译文时退回日文原文）。
 */
object SrtWriter {

    data class Entry(
        val startMs: Long,
        val endMs: Long,
        val zh: String,
        val jp: String
    )

    fun build(entries: List<Entry>): String {
        val sb = StringBuilder(entries.size * 90)
        var index = 0
        var lastEnd = 0L
        entries.forEach { e ->
            val zh = e.zh.trim()
            val jp = e.jp.trim()
            val text = if (zh.isNotEmpty()) zh else jp
            if (text.isEmpty()) return@forEach

            // 时间戳修正：不要重叠、不要零长度，否则播放器会跳字
            var start = if (e.startMs > lastEnd) e.startMs else lastEnd + 1
            var end = e.endMs
            if (end < start + 500) end = start + 500
            lastEnd = end

            index++
            sb.append(index).append('\n')
            sb.append(ts(start)).append(" --> ").append(ts(end)).append('\n')
            sb.append(text).append('\n')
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
