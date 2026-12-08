package io.github.jpzh

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.jpzh.api.ApiTools
import io.github.jpzh.mt.LlmTranslator
import io.github.jpzh.subtitle.OutTarget
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var statusView: TextView
    private lateinit var zhView: TextView
    private lateinit var jpView: TextView
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var startBtn: Button

    private lateinit var asrUrlField: EditText
    private lateinit var asrKeyField: EditText
    private lateinit var asrModelField: EditText
    private lateinit var mtUrlField: EditText
    private lateinit var mtKeyField: EditText
    private lateinit var mtModelField: EditText

    private lateinit var selectedVideoView: TextView
    private lateinit var batchPhase: TextView
    private lateinit var batchDetail: TextView
    private lateinit var batchResult: TextView
    private lateinit var batchBar: ProgressBar
    private lateinit var batchStart: Button
    private lateinit var outTargetView: TextView
    private lateinit var fontField: EditText
    private lateinit var promptField: EditText

    private var stylePreview: TextView? = null

    private var selectedUri: Uri? = null
    private var selectedName: String = ""

    private var pendingStart = false

    private val folderLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                }
                Prefs.outTreeUri = uri.toString()
                Prefs.outTreeName = OutTarget.readableTreeName(uri)
                updateOutTargetView()
            }
        }

    private val videoLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                selectedUri = uri
                selectedName = queryDisplayName(uri)
                selectedVideoView.text = selectedName
                Batch.result.value = ""
            }
        }

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (!pendingStart) return@registerForActivityResult
            pendingStart = false
            val ok = result[Manifest.permission.RECORD_AUDIO] ?: hasAudioPermission()
            if (ok) continueStart() else toast("没有录音权限，采集不了声音")
        }

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val data = r.data
            if (r.resultCode == RESULT_OK && data != null) {
                CaptureService.projectionCode = r.resultCode
                CaptureService.projectionData = data
                startCaptureService()
            } else {
                toast("没有授权，内录无法开始")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setContentView(buildUi())
        bindState()
    }

    override fun onResume() {
        super.onResume()
        if (pendingStart && Settings.canDrawOverlays(this)) {
            pendingStart = false
            continueStart()
        }
    }

    // ---------------------------------------------------------------- 界面

    private fun buildUi(): View {
        val scroll = ScrollView(this).apply { setBackgroundColor(c(0xFF0E1116)) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(32))
        }
        scroll.addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(title("日语实时字幕"))
        root.addView(note("把手机上正在播放的日语声音实时转成中文字幕，悬浮在 App 上层。"))
        root.addView(divider())

        // ---- 运行状态
        val stateCard = card()
        statusView = TextView(this).apply {
            text = "待机"
            setTextColor(c(0xFF7FD1A0))
            textSize = 13f
        }
        zhView = TextView(this).apply {
            text = "等待字幕…"
            setTextColor(c(0xFFE6EDF3))
            textSize = 19f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(2))
        }
        jpView = TextView(this).apply {
            text = ""
            setTextColor(c(0xFF8A97A6))
            textSize = 13f
        }
        stateCard.addView(statusView)
        stateCard.addView(zhView)
        stateCard.addView(jpView)
        root.addView(stateCard)

        // ---- 启动/停止
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, dp(4))
        }
        startBtn = button("开始字幕", true) { onStartClicked() }
        val stopBtn = button("停止", false) { stopAll() }
        btnRow.addView(startBtn, LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(10) })
        btnRow.addView(stopBtn, LinearLayout.LayoutParams(0, dp(48), 1f))
        root.addView(btnRow)

        root.addView(note("第一次会弹一次「录制或投射屏幕」授权，只用来取内录音频，不录画面；授权每次点开始都要重新给。"))

        // ---- 采集
        root.addView(header("采集"))
        val capCard = card()
        capCard.addView(
            switchRow("用麦克风而不是内录", Prefs.useMic) { on ->
                Prefs.useMic = on
                toast(if (on) "改为麦克风模式，下一步会要录音权限" else "改为内录模式，下一步会要录屏授权")
            }
        )
        capCard.addView(note("内录：直接抓手机播放的音频，最干净，但 Netflix 这类禁止内录的 App 会是静音。麦克风：对着外放收音，环境吵就会差。"))
        val sensLabel = label("断句灵敏度：${fmt(Prefs.vadSensitivity)}")
        capCard.addView(sensLabel)
        capCard.addView(
            slider(5, 20, (Prefs.vadSensitivity * 10).toInt()) { v ->
                Prefs.vadSensitivity = v / 10f
                sensLabel.text = "断句灵敏度：${fmt(Prefs.vadSensitivity)}"
            }
        )
        root.addView(capCard)

        // ---- 语音识别
        root.addView(header("语音识别"))
        val asrCard = card()
        asrCard.addView(
            radioGroup(
                listOf("http" to "云端接口（推荐，识别准、延迟低）", "local" to "本机 whisper.cpp（需自行编译）"),
                Prefs.asrEngine
            ) { Prefs.asrEngine = it }
        )
        asrCard.addView(
            presets(
                listOf(
                    Preset("硅基流动") {
                        setField(asrUrlField, "https://api.siliconflow.cn/v1/audio/transcriptions")
                        setField(asrModelField, "FunAudioLLM/SenseVoiceSmall")
                    },
                    Preset("OpenAI") {
                        setField(asrUrlField, "https://api.openai.com/v1/audio/transcriptions")
                        setField(asrModelField, "gpt-4o-mini-transcribe")
                    }
                )
            )
        )
        asrUrlField = field("接口地址", Prefs.asrUrl) { Prefs.asrUrl = it }
        asrKeyField = field("API Key", Prefs.asrKey) { Prefs.asrKey = it }
        asrModelField = field("模型名", Prefs.asrModel) { Prefs.asrModel = it }
        asrCard.addView(asrUrlField)
        asrCard.addView(asrKeyField)
        asrCard.addView(asrModelField)
        asrCard.addView(
            switchRow("附带 language=ja / prompt 字段", Prefs.asrSendLang) { Prefs.asrSendLang = it }
        )
        asrCard.addView(
            apiButtonRow(
                onTest = { testAsr() },
                onPickModel = { pickModel(asr = true) }
            )
        )
        asrCard.addView(note("DeepSeek 只有对话接口、没有语音识别，所以这里必须用另一家（硅基流动有免费额度，或 OpenAI）。"))
        asrCard.addView(note("有些自建 ASR 服务不认 language/prompt 这两个字段会报 400，关掉上面的开关即可。"))
        root.addView(asrCard)

        // ---- 翻译
        root.addView(header("翻译"))
        val mtCard = card()
        mtCard.addView(
            radioGroup(
                listOf(
                    "llm" to "云端大模型（推荐，通顺）",
                    "mlkit" to "本机 ML Kit（离线，要下语言包）",
                    "off" to "不翻译，只显示日文"
                ),
                Prefs.mtEngine
            ) { Prefs.mtEngine = it }
        )
        mtCard.addView(
            presets(
                listOf(
                    Preset("DeepSeek") {
                        setField(mtUrlField, "https://api.deepseek.com/chat/completions")
                        setField(mtModelField, "deepseek-chat")
                    },
                    Preset("硅基流动") {
                        setField(mtUrlField, "https://api.siliconflow.cn/v1/chat/completions")
                        setField(mtModelField, "Qwen/Qwen2.5-7B-Instruct")
                    },
                    Preset("OpenAI") {
                        setField(mtUrlField, "https://api.openai.com/v1/chat/completions")
                        setField(mtModelField, "gpt-4o-mini")
                    }
                )
            )
        )
        mtUrlField = field("接口地址", Prefs.mtUrl) { Prefs.mtUrl = it }
        mtKeyField = field("API Key", Prefs.mtKey) { Prefs.mtKey = it }
        mtModelField = field("模型名", Prefs.mtModel) { Prefs.mtModel = it }
        mtCard.addView(mtUrlField)
        mtCard.addView(mtKeyField)
        mtCard.addView(mtModelField)
        mtCard.addView(
            apiButtonRow(
                onTest = { testChat() },
                onPickModel = { pickModel(asr = false) }
            )
        )
        mtCard.addView(note("默认 deepseek-chat。别用 deepseek-reasoner，它要先推理一大段，字幕会卡好几秒。"))
        root.addView(mtCard)

        // ---- 翻译提示词
        root.addView(header("翻译提示词"))
        val promptCard = card()
        promptCard.addView(note("每次翻译都会把这段作为 system prompt 发过去。默认已经压掉了句末标点、限了长度。"))
        promptField = multiField(
            hint = "留空 = 用内置默认",
            initial = Prefs.mtPrompt,
            onChanged = { Prefs.mtPrompt = it }
        )
        promptCard.addView(promptField)
        promptCard.addView(
            button("载入默认提示词（可编辑）", false) {
                Prefs.mtPrompt = LlmTranslator.DEFAULT_PROMPT
                setField(promptField, LlmTranslator.DEFAULT_PROMPT)
                toast("已载入默认提示词，可以自己改")
            }
        )
        root.addView(promptCard)

        // ---- 配置档案
        root.addView(header("配置档案"))
        val profileCard = card()
        val profileRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        val saveBtn = button("存为档案", false) { saveProfileDialog() }
        val loadBtn = button("载入", false) { loadProfileDialog() }
        val delBtn = button("删除", false) { deleteProfileDialog() }
        profileRow.addView(saveBtn, LinearLayout.LayoutParams(0, dp(40), 1.2f).apply { rightMargin = dp(8) })
        profileRow.addView(loadBtn, LinearLayout.LayoutParams(0, dp(40), 1f).apply { rightMargin = dp(8) })
        profileRow.addView(delBtn, LinearLayout.LayoutParams(0, dp(40), 1f))
        profileCard.addView(profileRow)
        profileCard.addView(note("把整套识别+翻译配置（含 Key）存成命名档案，换服务商时一秒切回来。"))
        root.addView(profileCard)

        // ---- 字幕样式
        root.addView(header("字幕样式"))
        val styleCard = card()
        styleCard.addView(
            switchRow("中日双语（上面小字日文）", Prefs.bilingual) { Prefs.bilingual = it }
        )
        val fontLabel = label("字号：${Prefs.fontSizeSp}sp")
        styleCard.addView(fontLabel)
        styleCard.addView(
            slider(12, 34, Prefs.fontSizeSp) { v ->
                Prefs.fontSizeSp = v
                fontLabel.text = "字号：${v}sp"
            }
        )
        styleCard.addView(note("悬浮窗右侧的小圆钮可以上下拖动改位置，点一下可以临时收起/展开。"))
        root.addView(styleCard)

        // ---- 导出字幕的样式（SRT/ASS 共用，ASS 才带样式）
        root.addView(header("字幕样式（导出用）"))
        val subStyleCard = card()
        subStyleCard.addView(note("这些设置只影响导出的字幕文件：ASS 会把字体/颜色/描边写进去，播放器按它渲染。"))
        fontField = field("字体名，例如 Microsoft YaHei", Prefs.subFont) { Prefs.subFont = it }
        subStyleCard.addView(fontField)

        val sizeLabel = label("字号：${Prefs.subFontSize}")
        subStyleCard.addView(sizeLabel)
        subStyleCard.addView(
            slider(24, 96, Prefs.subFontSize) { v ->
                Prefs.subFontSize = v
                sizeLabel.text = "字号：$v"
                updatePreview()
            }
        )

        subStyleCard.addView(label("文字颜色"))
        subStyleCard.addView(
            colorRow(Prefs.subColor) { c ->
                Prefs.subColor = c
                updatePreview()
            }
        )

        val outlineLabel = label("描边宽度：${Prefs.subOutline}")
        subStyleCard.addView(outlineLabel)
        subStyleCard.addView(
            slider(0, 5, Prefs.subOutline) { v ->
                Prefs.subOutline = v
                outlineLabel.text = "描边宽度：$v"
                updatePreview()
            }
        )

        subStyleCard.addView(label("描边颜色"))
        subStyleCard.addView(colorRow(Prefs.subOutlineColor) { c -> Prefs.subOutlineColor = c })

        val marginLabel = label("距底部：${Prefs.subMarginV}%")
        subStyleCard.addView(marginLabel)
        subStyleCard.addView(
            slider(5, 60, Prefs.subMarginV) { v ->
                Prefs.subMarginV = v
                marginLabel.text = "距底部：$v%"
            }
        )

        val preview = TextView(this).apply {
            text = "字幕预览 あいうえお 你好"
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(2))
        }
        stylePreview = preview
        subStyleCard.addView(preview)
        updatePreview()
        root.addView(subStyleCard)

        // ---- 视频批量出字幕
        root.addView(header("视频生成字幕（离线批处理）"))
        val batchCard = card()
        batchCard.addView(note("选一个本地视频，后台把整部跑成字幕文件。流程是「整段解码 → 切分语音 → 识别翻译」，进度条会先快速走完解码，再按句数推进并给出剩余时间。锁屏也会继续。"))

        selectedVideoView = TextView(this).apply {
            text = "未选择视频"
            setTextColor(c(0xFF9AA7B4))
            textSize = 12f
            setPadding(0, dp(8), 0, dp(4))
        }
        batchCard.addView(selectedVideoView)
        batchCard.addView(button("选择视频文件", false) { videoLauncher.launch(arrayOf("video/*")) })
        batchCard.addView(switchRow("双语（中文 + 日文）", Prefs.srtBilingual) { Prefs.srtBilingual = it })
        batchCard.addView(switchRow("导出 SRT（通用格式）", Prefs.exportSrt) { Prefs.exportSrt = it })
        batchCard.addView(switchRow("导出 ASS（带字体/颜色/描边）", Prefs.exportAss) { Prefs.exportAss = it })

        outTargetView = TextView(this).apply {
            text = ""
            setTextColor(c(0xFF9AA7B4))
            textSize = 12f
            setPadding(0, dp(10), 0, dp(2))
        }
        batchCard.addView(outTargetView)
        val outRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(2))
        }
        outRow.addView(
            button("选输出文件夹", false) { folderLauncher.launch(null) },
            LinearLayout.LayoutParams(0, dp(38), 1f).apply { rightMargin = dp(8) }
        )
        outRow.addView(
            button("恢复默认", false) {
                Prefs.outTreeUri = ""
                Prefs.outTreeName = ""
                updateOutTargetView()
            },
            LinearLayout.LayoutParams(0, dp(38), 1f)
        )
        batchCard.addView(outRow)
        updateOutTargetView()

        batchCard.addView(
            button("硬字幕 ffmpeg 命令", false) { showFfmpegDialog() }
        )

        val batchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(2))
        }
        batchStart = button("开始生成", true) { startBatch() }
        val batchCancel = button("取消", false) { cancelBatch() }
        batchRow.addView(batchStart, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(10) })
        batchRow.addView(batchCancel, LinearLayout.LayoutParams(0, dp(44), 1f))
        batchCard.addView(batchRow)

        batchBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
        }
        batchCard.addView(
            batchBar,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(18)).apply { topMargin = dp(10) }
        )

        batchPhase = TextView(this).apply {
            text = "待机"
            setTextColor(c(0xFF7FD1A0))
            textSize = 12f
            setPadding(0, dp(6), 0, dp(2))
        }
        batchDetail = TextView(this).apply {
            text = ""
            setTextColor(c(0xFF9AA7B4))
            textSize = 12f
        }
        batchResult = TextView(this).apply {
            text = ""
            setTextColor(c(0xFFFFD479))
            textSize = 12f
            setPadding(0, dp(6), 0, 0)
        }
        batchCard.addView(batchPhase)
        batchCard.addView(batchDetail)
        batchCard.addView(batchResult)
        root.addView(batchCard)

        // ---- 日志
        root.addView(header("日志"))
        logScroll = ScrollView(this).apply {
            setBackgroundColor(c(0xFF141A21))
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        logView = TextView(this).apply {
            setTextColor(c(0xFF9AA7B4))
            textSize = 11f
            typeface = Typeface.MONOSPACE
            text = ""
        }
        logScroll.addView(logView)
        root.addView(logScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(160)))

        return scroll
    }

    private fun bindState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    Ui.status.collect { statusView.text = it }
                }
                launch {
                    Ui.zh.collect { zhView.text = it.ifBlank { "等待字幕…" } }
                }
                launch {
                    Ui.jp.collect { jpView.text = it }
                }
                launch {
                    Ui.log.collect {
                        logView.text = it
                        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
                    }
                }
                launch {
                    Ui.running.collect { running ->
                        startBtn.text = if (running) "运行中…" else "开始字幕"
                        startBtn.alpha = if (running) 0.6f else 1f
                    }
                }
                launch {
                    Batch.phase.collect { batchPhase.text = it }
                }
                launch {
                    Batch.detail.collect { batchDetail.text = it }
                }
                launch {
                    Batch.result.collect { batchResult.text = it }
                }
                launch {
                    Batch.progress.collect { p ->
                        batchBar.progress = (p.coerceIn(0f, 1f) * 1000).toInt()
                    }
                }
                launch {
                    Batch.running.collect { r ->
                        batchStart.text = if (r) "生成中…" else "开始生成"
                        batchStart.alpha = if (r) 0.6f else 1f
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- 流程

    private fun onStartClicked() {
        if (Ui.running.value) {
            toast("正在跑了，先点停止")
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            pendingStart = true
            requestOverlayPermission()
            return
        }
        if (!hasAudioPermission()) {
            pendingStart = true
            permLauncher.launch(
                arrayOf(
                    Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.POST_NOTIFICATIONS
                )
            )
            return
        }
        continueStart()
    }

    private fun continueStart() {
        if (!Settings.canDrawOverlays(this)) {
            pendingStart = true
            requestOverlayPermission()
            return
        }
        if (Prefs.useMic) {
            if (!hasAudioPermission()) {
                pendingStart = true
                permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                return
            }
            startCaptureService()
            return
        }
        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            projectionLauncher.launch(mpm.createScreenCaptureIntent())
        } catch (t: Throwable) {
            toast("发起录屏授权失败：${t.message}")
        }
    }

    private fun startCaptureService() {
        try {
            ContextCompat.startForegroundService(
                this,
                Intent(this, CaptureService::class.java)
            )
        } catch (t: Throwable) {
            toast("启动服务失败：${t.message}")
        }
    }

    private fun stopAll() {
        try {
            startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
        } catch (_: Throwable) {
        }
        try {
            stopService(Intent(this, CaptureService::class.java))
        } catch (_: Throwable) {
        }
        Ui.setStatus("已停止")
    }

    private fun requestOverlayPermission() {
        toast("请打开「显示在其他应用上层」权限")
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (t: Throwable) {
            toast("打不开悬浮窗设置：${t.message}")
        }
    }

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    // ---------------------------------------------------------------- 配置档案

    private fun saveProfileDialog() {
        val input = EditText(this).apply {
            hint = "档案名"
            setText(guessProfileName())
            setSingleLine(true)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        AlertDialog.Builder(this)
            .setTitle("保存当前配置为档案")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val name = input.text.toString().trim().ifBlank { "档案" }
                Profiles.upsert(Profiles.current(name))
                toast("已保存档案：$name")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun loadProfileDialog() {
        val items = Profiles.list()
        if (items.isEmpty()) {
            toast("还没存过档案，先点「存为档案」")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("载入哪套配置")
            .setItems(items.map { it.name }.toTypedArray()) { _, which ->
                val p = items[which]
                Profiles.apply(p)
                refreshFields()
                toast("已切换到 ${p.name}")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun deleteProfileDialog() {
        val items = Profiles.list()
        if (items.isEmpty()) {
            toast("没有可删除的档案")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("删除哪个档案")
            .setItems(items.map { it.name }.toTypedArray()) { _, which ->
                Profiles.remove(items[which].name)
                toast("已删除 ${items[which].name}")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun refreshFields() {
        setField(asrUrlField, Prefs.asrUrl)
        setField(asrKeyField, Prefs.asrKey)
        setField(asrModelField, Prefs.asrModel)
        setField(mtUrlField, Prefs.mtUrl)
        setField(mtKeyField, Prefs.mtKey)
        setField(mtModelField, Prefs.mtModel)
    }

    private fun guessProfileName(): String {
        fun host(url: String): String = try {
            java.net.URI(url.trim()).host?.removePrefix("api.")?.substringBefore('.') ?: ""
        } catch (_: Exception) {
            ""
        }

        val a = host(Prefs.asrUrl)
        val m = host(Prefs.mtUrl)
        return when {
            a.isNotEmpty() && m.isNotEmpty() -> "$a + $m"
            a.isNotEmpty() -> a
            else -> "新档案"
        }
    }

    // ---------------------------------------------------------------- 批量字幕

    private fun queryDisplayName(uri: Uri): String {
        var name = uri.lastPathSegment ?: "video"
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) {
                            val v = c.getString(idx)
                            if (!v.isNullOrBlank()) name = v
                        }
                    }
                }
        } catch (_: Throwable) {
        }
        return name
    }

    private fun startBatch() {
        val uri = selectedUri
        if (uri == null) {
            toast("先点「选择视频文件」")
            return
        }
        if (Batch.running.value) {
            toast("已经在生成了")
            return
        }
        Batch.result.value = ""
        try {
            BatchSubtitleService.start(this, uri, selectedName, Prefs.srtBilingual)
            toast("已开始，锁屏也会继续跑")
        } catch (t: Throwable) {
            toast("启动失败：${t.message}")
        }
    }

    private fun cancelBatch() {
        if (!Batch.running.value) {
            Batch.phase.value = "待机"
            toast("当前没有在跑的任务")
            return
        }
        BatchSubtitleService.cancel(this)
    }

    private fun updateOutTargetView() {
        val label = OutTarget.label()
        outTargetView.text =
            if (Prefs.outTreeUri.isBlank()) "输出位置：$label（默认）" else "输出位置：$label"
    }

    // ---------------------------------------------------------------- 字幕样式

    private fun dot(color: Int, selected: Boolean) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        setStroke(dp(if (selected) 3 else 2), if (selected) c(0xFF4C8DFF) else c(0xFF39434F))
    }

    private fun colorRow(current: Int, onPick: (Int) -> Unit): LinearLayout {
        val colors = intArrayOf(
            c(0xFFFFFFFF), c(0xFFFFFF00), c(0xFF00FFFF),
            c(0xFF7CFC00), c(0xFFFF9AD5), c(0xFFFFA500), c(0xFF000000)
        )
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(8))
        }
        val views = ArrayList<View>()
        val cols = ArrayList<Int>()

        fun repaint(sel: Int) {
            views.forEachIndexed { i, v -> v.background = dot(cols[i], cols[i] == sel) }
        }

        colors.forEach { col ->
            val v = View(this).apply {
                setOnClickListener {
                    onPick(col)
                    repaint(col)
                }
            }
            views.add(v)
            cols.add(col)
            row.addView(
                v,
                LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                    rightMargin = dp(10)
                    topMargin = dp(4)
                }
            )
        }
        repaint(current)
        return row
    }

    private fun updatePreview() {
        val p = stylePreview ?: return
        p.setTextColor(Prefs.subColor)
        p.textSize = (Prefs.subFontSize / 2.8f).coerceIn(12f, 34f)
    }

    private fun showFfmpegDialog() {
        val cmd = "ffmpeg -i \"视频.mp4\" -vf \"ass=字幕.ass\" -c:v libx264 " +
            "-crf 20 -preset medium -c:a copy \"视频-硬字幕.mp4\""
        AlertDialog.Builder(this)
            .setTitle("在电脑上烧硬字幕")
            .setMessage(
                "1. 视频和同名的 .ass 放同一个文件夹\n" +
                    "2. 改命令里的文件名，终端跑一遍\n" +
                    "3. -crf 20 是画质，数字越小越清晰、文件越大\n\n" +
                    cmd
            )
            .setPositiveButton("复制命令") { _, _ -> copyToClipboard(cmd) }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun copyToClipboard(text: String) {
        try {
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            cm.setPrimaryClip(android.content.ClipData.newPlainText("ffmpeg", text))
            toast("命令已复制")
        } catch (t: Throwable) {
            toast("复制失败：${t.message}")
        }
    }

    // ---------------------------------------------------------------- 小组件

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun c(v: Long): Int = v.toInt()

    private fun fmt(f: Float): String = String.format("%.1f", f)

    private fun title(t: String) = TextView(this).apply {
        text = t
        setTextColor(c(0xFFF2F6FA))
        textSize = 22f
        setTypeface(typeface, Typeface.BOLD)
    }

    private fun header(t: String) = TextView(this).apply {
        text = t
        setTextColor(c(0xFF4C8DFF))
        textSize = 12f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(18), 0, dp(6))
    }

    private fun label(t: String) = TextView(this).apply {
        text = t
        setTextColor(c(0xFF9AA7B4))
        textSize = 12f
        setPadding(0, dp(6), 0, dp(2))
    }

    private fun note(t: String) = TextView(this).apply {
        text = t
        setTextColor(c(0xFF6E7A88))
        textSize = 11.5f
        setLineSpacing(dp(2).toFloat(), 1f)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(c(0xFF1D252E))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
            .apply { topMargin = dp(12) }
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(14))
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(c(0xFF151C24))
            setStroke(dp(1), c(0xFF222C36))
        }
    }

    private fun button(t: String, primary: Boolean, onClick: () -> Unit) = Button(this).apply {
        text = t
        isAllCaps = false
        setTextColor(if (primary) c(0xFF06121F) else c(0xFFD5DEE7))
        textSize = 15f
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(if (primary) c(0xFF4C8DFF) else c(0xFF232C36))
        }
        setOnClickListener { onClick() }
    }

    private fun field(hint: String, initial: String, onChanged: (String) -> Unit): EditText =
        EditText(this).apply {
            this.hint = hint
            setText(initial)
            setTextColor(c(0xFFE6EDF3))
            setHintTextColor(c(0xFF55606C))
            textSize = 13f
            setSingleLine(true)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(c(0xFF0F151B))
                setStroke(dp(1), c(0xFF28323C))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, cc: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, cc: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    onChanged(s?.toString().orEmpty())
                }
            })
        }

    private fun setField(f: EditText, value: String) {
        if (f.text.toString() == value) return
        f.setText(value)
        f.setSelection(value.length)
    }

    private fun multiField(hint: String, initial: String, onChanged: (String) -> Unit): EditText =
        EditText(this).apply {
            this.hint = hint
            setText(initial)
            setTextColor(c(0xFFE6EDF3))
            setHintTextColor(c(0xFF55606C))
            textSize = 12f
            gravity = Gravity.TOP or Gravity.START
            minLines = 4
            maxLines = 10
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(c(0xFF0F151B))
                setStroke(dp(1), c(0xFF28323C))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, cc: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, cc: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    onChanged(s?.toString().orEmpty())
                }
            })
        }

    private fun apiButtonRow(onTest: () -> Unit, onPickModel: () -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        row.addView(
            button("测试连接", false) { onTest() },
            LinearLayout.LayoutParams(0, dp(38), 1f).apply { rightMargin = dp(8) }
        )
        row.addView(
            button("选择模型", false) { onPickModel() },
            LinearLayout.LayoutParams(0, dp(38), 1f)
        )
        return row
    }

    private fun testAsr() {
        toast("正在测识别接口…")
        lifecycleScope.launch {
            try {
                val ms = ApiTools.testAsr(Prefs.asrUrl, Prefs.asrKey, Prefs.asrModel, Prefs.asrSendLang)
                alert("识别接口可用", "往返 ${ms}ms\n模型：${Prefs.asrModel}")
            } catch (e: Exception) {
                alert("识别接口失败", e.message ?: "未知错误")
            }
        }
    }

    private fun testChat() {
        toast("正在测翻译接口…")
        lifecycleScope.launch {
            try {
                val ms = ApiTools.testChat(Prefs.mtUrl, Prefs.mtKey, Prefs.mtModel)
                alert("翻译接口可用", "往返 ${ms}ms\n模型：${Prefs.mtModel}")
            } catch (e: Exception) {
                alert("翻译接口失败", e.message ?: "未知错误")
            }
        }
    }

    private fun pickModel(asr: Boolean) {
        val endpoint = if (asr) Prefs.asrUrl else Prefs.mtUrl
        val key = if (asr) Prefs.asrKey else Prefs.mtKey
        toast("正在拉取模型列表…")
        lifecycleScope.launch {
            try {
                val all = ApiTools.fetchModels(endpoint, key)
                val list = if (asr) {
                    all.filter { ApiTools.looksLikeAsrModel(it) }.ifEmpty { all }
                } else {
                    all
                }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(if (asr) "识别模型（${list.size}）" else "翻译模型（${list.size}）")
                    .setItems(list.toTypedArray()) { _, which ->
                        if (asr) setField(asrModelField, list[which]) else setField(mtModelField, list[which])
                        toast("已选：${list[which]}")
                    }
                    .setNegativeButton("取消", null)
                    .show()
            } catch (e: Exception) {
                alert("拉取模型列表失败", e.message ?: "未知错误")
            }
        }
    }

    private fun alert(title: String, message: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun switchRow(title: String, initial: Boolean, onChecked: (Boolean) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val tv = TextView(this).apply {
            text = title
            setTextColor(c(0xFFD5DEE7))
            textSize = 13f
        }
        val sw = Switch(this).apply {
            isChecked = initial
            setOnCheckedChangeListener { _, v -> onChecked(v) }
        }
        row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(sw)
        return row
    }

    private fun slider(from: Int, to: Int, progress: Int, onChange: (Int) -> Unit): SeekBar =
        SeekBar(this).apply {
            max = (to - from).coerceAtLeast(1)
            this.progress = (progress - from).coerceIn(0, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, user: Boolean) {
                    if (user) onChange(p + from)
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }

    private fun radioGroup(options: List<Pair<String, String>>, current: String, onPick: (String) -> Unit): RadioGroup {
        val group = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        options.forEachIndexed { index, opt ->
            val value = opt.first
            val title = opt.second
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = title
                setTextColor(c(0xFFD5DEE7))
                textSize = 13f
                isChecked = value == current
                setPadding(0, dp(6), 0, dp(6))
            }
            group.addView(rb)
            if (value == current) group.check(rb.id)
        }
        group.setOnCheckedChangeListener { g, id ->
            val idx = (0 until g.childCount).firstOrNull { g.getChildAt(it).id == id }
                ?: return@setOnCheckedChangeListener
            onPick(options[idx].first)
        }
        return group
    }

    private fun presets(items: List<Preset>): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        items.forEach { item ->
            val b = Button(this).apply {
                text = item.name
                isAllCaps = false
                textSize = 11f
                setTextColor(c(0xFF9AA7B4))
                minHeight = 0
                minimumHeight = 0
                setPadding(dp(10), dp(2), dp(10), dp(2))
                background = GradientDrawable().apply {
                    cornerRadius = dp(20).toFloat()
                    setColor(c(0xFF1B232C))
                }
                setOnClickListener { item.action() }
            }
            row.addView(
                b,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30))
                    .apply { rightMargin = dp(8) }
            )
        }
        return row
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    /** 预设按钮：name 显示文字，action 是点击回调。 */
    private class Preset(val name: String, val action: () -> Unit)
}
