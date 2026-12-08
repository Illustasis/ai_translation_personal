#!/usr/bin/env bash
# 把 whisper.cpp 源码拉进 app/src/main/cpp/，然后用 -PlocalWhisper=true 构建。
# 只在你想完全离线跑识别时才需要。
set -euo pipefail

cd "$(dirname "$0")/.."
DEST="app/src/main/cpp/whisper.cpp"

if [ -d "$DEST" ]; then
  echo "已经存在：$DEST"
else
  git clone --depth 1 https://github.com/ggerganov/whisper.cpp "$DEST"
  # 去掉上游自带的 .git，避免打成子模块的麻烦
  rm -rf "$DEST/.git"
fi

cat <<'EOF'

whisper.cpp 已就位。接下来：

1) 构建（需要 NDK 26）：
     gradle :app:assembleDebug -PlocalWhisper=true

2) 模型放进手机（示例用 base，日语够用；要更准换 small）：
     curl -L -o ggml-base.bin \
       https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin
     adb push ggml-base.bin /sdcard/Download/
     然后在 App 里：识别引擎选「本机 whisper.cpp」，
     把模型文件复制到 /data/data/io.github.jpzh/files/ggml-model.bin
     （root / Shizuku 环境：
      su -c 'cp /sdcard/Download/ggml-base.bin /data/data/io.github.jpzh/files/ggml-model.bin'）

   模型越大越准越慢：base ~142MB 实时率约 0.6~1.0x，small ~466MB 会更慢。
EOF
