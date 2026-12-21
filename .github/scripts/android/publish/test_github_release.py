"""覆盖初次发版、草稿续传和重跑时的来源校验，不调用线上接口。"""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from android.publish import github_release
from release.verify import github_release_files, sha256_file


class GitHubReleaseTest(unittest.TestCase):
    """用临时产物和模拟 GitHub 状态验证发布顺序与重跑行为。"""

    def setUp(self):
        """准备同批五份附件以及一份可被逐步补齐的草稿。"""
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.artifacts = Path(temp.name)
        self.repository = "owner/project"
        self.target = "a" * 40
        self.prepare_artifacts("v7.0.1-95-android")

    def prepare_artifacts(self, tag):
        """按指定发布范围生成附件名，模拟双端和 Android 单端使用各自的版本标签。"""
        self.tag = tag
        self.notes = "发版文案" * 8
        batch = self.tag + "-20261220-1230"
        (self.artifacts / "release-metadata.json").write_text(json.dumps({"tag": self.tag}), encoding="utf-8")
        (self.artifacts / "release-notes.txt").write_text(self.notes + "\n", encoding="utf-8")
        (self.artifacts / "SHA256SUMS").write_text("".join(f"hash  {name}\n" for name in (
            f"CyxbsMobile-{batch}.Apk", f"proguardMapping-{batch}.txt", f"AppNav-{batch}.md")), encoding="utf-8")
        self.files = github_release_files(self.artifacts, self.tag)
        for file in self.files.values():
            file.write_bytes(file.name.encode())
        self.release = dict(id=7, tag_name=self.tag, name=self.tag, target_commitish=self.target,
                            body="## Android\n\n" + self.notes, draft=True, prerelease=False, assets=[])
        self.calls = []

    def asset(self, name, asset_id):
        """生成 GitHub 对应附件上传成功时返回的摘要。"""
        return dict(name=name, id=asset_id, state="uploaded", size=self.files[name].stat().st_size,
                    digest=f"sha256:{sha256_file(self.files[name])}")

    def run_publish(self, existing=True):
        """记录 GitHub 写入，模拟 REST 状态和上传后的文件摘要。"""
        def api(path, *args):
            """修改模拟草稿，公开之前必须已上传全部附件。"""
            if path.endswith("?per_page=100"):
                return [[self.release] if existing else []]
            if "DELETE" in args:
                asset_id = int(path.rsplit("/", 1)[1])
                self.release["assets"] = [asset for asset in self.release["assets"] if asset["id"] != asset_id]
            if "PATCH" in args:
                self.assertEqual({asset["name"] for asset in self.release["assets"]}, self.files.keys())
                self.release["draft"] = False
            if args:
                self.calls.append((path, args))
            return self.release

        def upload(command, check):
            """模拟 gh 上传附件，并确保没有覆盖已存在的文件。"""
            self.assertTrue(check)
            self.assertNotIn("--clobber", command)
            for i, filename in enumerate(command[4:-2], 100):
                name = Path(filename).name
                self.assertNotIn(name, {asset["name"] for asset in self.release["assets"]})
                self.release["assets"].append(self.asset(name, i))
                self.calls.append(("upload", name))

        with patch.object(github_release, "gh_api", api), patch.object(github_release, "verify_tag"), \
                patch.object(github_release.subprocess, "run", upload):
            github_release.publish(self.repository, self.artifacts, self.target)

    def test_fresh_release_and_rerun(self):
        """首次创建草稿后公开，完整版本重跑时不再写入。"""
        self.run_publish(existing=False)
        self.assertIn("POST", self.calls[0][1])
        self.assertIn("body=## Android\n\n" + self.notes, self.calls[0][1])
        self.assertIn("PATCH", self.calls[-1][1])
        self.calls.clear()
        self.run_publish()
        self.assertEqual(self.calls, [])

    def test_dual_release_after_ios_approval(self):
        """首发只有 Android，iOS 补齐后重跑不覆盖正文，Android 文案变更仍拒绝发布。"""
        self.prepare_artifacts("v7.0.1-95")
        self.run_publish(existing=False)
        self.assertIn("body=## Android\n\n" + self.notes, self.calls[0][1])
        self.release["body"] += "\n\n## iOS\n\n" + "苹果文案" * 8
        self.release["assets"].append({"name": "iOS-dSYM-v7.0.1-95-Build76-20261220-1330.zip"})
        self.calls.clear()
        self.run_publish()
        self.assertEqual(self.calls, [])
        self.release["body"] = self.release["body"].replace(self.notes, self.notes + "变更")
        with self.assertRaisesRegex(ValueError, "更新内容"):
            self.run_publish()

    def test_resume_draft(self):
        """保留已上传文件，移除同名空占位文件并补齐草稿。"""
        first, second, *_ = self.files
        self.release["assets"] = [self.asset(first, 1), dict(name=second, id=2, state="starter", size=0)]
        self.run_publish()
        self.assertEqual(self.calls[0], ("repos/owner/project/releases/assets/2", ("--method", "DELETE")))
        self.assertEqual({name for action, name in self.calls if action == "upload"}, self.files.keys() - {first})
        self.assertFalse(self.release["draft"])

    def test_reject_conflicting_draft(self):
        """草稿关联不同提交或已经上传的附件摘要不一致时停止，无远端写入。"""
        self.release["target_commitish"] = "b" * 40
        with self.assertRaisesRegex(ValueError, "目标提交"):
            self.run_publish()
        self.release["target_commitish"] = self.target
        self.release["assets"] = [dict(self.asset(next(iter(self.files)), 1), digest="sha256:wrong")]
        with self.assertRaisesRegex(ValueError, "哈希不匹配"):
            self.run_publish()
        self.assertEqual(self.calls, [])


if __name__ == "__main__":
    unittest.main()
