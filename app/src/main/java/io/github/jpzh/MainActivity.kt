package io.github.jpzh

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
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

    private var pendingStart = false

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
        mtCard.addView(note("默认 deepseek-chat。别用 deepseek-reasoner，它要先推理一大段，字幕会卡好几秒。"))
        root.addView(mtCard)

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
