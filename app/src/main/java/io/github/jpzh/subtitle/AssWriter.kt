package io.github.jpzh.subtitle

import java.util.Locale

/**
 * 带样式的 ASS 字幕（Advanced SubStation Alpha）。
 *
 * 相比 SRT，ASS 能写字体、字号、颜色、描边、阴影、位置——VLC / MX Player / PotPlayer / mpv
 * 都会按这些参数渲染，所以不用重编码视频就能"看起来像烧进去的"。
 */
object AssWriter {

    data class Style(
        val fontName: String,
        /** ASS 以 PlayResY=1080 为基准，48 大约等于 1080p 下 48px */
        val fontSize: Int,
        /** ARGB */
        val primaryColor: Int,
        val outlineColor: Int,
        val outlineWidth: Int,
        val shadow: Int,
        /** 距底部百分比 -> MarginV */
        val marginVPercent: Int,
        val bilingual: Boolean
    )

    fun build(entries: List<SrtWriter.Entry>, style: Style): String {
        val marginV = (1080L * style.marginVPercent / 100L).toInt().coerceIn(0, 900)
        val sb = StringBuilder(entries.size * 110 + 600)

        sb.append("[Script Info]\n")
        sb.append("ScriptType: v4.00+\n")
        sb.append("PlayResX: 1920\n")
        sb.append("PlayResY: 1080\n")
        sb.append("WrapStyle: 0\n")
        sb.append("ScaledBorderAndShadow: yes\n")
        sb.append("YCbCr Matrix: TV.709\n\n")

        sb.append("[V4+ Styles]\n")
        sb.append(
            "Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, " +
                "BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, " +
                "BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\n"
        )
        sb.append("Style: Default,")
        sb.append(style.fontName.replace(",", " ")).append(',')
        sb.append(style.fontSize.coerceIn(12, 200)).append(',')
        sb.append(assColor(style.primaryColor)).append(',')
        sb.append(assColor(style.primaryColor)).append(',')
        sb.append(assColor(style.outlineColor)).append(',')
        sb.append("&H80000000,")                       // BackColour：阴影色
        sb.append("-1,")                               // Bold
        sb.append("0,0,0,")                            // Italic, Underline, StrikeOut
        sb.append("100,100,0,0,")                      // ScaleX, ScaleY, Spacing, Angle
        sb.append("1,")                                // BorderStyle = outline+shadow
        sb.append(style.outlineWidth.coerceIn(0, 10)).append(',')
        sb.append(style.shadow.coerceIn(0, 10)).append(',')
        sb.append("2,")                                // Alignment = 底部居中
        sb.append("40,40,").append(marginV).append(',')
        sb.append("1\n\n")                             // Encoding = 默认

        sb.append("[Events]\n")
        sb.append("Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n")

        var lastEnd = 0L
        entries.forEach { e ->
            val zh = e.zh.trim()
            val jp = e.jp.trim()
            if (zh.isEmpty() && jp.isEmpty()) return@forEach

            var start = if (e.startMs > lastEnd) e.startMs else lastEnd + 1
            var end = e.endMs
            if (end < start + 500) end = start + 500
            lastEnd = end

            val text = when {
                zh.isEmpty() -> escape(jp)
                style.bilingual && jp.isNotEmpty() -> escape(zh) + "\\N" + escape(jp)
                else -> escape(zh)
            }

            sb.append("Dialogue: 0,")
            sb.append(ts(start)).append(',').append(ts(end))
            sb.append(",Default,,0,0,0,,")
            sb.append(text)
            sb.append('\n')
        }
        return sb.toString()
    }

    /** ASS 时间：H:MM:SS.cc（厘秒） */
    private fun ts(ms: Long): String {
        val t = if (ms < 0) 0 else ms
        val h = t / 3_600_000
        val m = (t % 3_600_000) / 60_000
        val s = (t % 60_000) / 1000
        val cs = (t % 1000) / 10
        return String.format(Locale.US, "%d:%02d:%02d.%02d", h, m, s, cs)
    }

    /** ARGB -> ASS 的 &HAABBGGRR（ASS 的 alpha 是反的，00 = 不透明） */
    private fun assColor(argb: Int): String {
        val a = (argb ushr 24) and 0xFF
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return String.format(Locale.US, "&H%02X%02X%02X%02X", 255 - a, b, g, r)
    }

    private fun escape(s: String): String =
        s.replace("\\", "\\\\").replace("{", "(").replace("}", ")").replace("\n", "\\N")
}
