#!/usr/bin/env bash
# 两个 APK 必须在同一个工作区使用同一份签名，才能跨包运行 instrumentation。
set -euo pipefail

./gradlew :cyxbs-applications:pro:assembleRelease -Pcyxbs.ciReleaseX86_64=true --no-configuration-cache
./gradlew -p .github/mock-test/android assembleDebug --no-configuration-cache

mkdir -p ui-test-artifacts
cp cyxbs-applications/pro/build/outputs/apk/release/pro-release.apk ui-test-artifacts/pro-release.apk
cp .github/mock-test/android/build/outputs/apk/debug/cyxbs-mock-android-debug.apk ui-test-artifacts/course-mock-test.apk
