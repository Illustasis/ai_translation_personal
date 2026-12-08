package io.github.jpzh.video

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import io.github.jpzh.audio.Downsampler
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 从视频文件里解出音轨，转成 16 kHz 单声道 PCM16 往外吐。
 *
 * 走 MediaExtractor + MediaCodec 同步模式，不依赖 ffmpeg。
 * 支持系统解码器能解的音频：AAC / MP3 / Opus / Vorbis / FLAC(部分机型) / AC3(部分机型)。
 */
class AudioDecoder(
    private val context: Context,
    private val uri: Uri
) {

    companion object {
        private const val TAG = "AudioDecoder"
        const val TARGET_RATE = 16000
    }

    /** 视频总时长（毫秒），0 表示拿不到 */
    var durationMs: Long = 0L
        private set

    /** 例如 "audio/mp4a-latm 44100Hz 2ch"，写日志用 */
    var sourceDesc: String = ""
        private set

    /**
     * @param onPcm 收到 16k mono PCM；返回 false 表示要求中止
     * @param onProgress 当前解码到的位置（毫秒）
     * @return true = 正常解完
     */
    fun decode(onPcm: (ShortArray) -> Boolean, onProgress: (Long) -> Unit): Boolean {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)

            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            if (trackIndex < 0 || format == null) {
                Log.w(TAG, "这个文件没有音轨")
                return false
            }
            extractor.selectTrack(trackIndex)

            val mime = format.getString(MediaFormat.KEY_MIME) ?: return false
            var rate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else 44100
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else 2
            durationMs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION) / 1000L
            } else 0L
            sourceDesc = "$mime ${rate}Hz ${channels}ch"

            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(format, null, null, 0)
            c.start()

            var down = makeDownsampler(rate, channels)
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var aborted = false

            while (!outputDone && !aborted) {
                if (!inputDone) {
                    val inIdx = c.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val buf = c.getInputBuffer(inIdx)
                        val size = if (buf == null) -1 else extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            c.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            c.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = c.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = c.outputFormat
                        if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            encoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                        down = makeDownsampler(rate, channels)
                    }

                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        // 没数据，下一轮
                    }

                    outIdx >= 0 -> {
                        if (info.size > 0) {
                            val ob = c.getOutputBuffer(outIdx)
                            if (ob != null) {
                                ob.position(info.offset)
                                ob.limit(info.offset + info.size)
                                val shorts = toShorts(ob, info.size, encoding)
                                if (shorts != null && shorts.isNotEmpty()) {
                                    val mono = down?.process(shorts, shorts.size) ?: shorts
                                    if (mono.isNotEmpty() && !onPcm(mono)) {
                                        aborted = true
                                    }
                                }
                            }
                            onProgress(info.presentationTimeUs / 1000L)
                        }
                        c.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            return !aborted
        } catch (t: Throwable) {
            Log.e(TAG, "解码失败", t)
            return false
        } finally {
            try {
                codec?.stop()
            } catch (_: Throwable) {
            }
            try {
                codec?.release()
            } catch (_: Throwable) {
            }
            try {
                extractor.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun makeDownsampler(rate: Int, channels: Int): Downsampler? {
        if (rate <= 0 || channels <= 0) return null
        return if (rate == TARGET_RATE && channels == 1) null else Downsampler(rate, TARGET_RATE, channels)
    }

    private fun toShorts(buffer: ByteBuffer, size: Int, encoding: Int): ShortArray? {
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
            val fb = buffer.asFloatBuffer()
            val out = ShortArray(fb.remaining())
            for (i in out.indices) {
                val v = fb.get(i)
                out[i] = (v * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            }
            return out
        }
        val sb = buffer.asShortBuffer()
        val out = ShortArray(sb.remaining())
        sb.get(out)
        return out
    }
}
