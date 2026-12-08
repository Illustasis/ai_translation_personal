#!/usr/bin/env bash
# 本地一键构建（需要 JDK 17 + Android SDK + Gradle 8.7）
set -euo pipefail
cd "$(dirname "$0")"

if [ -z "${ANDROID_HOME:-}" ] && [ -z "${ANDROID_SDK_ROOT:-}" ]; then
  echo "❌ 先设置 ANDROID_HOME（Android SDK 目录）"
  exit 1
fi

if ! command -v gradle >/dev/null 2>&1; then
  echo "❌ 没找到 gradle。装一个 8.7+ 的，或用 Android Studio 打开本工程。"
  exit 1
fi

EXTRA=""
if [ "${WITH_WHISPER:-0}" = "1" ]; then
  EXTRA="-PlocalWhisper=true"
  echo "→ 带本机 whisper（需要 NDK 26.1）"
fi

gradle :app:assembleDebug $EXTRA --no-daemon

APK="app/build/outputs/apk/debug/app-debug.apk"
if [ -f "$APK" ]; then
  echo "✅ 产物：$APK"
  if command -v adb >/dev/null 2>&1; then
    read -r -p "现在 adb install 吗？[y/N] " ans
    case "$ans" in
      y|Y) adb install -r "$APK" ;;
    esac
  fi
else
  echo "❌ 没找到产物，看看上面的报错"
  exit 1
fi
