#!/usr/bin/env bash
# CardForge で floorgit を使うための準備（Linux のクラウド環境向け。何度実行してもよい）
#   bash tools/floorgit/setup.sh
# 必要なネットワーク: dl.google.com（Android SDK）、downloads.gradle.org（Gradle 本体）、Maven Central、PyPI
set -euo pipefail
cd "$(dirname "$0")/../.."
SDK="${ANDROID_HOME:-/opt/android-sdk}"

if [ ! -f "$SDK/platforms/android-34/android.jar" ]; then
  echo "== Android SDK を $SDK に入れます"
  mkdir -p "$SDK/cmdline-tools"
  tmp="$(mktemp -d)"
  curl -sSfLo "$tmp/clt.zip" https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
  unzip -q -o "$tmp/clt.zip" -d "$tmp"
  rm -rf "$SDK/cmdline-tools/latest"
  mv "$tmp/cmdline-tools" "$SDK/cmdline-tools/latest"
  # pipefail の下では、sdkmanager が終わった時点で yes が SIGPIPE で落ちて 141 になるので、yes の失敗は見ない
  { yes || true; } | "$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" "platforms;android-34" "build-tools;34.0.0" >/dev/null
fi
export ANDROID_HOME="$SDK"

echo "== floorgit を入れます"
python3 -m pip install -q --upgrade tools/floorgit/floorgit-0.3.1-py3-none-any.whl 2>/dev/null \
  || python3 -m pip install -q --break-system-packages --upgrade tools/floorgit/floorgit-0.3.1-py3-none-any.whl
floorgit --version

# 依存の初回取得は Maven Central が 429 を返すことがあるので、間を置いて数回試す
echo "== Gradle の依存を取得してテストを1回走らせます"
for i in 1 2 3 4 5 6; do
  if ./gradlew :app:testDebugUnitTest --no-daemon -q --max-workers=1; then break; fi
  [ "$i" = 6 ] && { echo "Gradle が通りませんでした"; exit 1; }
  sleep 20
done

grep -qx '.floorgit/' .git/info/exclude 2>/dev/null || echo '.floorgit/' >> .git/info/exclude
floorgit doctor
