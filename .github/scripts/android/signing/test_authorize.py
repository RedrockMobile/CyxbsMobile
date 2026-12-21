"""离线核对签名授权。运行时将 .github/scripts 加到 PYTHONPATH。"""

import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from android.signing import authorize


class SigningRequestTest(unittest.TestCase):
    """模拟 GitHub 服务端记录，不依赖组织权限，也不加载真实凭据。"""

    def setUp(self):
        """准备同一发版 PR 的作者、首次触发人和重跑人，分别验证成员资格。"""
        self.repo = "owner/project"
        repo = {"full_name": self.repo}
        self.pr = {
            "number": 42, "state": "open", "draft": False, "user": {"login": "author"},
            "title": "v7.0.1-95", "body": "## Android\n" + "安卓文案" * 10 + "\n## iOS\n" + "苹果文案" * 10,
            "base": {"repo": repo, "ref": "release", "sha": "base"},
            "head": {"repo": repo, "ref": "develop", "sha": "head"},
        }
        self.run = {
            "id": 123, "event": "pull_request", "path": ".github/workflows/release-candidate.yml",
            "head_repository": repo, "head_branch": "develop", "head_sha": "head",
            "pull_requests": [{"number": 42}], "status": "in_progress",
            "actor": {"login": "actor"}, "triggering_actor": {"login": "rerunner"},
        }

    def test_source(self):
        """仅签双端和 Android 发版包，不允许同步、iOS、过期提交或手动请求借用签名。"""
        def validate(actor="github-actions[bot]"):
            """模拟从受保护分支收到的签名请求。"""
            return authorize.validate_source(self.repo, self.pr, self.run, "workflow_dispatch", "base", actor)

        self.assertEqual(validate()["tag"], "v7.0.1-95")
        self.pr["head"]["ref"] = self.run["head_branch"] = "release-test"
        self.pr["title"] = "v7.0.1-95-android"
        self.assertEqual(validate()["tag"], self.pr["title"])
        self.assertRaises(ValueError, validate, "manual")
        for record, field, value in (
            (self.pr, "title", "sync-release"), (self.pr, "title", "v7.0.1-95-ios"),
            (self.pr["head"], "repo", {"full_name": "other/project"}), (self.pr, "draft", True),
            (self.run, "path", ".github/workflows/main.yml"), (self.run, "head_sha", "old"),
            (self.run, "pull_requests", [{"number": 43}]), (self.run, "status", "completed"),
        ):
            with self.subTest(field=field, value=value), patch.dict(record, {field: value}):
                self.assertRaises(ValueError, validate)

    def test_membership_and_artifact(self):
        """任何一个人缺少资格或附件已过期时都不能把产物 ID 交给签名机。"""
        with TemporaryDirectory() as tmp:
            output = Path(tmp, "output")
            env = dict(GITHUB_REPOSITORY=self.repo, GH_TOKEN="repo", TEAM_TOKEN="team", PR_NUMBER="42",
                       GITHUB_SHA="base", GITHUB_TRIGGERING_ACTOR="github-actions[bot]", SOURCE_RUN="123",
                       GITHUB_EVENT_NAME="workflow_dispatch", GITHUB_OUTPUT=str(output))
            artifact = {"id": 7, "name": "android-sign-input", "expired": False}
            responses = {
                "repos/owner/project/pulls/42": self.pr, "repos/owner/project/actions/runs/123": self.run,
                "repos/owner/project/actions/runs/123/artifacts?name=android-sign-input": {"artifacts": [artifact]},
            }
            members = {"author": "active", "actor": "active", "rerunner": "active"}

            def api(path, token):
                """校验只有成员查询才会带组织令牌。"""
                if path.startswith("orgs/owner/teams/multiplatform/memberships/"):
                    self.assertEqual(token, "team")
                    return {"state": members[path.split("/")[-1]]}
                self.assertEqual(token, "repo")
                return responses[path]

            with patch.dict(os.environ, env), patch.object(authorize, "api", api):
                for login in members.copy():
                    with patch.dict(members, {login: "pending"}):
                        self.assertRaises(ValueError, authorize.main)
                with patch.dict(artifact, expired=True):
                    self.assertRaises(ValueError, authorize.main)
                self.assertFalse(output.exists())
                authorize.main()
                self.assertEqual(output.read_text(), "artifact_id=7\ntag=v7.0.1-95\n")
