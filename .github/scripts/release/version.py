#!/usr/bin/env python3
"""读取双端工程版本，按线上版本计算 Android 候选包版本并预备下一版。"""

from __future__ import annotations

import argparse
import json
import plistlib
import re
from pathlib import Path


RELEASE_TITLE = re.compile(r"v([0-9]+\.[0-9]+\.[0-9]+)-([1-9][0-9]*)(?:-(android|ios))?")
PROPERTY_PATTERN = re.compile(r"^(cyxbs\.version(?:Code|Name))=(.*)$", re.MULTILINE)


def read_versions(path: Path) -> tuple[int, str]:
    """读取当前检出中 App、Widget 和 KMP 共用的版本。"""
    content = path.read_text(encoding="utf-8")
    matches = PROPERTY_PATTERN.findall(content)
    properties = dict(matches)
    if len(matches) != 2 or set(properties) != {"cyxbs.versionCode", "cyxbs.versionName"}:
        raise ValueError(f"{path} 的版本属性缺失或重复")
    code = int(properties["cyxbs.versionCode"])
    name = properties["cyxbs.versionName"]
    if code <= 0 or not re.fullmatch(r"\d+\.\d+\.\d+(?:-[A-Za-z0-9.-]+)?", name):
        raise ValueError(f"{path} 的版本值非法")
    return code, name


def apply_ios_release(path: Path, tag: str) -> None:
    """只在 CI 临时检出中按发版标签设置版本，App、Widget 和 KMP 读取同一份 Gradle 属性。"""
    # 模拟器直接接收 PR 标签，Cloud 使用固定的归档标签，二者都只写入数字版本。
    tag = tag.removesuffix("-ios")
    # 合入前的内测标签附带提交号，PR 更新后即使版本不变也不会移动旧标签。
    match = re.fullmatch(
        r"(?:v|ios-release-pr-[1-9][0-9]*-(?:internal-[0-9a-f]{40}-)?|ios-fix-pr-[1-9][0-9]*-)"
        r"([0-9]+\.[0-9]+\.[0-9]+)-([1-9][0-9]*)", tag)
    if not match:
        raise ValueError("iOS 归档标签缺少有效的 PR 号、版本号或构建号")
    name, code = match.groups()
    read_versions(path)
    # 这里的 code 是项目共用构建号，Apple 的 CFBundleVersion 仍由 Cloud 分配。
    content = path.read_text(encoding="utf-8")
    content = re.sub(r"^cyxbs\.versionName=.*$", f"cyxbs.versionName={name}", content, flags=re.MULTILINE)
    content = re.sub(r"^cyxbs\.versionCode=.*$", f"cyxbs.versionCode={code}", content, flags=re.MULTILINE)
    path.write_text(content, encoding="utf-8")


def write_ios_plist(template: Path, output: Path, version: str) -> None:
    """为当前 target 生成待 Xcode 处理的 Info.plist，保留签名和构建号等占位符。"""
    info = plistlib.loads(template.read_bytes())
    info["CFBundleShortVersionString"] = version
    output.write_bytes(plistlib.dumps(info, sort_keys=False))


def parse_online_version_name(name: object) -> tuple[int, int, int] | None:
    """线上版本名只有符合 X.Y.Z 时才参与比较；异常值允许覆盖发版。"""
    if not isinstance(name, str) or not re.fullmatch(r"\d+\.\d+\.\d+", name):
        return None
    try:
        return tuple(int(part) for part in name.split("."))
    except ValueError:
        # 过长数字段也可能无法转成整数，按异常线上值处理。
        return None


def read_online_version(path: Path) -> tuple[int, object]:
    """读取 CI 保存的线上快照；code 必须有效，name 原样保留供发布前复核。"""
    data = json.loads(path.read_text(encoding="utf-8"))
    code = data.get("versionCode")
    if type(code) is not int or code <= 0:
        raise ValueError("线上 versionCode 非法")
    if "versionName" not in data:
        raise ValueError("线上版本快照缺少 versionName 字段")
    return code, data["versionName"]


def fetch_online_version(output: Path) -> None:
    """无令牌读取掌邮公开版本接口，只把版本名与版本号写入快照。"""
    import requests

    response = requests.get("https://app.redrock.team/cyxbsAppUpdate.json", timeout=(30, 60))
    response.raise_for_status()
    data = response.json()
    code = data["version_code"]
    name = data.get("version_name")
    if type(code) is not int or code <= 0:
        raise ValueError("线上 versionCode 非法")
    if parse_online_version_name(name) is None:
        print("::warning::线上 versionName 格式异常，本次允许以 PR 标题覆盖；仍会校验 versionCode。")
    output.write_text(json.dumps({"versionCode": code, "versionName": name}) + "\n", encoding="utf-8")


def latest_android_release(tags: list[str]) -> tuple[str, int]:
    """从含 APK 的正式 Release 标签中取最大构建号，避免 iOS 发布或旧版本补传改变排序。"""
    releases = []
    for tag in tags:
        match = RELEASE_TITLE.fullmatch(tag)
        if match and match[3] != "ios":
            releases.append((tag, int(match[2])))
    if not releases:
        raise ValueError("未找到带 APK 的正式 Android Release，无法核对构建号")
    return max(releases, key=lambda item: item[1])


def validate_release_notes(body: str) -> str:
    """校验单个平台最终使用的文案，去掉首尾空白后计数并返回。"""
    notes = body.strip()
    if not 30 <= len(notes) <= 4000:
        raise ValueError(f"实际发布的文案须为 30～4000 个字符，当前为 {len(notes)} 个字符")
    return notes


def prepare(root: Path, online_code: int, online_name: object, title: str, body: str) -> dict:
    """按线上 code 加一及 PR 标题生成候选版本，写入当前 CI 工作区。"""
    match = RELEASE_TITLE.fullmatch(title)
    if not match or match[3] == "ios":
        raise ValueError("Android 发版标题必须为 vX.Y.Z-N 或 vX.Y.Z-N-android")
    notes = validate_release_notes(body)
    if type(online_code) is not int or online_code <= 0:
        raise ValueError("线上 versionCode 非法")
    new_name = match[1]
    base_parts = parse_online_version_name(online_name)
    if base_parts is not None and tuple(map(int, new_name.split("."))) <= base_parts:
        raise ValueError("PR 版本号必须高于线上当前版本")
    new_code = online_code + 1
    if match[2] != str(new_code):
        raise ValueError(f"标题中的 Android 构建号须为官网当前 versionCode 加一，请填写 {new_code}")
    if new_code >= 2_100_000_000:
        raise ValueError("versionCode 即将超出 Android 可用范围")

    # develop 中已有的版本值不作为发版依据；只要求两个受控键存在且唯一。
    properties_path = root / "gradle.properties"
    content = properties_path.read_text(encoding="utf-8")
    if len(PROPERTY_PATTERN.findall(content)) != 2:
        raise ValueError("gradle.properties 中的版本属性缺失或重复")
    content = re.sub(r"^cyxbs\.versionCode=.*$", f"cyxbs.versionCode={new_code}", content, flags=re.MULTILINE)
    content = re.sub(r"^cyxbs\.versionName=.*$", f"cyxbs.versionName={new_name}", content, flags=re.MULTILINE)
    properties_path.write_text(content, encoding="utf-8")
    (root / "build-logic/release-notes.txt").write_text(notes + "\n", encoding="utf-8")
    return {"versionName": new_name, "versionCode": new_code, "tag": title}


def bump(root: Path, metadata: dict) -> int:
    """发布后在 release 将 code 和版本名 z 位各加一，供后续合入 develop。"""
    path = root / "gradle.properties"
    code, name = read_versions(path)
    if (code, name) != (metadata["versionCode"], metadata["versionName"]):
        raise ValueError("release 的版本文件与本次发布不一致")
    next_code = code + 1
    major, minor, patch = (int(part) for part in name.split("."))
    next_name = f"{major}.{minor}.{patch + 1}-alpha"
    content = path.read_text(encoding="utf-8")
    content = re.sub(r"^cyxbs\.versionCode=.*$", f"cyxbs.versionCode={next_code}", content, flags=re.MULTILINE)
    content = re.sub(r"^cyxbs\.versionName=.*$", f"cyxbs.versionName={next_name}", content, flags=re.MULTILINE)
    path.write_text(content, encoding="utf-8")
    return next_code


def main() -> None:
    """用子命令区分线上读取、候选注入和 release 下一版回写。"""
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="command", required=True)
    ios = commands.add_parser("ios", help="输出 App 和 Widget 共用的版本号")
    ios.add_argument("--properties", type=Path, default=Path("gradle.properties"))
    ios.add_argument("--plist", type=Path, nargs=2, metavar=("TEMPLATE", "OUTPUT"))
    ios.add_argument("--release-tag", help="仅在临时构建目录按指定 iOS 标签设置发版版本")
    online = commands.add_parser("online")
    online.add_argument("--output", type=Path, required=True)
    candidate = commands.add_parser("prepare")
    candidate.add_argument("--root", type=Path, default=Path.cwd())
    candidate.add_argument("--online-file", type=Path, required=True)
    candidate.add_argument("--title", required=True)
    candidate.add_argument("--body-file", type=Path, required=True)
    candidate.add_argument("--output", type=Path, required=True)
    next_version = commands.add_parser("bump")
    next_version.add_argument("--root", type=Path, default=Path.cwd())
    next_version.add_argument("--metadata", type=Path, required=True)
    args = parser.parse_args()
    if args.command == "ios":
        if args.release_tag:
            apply_ios_release(args.properties, args.release_tag)
        # Apple 版本只取 X.Y.Z，保留 Gradle 开发后缀，构建号由 Cloud 分配。
        _, name = read_versions(args.properties)
        version = name.partition("-")[0]
        if args.plist:
            write_ios_plist(*args.plist, version)
        print(version)
    elif args.command == "online":
        fetch_online_version(args.output)
    elif args.command == "prepare":
        code, name = read_online_version(args.online_file)
        metadata = prepare(args.root, code, name, args.title,
                           args.body_file.read_text(encoding="utf-8"))
        args.output.write_text(json.dumps(metadata, ensure_ascii=False) + "\n", encoding="utf-8")
    else:
        metadata = json.loads(args.metadata.read_text(encoding="utf-8"))
        print(bump(args.root, metadata))


if __name__ == "__main__":
    main()
