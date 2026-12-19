#!/bin/sh
set -eu

# Xcode Cloud discovers this directory beside the production workspace.
CI_SCRIPTS_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
IOS_APP_DIR=$(dirname "$CI_SCRIPTS_DIR")
REPOSITORY_DIR=$(CDPATH= cd -- "$IOS_APP_DIR/../../.." && pwd)
# 仅正式重打和拒审补发使用固定标签。构建前覆盖临时检出的版本，避免改动分支或 Cloud 共享配置。
case "${CI_GIT_REF:-}" in
  refs/tags/ios-release-pr-*|refs/tags/ios-fix-pr-*)
    cd "$REPOSITORY_DIR"
    python3 .github/scripts/release/version.py ios --release-tag "${CI_GIT_REF#refs/tags/}"
    ;;
esac
export HOMEBREW_NO_AUTO_UPDATE=1
export HOMEBREW_NO_INSTALL_CLEANUP=1

brew list --versions openjdk@21 >/dev/null 2>&1 || brew install openjdk@21
command -v pod >/dev/null 2>&1 || brew install cocoapods
. "$CI_SCRIPTS_DIR/xcode_cloud_environment.sh"

java -version
# Cloud 只做真机归档，模拟器依赖由 GitHub 的 iOS 测试任务安装。
IS_SIMULATOR=0 sh "$CI_SCRIPTS_DIR/install_pods.sh"

cd "$REPOSITORY_DIR"
# Download and check the repository's Gradle wrapper before xcodebuild starts.
./gradlew --version
