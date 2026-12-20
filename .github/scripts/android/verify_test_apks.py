"""发版模拟器只运行通过版本、来源、文案和文件校验的两份 APK。"""

import json
import os
from pathlib import Path

from release.verify import candidate_files, sha256_file


def verify_test_artifacts(directory, metadata, head, notes):
    """核对正式 ARM64 包与独立测试 APK，返回正式包路径，不更改下载内容。"""
    if json.loads((directory / "release-metadata.json").read_text()) != metadata:
        raise ValueError("ARM64 候选包的版本与版本检查结果不一致")
    if (directory / "release-head.sha").read_text().strip() != head:
        raise ValueError("ARM64 候选包的来源提交与 PR 不一致")
    if (directory / "release-notes.txt").read_text().strip() != notes.strip():
        raise ValueError("ARM64 候选包的更新文案与 PR 不一致")

    app, _, _ = candidate_files(directory / "UI-SHA256SUMS", metadata["tag"])
    apks = (app, directory / "android-ui-test.apk")
    for apk in apks:
        if not apk.is_file() or not apk.stat().st_size:
            raise ValueError(f"模拟器测试产物缺失或为空：{apk.name}")
    checksums = "".join(f"{sha256_file(apk)}  {apk.name}\n" for apk in apks)
    if (directory / "UI-SHA256SUMS").read_text() != checksums:
        raise ValueError("模拟器应用或测试 APK 的 SHA256 校验失败")
    return app


if __name__ == "__main__":
    path = verify_test_artifacts(
        Path("ui-test-artifacts"), json.loads(os.environ["CHECKED_RELEASE_METADATA"]),
        os.environ["PR_HEAD_SHA"], os.environ["PR_BODY"],
    )
    # 分享文件使用 .Apk，adb install 需要小写扩展名。只在测试 Runner 上改名。
    path.rename(path.with_name("pro-release.apk"))
