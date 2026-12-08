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
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import io.github.jpzh.asr.AsrEngine
import io.github.jpzh.asr.AsrEngines
import io.github.jpzh.audio.AudioCapture
import io.github.jpzh.audio.VadSegmenter
import io.github.jpzh.mt.NoopTranslator
import io.github.jpzh.mt.Translator
import io.github.jpzh.mt.Translators
import io.github.jpzh.overlay.SubtitleOverlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 前台服务：采集 -> VAD 断句 -> 识别 -> 翻译 -> 悬浮字幕。
 */
class CaptureService : Service() {

    companion object {
        private const val TAG = "CaptureService"
        private const val CHANNEL_ID = "jpzh_run"
        private const val NOTIF_ID = 0x1A2B
        const val ACTION_STOP = "io.github.jpzh.action.STOP"

        /** Activity 拿到系统授权后写进来，服务读取。只能用一次。 */
        @Volatile
        var projectionCode: Int = 0

        @Volatile
        var projectionData: Intent? = null

        fun clearProjection() {
            projectionCode = 0
            projectionData = null
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val queue = Channel<ShortArray>(capacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val prevLines = ArrayDeque<String>()

    private var overlay: SubtitleOverlay? = null
    private var capture: AudioCapture? = null
    private var asr: AsrEngine? = null
    private var translator: Translator? = null
    private var projection: MediaProjection? = null
    private var worker: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (started) return START_NOT_STICKY

        val fgsType = if (Prefs.useMic) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(NOTIF_ID, buildNotification(), fgsType)
            } else {
                startForeground(NOTIF_ID, buildNotification())
            }
        } catch (t: Throwable) {
            fail("前台服务启动失败：${t.message}")
            return START_NOT_STICKY
        }

        started = true
        Ui.running.value = true
        Ui.clear()
        Ui.setStatus(if (Prefs.useMic) "麦克风采集中" else "内录采集中")

        val ov = SubtitleOverlay(this)
        ov.show()
        overlay = ov

        try {
            asr = AsrEngines.create(this)
            translator = Translators.create()
        } catch (t: Throwable) {
            fail("初始化识别/翻译失败：${t.message}")
            return START_NOT_STICKY
        }

        if (!Prefs.useMic) {
            val data = projectionData
            val code = projectionCode
            if (data == null || code == 0) {
                fail("没有拿到录屏授权，请重新点一次「开始」")
                return START_NOT_STICKY
            }
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val mp = try {
                mpm.getMediaProjection(code, data)
            } catch (t: Throwable) {
                null
            }
            if (mp == null) {
                fail("媒体投影创建失败（授权已用掉或已过期），请重新授权")
                return START_NOT_STICKY
            }
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    Ui.addLog("系统回收了投屏授权")
                    stopSelf()
                }
            }, Handler(Looper.getMainLooper()))
            projection = mp
        }

        acquireWakeLock()

        val vad = VadSegmenter(16000, Prefs.vadSensitivity) { seg ->
            queue.trySend(seg)
        }

        val cap = AudioCapture(
            projection = projection,
            useMic = Prefs.useMic,
            onSamples = { pcm -> vad.feed(pcm) },
            onError = { msg ->
                Ui.addLog(msg)
                Ui.setStatus(msg)
            }
        )
        capture = cap
        if (!cap.start()) {
            fail("音频采集没能启动，看下面的日志")
            return START_NOT_STICKY
        }

        worker = scope.launch {
            for (segment in queue) {
                try {
                    handleSegment(segment)
                } catch (t: Throwable) {
                    Ui.addLog("处理失败：${t.message}")
                }
            }
        }

        Ui.addLog("启动：${asr?.label} / ${translator?.label}")
        return START_NOT_STICKY
    }

    private suspend fun handleSegment(segment: ShortArray) {
        val t0 = System.currentTimeMillis()
        val engine = asr ?: return

        Ui.setStatus("识别中…")
        val jp = try {
            engine.transcribe(segment, 16000)?.trim().orEmpty()
        } catch (e: Exception) {
            Ui.addLog("识别失败：${e.message}")
            Ui.setStatus("识别失败")
            return
        }
        if (jp.isEmpty()) {
            Ui.setStatus("监听中")
            return
        }
        Ui.jp.value = jp

        var zh = ""
        val mt = translator
        if (mt != null && mt !is NoopTranslator) {
            Ui.setStatus("翻译中…")
            zh = try {
                mt.translate(jp, prevLines.toList()).orEmpty()
            } catch (e: Exception) {
                Ui.addLog("翻译失败：${e.message}")
                ""
            }
        }

        prevLines.addLast(jp)
        while (prevLines.size > 4) prevLines.removeFirst()

        withContext(Dispatchers.Main) {
            overlay?.update(jp, zh, Prefs.bilingual)
        }
        Ui.zh.value = zh

        val cost = System.currentTimeMillis() - t0
        Ui.setStatus("监听中 · 上一句 ${cost}ms")
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jpzh:capture").apply {
                setReferenceCounted(false)
                acquire(4 * 60 * 60 * 1000L)
            }
        } catch (_: Throwable) {
        }
    }

    private fun fail(msg: String) {
        Ui.addLog(msg)
        Ui.setStatus(msg)
        stopSelf()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "字幕运行中", NotificationManager.IMPORTANCE_LOW)
            )
        }

        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("日语实时字幕")
            .setContentText(if (Prefs.useMic) "麦克风采集中" else "内录采集中")
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openIntent)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stat),
                    "停止",
                    stopIntent
                ).build()
            )
            .build()
    }

    override fun onDestroy() {
        started = false
        Ui.running.value = false
        Ui.setStatus("已停止")

        worker?.cancel()
        worker = null
        scope.cancel()

        capture?.stop()
        capture = null

        try {
            projection?.stop()
        } catch (_: Throwable) {
        }
        projection = null

        overlay?.hide()
        overlay = null

        try {
            asr?.close()
        } catch (_: Throwable) {
        }
        asr = null

        try {
            translator?.close()
        } catch (_: Throwable) {
        }
        translator = null

        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        wakeLock = null
        clearProjection()

        super.onDestroy()
    }
}
