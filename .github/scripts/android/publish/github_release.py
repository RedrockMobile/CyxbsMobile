"""从已验证的 Android 候选产物发布 GitHub Release，支持续传同一版本的草稿。"""

import argparse
import json
import os
import subprocess
from pathlib import Path

from release.verify import android_release_body, verify_github_release


def gh_api(path: str, *args: str):
    """调用当前受保护任务的 GitHub API，网络或权限失败时直接停止。"""
    result = subprocess.check_output(["gh", "api", path, *args], text=True)
    return json.loads(result) if result.strip() else None


def verify_tag(tag: str, target: str) -> None:
    """已有标签必须指向本次提交。注解标签按最终指向的提交核对。"""
    ref = f"refs/tags/{tag}"
    result = subprocess.check_output(["git", "ls-remote", "--tags", "origin", ref, f"{ref}^{{}}"], text=True)
    refs = {name: sha for sha, name in (line.split() for line in result.splitlines())}
    actual = refs.get(f"{ref}^{{}}", refs.get(ref))
    if actual and actual != target:
        raise ValueError(f"标签 {tag} 已指向其他提交，停止发布")


def publish(repository: str, artifacts: Path, target: str) -> None:
    """查询已有版本，复用已发布的完整 Release，或把匹配的草稿补齐后发布。"""
    tag = json.loads((artifacts / "release-metadata.json").read_text(encoding="utf-8"))["tag"]
    path = f"repos/{repository}/releases"
    # 按 tag 查询的 REST 接口只返回已发布的 Release。列表可同时找到上次遗留的草稿。
    pages = gh_api(f"{path}?per_page=100", "--paginate", "--slurp")
    matches = [item for page in pages for item in page if item["tag_name"] == tag]
    if len(matches) > 1:
        raise ValueError(f"存在多个标签为 {tag} 的 Release，请先核对对应的草稿")
    verify_tag(tag, target)
    if matches:
        release = matches[0]
    else:
        notes = android_release_body(artifacts)
        release = gh_api(
            path, "--method", "POST", "-f", f"tag_name={tag}", "-f", f"name={tag}",
            "-f", f"target_commitish={target}", "-f", f"body={notes}", "-F", "draft=true",
        )
    missing = verify_github_release(release, artifacts, target, allow_draft=True)
    if not release["draft"]:
        return

    # 只移除本次草稿里 GitHub 因上传中断留下的同名空占位附件，已传好的文件保持原样。
    missing_names = {file.name for file in missing}
    for asset in release["assets"]:
        if asset["name"] in missing_names:
            gh_api(f"{path}/assets/{asset['id']}", "--method", "DELETE")
    if missing:
        subprocess.run(["gh", "release", "upload", tag, *(str(file) for file in missing), "--repo", repository], check=True)

    # 重新读附件摘要。所有文件匹配后才公开 Release，并将 Android 包设为 Latest。
    release_path = f"{path}/{release['id']}"
    draft = gh_api(release_path)
    if verify_github_release(draft, artifacts, target, allow_draft=True):
        raise ValueError(f"GitHub 草稿 {tag} 的附件尚未上传完整")
    if draft["draft"]:
        verify_tag(tag, target)
        published = gh_api(release_path, "--method", "PATCH", "-F", "draft=false", "-f", "make_latest=true")
        verify_github_release(published, artifacts, target)


def main() -> None:
    """从发版任务接收原候选目录，使用已回写的正式版本提交创建标签。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--artifacts", type=Path, required=True)
    args = parser.parse_args()
    target = (args.artifacts / "release-commit.sha").read_text(encoding="utf-8").strip()
    try:
        publish(os.environ["GITHUB_REPOSITORY"], args.artifacts, target)
    except ValueError as error:
        raise SystemExit(str(error)) from None


if __name__ == "__main__":
    main()
