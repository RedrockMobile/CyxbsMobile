"""检查 develop 缓存是否需要补齐，在新快照可见后按 ID 清理同类旧快照。"""

import json
import os
import subprocess
import sys

from keys import gradle_keys, ios_keys

REF = "refs/heads/develop"
# 同一类 Gradle 快照会同时存在于两个平台，清理必须同时匹配类别与平台。
ANDROID = {("cyxbs-wrapper", "Linux-X64"), ("cyxbs-gradle", "Linux-X64")}
IOS = {("cyxbs-wrapper", "macOS-ARM64"), ("cyxbs-gradle", "macOS-ARM64")}
IOS.update((category, "ARM64") for category in ("cyxbs-konan", "cyxbs-native", "cyxbs-pods", "cyxbs-compiler"))


def missing(entries, keys):
    """在 Linux 上先查缓存目录，避免普通业务改动也启动 macOS 构建机。"""
    names = [item["key"] for item in entries if item["ref"] == REF and item["size_in_bytes"] > 0]

    def has(prefix, *inputs):
        """Xcode 构建号到 macOS 上再核对，预检只比对架构、依赖和源码摘要。"""
        suffix = "|" + "|".join(keys[key] for key in inputs)
        return any(name.startswith(prefix + "|") and name.rsplit("|", 1)[0].endswith(suffix)
                   for name in names)

    def gradle_ready(platform, job):
        """确认该平台的预热任务已保存发行包、依赖和 Gradle 构建缓存索引。"""
        return (has(f"cyxbs-wrapper|{platform}", "wrapper")
                and has(f"cyxbs-gradle|{platform}", "wrapper", "dependencies")
                and any(name.startswith(f"gradle-home-v2|{platform}|{job}[") for name in names))

    android = gradle_ready("Linux-X64", "android")
    ios = (gradle_ready("macOS-ARM64", "build")
           and has("cyxbs-konan|ARM64", "kotlin") and has("cyxbs-pods|ARM64", "pods")
           and has("cyxbs-native|ARM64", "kotlin", "libraries")
           and has("cyxbs-compiler|ARM64", "compiler"))
    return {"android": not android, "ios": not ios}


def obsolete(entries, generation, groups):
    """只清理本轮已写入的同类旧条目。Gradle 管理的分组可能互相引用，交给其自行管理。"""
    current = {}
    candidates = []
    for item in entries:
        category, _, detail = item["key"].partition("|")
        group = (category, detail.partition("|")[0])
        if item["ref"] != REF or group not in groups:
            continue
        candidates.append((group, item))
        if item["key"].endswith("|" + generation) and item["size_in_bytes"] > 0:
            current[group] = item["created_at"]
    return [item["id"] for group, item in candidates
            if group in current and item["created_at"] < current[group]]


def main():
    """预检任务只读，只有构建成功后的独立任务有删除权限。"""
    endpoint = f"repos/{os.environ['GITHUB_REPOSITORY']}/actions/caches"
    data = subprocess.check_output(["gh", "api", "--paginate", "--jq", ".actions_caches[]",
                                    f"{endpoint}?ref={REF}&per_page=100"], text=True)
    entries = [json.loads(line) for line in data.splitlines()]
    if sys.argv[1] == "plan":
        for platform, needed in missing(entries, {**gradle_keys(), **ios_keys()}).items():
            print(f"{platform}={str(needed).lower()}")
    elif sys.argv[1] == "cleanup":
        groups = set()
        if os.environ["ANDROID_RESULT"] == "success":
            groups.update(ANDROID)
        if os.environ["IOS_RESULT"] == "success":
            groups.update(IOS)
        generation = f"{os.environ['GITHUB_RUN_ID']}.{os.environ['GITHUB_RUN_ATTEMPT']}"
        for entry_id in obsolete(entries, generation, groups):
            print(f"清理已被本轮快照替代的 develop 缓存 {entry_id}")
            subprocess.run(["gh", "api", "--method", "DELETE", f"{endpoint}/{entry_id}"], check=True)


if __name__ == "__main__":
    main()
