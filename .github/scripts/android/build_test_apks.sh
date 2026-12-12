#!/usr/bin/env bash
# 日常 PR 使用测试签名。发版 PR 直接下载正式 ARM64 包，不执行本脚本。
set -euo pipefail

./gradlew :cyxbs-applications:pro:assembleRelease --no-configuration-cache
./gradlew -p .github/mock-test/android assembleDebug --no-configuration-cache

mkdir -p ui-test-artifacts
cp cyxbs-applications/pro/build/outputs/apk/release/pro-release.apk ui-test-artifacts/pro-release.apk
cp .github/mock-test/android/build/outputs/apk/debug/cyxbs-mock-android-debug.apk ui-test-artifacts/course-mock-test.apk
