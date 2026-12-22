"""按各类缓存实际使用的输入计算摘要。PR 与 develop 的预热检查共用同一组规则。"""

import hashlib
import re
import subprocess
import sys
from pathlib import Path

IOS = Path("cyxbs-applications/pro/iosApp")


def digest(data):
    """将文件内容或 Git 索引摘要转换成短缓存键。"""
    return hashlib.sha256(data).hexdigest()[:24]


def tracked_files(patterns):
    """只看检出时已跟踪的文件，避免 pod install 或发版临时改版本造成重复上传。"""
    return digest(subprocess.check_output(["git", "ls-files", "-s", "-z", "--", *patterns]))


def native_versions(catalog):
    """LLVM 跟随 Kotlin。常用跨平台库的版本变化只更新 Release 依赖快照。"""
    # 这里决定何时另存快照，具体依赖是否可用仍由 Kotlin/Native 校验。
    versions = dict(re.findall(r'^([\w-]+)\s*=\s*"([^"]+)"', catalog.split("[libraries]")[0], re.M))
    native = sorted((name, version) for name, version in versions.items()
                    if name.startswith(("kotlinx-", "kmp-", "compose-", "ktor", "androidx-room", "androidx-sqlite"))
                    or name in {"coil", "filekit", "okio", "moko-permissions", "multiweb"})
    return digest(versions["kotlin"].encode()), digest(repr(native).encode())


def gradle_keys():
    """两端使用同一组 Gradle 配置计算依赖摘要，按运行平台分别保存。"""
    return {
        "wrapper": digest(Path("gradle/wrapper/gradle-wrapper.properties").read_bytes()),
        "dependencies": tracked_files(["gradle/libs.versions.toml", "*.gradle.kts", "build-logic/**/*.kt"]),
    }


def ios_keys():
    """仅按工具链和原生工程更新快照，普通 Kotlin 业务代码变动交给 Gradle 判断。"""
    kotlin, libraries = native_versions(Path("gradle/libs.versions.toml").read_text(encoding="utf-8"))
    # Swift、Clang 的编译参数和源文件会影响编译结果。排除图片、文档及 Cloud 脚本。
    sources = ["swift", "h", "m", "mm", "pch", "xcconfig", "pbxproj", "xcscheme", "intentdefinition"]
    return {
        "kotlin": kotlin,
        "libraries": libraries,
        "pods": digest((IOS / "Podfile.lock").read_bytes()),
        "compiler": tracked_files([f"{IOS}/*.{ext}" for ext in sources] + [f"{IOS}/Podfile*"]),
    }


if __name__ == "__main__":
    platform = {"gradle": gradle_keys, "ios": ios_keys}[sys.argv[1]]
    for key, value in platform().items():
        print(f"{key}={value}")
