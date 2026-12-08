package io.github.jpzh

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * 界面和服务之间共享的运行状态。Activity 只订阅，服务负责写。
 */
object Ui {

    val status = MutableStateFlow("待机")
    val zh = MutableStateFlow("")
    val jp = MutableStateFlow("")
    val running = MutableStateFlow(false)
    val log = MutableStateFlow("")

    fun setStatus(s: String) {
        status.value = s
    }

    fun addLog(line: String) {
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        log.update { old ->
            val merged = if (old.isEmpty()) "$t  $line" else "$old\n$t  $line"
            if (merged.length > 6000) merged.substring(merged.length - 6000) else merged
        }
    }

    fun clear() {
        zh.value = ""
        jp.value = ""
        log.value = ""
    }
}

/**
 * 视频批量出字幕的运行状态。
 */
object Batch {
    val running = MutableStateFlow(false)
    val phase = MutableStateFlow("待机")
    val progress = MutableStateFlow(0f)
    val detail = MutableStateFlow("")
    val result = MutableStateFlow("")

    fun reset() {
        running.value = false
        phase.value = "准备中…"
        progress.value = 0f
        detail.value = ""
        result.value = ""
    }
}
