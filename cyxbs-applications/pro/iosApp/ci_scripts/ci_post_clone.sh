#!/bin/sh
set -eu

# Xcode Cloud discovers this directory beside the production workspace.
CI_SCRIPTS_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
IOS_APP_DIR=$(dirname "$CI_SCRIPTS_DIR")
REPOSITORY_DIR=$(CDPATH= cd -- "$IOS_APP_DIR/../../.." && pwd)
# 自定义变量由 Cloud 注入克隆脚本。仅在临时检出中传递这个数字，避免依赖 Xcode 的环境继承。
# 并发限制的原因与默认值见 gradle_proxy.py。工作流变量配置见 Apple 文档。
# https://developer.apple.com/documentation/xcode/environment-variable-reference
printf '%s\n' "${IOS_CLOUD_MAVEN_DOWNLOAD_CONCURRENCY:-}" > "$CI_SCRIPTS_DIR/.maven-concurrency"
# 正式重打和补发使用固定标签。构建前覆盖临时检出的版本，避免改动分支或 Cloud 共享配置。
case "${CI_GIT_REF:-}" in
  refs/tags/ios-release-pr-*|refs/tags/ios-fix-pr-*)
    cd "$REPOSITORY_DIR"
    python3 .github/scripts/release/version.py ios --release-tag "${CI_GIT_REF#refs/tags/}"
    ;;
esac
export HOMEBREW_NO_AUTO_UPDATE=1
export HOMEBREW_NO_INSTALL_CLEANUP=1

# 仅当 Homebrew 重命名临时下载文件时找不到文件，才重试一次指定工具。其他错误直接终止。
install_tool() {
  log=$(mktemp)
  if brew install "$1" >"$log" 2>&1; then
    cat "$log"
  else
    cat "$log" >&2
    grep -q 'No such file or directory @ rb_file_s_rename.*[.]incomplete' "$log" || exit 1
    echo "Homebrew 临时下载文件消失，重试安装 $1"
    brew install "$1"
  fi
  rm -f "$log"
}
brew list --versions openjdk@21 >/dev/null 2>&1 || install_tool openjdk@21
command -v pod >/dev/null 2>&1 || install_tool cocoapods
. "$CI_SCRIPTS_DIR/xcode_cloud_environment.sh"

java -version
# Cloud 只做真机归档，模拟器依赖由 GitHub 的 iOS 测试任务安装。
IS_SIMULATOR=0 sh "$CI_SCRIPTS_DIR/install_pods.sh"

cd "$REPOSITORY_DIR"
# Download and check the repository's Gradle wrapper before xcodebuild starts.
./gradlew --version
