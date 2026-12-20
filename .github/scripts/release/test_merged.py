"""模拟 GitHub 的提交关联和 PR 详情，验证受保护分支的发版入口。"""

import unittest
from unittest.mock import Mock

from release.merged import find_merged_pr, release_targets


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
        self.pr["body"] = "本次更新说明" * 8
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
