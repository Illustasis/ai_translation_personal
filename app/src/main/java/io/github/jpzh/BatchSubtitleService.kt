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
import io.github.jpzh.audio.VadSegmenter
import io.github.jpzh.mt.NoopTranslator
import io.github.jpzh.mt.Translator
import io.github.jpzh.mt.Translators
import io.github.jpzh.subtitle.AssWriter
import io.github.jpzh.subtitle.OutTarget
import io.github.jpzh.subtitle.SrtWriter
import io.github.jpzh.video.AudioDecoder
import kotlinx.coroutines.runBlocking
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * 视频转字幕批处理，分三段跑：
 *
 *   A. 整段解码成 16k mono PCM 落到缓存文件（快，进度 0~25%）
 *   B. 顺序扫一遍 PCM 做 VAD，只记每句的采样区间，不占内存（进度 25~35%）
 *   C. 按区间回读 PCM，识别(2 路并发) -> 翻译(严格按顺序，保留上下文)（进度 35~98%）
 *
 * 这样解码不再被识别"拖住"，也就不会出现"前 3 分钟飞快、之后卡死"的现象。
 */
class BatchSubtitleService : Service() {

    companion object {
        private const val CHANNEL_ID = "jpzh_batch"
        private const val NOTIF_ID = 0x1A2C
        private const val MAX_CONSECUTIVE_FAIL = 4
        private const val SAMPLE_RATE = 16000

        /** 识别并发数：2 路一般不会触发限流，再高容易出现 429 */
        private const val ASR_WORKERS = 2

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

    private data class SegRef(val startSample: Long, val count: Int, val startMs: Long, val endMs: Long)

    @Volatile
    private var cancelled = false

    @Volatile
    private var durationMs = 0L

    private var asr: AsrEngine? = null
    private var translator: Translator? = null
    private var jobThread: Thread? = null
    private var asrPool: ExecutorService? = null

    private val entries = ArrayList<SrtWriter.Entry>()
    private val segRefs = ArrayList<SegRef>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            val active = jobThread?.isAlive == true
            cancelled = true
            if (active) {
                Batch.phase.value = "正在取消…"
            } else {
                // 没有在跑的任务：直接收摊，别把界面卡在"正在取消"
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
        if (jobThread?.isAlive == true) return START_NOT_STICKY

        try {
            startForeground(
                NOTIF_ID,
                buildNotification("准备中…"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } catch (t: Throwable) {
            Batch.phase.value = "前台服务启动失败：${t.message}"
            stopSelf()
            return START_NOT_STICKY
        }

        entries.clear()
        segRefs.clear()
        cancelled = false
        durationMs = 0L
        Batch.reset()
        Batch.running.value = true
        Batch.phase.value = "解码音频…"

        jobThread = Thread({ runJob(Uri.parse(uriStr), title, bilingual) }, "batch-job").also {
            it.start()
        }
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- 主流程

    private fun runJob(uri: Uri, title: String, bilingual: Boolean) {
        val pcmFile = File(cacheDir, "jpzh_${System.currentTimeMillis()}.pcm")
        try {
            asr = AsrEngines.create(this)
            translator = Translators.create()

            if (!decodeToFile(uri, pcmFile)) {
                if (!cancelled) {
                    Batch.phase.value = "音频解码失败（可能是 DTS/AC3 这类系统解不了的音轨）"
                }
                return
            }
            if (cancelled) return

            if (durationMs <= 0L) durationMs = pcmFile.length() / 2L * 1000L / SAMPLE_RATE

            Batch.phase.value = "切分语音…"
            scanSegments(pcmFile)
            if (cancelled) return
            if (segRefs.isEmpty()) {
                Batch.phase.value = "没识别出人声，没生成文件"
                return
            }

            Batch.phase.value = "识别 + 翻译…"
            if (!processSegments(pcmFile)) return
            if (cancelled) return

            writeFiles(title, bilingual)
        } catch (t: Throwable) {
            if (!cancelled) Batch.phase.value = "失败：${t.message}"
        } finally {
            pcmFile.delete()
            runCatching { asr?.close() }
            runCatching { translator?.close() }
            asrPool?.shutdownNow()
            if (cancelled) Batch.phase.value = "已取消"
            Batch.running.value = false
            stopSelf()
        }
    }

    /** A 阶段：整段解码，PCM 直接落盘。 */
    private fun decodeToFile(uri: Uri, out: File): Boolean {
        val decoder = AudioDecoder(this, uri)
        val writer = PcmWriter(out)
        var ok = false
        try {
            ok = decoder.decode(
                onPcm = { pcm ->
                    writer.write(pcm)
                    !cancelled
                },
                onProgress = { posMs ->
                    if (durationMs <= 0L) durationMs = decoder.durationMs
                    if (durationMs > 0L) {
                        val frac = (posMs.toFloat() / durationMs).coerceIn(0f, 1f)
                        Batch.progress.value = 0.25f * frac
                        Batch.detail.value = "解码 ${fmt(posMs)} / ${fmt(durationMs)}"
                    }
                }
            )
        } finally {
            writer.close()
        }
        return ok && out.length() > 0
    }

    /** B 阶段：顺序扫 PCM 做 VAD，只记录每句的采样区间。 */
    private fun scanSegments(file: File) {
        val vad = VadSegmenter(SAMPLE_RATE, Prefs.vadSensitivity) { seg ->
            val startSample = if (seg.startSample >= 0) {
                seg.startSample
            } else {
                seg.endMs * SAMPLE_RATE / 1000L - seg.pcm.size
            }
            segRefs.add(SegRef(startSample, seg.pcm.size, seg.startMs, seg.endMs))
        }

        val totalBytes = file.length()
        val buf = ShortArray(SAMPLE_RATE)   // 1 秒一块
        RandomAccessFile(file, "r").use { f ->
            var readSamples = 0L
            while (!cancelled) {
                val n = readShorts(f, buf)
                if (n <= 0) break
                vad.feed(buf.copyOf(n))
                readSamples += n
                if (totalBytes > 0) {
                    val frac = (readSamples * 2.0 / totalBytes).toFloat().coerceIn(0f, 1f)
                    Batch.progress.value = 0.25f + 0.10f * frac
                    Batch.detail.value = "切分语音… 已找到 ${segRefs.size} 段"
                }
            }
        }
        Batch.progress.value = 0.35f
    }

    /** C 阶段：识别 2 路并发，翻译严格按顺序（保住上下文），结果按句子顺序写回。 */
    private fun processSegments(file: File): Boolean {
        val engine = asr ?: return false
        val total = segRefs.size
        val results = arrayOfNulls<String>(total)
        val queue = LinkedBlockingQueue<Pair<Int, String>>(total + 8)
        val pool = Executors.newFixedThreadPool(ASR_WORKERS)
        asrPool = pool

        val errCount = AtomicInteger(0)
        val lastErr = AtomicReference("")

        for (i in 0 until total) {
            val ref = segRefs[i]
            pool.execute {
                var text = ""
                try {
                    val pcm = readSegmentPcm(file, ref)
                    if (pcm.isNotEmpty()) {
                        text = runBlocking { engine.transcribe(pcm, SAMPLE_RATE) }.orEmpty()
                    }
                } catch (e: Exception) {
                    errCount.incrementAndGet()
                    lastErr.set(e.message ?: e.javaClass.simpleName)
                    text = ""
                }
                runCatching { queue.put(i to text) }
            }
        }
        pool.shutdown()

        val mtEngine = translator
        val prev = ArrayDeque<String>()
        val started = System.currentTimeMillis()
        var failStreak = 0

        for (i in 0 until total) {
            if (cancelled) return false
            val jp = awaitResult(queue, results, i) ?: return false
            if (jp.isBlank()) {
                updateAsrProgress(i + 1, total, started)
                continue
            }

            var zh = ""
            if (mtEngine != null && mtEngine !is NoopTranslator) {
                zh = try {
                    runBlocking { mtEngine.translate(jp, prev.toList()) }.orEmpty()
                } catch (e: Exception) {
                    failStreak++
                    lastErr.set(e.message ?: "")
                    if (failStreak >= MAX_CONSECUTIVE_FAIL) {
                        Batch.phase.value = "翻译连续失败：${e.message}"
                        return false
                    }
                    ""
                }
                if (zh.isNotBlank()) failStreak = 0
            }

            prev.addLast(jp)
            while (prev.size > 3) prev.removeFirst()

            entries.add(SrtWriter.Entry(segRefs[i].startMs, segRefs[i].endMs, zh, jp))
            updateAsrProgress(i + 1, total, started)
            if (entries.size % 10 == 0) postProgress("已生成 ${entries.size} 条")
        }

        if (entries.isEmpty() && errCount.get() > 0) {
            Batch.phase.value = "识别全部失败：${lastErr.get()}"
            return false
        }
        return true
    }

    private fun updateAsrProgress(done: Int, total: Int, startedAt: Long) {
        if (total <= 0) return
        val frac = done.toFloat() / total
        Batch.progress.value = 0.35f + 0.60f * frac
        val elapsed = System.currentTimeMillis() - startedAt
        val eta = if (done > 0) elapsed / done * (total - done) else 0L
        Batch.detail.value = "识别 $done/$total · 剩约 ${etaText(eta)}"
    }

    /** 等第 i 句的识别结果；期间把乱序到达的结果先缓存起来。 */
    private fun awaitResult(
        queue: LinkedBlockingQueue<Pair<Int, String>>,
        results: Array<String?>,
        i: Int
    ): String? {
        while (!cancelled) {
            val cached = results[i]
            if (cached != null) return cached
            val item = queue.poll(250, TimeUnit.MILLISECONDS) ?: continue
            results[item.first] = item.second
        }
        return null
    }

    private fun writeFiles(title: String, bilingual: Boolean) {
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
            return
        }

        Batch.progress.value = 1f
        Batch.phase.value = "完成"
        Batch.detail.value = "${entries.size} 条字幕"
        Batch.result.value = "已保存：${saved.joinToString("；")}"
    }

    // ---------------------------------------------------------------- PCM 文件读写

    private fun readShorts(f: RandomAccessFile, buf: ShortArray): Int {
        val bytes = ByteArray(buf.size * 2)
        var got = 0
        while (got < bytes.size) {
            val r = f.read(bytes, got, bytes.size - got)
            if (r < 0) break
            got += r
        }
        val n = got / 2
        for (i in 0 until n) {
            buf[i] = (((bytes[i * 2 + 1].toInt() shl 8) or (bytes[i * 2].toInt() and 0xFF))).toShort()
        }
        return n
    }

    private fun readSegmentPcm(file: File, ref: SegRef): ShortArray {
        if (ref.count <= 0) return ShortArray(0)
        RandomAccessFile(file, "r").use { f ->
            f.seek(ref.startSample * 2)
            val bytes = ByteArray(ref.count * 2)
            var got = 0
            while (got < bytes.size) {
                val r = f.read(bytes, got, bytes.size - got)
                if (r < 0) break
                got += r
            }
            val n = got / 2
            val out = ShortArray(n)
            for (i in 0 until n) {
                out[i] = (((bytes[i * 2 + 1].toInt() shl 8) or (bytes[i * 2].toInt() and 0xFF))).toShort()
            }
            return out
        }
    }

    private class PcmWriter(file: File) : Closeable {
        private val out = BufferedOutputStream(FileOutputStream(file), 256 * 1024)

        fun write(pcm: ShortArray) {
            if (pcm.isEmpty()) return
            val b = ByteArray(pcm.size * 2)
            for (i in pcm.indices) {
                val v = pcm[i].toInt()
                b[i * 2] = (v and 0xFF).toByte()
                b[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
            }
            out.write(b)
        }

        override fun close() {
            runCatching {
                out.flush()
                out.close()
            }
        }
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

    private fun etaText(ms: Long): String {
        if (ms <= 30_000) return "不到 1 分钟"
        val m = ms / 60_000
        val s = (ms % 60_000) / 1000
        return if (m > 0) "${m} 分 ${s} 秒" else "${s} 秒"
    }

    override fun onDestroy() {
        cancelled = true
        asrPool?.shutdownNow()
        Batch.running.value = false
        super.onDestroy()
    }
}
