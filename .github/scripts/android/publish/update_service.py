#!/usr/bin/env python3
"""上传正式 APK，同步掌邮官网并生成 GitHub Release 更新附件。"""

import argparse
import hashlib
import json
import os
from pathlib import Path

import requests

from release.verify import candidate_files, sha256_file
from release.version import read_online_version


BASE_URL = "https://app.redrock.team"


def update_info(metadata: dict, notes: str, apk_url: str) -> dict:
    """官网与 GitHub 共用同一份版本和文案，仅下载地址随发布渠道变化。"""
    return {
        "apk_url": apk_url,
        "update_content": notes,
        "version_code": metadata["versionCode"],
        "version_name": metadata["versionName"],
    }


def write_release_json(apk: Path, metadata: dict, notes: str, repository: str) -> None:
    """在 APK 旁生成固定名称的更新附件，供客户端通过 latest 查询。"""
    # 下载地址锁定本次 tag，避免用户点击更新时 latest 已指向下一版。代理前缀由客户端按线路添加。
    url = f"https://github.com/{repository}/releases/download/{metadata['tag']}/{apk.name}"
    payload = update_info(metadata, notes, url)
    apk.with_name("cyxbsAppUpdate.json").write_text(
        json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )


def verify_download(session: requests.Session, url: str, apk: Path) -> None:
    """下载服务端返回的文件并核对哈希，防止版本信息指向损坏的包。"""
    if not url.startswith("https://"):
        raise ValueError("服务端 APK 地址必须使用 HTTPS")
    digest = hashlib.sha256()
    # CDN 地址来自服务端响应，不向该地址转发发版 token。
    with requests.get(url, stream=True, timeout=(30, 1800)) as response:
        response.raise_for_status()
        for block in response.iter_content(1024 * 1024):
            if block:
                digest.update(block)
    if digest.hexdigest() != sha256_file(apk):
        raise ValueError("服务端下载的 APK 与本次构建文件不一致")


def publish(apk: Path, metadata: dict, notes: str, token: str,
            checked_online: tuple[int, object]) -> str:
    """校验线上版本仍与候选检查时一致，再上传 APK 并更新版本 JSON。"""
    if not token:
        raise ValueError("缺少 RELEASE_TOKEN")
    if not apk.is_file() or apk.stat().st_size == 0:
        raise ValueError("正式 APK 不存在或为空")
    session = requests.Session()
    session.headers.update({"token": token})
    # 版本 JSON 是公开接口；令牌只用于后续上传和写入请求。
    response = requests.get(f"{BASE_URL}/cyxbsAppUpdate.json", timeout=(30, 60))
    response.raise_for_status()
    current = response.json()
    new_code = metadata["versionCode"]
    new_name = metadata["versionName"]
    if current["version_code"] == new_code:
        # 官网没有占用状态。同一构建号可能来自上次部分成功的发布，逐项核对后才算官网已更新。
        if current["version_name"] != new_name:
            raise ValueError("官网与候选包的构建号相同，但版本名不同")
        if current["update_content"] != notes:
            raise ValueError("官网与候选包的构建号相同，但更新文案不同")
        verify_download(session, current["apk_url"], apk)
        return current["apk_url"]
    if (current["version_code"], current.get("version_name")) != checked_online:
        raise ValueError("线上版本在候选检查后发生变化，请重新发起发版检查")
    if current["version_code"] != new_code - 1:
        raise ValueError("线上 versionCode 与本次发布不连续")

    # 分享文件使用 .Apk；上传接口仍按原有小写 .apk 文件名接收同一份内容。
    upload_name = apk.name[:-4] + ".apk" if apk.suffix == ".Apk" else apk.name
    with apk.open("rb") as source:
        response = session.post(
            f"{BASE_URL}/upload_apk",
            files={"file": (upload_name, source, "application/octet-stream")},
            # urllib3 在发完请求体后才切换到读取超时。给 APK 写入留 10 分钟，避免慢速上传在 30 秒时中断。
            timeout=(600, 18000),
        )
    response.raise_for_status()
    uploaded = response.json()
    if not uploaded.get("ok") or not uploaded.get("data"):
        raise ValueError("服务端没有返回有效 APK 下载地址")
    apk_url = uploaded["data"]
    verify_download(session, apk_url, apk)
    payload = update_info(metadata, notes, apk_url)
    response = session.post(f"{BASE_URL}/cyxbsAppUpdate.json", json=payload, timeout=(30, 60))
    response.raise_for_status()
    result = response.json()
    if any(result.get(key) != value for key, value in payload.items()):
        raise ValueError("服务端保存的版本信息与提交内容不一致")
    return apk_url


def main() -> None:
    """用同一候选包分别生成 GitHub 清单和更新官网，两次执行互不依赖。"""
    parser = argparse.ArgumentParser()
    parser.add_argument("--artifacts", type=Path, required=True)
    target = parser.add_mutually_exclusive_group(required=True)
    target.add_argument("--repository", help="仅生成 GitHub Release 更新清单")
    target.add_argument("--online-file", type=Path, help="根据候选检查时的线上快照更新官网")
    args = parser.parse_args()
    metadata = json.loads((args.artifacts / "release-metadata.json").read_text(encoding="utf-8"))
    notes = (args.artifacts / "release-notes.txt").read_text(encoding="utf-8").strip()
    apk, _, _ = candidate_files(args.artifacts / "SHA256SUMS", metadata["tag"])
    if args.repository:
        write_release_json(apk, metadata, notes, args.repository)
    else:
        checked_online = read_online_version(args.online_file)
        print(publish(apk, metadata, notes, os.environ.get("RELEASE_TOKEN", ""), checked_online))


if __name__ == "__main__":
    main()
