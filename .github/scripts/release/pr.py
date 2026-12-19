#!/usr/bin/env python3
"""把发版 PR 的标题和正文解析为双端共用的版本与各端文案。"""

from __future__ import annotations

import json
import re
import sys

from release.version import validate_release_notes


TITLE = re.compile(r"v([0-9]+\.[0-9]+\.[0-9]+)-([1-9][0-9]*)(?:-(android|ios))?")
TITLE_GUIDE = "<!-- release-title-guide -->"
TEMPLATE_COMMENT = re.compile(r"<!--.*?-->", re.DOTALL)
SECTION = re.compile(
    r"^##[ \t]+(标题说明|通用发版文案|全端发版文案|Android|iOS)"
    r"(?:[ \t]*(?:单独)?发版(?:文案|文档)(?:[ \t]*（可选）)?)?[ \t]*\r?$",
    re.MULTILINE,
)


def parse_release_title(title: str) -> tuple[str, str, tuple[str, ...]]:
    """返回版本号、带构建号的 tag 和目标平台；省略平台后缀时发双端。"""
    match = TITLE.fullmatch(title)
    if not match:
        raise ValueError("PR 标题必须为 vX.Y.Z-N、vX.Y.Z-N-android 或 vX.Y.Z-N-ios，N 为构建号")
    version, build_number, suffix = match.groups()
    tag = f"v{version}-{build_number}"
    if suffix is None:
        return version, tag, ("Android", "iOS")
    platform = {"android": "Android", "ios": "iOS"}[suffix]
    return version, tag, (platform,)


def parse_release_pr(title: str, body: str | None) -> dict[str, str | None]:
    """只解析所选平台的文案，优先使用专属文案，其次使用通用文案。"""
    version, tag, platforms = parse_release_title(title)
    # 模板末尾的标题示例在 PR 上可见。先截掉说明，再清除编辑器里的 HTML 提示。
    body_before_guide = (body or "").partition(TITLE_GUIDE)[0]
    text = TEMPLATE_COMMENT.sub("", body_before_guide).strip()
    preamble, *sections = SECTION.split(text)
    notes = {}
    if sections:
        if preamble.strip():
            raise ValueError("请将更新文案填在对应区块内")
        for name, value in zip(sections[::2], sections[1::2]):
            # 旧 PR 在合入时也会重新解析，两种标题共用一个区块，不能重复填写。
            if name == "全端发版文案":
                name = "通用发版文案"
            if name != "通用发版文案" and name not in platforms:
                continue
            if name in notes:
                raise ValueError(f"分段标题「{name}」只能出现一次")
            notes[name] = value.strip()
        shared = notes.get("通用发版文案", "")
    else:
        shared = text

    checked: dict[str, str | None] = {"Android": None, "iOS": None}
    for platform in platforms:
        # 标题说明只帮助填写 PR。每端只发布自己的区块或通用文案，避免重复。
        value = notes.get(platform) or shared
        if not value:
            raise ValueError(f"缺少 {platform} 发版文案，请填写「通用发版文案」或「{platform} 单独发版文案」")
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
