#!/usr/bin/env python3
"""发版完成后，把同一份正式 ARM64 mapping 补传到 Bugly；由 CI 将失败降级为警告。"""

from __future__ import annotations

import argparse
import os
import shutil
import tempfile
import zipfile
from pathlib import Path

from release.bugly import download_tool, upload_symbols, verify_tool
from release.verify import candidate_files, check_artifact


APP_PACKAGE = "com.mredrock.cyxbs"


def upload_mapping(artifacts: Path, expected_head: str, tool: Path | None = None) -> dict:
    """复核正式产物来源、版本、哈希后上传；密钥取环境变量，绝不读取预增后的版本文件。"""
    credentials = {}
    for name in ("BUGLY_APP_ID", "BUGLY_APP_KEY"):
        value = os.environ.get(name, "").strip()
        if not value:
            raise ValueError(f"缺少 GitHub Actions Secret {name}，无法上传 Bugly mapping")
        credentials[name] = value
    metadata = check_artifact(artifacts, expected_head)
    _, mapping, _ = candidate_files(artifacts / "SHA256SUMS", metadata["tag"])
    with tempfile.TemporaryDirectory(prefix="cyxbs-bugly-") as temporary:
        directory = Path(temporary)
        if tool is None:
            tool = download_tool(directory)
        else:
            tool = tool.resolve()
            verify_tool(tool)
        # 只改工具输入文件名；内容仍是 CI 已校验、GitHub Release 保存的同一份 ARM64 mapping。
        staged_mapping = directory / "mapping.txt"
        shutil.copyfile(mapping, staged_mapping)
        upload_symbols(directory, tool, app_id=credentials["BUGLY_APP_ID"], app_key=credentials["BUGLY_APP_KEY"],
                       bundle=APP_PACKAGE, version=metadata["versionName"], platform="Android", source=staged_mapping)
    return metadata


def main() -> None:
    """CI 最后调用本命令；失败返回非零并输出中文警告，工作流负责保持发版成功状态。"""
    parser = argparse.ArgumentParser()
    parser.add_argument("--artifacts", type=Path, required=True)
    parser.add_argument("--head", required=True)
    parser.add_argument("--tool", type=Path)
    args = parser.parse_args()
    try:
        metadata = upload_mapping(args.artifacts, args.head, args.tool)
    except (OSError, ValueError, RuntimeError, zipfile.BadZipFile) as error:
        # 不打印含 Java 命令或 App Key 的异常堆栈；非零结果由 continue-on-error 接住。
        print(f"::warning::Bugly mapping 补传失败，不影响已完成的发版：{error}")
        raise SystemExit(1) from None
    message = f"Bugly mapping 上传成功：{APP_PACKAGE} / {metadata['versionName']}（code {metadata['versionCode']}）"
    print(message)
    if summary := os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(summary, "a", encoding="utf-8") as target:
            target.write(f"\n### Bugly mapping\n\n{message}\n")


if __name__ == "__main__":
    main()
