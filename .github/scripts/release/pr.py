#!/usr/bin/env python3
"""把发版 PR 的标题和正文解析为双端共用的版本与各端文案。"""

from __future__ import annotations

import json
import re
import sys

from release.version import RELEASE_TITLE, validate_release_notes


TITLE_GUIDE = "<!-- release-title-guide -->"
TEMPLATE_COMMENT = re.compile(r"<!--.*?-->", re.DOTALL)
SECTION = re.compile(r"^##[ \t]+([^\r\n]+)\r?$", re.MULTILINE)


def parse_release_title(title: str) -> tuple[str, str, tuple[str, ...]]:
    """保留完整标题作为 GitHub Release 标签，平台后缀只影响发布范围，不写入应用版本。"""
    match = RELEASE_TITLE.fullmatch(title)
    if not match:
        raise ValueError("PR 标题必须为 vX.Y.Z-N、vX.Y.Z-N-android 或 vX.Y.Z-N-ios，N 为构建号")
    version, _, suffix = match.groups()
    if suffix is None:
        return version, title, ("Android", "iOS")
    platform = {"android": "Android", "ios": "iOS"}[suffix]
    return version, title, (platform,)


def parse_release_pr(title: str, body: str | None) -> dict[str, str | None]:
    """标题决定发版范围，所选平台必须各自填写文案，未选中的平台不参与发布。"""
    version, tag, platforms = parse_release_title(title)
    # 模板末尾的标题示例在 PR 上可见。先截掉说明，再清除编辑器里的 HTML 提示。
    body_before_guide = (body or "").partition(TITLE_GUIDE)[0]
    text = TEMPLATE_COMMENT.sub("", body_before_guide).strip()
    preamble, *sections = SECTION.split(text)
    if preamble.strip():
        raise ValueError("请在 ## Android 或 ## iOS 标题下填写更新文案")
    notes = {}
    for heading, value in zip(sections[::2], sections[1::2]):
        # 已打开的发版 PR 仍使用原模板的平台长标题，合入后也要能复核同一份文案。
        name = heading.strip().removesuffix(" 单独发版文案（可选）")
        if name not in ("Android", "iOS"):
            raise ValueError(f"无法识别「{heading}」，请使用 ## Android 或 ## iOS")
        if name not in platforms:
            continue
        if name in notes:
            raise ValueError(f"分段标题「{name}」只能出现一次")
        notes[name] = value.strip()

    checked: dict[str, str | None] = {"Android": None, "iOS": None}
    for platform in platforms:
        value = notes.get(platform)
        if not value:
            raise ValueError(f"缺少 {platform} 发版文案，请在 ## {platform} 标题下填写更新说明")
        # Android 候选文件读取时会统一换行，提审端沿用之前写入摘要的原始换行。
        if platform == "Android":
            value = value.replace("\r\n", "\n")
        try:
            checked[platform] = validate_release_notes(value)
        except ValueError as error:
            raise ValueError(f"{platform} 文案不符合要求：{error}") from error
    return {"version": version, "tag": tag, "android": checked["Android"], "ios": checked["iOS"]}


def main() -> None:
    """从标准输入读取 GitHub PR JSON，供合入后工作流复核同一套发版规则。"""
    pr = json.load(sys.stdin)
    try:
        plan = parse_release_pr(pr["title"], pr.get("body"))
    except ValueError as error:
        raise SystemExit(str(error)) from None
    print(json.dumps(plan, ensure_ascii=False))


if __name__ == "__main__":
    main()
