"""验证发版标题、模板和各平台实际收到的更新文案。"""

import unittest
from pathlib import Path

from release_pr import parse_release_pr, parse_release_title


ANDROID = "修复 Android 课表刷新失败的问题，并改善弱网时的提示与加载体验。"
IOS = "修复 iOS 课程详情的滚动位置，并优化切换教学周后的界面刷新体验。"
SHARED = "优化课表同步后的数据展示，修复周次切换异常，并提升网络请求失败时的提示清晰度。"
ANDROID_HEADING = "## Android 单独发版文案（可选）"
IOS_HEADING = "## iOS 单独发版文档（可选）"


class ReleasePrTests(unittest.TestCase):
    """验证单端、双端的发版标题及对应文案。"""

    def test_title_selects_platforms(self):
        """标题须有构建号，平台后缀只决定发版范围。"""
        self.assertEqual(parse_release_title("v7.0.0-94"), ("7.0.0", "v7.0.0-94", ("Android", "iOS")))
        self.assertEqual(parse_release_title("v7.0.0-94-android"), ("7.0.0", "v7.0.0-94", ("Android",)))
        self.assertEqual(parse_release_title("v7.0.0-94-ios"), ("7.0.0", "v7.0.0-94", ("iOS",)))
        for invalid in ("v7.0.0", "v7.0.0-ios", "v7.0.0-0", "v7.0.0-ios-94", "v7.0.0-94-android-ios"):
            with self.subTest(title=invalid), self.assertRaisesRegex(ValueError, "PR 标题"):
                parse_release_title(invalid)

    def test_plain_notes_follow_selected_platforms(self):
        """原有双端正文仍可共用，单端正文只进入对应的发布流程。"""
        self.assertEqual(parse_release_pr("v7.0.0-94", ANDROID),
                         {"version": "7.0.0", "tag": "v7.0.0-94", "android": ANDROID, "ios": ANDROID})
        self.assertEqual(parse_release_pr("v7.0.0-94-android", ANDROID)["android"], ANDROID)
        self.assertIsNone(parse_release_pr("v7.0.0-94-android", ANDROID)["ios"])
        self.assertEqual(parse_release_pr("v7.0.0-94-ios", IOS)["ios"], IOS)
        self.assertIsNone(parse_release_pr("v7.0.0-94-ios", IOS)["android"])

    def test_template_uses_shared_notes_only_where_needed(self):
        """实际模板保留四个区块，每端独立覆盖全端文案，说明不进入发布内容。"""
        template = Path(__file__).resolve().parents[2] / "PULL_REQUEST_TEMPLATE/release.md"
        body = template.read_text(encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "缺少 Android 发版文案"):
            parse_release_pr("v7.0.0-94", body)
        body = body.replace("## 全端发版文案", f"## 全端发版文案\n\n{SHARED}", 1)
        self.assertEqual(parse_release_pr("v7.0.0-94", body),
                         {"version": "7.0.0", "tag": "v7.0.0-94", "android": SHARED, "ios": SHARED})
        body = body.replace(ANDROID_HEADING, f"{ANDROID_HEADING}\n\n{ANDROID}", 1)
        self.assertEqual(parse_release_pr("v7.0.0-94", body),
                         {"version": "7.0.0", "tag": "v7.0.0-94", "android": ANDROID, "ios": SHARED})
        self.assertEqual(parse_release_pr("v7.0.0-94-android", body),
                         {"version": "7.0.0", "tag": "v7.0.0-94", "android": ANDROID, "ios": None})
        body = body.replace(IOS_HEADING, f"{IOS_HEADING}\n\n{IOS}", 1)
        self.assertEqual(parse_release_pr("v7.0.0-94", body),
                         {"version": "7.0.0", "tag": "v7.0.0-94", "android": ANDROID, "ios": IOS})
        self.assertEqual(parse_release_pr("v7.0.0-94-ios", body),
                         {"version": "7.0.0", "tag": "v7.0.0-94", "android": None, "ios": IOS})

    def test_unselected_notes_are_ignored(self):
        """其他端的文案不能替代所选端，也不会因为内容或重复标题影响单端发版。"""
        only_ios = f"{IOS_HEADING}\n{IOS}\n## iOS\n{'修' * 4001}"
        with self.assertRaisesRegex(ValueError, "缺少 Android 发版文案"):
            parse_release_pr("v7.0.0-94-android", only_ios)
        with_shared = f"## 全端发版文案\n{SHARED}\n{only_ios}"
        self.assertEqual(parse_release_pr("v7.0.0-94-android", with_shared),
                         {"version": "7.0.0", "tag": "v7.0.0-94", "android": SHARED, "ios": None})
        with_android = f"{with_shared}\n{ANDROID_HEADING}\n{ANDROID}"
        self.assertEqual(parse_release_pr("v7.0.0-94-android", with_android),
                         {"version": "7.0.0", "tag": "v7.0.0-94", "android": ANDROID, "ios": None})

    def test_single_platform_headed_body(self):
        """旧的短标题仍可用于单端文案。"""
        self.assertEqual(parse_release_pr("v7.0.0-94-ios", f"## iOS\n{IOS}")["ios"], IOS)

    def test_rejects_sections_not_matching_title(self):
        """选中端缺文案、重复分段或有未归类正文时会报错。"""
        for title, body, message in (
            ("v7.0.0-94", f"## Android\n{ANDROID}", "缺少 iOS 发版文案"),
            ("v7.0.0-94", f"## Android\n{ANDROID}\n## Android 发版文档\n{ANDROID}", "分段标题"),
            ("v7.0.0-94-ios", f"## Android\n{ANDROID}", "缺少 iOS 发版文案"),
            ("v7.0.0-94", f"{ANDROID}\n## iOS\n{IOS}", "对应区块"),
        ):
            with self.subTest(title=title, body=body), self.assertRaisesRegex(ValueError, message):
                parse_release_pr(title, body)

    def test_checks_length_per_platform(self):
        """双端正文总长可以大于 4000，各端仍须分别满足上下限。"""
        body = f"## Android\n{'改' * 4000}\n## iOS\n{'修' * 4000}"
        self.assertEqual(len(parse_release_pr("v7.0.0-94", body)["ios"]), 4000)
        with self.assertRaisesRegex(ValueError, "iOS 文案"):
            parse_release_pr("v7.0.0-94", body + "。")
        with self.assertRaisesRegex(ValueError, "Android 文案"):
            parse_release_pr("v7.0.0-94", f"## Android\n{'改' * 29}\n## iOS\n{IOS}")
        with self.assertRaisesRegex(ValueError, "iOS 文案"):
            parse_release_pr("v7.0.0-94", f"## 全端发版文案\n{SHARED}\n## iOS 发版文档\n简短")
