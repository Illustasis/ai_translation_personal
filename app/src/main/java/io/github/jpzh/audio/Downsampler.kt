package io.github.jpzh.audio

import kotlin.math.PI
import kotlin.math.exp

/**
 * 把任意采样率 / 声道的 PCM16 转成 16 kHz 单声道。
 *
 * 做法：双一阶级联低通(抗混叠) -> 线性插值重采样。对语音识别足够，
 * 好处是流式处理、状态都在类里，不依赖任何第三方库。
 */
class Downsampler(
    private val inRate: Int,
    private val outRate: Int,
    private val channels: Int
) {
    private val ratio = inRate.toDouble() / outRate.toDouble()
    private val alpha = (1.0 - exp(-2.0 * PI * 7000.0 / inRate)).toFloat()
    private var lp1 = 0f
    private var lp2 = 0f
    private var carry = FloatArray(0)
    private var pos = 0.0

    fun process(input: ShortArray, length: Int): ShortArray {
        if (length <= 0) return ShortArray(0)
        val frames = length / channels
        if (frames <= 0) return ShortArray(0)

        val src = FloatArray(carry.size + frames)
        System.arraycopy(carry, 0, src, 0, carry.size)

        var k = carry.size
        for (i in 0 until frames) {
            var s = 0f
            for (c in 0 until channels) s += input[i * channels + c].toFloat()
            val mono = s / channels
            lp1 += alpha * (mono - lp1)
            lp2 += alpha * (lp1 - lp2)
            src[k++] = lp2
        }

        val out = ArrayList<Float>(src.size / 3 + 8)
        var p = pos
        while (p + 1.0 < src.size) {
            val i0 = p.toInt()
            val frac = (p - i0).toFloat()
            out.add(src[i0] + (src[i0 + 1] - src[i0]) * frac)
            p += ratio
        }

        val keepFrom = p.toInt().coerceIn(0, src.size)
        carry = src.copyOfRange(keepFrom, src.size)
        pos = p - keepFrom

        val shorts = ShortArray(out.size)
        for (i in out.indices) {
            shorts[i] = (out[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return shorts
    }
}
