#!/usr/bin/env python3
"""复核候选 APK、PR 合并提交、版本回写及 GitHub Release。"""

import argparse
import hashlib
import json
import os
import re
import subprocess
import zipfile
from pathlib import Path

from release.pr import parse_release_pr
from release.version import parse_online_version_name, read_online_version, read_versions


def candidate_run_id(runs: list[dict], pr: dict, repository: str) -> int:
    """按同仓库的 PR 编号和提交选择最新候选，失败时禁止退回早先的成功包。"""
    # PR 合入后 GitHub 可能清空 pull_requests，运行标题保留了工作流生成的完整编号。
    prefix = f"release #{pr['number']} · "
    matches = [
        run for run in runs
        if run["event"] == "pull_request" and run["head_sha"] == pr["head"]["sha"]
        and (run["head_repository"] or {}).get("full_name") == repository
        and run["path"].split("@", 1)[0] == ".github/workflows/release-candidate.yml"
        and run["display_title"].startswith(prefix)
        and (not run.get("pull_requests") or any(item["number"] == pr["number"] for item in run["pull_requests"]))
    ]
    if not matches:
        raise ValueError(f"找不到本仓库 PR #{pr['number']} 对应提交的发版检查运行")
    return max(matches, key=lambda run: (run["created_at"], run["id"]))["id"]


def sha256_file(path: Path) -> str:
    """分块计算候选附件哈希，避免把 APK 整体读入内存。"""
    hasher = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            hasher.update(block)
    return hasher.hexdigest()


def candidate_names(names: list[str], tag: str) -> tuple[str, str, str]:
    """从指定版本的最新批次推导 APK、mapping 和路由表的文件名，调用方核对所需文件。"""
    build = rf"({re.escape(tag)}-[0-9]{{8}}-[0-9]{{4}})"
    builds = []
    for name in names:
        match = (re.fullmatch(rf"CyxbsMobile-{build}\.Apk", name)
                 or re.fullmatch(rf"proguardMapping-{build}\.txt", name)
                 or re.fullmatch(rf"AppNav-{build}\.md", name))
        if match:
            builds.append(match.group(1))
    if not builds:
        raise ValueError(f"找不到 {tag} 的候选产物")
    # 同版本的北京时间按 yyyyMMdd-HHmm 排序。最新批次缺文件时让校验失败，避免退回旧包。
    latest = max(builds)
    return f"CyxbsMobile-{latest}.Apk", f"proguardMapping-{latest}.txt", f"AppNav-{latest}.md"


def candidate_files(checksums: Path, tag: str) -> tuple[Path, Path, Path]:
    """从校验清单推导同次构建的三个路径，UI 测试清单只需使用 APK 路径。"""
    names = [line.partition("  ")[2] for line in checksums.read_text(encoding="utf-8").splitlines()]
    apk, mapping, app_nav = candidate_names(names, tag)
    return checksums.parent / apk, checksums.parent / mapping, checksums.parent / app_nav


def extract_release_metadata(directory: Path) -> None:
    """检查并解压候选目录中的六份元数据，保留原始 ZIP 供正式发布和重跑校验。"""
    expected = {"release-metadata.json", "release-base.sha", "release-head.sha",
                "online-release.json", "release-notes.txt", "SHA256SUMS"}
    with zipfile.ZipFile(directory / "release-metadata.zip") as archive:
        # 先核对完整文件列表，避免解压时覆盖单独下载的正式 APK、mapping 或路由表。
        names = archive.namelist()
        if len(names) != len(expected) or set(names) != expected:
            raise ValueError("release-metadata.zip 中的发版校验文件缺失、重复或包含额外文件")
        archive.extractall(directory, members=names)


def check_artifact(directory: Path, expected_head: str) -> dict:
    """核对候选包来源、ABI、路由表版本及各附件的 SHA256。"""
    metadata = json.loads((directory / "release-metadata.json").read_text(encoding="utf-8"))
    name = metadata.get("versionName")
    code = metadata.get("versionCode")
    if not isinstance(name, str) or not re.fullmatch(r"\d+\.\d+\.\d+", name):
        raise ValueError("候选版本名非法")
    # 候选只允许双端和 Android 单端，合入时再与实际的发版 PR 标题精确核对。
    if type(code) is not int or code <= 0 or metadata.get("tag") not in (f"v{name}-{code}", f"v{name}-{code}-android"):
        raise ValueError("候选版本号或 tag 非法")
    if (directory / "release-head.sha").read_text(encoding="utf-8").strip() != expected_head:
        raise ValueError("候选产物的 PR 提交不匹配")

    apk, mapping, app_nav = candidate_files(directory / "SHA256SUMS", metadata["tag"])
    expected = {apk.name, mapping.name, app_nav.name}
    checksums = (directory / "SHA256SUMS").read_text(encoding="utf-8").splitlines()
    actual = set()
    for line in checksums:
        digest, separator, filename = line.partition("  ")
        if not separator or filename not in expected or filename in actual or not re.fullmatch(r"[0-9a-f]{64}", digest):
            raise ValueError("候选产物的 SHA256SUMS 非法")
        path = directory / filename
        if not path.is_file() or path.stat().st_size == 0:
            raise ValueError(f"候选产物不存在或为空：{filename}")
        if sha256_file(path) != digest:
            raise ValueError(f"候选产物哈希不匹配：{filename}")
        actual.add(filename)
    if actual != expected:
        raise ValueError("APK、混淆文件与 AppNav.md 必须各有一份哈希记录")
    # 仓库里也有开发版路由表，防止误将它作为正式版附件发布。
    routes = app_nav.read_text(encoding="utf-8").splitlines()
    if f"- versionCode: {code}" not in routes or f"- versionName: {name}" not in routes:
        raise ValueError("AppNav.md 的版本与候选 APK 不一致")
    with zipfile.ZipFile(apk) as archive:
        abis = {entry.split("/")[1] for entry in archive.namelist()
                if entry.startswith("lib/") and entry.endswith(".so")}
    if abis != {"arm64-v8a"}:
        raise ValueError(f"正式 APK 必须只含 arm64-v8a，实际为 {sorted(abis)}")
    return metadata


def verify_merged_release(root: Path, pr: dict, artifacts: Path,
                          merge_sha: str, repository: str) -> dict:
    """把合并 PR、候选产物及检查时的线上版本绑定到同一次发版。"""
    head = pr["head"]["sha"]
    metadata = check_artifact(artifacts, head)
    notes = (artifacts / "release-notes.txt").read_text(encoding="utf-8").strip()
    plan = parse_release_pr(pr["title"], pr.get("body"))
    if (not pr.get("merged_at") or pr.get("merge_commit_sha") != merge_sha
            or pr["base"]["ref"] != "release" or pr["head"]["ref"] != "develop"
            or pr["head"]["repo"]["full_name"] != repository
            or plan["tag"] != metadata["tag"]
            or plan["android"] != notes):
        raise ValueError("合并 PR 与候选版本信息不一致")
    parents = subprocess.check_output(
        ["git", "rev-list", "--parents", "-n", "1", merge_sha], cwd=root, text=True,
    ).split()
    base = (artifacts / "release-base.sha").read_text(encoding="utf-8").strip()
    if parents != [merge_sha, base, head]:
        raise ValueError("release 提交必须是已检查基线与 PR 提交的合并提交")
    # 正式版本由 PR 检查时保存的线上快照推导，不依赖 develop 文件中的旧值。
    online_code, online_name = read_online_version(artifacts / "online-release.json")
    if metadata["versionCode"] != online_code + 1:
        raise ValueError("候选 APK 的 versionCode 不是线上版本加一")
    candidate = tuple(int(part) for part in metadata["versionName"].split("."))
    current = parse_online_version_name(online_name)
    if current is not None and candidate <= current:
        raise ValueError("候选 APK 的 versionName 未高于线上版本")
    return metadata


def verify_committed_release(root: Path, parent: str, artifacts: Path) -> None:
    """重跑时只接受紧邻原合并提交且与候选包一致的版本回写提交。"""
    commit = subprocess.check_output(
        ["git", "rev-parse", "HEAD"], cwd=root, text=True,
    ).strip()
    parents = subprocess.check_output(
        ["git", "rev-list", "--parents", "-n", "1", commit], cwd=root, text=True,
    ).split()
    if parents != [commit, parent]:
        raise ValueError("release 当前提交不是本次 PR 合并后的版本回写提交")
    subject = subprocess.check_output(
        ["git", "log", "-1", "--format=%s"], cwd=root, text=True,
    ).strip()
    metadata = json.loads((artifacts / "release-metadata.json").read_text(encoding="utf-8"))
    if subject != f":bookmark: 发布{metadata['versionName']}版本（versionCode {metadata['versionCode']}）":
        raise ValueError("release 回写提交的版本标题与候选产物不一致")
    changed = set(subprocess.check_output(
        ["git", "diff-tree", "--no-commit-id", "--name-only", "-r", "HEAD"],
        cwd=root, text=True,
    ).splitlines())
    if not changed <= {"gradle.properties", "build-logic/release-notes.txt"}:
        raise ValueError("release 回写提交包含版本文件以外的修改")
    code, name = read_versions(root / "gradle.properties")
    if (code, name) != (metadata["versionCode"], metadata["versionName"]):
        raise ValueError("release 回写提交的版本号与候选 APK 不一致")
    notes = (root / "build-logic/release-notes.txt").read_text(encoding="utf-8")
    if notes != (artifacts / "release-notes.txt").read_text(encoding="utf-8"):
        raise ValueError("release 回写提交的更新文案与候选 APK 不一致")


def verify_next_version_commit(root: Path, published: str, artifacts: Path) -> None:
    """核对第二次 release 提交只预增版本号，并且父节点是正式发布提交。"""
    commit = subprocess.check_output(
        ["git", "rev-parse", "HEAD"], cwd=root, text=True,
    ).strip()
    parents = subprocess.check_output(
        ["git", "rev-list", "--parents", "-n", "1", commit], cwd=root, text=True,
    ).split()
    if parents != [commit, published]:
        raise ValueError("下一版本提交不是本次正式发布提交的直接子节点")
    metadata = json.loads((artifacts / "release-metadata.json").read_text(encoding="utf-8"))
    major, minor, patch = (int(part) for part in metadata["versionName"].split("."))
    next_name = f"{major}.{minor}.{patch + 1}-alpha"
    next_code = metadata["versionCode"] + 1
    subject = subprocess.check_output(
        ["git", "log", "-1", "--format=%s"], cwd=root, text=True,
    ).strip()
    if subject != f":bookmark: 预备{next_name}版本（versionCode {next_code}）":
        raise ValueError("下一版本提交标题与预增版本不一致")
    changed = set(subprocess.check_output(
        ["git", "diff-tree", "--no-commit-id", "--name-only", "-r", "HEAD"],
        cwd=root, text=True,
    ).splitlines())
    if changed != {"gradle.properties"}:
        raise ValueError("下一版本提交必须只修改 gradle.properties")
    current = (root / "gradle.properties").read_text(encoding="utf-8")
    published_content = subprocess.check_output(
        ["git", "show", f"{published}:gradle.properties"], cwd=root, text=True,
    )
    # 第二次提交只允许替换两个版本属性，其他 Gradle 配置必须与正式发布提交相同。
    without_values = lambda content: re.sub(
        r"^(cyxbs\.version(?:Code|Name))=.*$", r"\1=", content, flags=re.MULTILINE,
    )
    if without_values(current) != without_values(published_content):
        raise ValueError("下一版本提交修改了版本属性以外的 Gradle 配置")
    if read_versions(root / "gradle.properties") != (next_code, next_name):
        raise ValueError("下一版本提交的 versionCode 或 versionName 不正确")
    if (root / "build-logic/release-notes.txt").read_text(encoding="utf-8") != (artifacts / "release-notes.txt").read_text(encoding="utf-8"):
        raise ValueError("下一版本提交改动了已发布的更新文案")


def github_release_files(artifacts: Path, tag: str) -> dict[str, Path]:
    """从候选校验清单定位应发布的五份文件，供检查及补传共用。"""
    apk, mapping, app_nav = candidate_files(artifacts / "SHA256SUMS", tag)
    return {path.name: path for path in (apk, mapping, app_nav, artifacts / "release-metadata.zip",
                                        artifacts / "cyxbsAppUpdate.json")}


def android_release_body(artifacts: Path) -> str:
    """只给 GitHub 正文加标题，官网和更新 JSON 继续使用候选包的纯文本。"""
    notes = (artifacts / "release-notes.txt").read_text(encoding="utf-8").strip()
    return f"## Android\n\n{notes}"


def verify_github_release(release: dict, artifacts: Path, target: str, *, allow_draft: bool = False) -> list[Path]:
    """核对发布信息和已有附件。允许恢复草稿时，返回缺少的原候选文件。"""
    metadata = json.loads((artifacts / "release-metadata.json").read_text(encoding="utf-8"))
    body = (release.get("body") or "").replace("\r\n", "\n").strip()
    draft = release["draft"]
    # 双端公开后允许追加通过审核的 iOS 段。重跑时仍逐字校验 Android 原文。
    dual = not draft and not metadata["tag"].endswith("-android")
    if dual and "\n\n## iOS\n\n" in body:
        parse_release_pr(metadata["tag"], body)
        body = body.partition("\n\n## iOS\n\n")[0]
    if (release["prerelease"] or (draft and not allow_draft)
            or release.get("tag_name") != metadata["tag"]
            or release.get("target_commitish") != target
            or release.get("name") != metadata["tag"]
            or body != android_release_body(artifacts)):
        raise ValueError("已有 GitHub Release 的标题、版本、目标提交或更新内容不匹配")
    expected = github_release_files(artifacts, metadata["tag"])
    assets = {asset["name"]: asset for asset in release["assets"]}
    # iOS 审核通过后独立追加同版本符号，重跑 Android 时仍须完整核对原有附件。
    symbols = rf"iOS-dSYM-{re.escape(metadata['tag'])}-Build[0-9]+(?:\.[0-9]+){{0,2}}-[0-9]{{8}}-[0-9]{{4}}\.zip"
    android_assets = set(assets)
    if dual:
        android_assets = {name for name in assets if not re.fullmatch(symbols, name)}
    if android_assets - expected.keys():
        raise ValueError("已有 GitHub Release 的附件不匹配")
    missing = []
    for name, local in expected.items():
        asset = assets.get(name)
        # GitHub 上传中断可能留下空的 starter 附件，只有匹配来源的草稿允许补传。
        if draft and (asset is None or (asset["state"] == "starter" and asset["size"] == 0)):
            missing.append(local)
            continue
        if asset is None or asset["state"] != "uploaded":
            raise ValueError(f"已有 GitHub Release 附件未上传：{name}")
        digest = sha256_file(local)
        # GitHub Assets API 返回 sha256 digest；缺失时拒绝跳过二进制内容校验。
        if asset.get("digest") != f"sha256:{digest}":
            raise ValueError(f"已有 GitHub Release 附件哈希不匹配：{name}")
    return missing


def main() -> None:
    """为 PR 产物、合并提交及发布重跑提供独立的校验子命令。"""
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="command", required=True)
    artifact = commands.add_parser("artifact")
    artifact.add_argument("--directory", type=Path, required=True)
    artifact.add_argument("--head", required=True)
    merged = commands.add_parser("merge")
    merged.add_argument("--root", type=Path, default=Path.cwd())
    merged.add_argument("--pr", type=Path, required=True)
    merged.add_argument("--artifacts", type=Path, required=True)
    committed = commands.add_parser("commit")
    committed.add_argument("--root", type=Path, default=Path.cwd())
    committed.add_argument("--parent", required=True)
    committed.add_argument("--artifacts", type=Path, required=True)
    next_version = commands.add_parser("next")
    next_version.add_argument("--root", type=Path, default=Path.cwd())
    next_version.add_argument("--published", required=True)
    next_version.add_argument("--artifacts", type=Path, required=True)
    github = commands.add_parser("github-release")
    github.add_argument("--release", type=Path, required=True)
    github.add_argument("--artifacts", type=Path, required=True)
    github.add_argument("--target", required=True)
    args = parser.parse_args()
    if args.command == "artifact":
        extract_release_metadata(args.directory)
        print(json.dumps(check_artifact(args.directory, args.head), ensure_ascii=False))
    elif args.command == "merge":
        extract_release_metadata(args.artifacts)
        pr = json.loads(args.pr.read_text(encoding="utf-8"))
        result = verify_merged_release(args.root, pr, args.artifacts,
                                       os.environ["GITHUB_SHA"], os.environ["GITHUB_REPOSITORY"])
        print(json.dumps(result, ensure_ascii=False))
    elif args.command == "commit":
        verify_committed_release(args.root, args.parent, args.artifacts)
    elif args.command == "next":
        verify_next_version_commit(args.root, args.published, args.artifacts)
    else:
        release = json.loads(args.release.read_text(encoding="utf-8"))
        verify_github_release(release, args.artifacts, args.target)


if __name__ == "__main__":
    main()
