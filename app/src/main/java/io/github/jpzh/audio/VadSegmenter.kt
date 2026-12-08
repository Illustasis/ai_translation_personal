package io.github.jpzh.audio

/**
 * 基于能量的语音端点检测。
 *
 * 输入 16 kHz mono PCM16 的连续流，输出"一句话"的片段（带在整段音频里的起止毫秒）：
 *  - 检测到连续有人声 -> 开始累积（带 300 ms 预录）
 *  - 静音超过 450 ms -> 收尾输出
 *  - 超过 7 s 仍在说 -> 强制切段，避免字幕延迟无限变长
 *  - 一句里有效人声不足 200 ms -> 丢弃（避免把键盘声/音乐残响当说话）
 */
class VadSegmenter(
    private val sampleRate: Int = 16000,
    private val sensitivity: Float = 1.0f,
    private val onSegment: (SpeechSegment) -> Unit
) {
    private val frameSize = sampleRate / 50                 // 20 ms
    private val preRollLen = sampleRate * 300 / 1000        // 300 ms
    private val minVoiced = sampleRate * 200 / 1000         // 200 ms
    private val silenceHang = sampleRate * 450 / 1000       // 450 ms
    private val softMaxLen = sampleRate * 7                 // 7 s 强制切段，控制延迟

    private val frame = ShortArray(frameSize)
    private var frameFill = 0

    private val preRoll = ShortBuf(preRollLen * 2)
    private val cur = ShortBuf(softMaxLen + silenceHang + preRollLen + frameSize * 4)

    private var noiseFloor = 200.0
    private var inSpeech = false
    private var silenceAcc = 0
    private var voicedAcc = 0
    private var voicedRun = 0

    /** 已经喂进来的总采样数，用来算时间戳。 */
    private var fed = 0L

    fun feed(pcm: ShortArray) {
        var i = 0
        while (i < pcm.size) {
            val take = minOf(frameSize - frameFill, pcm.size - i)
            System.arraycopy(pcm, i, frame, frameFill, take)
            frameFill += take
            i += take
            fed += take
            if (frameFill == frameSize) {
                onFrame(frame)
                frameFill = 0
            }
        }
    }

    fun reset() {
        inSpeech = false
        silenceAcc = 0
        voicedAcc = 0
        voicedRun = 0
        frameFill = 0
        fed = 0
        cur.clear()
        preRoll.clear()
    }

    private fun onFrame(f: ShortArray) {
        var sum = 0.0
        for (s in f) {
            val v = s.toDouble()
            sum += v * v
        }
        val rms = Math.sqrt(sum / f.size)

        val threshold = maxOf(noiseFloor * 3.2, 150.0) / sensitivity.coerceIn(0.4f, 3.0f)
        val voiced = rms > threshold

        if (!voiced && !inSpeech) {
            // 只在静音时更新噪声底，说话时会被人声拉高
            noiseFloor = noiseFloor * 0.95 + rms * 0.05
        }

        if (!inSpeech) {
            if (voiced) {
                voicedRun++
                preRoll.append(f)
                preRoll.keepLast(preRollLen)
                // 连续 2 帧才算真的开口，过滤爆破音
                if (voicedRun >= 2) {
                    inSpeech = true
                    silenceAcc = 0
                    voicedAcc = preRoll.size
                    cur.clear()
                    cur.append(preRoll.tail(preRollLen))
                    preRoll.clear()
                    voicedRun = 0
                }
            } else {
                voicedRun = 0
                preRoll.append(f)
                preRoll.keepLast(preRollLen)
            }
            return
        }

        cur.append(f)
        if (voiced) {
            silenceAcc = 0
            voicedAcc += frameSize
        } else {
            silenceAcc += frameSize
        }

        if (silenceAcc >= silenceHang || cur.size >= softMaxLen) {
            val pcm = cur.toArray()
            val hadVoice = voicedAcc >= minVoiced
            inSpeech = false
            silenceAcc = 0
            voicedAcc = 0
            voicedRun = 0
            cur.clear()
            preRoll.clear()
            if (hadVoice) {
                val start = fed - pcm.size
                onSegment(
                    SpeechSegment(
                        startMs = start * 1000L / sampleRate,
                        endMs = fed * 1000L / sampleRate,
                        pcm = pcm,
                        startSample = start
                    )
                )
            }
        }
    }
}
