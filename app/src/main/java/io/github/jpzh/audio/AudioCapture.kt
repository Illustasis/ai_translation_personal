package io.github.jpzh.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.util.Log

/**
 * 采集手机正在播放的声音（AudioPlaybackCapture），或退回到麦克风采集。
 *
 * 输出统一为 16 kHz / 单声道 / PCM16，通过 [onSamples] 回调。
 * 内录优先直接申请 16k 单声道；部分机型不支持时会退到 48k/44.1k 立体声再本地重采样。
 */
class AudioCapture(
    private val projection: MediaProjection?,
    private val useMic: Boolean,
    private val onSamples: (ShortArray) -> Unit,
    private val onError: (String) -> Unit
) {
    companion object {
        const val SAMPLE_RATE = 16000
        private const val TAG = "AudioCapture"
    }

    private var record: AudioRecord? = null
    private var thread: Thread? = null

    @Volatile
    private var running = false

    fun start(): Boolean {
        val built = build() ?: run {
            onError(
                if (useMic) "麦克风初始化失败，检查录音权限"
                else "内录初始化失败：请确认有 App 正在外放/耳机播放（Netflix 这类禁止内录的会静音）"
            )
            return false
        }
        val rec = built.first
        val down = built.second
        record = rec
        try {
            rec.startRecording()
        } catch (t: Throwable) {
            Log.e(TAG, "startRecording failed", t)
            onError("开始采集失败：${t.message}")
            return false
        }
        running = true
        thread = Thread({ loop(rec, down) }, "audio-capture").also { it.start() }
        return true
    }

    @SuppressLint("MissingPermission")
    private fun build(): Pair<AudioRecord, Downsampler?>? {
        val configs = arrayOf(
            intArrayOf(16000, 1),
            intArrayOf(48000, 2),
            intArrayOf(44100, 2)
        )
        for (cfg in configs) {
            val rate = cfg[0]
            val ch = cfg[1]
            try {
                val mask = if (ch == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO
                val minBuf = AudioRecord.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
                if (minBuf <= 0) continue

                val format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(mask)
                    .build()

                val builder = AudioRecord.Builder()
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(minBuf * 4)

                if (useMic) {
                    builder.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                } else {
                    val proj = projection ?: return null
                    val capture = AudioPlaybackCaptureConfiguration.Builder(proj)
                        .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                        .addMatchingUsage(AudioAttributes.USAGE_GAME)
                        .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                        .build()
                    builder.setAudioPlaybackCaptureConfig(capture)
                }

                val rec = builder.build()
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    rec.release()
                    continue
                }
                val down = if (rate == SAMPLE_RATE && ch == 1) null else Downsampler(rate, SAMPLE_RATE, ch)
                Log.i(TAG, "open $rate Hz / $ch ch, down=${down != null}")
                return rec to down
            } catch (t: Throwable) {
                Log.w(TAG, "open $rate/$ch failed", t)
            }
        }
        return null
    }

    private fun loop(rec: AudioRecord, down: Downsampler?) {
        val size = (rec.bufferSizeInFrames.coerceAtLeast(1024) * 2).coerceAtLeast(4096)
        val buf = ShortArray(size)
        while (running) {
            val read = try {
                rec.read(buf, 0, buf.size)
            } catch (t: Throwable) {
                Log.e(TAG, "read failed", t)
                -1
            }
            if (read > 0) {
                val mono = if (down == null) {
                    buf.copyOf(read)
                } else {
                    down.process(buf, read)
                }
                if (mono.isNotEmpty()) onSamples(mono)
            } else if (read < 0) {
                if (running) onError("音频读取中断（$read），可能被系统回收")
                break
            }
        }
    }

    fun stop() {
        running = false
        try {
            record?.stop()
        } catch (_: Throwable) {
        }
        thread?.join(600)
        try {
            record?.release()
        } catch (_: Throwable) {
        }
        record = null
        thread = null
    }
}
