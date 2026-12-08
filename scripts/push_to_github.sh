#!/usr/bin/env bash
# 一键把本工程推到 GitHub（REST API 建仓库 + git push），推完 Actions 会自动出 APK。
#
# 用法：
#   GITHUB_TOKEN=ghp_xxx bash scripts/push_to_github.sh [仓库名] [用户名]
#
# Token 在 https://github.com/settings/tokens 建（classic），要勾 repo 和 workflow。
# 少了 workflow 这个 scope 的话，推送 .github/workflows/ 会被 GitHub 拒绝。
set -euo pipefail
cd "$(dirname "$0")/.."

REPO="${1:-JpZhSub}"
ACCOUNT="${2:-}"
TOKEN="${3:-${GITHUB_TOKEN:-}}"
API="https://api.github.com"
BRANCH="main"

if [ -z "$TOKEN" ]; then
  cat <<'EOF'
用法：
  GITHUB_TOKEN=ghp_xxxx bash scripts/push_to_github.sh [仓库名] [用户名]

Token：https://github.com/settings/tokens → Generate new token (classic)
勾选 repo（私有仓库要）和 workflow（推 .github/workflows/ 必需）
EOF
  exit 1
fi

export GIT_TERMINAL_PROMPT=0

api() {
  curl -sS -H "Authorization: Bearer $TOKEN" \
       -H "Accept: application/vnd.github+json" \
       -H "X-GitHub-Api-Version: 2022-11-28" "$@"
}

if [ -z "$ACCOUNT" ]; then
  ACCOUNT=$(api "$API/user" | grep -o '"login":[[:space:]]*"[^"]*"' | head -1 | sed 's/.*"\([^"]*\)"$/\1/' || true)
fi
if [ -z "$ACCOUNT" ]; then
  echo "❌ 拿不到 GitHub 用户名，token 可能无效或没网"
  exit 1
fi
echo "→ 账号 $ACCOUNT，仓库 $REPO"

echo "→ 建仓库（已存在就复用）"
resp=$(api -X POST "$API/user/repos" \
  -d "{\"name\":\"$REPO\",\"private\":false,\"auto_init\":false,\"description\":\"日语实时中文字幕：手机内录音频 → 日文识别 → 中文翻译 → 悬浮字幕\"}")
case "$resp" in
  *'"full_name"'*) echo "   已创建" ;;
  *) echo "   跳过：$(echo "$resp" | head -c 160)" ;;
esac

echo "→ 本地提交"
if ! git rev-parse --git-dir > /dev/null 2>&1; then
  git init -q -b "$BRANCH"
fi
git config user.name "$ACCOUNT"
git config user.email "$ACCOUNT@users.noreply.github.com"
git add -A
git commit -q -m "日语实时字幕：DeepSeek 翻译版" || echo "   没有新改动，直接推"

git remote remove origin > /dev/null 2>&1 || true
git remote add origin "https://github.com/$ACCOUNT/$REPO.git"

echo "→ 推送"
URL="https://x-access-token:$TOKEN@github.com/$ACCOUNT/$REPO.git"
if ! git push -q "$URL" "HEAD:refs/heads/$BRANCH"; then
  echo
  echo "❌ 推送被拒。多半是仓库里已经有内容（比如建仓库时勾了 README）。"
  echo "   先确认里面没有要保留的东西，再用 -f 强推："
  echo "   git push -f \"https://x-access-token:<你的TOKEN>@github.com/$ACCOUNT/$REPO.git\" HEAD:refs/heads/$BRANCH"
  exit 1
fi

cat <<EOF

✅ 推送完成
   仓库：   https://github.com/$ACCOUNT/$REPO
   Actions：https://github.com/$ACCOUNT/$REPO/actions

接下来：等 3~5 分钟 → 点最新一次「Build APK」→ 页面底部 Artifacts
→ jpzh-debug-apk → 下载解压，里面的 apk 直接装手机。
EOF
