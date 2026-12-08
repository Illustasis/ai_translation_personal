package io.github.jpzh

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.IBinder
import io.github.jpzh.asr.AsrEngine
import io.github.jpzh.asr.AsrEngines
import io.github.jpzh.audio.SpeechSegment
import io.github.jpzh.audio.VadSegmenter
import io.github.jpzh.mt.NoopTranslator
import io.github.jpzh.mt.Translator
import io.github.jpzh.mt.Translators
import io.github.jpzh.subtitle.AssWriter
import io.github.jpzh.subtitle.OutTarget
import io.github.jpzh.subtitle.SrtWriter
import io.github.jpzh.video.AudioDecoder
import kotlinx.coroutines.runBlocking
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 视频转字幕批处理：解出音轨 -> VAD 断句 -> 逐句识别 -> 逐句翻译 -> 存成 .srt。
 *
 * 走前台服务，锁屏也能跑完；进度写到 [Batch] 里给界面订阅。
 */
class BatchSubtitleService : Service() {

    companion object {
        private const val CHANNEL_ID = "jpzh_batch"
        private const val NOTIF_ID = 0x1A2C
        private const val MAX_CONSECUTIVE_FAIL = 5

        const val EXTRA_URI = "extra_uri"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_BILINGUAL = "extra_bilingual"
        const val ACTION_CANCEL = "io.github.jpzh.action.BATCH_CANCEL"

        fun start(context: Context, uri: Uri, title: String, bilingual: Boolean) {
            val intent = Intent(context, BatchSubtitleService::class.java)
                .putExtra(EXTRA_URI, uri.toString())
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_BILINGUAL, bilingual)
            context.startForegroundService(intent)
        }

        fun cancel(context: Context) {
            val intent = Intent(context, BatchSubtitleService::class.java).setAction(ACTION_CANCEL)
            runCatching { context.startService(intent) }
        }
    }

    private val queue = LinkedBlockingQueue<SpeechSegment>(24)
    private val poison = SpeechSegment(-1L, -1L, ShortArray(0))
    private val entries = ArrayList<SrtWriter.Entry>()

    @Volatile
    private var cancelled = false

    @Volatile
    private var durationMs = 0L

    @Volatile
    private var decoderDone = false

    private var asr: AsrEngine? = null
    private var translator: Translator? = null
    private var jobThread: Thread? = null
    private var decoderThread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            val active = jobThread?.isAlive == true
            cancelled = true
            queue.offer(poison)
            if (active) {
                Batch.phase.value = "正在取消…"
            } else {
                // 服务已经被拉起来了但没有在跑任务：直接收摊，别把界面卡在"正在取消"
                Batch.phase.value = "已取消"
                Batch.running.value = false
                stopSelf()
            }
            return START_NOT_STICKY
        }

        val uriStr = intent?.getStringExtra(EXTRA_URI)
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "video"
        val bilingual = intent?.getBooleanExtra(EXTRA_BILINGUAL, false) ?: false
        if (uriStr.isNullOrBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            startForeground(NOTIF_ID, buildNotification("准备中…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (t: Throwable) {
            Batch.phase.value = "前台服务启动失败：${t.message}"
            stopSelf()
            return START_NOT_STICKY
        }

        Batch.reset()
        Batch.running.value = true
        Batch.phase.value = "解码音频…"

        jobThread = Thread({ runJob(Uri.parse(uriStr), title, bilingual) }, "batch-job").also { it.start() }
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- 主流程

    private fun runJob(uri: Uri, title: String, bilingual: Boolean) {
        try {
            val asrEngine = AsrEngines.create(this)
            val mtEngine = Translators.create()
            asr = asrEngine
            translator = mtEngine

            val decoder = AudioDecoder(this, uri)
            val vad = VadSegmenter(16000, Prefs.vadSensitivity) { seg -> emit(seg) }

            decoderThread = Thread({
                try {
                    val ok = decoder.decode(
                        onPcm = { pcm ->
                            vad.feed(pcm)
                            !cancelled
                        },
                        onProgress = { posMs ->
                            if (durationMs <= 0L) durationMs = decoder.durationMs
                            if (durationMs > 0L) {
                                Batch.progress.value = (posMs.toFloat() / durationMs).coerceIn(0f, 1f) * 0.45f
                                Batch.detail.value = "解码中 ${fmt(posMs)} / ${fmt(durationMs)}"
                            }
                        }
                    )
                    if (!ok && !cancelled) Batch.phase.value = "音频解码未完成"
                } catch (t: Throwable) {
                    Batch.phase.value = "解码出错：${t.message}"
                } finally {
                    decoderDone = true
                    queue.offer(poison)
                }
            }, "batch-decode").also { it.start() }

            consume(asrEngine, mtEngine, bilingual)

            decoderThread?.join(3000)
            finish(title, bilingual)
        } catch (t: Throwable) {
            Batch.phase.value = "失败：${t.message}"
            Batch.running.value = false
            stopSelf()
        }
    }

    /**
     * 解码线程一边往里塞，这里一边消费。队列满了会反压住解码线程，内存不会爆。
     */
    private fun consume(asrEngine: AsrEngine, mtEngine: Translator, bilingual: Boolean) {
        val prev = ArrayDeque<String>()
        var failStreak = 0
        val total = durationMs

        while (true) {
            val seg = queue.poll(300, TimeUnit.MILLISECONDS)
            if (seg == null) {
                if (decoderDone && queue.isEmpty()) break
                if (cancelled) break
                continue
            }
            if (seg === poison) break
            if (cancelled) continue

            val jp = try {
                runBlocking { asrEngine.transcribe(seg.pcm, 16000) }
            } catch (e: Exception) {
                failStreak++
                if (failStreak >= MAX_CONSECUTIVE_FAIL) {
                    Batch.phase.value = "识别连续失败：${e.message}"
                    cancelled = true
                    break
                }
                null
            }

            if (jp.isNullOrBlank()) continue
            failStreak = 0

            var zh = ""
            if (mtEngine !is NoopTranslator) {
                zh = try {
                    runBlocking { mtEngine.translate(jp, prev.toList()) }.orEmpty()
                } catch (e: Exception) {
                    failStreak++
                    if (failStreak >= MAX_CONSECUTIVE_FAIL) {
                        Batch.phase.value = "翻译连续失败：${e.message}"
                        cancelled = true
                        break
                    }
                    ""
                }
            }

            prev.addLast(jp)
            while (prev.size > 3) prev.removeFirst()

            entries.add(SrtWriter.Entry(seg.startMs, seg.endMs, zh, jp))

            if (total > 0L) {
                Batch.progress.value = 0.45f + (seg.endMs.toFloat() / total).coerceIn(0f, 1f) * 0.5f
            }
            Batch.detail.value = "已生成 ${entries.size} 条 · 到 ${fmt(seg.endMs)}"
            if (entries.size % 10 == 0) {
                postProgress("已生成 ${entries.size} 条")
            }
        }
    }

    private fun finish(title: String, bilingual: Boolean) {
        if (cancelled) {
            Batch.phase.value = "已取消"
            Batch.running.value = false
            stopSelf()
            return
        }
        if (entries.isEmpty()) {
            Batch.phase.value = "没识别出人声，没生成文件"
            Batch.running.value = false
            stopSelf()
            return
        }

        Batch.phase.value = "写文件…"

        val base = title.substringBeforeLast('.').ifBlank { title }.ifBlank { "video" }
        var wantSrt = Prefs.exportSrt
        val wantAss = Prefs.exportAss
        if (!wantSrt && !wantAss) wantSrt = true

        val saved = ArrayList<String>()
        try {
            if (wantSrt) {
                val bytes = SrtWriter.build(entries, bilingual).toByteArray(Charsets.UTF_8)
                saved.add(OutTarget.save(this, "$base.jpzh.srt", "application/x-subrip", bytes))
            }
            if (wantAss) {
                val style = AssWriter.Style(
                    fontName = Prefs.subFont,
                    fontSize = Prefs.subFontSize,
                    primaryColor = Prefs.subColor,
                    outlineColor = Prefs.subOutlineColor,
                    outlineWidth = Prefs.subOutline,
                    shadow = Prefs.subShadow,
                    marginVPercent = Prefs.subMarginV,
                    bilingual = bilingual
                )
                val bytes = AssWriter.build(entries, style).toByteArray(Charsets.UTF_8)
                saved.add(OutTarget.save(this, "$base.jpzh.ass", "text/x-ssa", bytes))
            }
        } catch (t: Throwable) {
            Batch.phase.value = "保存失败：${t.message}"
            Batch.running.value = false
            stopSelf()
            return
        }

        Batch.progress.value = 1f
        Batch.phase.value = "完成"
        Batch.detail.value = "${entries.size} 条字幕"
        Batch.result.value = "已保存：${saved.joinToString("；")}"
        Batch.running.value = false
        stopSelf()
    }

    /** 把断句结果塞进队列；队列满就等，形成背压。返回 false 表示被取消。 */
    private fun emit(seg: SpeechSegment): Boolean {
        while (!cancelled) {
            if (queue.offer(seg, 300, TimeUnit.MILLISECONDS)) return true
        }
        return false
    }

    // ---------------------------------------------------------------- 通知

    private fun buildNotification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "生成字幕", NotificationManager.IMPORTANCE_LOW)
            )
        }

        val openIntent = PendingIntent.getActivity(
            this, 2,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val cancelIntent = PendingIntent.getService(
            this, 3,
            Intent(this, BatchSubtitleService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("生成字幕中")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stat),
                    "取消",
                    cancelIntent
                ).build()
            )
            .build()
    }

    private fun postProgress(text: String) {
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
        }
    }

    private fun fmt(ms: Long): String {
        val t = if (ms < 0) 0 else ms
        val m = t / 60_000
        val s = (t % 60_000) / 1000
        return String.format(java.util.Locale.US, "%02d:%02d", m, s)
    }

    override fun onDestroy() {
        cancelled = true
        queue.offer(poison)
        Batch.running.value = false
        runCatching { asr?.close() }
        runCatching { translator?.close() }
        super.onDestroy()
    }
}
