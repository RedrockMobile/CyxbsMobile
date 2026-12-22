"""模拟 GitHub 的提交关联和 PR 详情，验证受保护分支的发版入口。"""

import unittest
from unittest.mock import Mock

from release.merged import find_merged_pr, recovery_pr, release_targets
from release.pr import parse_release_pr


class MergedReleaseTest(unittest.TestCase):
    """针对一次真实合并决定发布范围，覆盖自动回写与联调分支。"""

    def setUp(self):
        """模拟 #659 的同步请求，区分 PR 源提交和合入提交。"""
        self.repo = "owner/app"
        repo = {"full_name": self.repo}
        self.pr = {
            "number": 659, "title": "sync-release", "body": None, "state": "closed",
            "merged": True, "merged_at": "2026-12-20T04:44:12Z", "merge_commit_sha": "merge",
            "head": {"ref": "develop", "sha": "source", "repo": repo},
            "base": {"ref": "release", "repo": repo},
            "user": {"login": "author"}, "merged_by": {"login": "merger"},
        }

    def test_sync_only(self):
        """合入 release 只同步；同一提交快进到 develop 时不得触发外测。"""
        api = Mock(side_effect=[[self.pr], self.pr, [self.pr]])
        pr = find_merged_pr(self.repo, "release", "merge", api)
        self.assertEqual(release_targets(pr), {"sync_only": True})
        self.assertIsNone(find_merged_pr(self.repo, "develop", "merge", api))

    def test_unrelated_push(self):
        """忽略普通推送、旧提交和外仓，拒绝歧义及 PR 详情不符的记录。"""
        fork = {**self.pr, "head": {"repo": {"full_name": "fork/app"}}}
        api = Mock(side_effect=[[], [self.pr], [fork], [self.pr, self.pr], [self.pr], {**self.pr, "merged": False}])
        for sha in ("merge", "old", "merge"):
            self.assertIsNone(find_merged_pr(self.repo, "release", sha, api))
        for _ in range(2):
            self.assertRaises(ValueError, find_merged_pr, self.repo, "release", "merge", api)

    def test_platforms(self):
        """平台后缀决定哪些任务能读发布凭据，联调和补发不能越权。"""
        self.pr["body"] = "## Android\n" + "安卓文案" * 8 + "\n## iOS\n" + "苹果文案" * 8
        for suffix, android, ios in [("", True, True), ("-android", True, False), ("-ios", False, True)]:
            self.pr["title"] = "v7.0.1-95" + suffix
            self.assertEqual(release_targets(self.pr), {"android": android, "ios": ios})
        self.pr["head"]["ref"] = "ios-fix/pr42_7.0.1_95"
        self.assertEqual(release_targets(self.pr), {"android": False, "ios": True})
        self.pr["title"] = "v7.0.1-95"
        self.assertRaises(ValueError, release_targets, self.pr)
        self.pr["head"]["ref"] = "release-test"
        for title in ("v7.0.1-95", "sync-release"):
            self.pr["title"] = title
            self.assertRaises(ValueError, release_targets, self.pr)

    def test_recovery(self):
        """只能从 release 恢复已合入的 iOS 归档，拒绝其他 PR 和任意输入。"""
        def recover(ref="refs/heads/release", number="659", build="18"):
            api = Mock(side_effect=[self.pr, [self.pr], self.pr])
            return recovery_pr(self.repo, ref, number, build, api)

        self.assertRaises(ValueError, recover)
        self.pr.update(title="v7.1.0-95-android", body="## Android\n" + "安卓文案" * 8)
        self.assertRaises(ValueError, recover)
        self.pr.update(title="v7.1.0-95-ios", body="## iOS\n" + "苹果文案" * 8)
        self.assertEqual(recover()["number"], 659)
        self.assertRaises(ValueError, recover, ref="refs/heads/develop")
        self.assertRaises(ValueError, recover, number="660")
        self.assertRaises(ValueError, recover, build="#18")
        self.pr["merged"] = False
        self.assertRaises(ValueError, recover)

    def test_platform_notes(self):
        """双端不能共用未分段的正文，单端忽略未选中的文案，已打开的 PR 可沿用原平台标题。"""
        android, ios = "安卓文案" * 8, "苹果文案" * 8
        title = "v7.1.0-95"
        body = f"## Android\n{android}\n## iOS\n{ios}"
        plan = parse_release_pr(title, body)
        self.assertEqual((plan["android"], plan["ios"]), (android, ios))
        old = body.replace("Android", "Android 单独发版文案（可选）").replace("iOS", "iOS 单独发版文案（可选）")
        self.assertEqual(parse_release_pr(title, old), plan)
        self.assertEqual(parse_release_pr(title + "-android", body.replace(ios, "短"))["ios"], None)
        self.assertEqual(parse_release_pr(title + "-ios", f"## iOS\n{ios}")["ios"], ios)
        for invalid in (android, f"## 通用发版文案\n{android}", f"## iOS\n{ios}",
                        f"## Android\n{android}\n## iOS\n<!-- 提示 -->", body + f"\n## iOS\n{ios}"):
            with self.subTest(body=invalid):
                self.assertRaises(ValueError, parse_release_pr, title, invalid)
