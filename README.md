# 日语实时字幕（JpZhSub）

**构建状态：GitHub Actions 已编译通过**，产物 debug APK 约 73 MB（体积大头是 ML Kit 的离线翻译库）。
只想跑云端翻译的话，把 `app/build.gradle.kts` 里的 `com.google.mlkit:translate` 依赖、`mt/MlKitTranslator.kt`
和界面上的那个选项删掉，APK 能瘦到 10 MB 以内。

把手机**正在播放的日语声音**实时识别成日文、翻译成中文，以悬浮字幕条叠在 App 上层。
典型用途：看日剧 / 日综 / 生放送 / 直播 / 游戏实况，没有字幕的时候顶上。

```
播放中的 App
   │  AudioPlaybackCapture（Android 10+ 系统内录，不录画面）
   ▼
AudioRecord 48k/44.1k → 本地重采样 16k 单声道
   ▼
VAD 断句（能量端点检测，450ms 静音收尾 / 最长 7s 强切）
   ▼
语音识别：云端 OpenAI 兼容 /audio/transcriptions（默认 SenseVoice）或本机 whisper.cpp
   ▼
翻译：云端大模型 chat/completions（默认）或本机 ML Kit
   ▼
悬浮窗：中文大字 + 日文小字，可拖动、点一下收起，点击穿透不挡操作
```

整条链路都是流式的：一段话说完 → 断句 → 识别 → 翻译 → 上屏。按这个结构，端到端**设计目标 1.5～2.5 秒**（句子短、网络好时更快；具体多少取决于你用的 ASR/翻译接口延迟）。

---

## 一、构建

这个工程**没有 `gradlew` 二进制**（我这边是 arm64 手机环境，编不了 APK），所以用下面任意一种方式出包。

### 方式 A：Android Studio（最省事）

1. Android Studio 打开本目录（`File → Open`，选 `settings.gradle.kts` 所在目录）
2. 等 Gradle Sync 完成（第一次会下依赖，约 300 MB）
3. 手机开「USB 调试」连电脑，点 Run ▶

默认配置：`compileSdk 34 / minSdk 29 / targetSdk 34`，需要 **JDK 17**（Android Studio 自带）。

### 方式 B：GitHub Actions（不用装 Android 环境，手机也能走完）

**B1. 建一个 Token（一次性）**

打开 <https://github.com/settings/tokens> → `Generate new token (classic)` → 勾 **`repo`** 和 **`workflow`** → 生成后复制 `ghp_...`（只显示一次）。

> `workflow` 这个 scope 不能漏：没有它，GitHub 会拒绝推送 `.github/workflows/` 里的文件。

**B2. 把工程推上去**

有本机 bash + git 的话，一条命令搞定（脚本会自动建仓库、提交、推送）：

```bash
cd 音乐修改
GITHUB_TOKEN=ghp_你的token bash scripts/push_to_github.sh JpZhSub
```

或者用电脑手动推：

```bash
git init -b main
git add .
git commit -m "init"
git remote add origin https://github.com/<你的用户名>/<仓库名>.git
git push -u origin main
```

**B3. 取 APK**

推完去 `https://github.com/<用户名>/<仓库名>/actions`，会看到自动跑起来的 **Build APK**。
等 3～5 分钟，进最新那次运行 → 页面底部 **Artifacts** → `jpzh-debug-apk` → 下载、解压，里面的 `app-debug.apk` 直接装手机。

工作流文件：`.github/workflows/android.yml`（Gradle 8.7 + JDK 17 + Android SDK 34，公开仓库 Actions 不花钱）。

### 方式 C：本地 Gradle

```bash
# 需要 JDK 17 + Android SDK（ANDROID_HOME 指向 SDK 目录）
export ANDROID_HOME=/path/to/Android/Sdk
gradle :app:assembleDebug          # Gradle 8.7
# 产物：app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 可选：完全离线识别（本机 whisper.cpp）

不想把音频发到云端就用这个，代价是要自己编 native 库 + 手机算力。

```bash
bash scripts/get_whisper.sh                       # 拉 whisper.cpp 源码
gradle :app:assembleDebug -PlocalWhisper=true     # 需要 NDK 26.1
```

然后把模型放到 App 私有目录（文件名固定）：

```bash
# base 模型约 142 MB，日语够用
curl -L -o ggml-base.bin https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin
adb push ggml-base.bin /sdcard/Download/
# root / Shizuku：
su -c 'cp /sdcard/Download/ggml-base.bin /data/data/io.github.jpzh/files/ggml-model.bin'
```

在 App 里把「语音识别」选成「本机 whisper.cpp」。没编 native 库时选它只会报错，不影响云端模式。

---

## 二、首次使用

1. 打开 App，填**两个** Key：识别用一家（默认硅基流动），翻译用 DeepSeek —— 两家是分开的，因为 DeepSeek 没有语音识别接口
2. 点 **开始字幕**，依次给三个权限：
   - **显示在其他应用上层**（悬浮窗，跳到系统设置开）
   - **录音权限**（内录也必须给，系统的硬性要求）
   - **录制或投射屏幕**弹窗 → 点「立即开始」。只用来取内录音频，**不录画面**
3. 切到你要看的 App 播放，字幕条会出现在屏幕下方

- 屏幕右侧那个「字」小圆钮：**上下拖**调高度，**点一下**收起/展开字幕
- 字幕本身是点击穿透的，不会挡住下面的操作
- 通知栏有「停止」按钮

> 「录制或投射屏幕」每次点开始都要重新授权，这是 Android 14 之后的系统规定，绕不过去。

---

## 三、API 配置

App 里已经做了预设按钮，点一下自动填地址和模型名，你只要填 Key。

### 语音识别（默认：硅基流动 SenseVoice）

| 项 | 值 |
|---|---|
| 接口地址 | `https://api.siliconflow.cn/v1/audio/transcriptions` |
| 模型名 | `FunAudioLLM/SenseVoiceSmall` |

SenseVoice 多语种、便宜、延迟低，日语识别质量对字幕够用。OpenAI 的
`https://api.openai.com/v1/audio/transcriptions` + `gpt-4o-mini-transcribe` 更准但更贵，
自建的 faster-whisper 服务只要是 OpenAI 兼容格式也能直接填。

> **DeepSeek 没有语音识别接口**，所以这一栏不能填 DeepSeek。识别和翻译是两家服务、两个 Key。
> 想一个 Key 都不用，就走下面的本机 whisper.cpp。

### 翻译（默认：DeepSeek）

| 项 | 值 |
|---|---|
| 接口地址 | `https://api.deepseek.com/chat/completions` |
| 模型名 | `deepseek-chat` |

Key 在 <https://platform.deepseek.com/api_keys> 建，`sk-...` 开头。

**别用 `deepseek-reasoner`**：它要先输出一大段思维链，一句话的译文会卡好几秒，字幕场景完全不能接受。

请求参数写死在 `mt/LlmTranslator.kt`：`temperature=0`、`max_tokens=220`、非流式。想换回硅基流动或 OpenAI，界面上点一下预设按钮就切，不用重新编译。

翻译会用最近 3 句日文当上下文，让代词和人名前后一致；prompt 在
`app/src/main/java/io/github/jpzh/mt/LlmTranslator.kt` 里，想改成更「字幕腔」或更「直译」直接改那段。

### 本机 ML Kit（离线免费）

翻译引擎选「本机 ML Kit」，首次会下载约 30 MB 日→中语言包。**国内网络基本下不下来**，下不动就还是用云端。

---

## 四、调参

| 现象 | 调法 |
|---|---|
| 字幕出得太慢 | 「断句灵敏度」调低一点（0.6 左右），静音更容易判定，收尾更快 |
| 一句话被切两半 | 灵敏度调高（1.3+），或把 `VadSegmenter.kt` 里 `silenceHang` 从 450ms 加到 700ms |
| 一直没字幕 | 先看日志区有没有报错；确认播放的 App 不是 Netflix/Amazon 这类禁止内录的 |
| 字幕里有幻觉句（「ご視聴ありがとうございました」） | 已经在 `HttpAsrEngine.clean()` 里过滤了一批，可以自己加；灵敏度调高地减少碎片段 |
| 翻译太啰嗦 | 改 `LlmTranslator.SYSTEM_PROMPT`，加一句「不超过 18 个字」 |

---

## 五、视频批量出字幕（备案模式）

实时字幕顾不上或者想留一份能拖进播放器的字幕文件，就用这个。

App 里滚到「视频生成字幕（离线批处理）」：

1. **选择视频文件**（系统文件选择器，支持 mp4/mkv 之类常见容器）
2. 想中日对照就打开「双语」
3. 导出格式按需勾：**SRT**（通用）/ **ASS**（带样式）
4. **开始生成**，可以切走、锁屏，前台服务会继续跑

**输出位置**：默认 `Download/JpZhSub/<视频名>.jpzh.srt|.ass`。想直接放到视频旁边，点「选输出文件夹」，选视频所在的那个文件夹（一次性授权，之后会记住）。选完之后所有字幕都写在那里。

**字幕样式**（「字幕样式（导出用）」那一栏）：字体名、字号、文字颜色、描边宽度和颜色、距底部距离。这些参数会写进 `.ass`，VLC / MX Player / PotPlayer / mpv 都会按它渲染——不重编码视频，画质无损，秒出。

进度分三段，不会再出现"前几分钟飞快、之后卡死"：

| 阶段 | 进度 | 说明 |
|---|---|---|
| A 整段解码 | 0～25% | 音轨解码成 16k 单声道 PCM 写进缓存文件，纯本地运算，很快 |
| B 切分语音 | 25～35% | 顺序扫一遍 PCM 做 VAD，只记录每句的采样区间，不占内存 |
| C 识别 + 翻译 | 35～100% | 按区间回读 PCM，识别 2 路并发；翻译严格按句子顺序，保住上下文 |

最后那段下面会显示「识别 137/412 · 剩约 6 分 20 秒」。

> 旧版本是"边解码边识别"：解码比识别快得多，队列（24 段）一满就只能干等，所以看起来像三分钟后突然变慢。现在解码先独立跑完，两件事不再互相拖。

### 想真的把字幕烧进画面？

那必须整片重编码，手机上跑一部 24 分钟番剧要一两个小时，所以 App 里没做。正确姿势是在电脑上一条命令搞定，App 里「硬字幕 ffmpeg 命令」按钮会给你现成的、带样式的命令，复制粘贴即可：

```bash
ffmpeg -i "视频.mp4" -vf "ass=视频.ass" -c:v libx264 -crf 20 -preset medium -c:a copy "视频-硬字幕.mp4"
```

`-crf` 越小画质越好文件越大，18～23 是常用区间。ASS 里的字体如果电脑没装，ffmpeg 会自动找替代字体——想完全一致就把字体名改成电脑上有的，或者在命令里加 `fontsdir=`。

**耗时和费用**：一份 24 分钟番剧大概断出 300～500 句，每句一次识别 + 一次翻译。按 2 秒一句算，十五到二十分钟跑完；接口按量计费，跑一部番的成本和实时看一遍差不多。

**解码依赖系统 MediaCodec**：AAC（mp4/mkv 里最常见）稳，MP3、Opus、Vorbis 一般也行；DTS、部分 AC3、以及带版权保护的文件系统解不了，会直接报"音频解码未完成"。遇到这种先用别的工具转成 AAC 的 mp4 再喂进来。

---

## 六、已知限制（说实话的部分）

- **禁止内录的 App 抓不到声音**：Netflix、Amazon Prime 等设置了 `ALLOW_CAPTURE_BY_NONE`，系统会返回静音。这时把「用麦克风」打开，靠外放漏音硬录，质量会差一截。
- **延迟 1.5～2.5 秒**，不是逐字字幕。要做到 300ms 级得用流式识别模型（sherpa-onnx 那类），这个工程的 VAD 断句式结构做不到。
- **通话、部分游戏的音频**抓不到（系统限制 `USAGE_VOICE_COMMUNICATION` 不可内录）。
- **音频会上云**（云端模式）。介意的话自己配本机 whisper + ML Kit，全离线。
- 屏幕内容不会被录，但系统授权弹窗写的是「录制或投射屏幕」，这是 Android API 决定的文案。
- 只做了日语→中文，源语言写死在 ASR 的 `language=ja` 和 ML Kit 的 `JAPANESE`，换语言要改两处。

---

## 七、代码结构

```
app/src/main/java/io/github/jpzh/
├── App.kt                    Application，初始化 Prefs
├── MainActivity.kt           界面：权限、参数、启停、日志预览
├── CaptureService.kt         前台服务：串起整条流水线
├── Ui.kt                     服务 ↔ 界面共享状态（StateFlow）
├── Prefs.kt                  配置存取
├── Http.kt                   OkHttp 单例
├── audio/
│   ├── AudioCapture.kt       内录/麦克风采集
│   ├── Downsampler.kt        48k/44.1k → 16k 单声道（低通 + 线性插值）
│   ├── VadSegmenter.kt       能量 VAD 断句
│   ├── ShortBuf.kt           环形/增长缓冲
│   └── Wav.kt                PCM → WAV
├── asr/
│   ├── AsrEngine.kt          识别接口
│   ├── HttpAsrEngine.kt      OpenAI 兼容 /audio/transcriptions
│   ├── LocalWhisperEngine.kt 本机 whisper.cpp（JNI）
│   └── AsrEngines.kt         工厂
├── mt/
│   ├── Translator.kt         翻译接口
│   ├── LlmTranslator.kt      云端 chat/completions
│   ├── MlKitTranslator.kt    本机 ML Kit
│   └── Translators.kt        工厂
└── overlay/
    └── SubtitleOverlay.kt    悬浮字幕窗（两个 window：字幕 + 拖动钮）
app/src/main/cpp/             whisper JNI（只有 -PlocalWhisper=true 才编）
```

想加新引擎：实现 `AsrEngine` 或 `Translator` 两个接口，在 `AsrEngines.create()` / `Translators.create()` 里加一个分支即可。
