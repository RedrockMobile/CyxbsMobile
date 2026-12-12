#!/bin/sh
# GitHub 模拟器和 Cloud 真机使用相同的锁文件。调用方通过 IS_SIMULATOR 选择依赖架构。
set -eu
cd "$(dirname "$0")/.."
version=$(awk '/^COCOAPODS:/ { print $2 }' Podfile.lock)
# --deployment 也会检查生成锁文件的 CocoaPods 版本，不能直接沿用镜像中的旧版本。
if [ "$(pod --version 2>/dev/null || true)" != "$version" ]; then
  export PATH="$(brew --prefix ruby)/bin:$PATH"
  export GEM_HOME="$(mktemp -d)"
  export PATH="$GEM_HOME/bin:$PATH"
  gem install cocoapods --version "$version" --no-document
fi

# Specs 源偶尔返回 502，保留原来的三次下载机会。
for attempt in 1 2 3; do
  if pod install --deployment; then
    exit 0
  fi
  if [ "$attempt" -lt 3 ]; then
    sleep 10
  fi
done
exit 1
