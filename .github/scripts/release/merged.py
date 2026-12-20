"""受保护分支收到 push 后，按本次提交找回合入的 PR，再决定允许执行哪些任务。"""

import json
import os
import subprocess

from release.pr import parse_release_pr


def find_merged_pr(repo, branch, sha, api):
    """仅接受目标分支、仓库和合入 SHA 完全相同的 PR。普通推送和自动回写没有匹配项。"""
    matches = [
        pr for pr in api(f"repos/{repo}/commits/{sha}/pulls")
        if pr["merge_commit_sha"] == sha and pr["merged_at"] and pr["base"]["ref"] == branch
        and pr["base"]["repo"]["full_name"] == repo and (pr["head"]["repo"] or {}).get("full_name") == repo
    ]
    if not matches:
        return None
    if len(matches) != 1:
        raise ValueError("无法唯一确定本次合入的 PR")
    # 提交关联列表缺少 merged_by，冲突通知需要从 PR 详情读取实际合并人。
    pr = api(f"repos/{repo}/pulls/{matches[0]['number']}")
    if (not pr["merged"] or pr["merge_commit_sha"] != sha or pr["base"]["ref"] != branch
            or pr["head"]["sha"] != matches[0]["head"]["sha"]):
        raise ValueError("PR 详情与合入提交不符")
    # 只向下游传递核验、版本解析和通知必需的数据，避免重复传递整份仓库对象。
    return {
        **{key: pr[key] for key in ("number", "title", "state", "merged", "merged_at", "merge_commit_sha")},
        "body": pr["body"] if branch == "release" else None,
        "base": {"ref": branch},
        "head": {"ref": pr["head"]["ref"], "sha": pr["head"]["sha"], "repo": {"full_name": repo}},
        "user": {"login": pr["user"]["login"]}, "merged_by": {"login": pr["merged_by"]["login"]},
    }


def release_targets(pr):
    """同步、双端、单端沿用候选 PR 标题规则。联调分支即使被绕过审批合入也禁止发版。"""
    source = pr["head"]["ref"]
    if source == "develop" and pr["title"] == "sync-release":
        return {"sync_only": True}
    if source != "develop" and not source.startswith("ios-fix/"):
        raise ValueError("不允许此分支发布到 release")
    plan = parse_release_pr(pr["title"], pr["body"])
    if source != "develop" and plan["android"] is not None:
        raise ValueError("iOS 补发分支禁止发布 Android")
    return {"android": plan["android"] is not None, "ios": plan["ios"] is not None}


def api(path):
    """使用本次工作流的只读令牌，查询失败时直接停止，不将网络错误当成普通推送。"""
    return json.loads(subprocess.check_output(["gh", "api", path]))


def main():
    """只有实际合入才输出 PR。release 修改版本的机器人推送由工作流入口过滤。"""
    branch = os.environ["GITHUB_REF_NAME"]
    pr = find_merged_pr(os.environ["GITHUB_REPOSITORY"], branch, os.environ["GITHUB_SHA"], api)
    if not pr:
        if branch == "release":
            raise ValueError("release push 未找到本仓库对应的已合入 PR")
        print("跳过非 PR 合入的 develop 推送。")
        return
    targets = release_targets(pr) if branch == "release" else {}
    print(f"已核对 {branch} 合入 PR #{pr['number']}")
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
        for key, value in {"pr": pr, **targets}.items():
            print(f"{key}={json.dumps(value, ensure_ascii=False)}", file=output)


if __name__ == "__main__":
    main()
