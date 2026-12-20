"""在受保护的 release 工作流里核对签名申请。只使用 GitHub 返回的身份和产物记录。"""

import json
import os
import subprocess

from release.pr import parse_release_pr


def api(path, token):
    """凭据只传给 gh，不传给后续 APK 工具，也不把私密团队查询结果打印到日志。"""
    env = {"PATH": os.environ["PATH"], "HOME": os.environ["HOME"], "GH_TOKEN": token}
    result = subprocess.run(["gh", "api", path], env=env, capture_output=True, text=True)
    if result.returncode:
        raise ValueError("无法核实签名请求，请检查运行记录及 GitHub App 的团队读取权限")
    return json.loads(result.stdout)


def validate_source(repo, pr, run, event, sha, actor):
    """仅允许同仓库、同一次 PR 运行的最新代码。手动传入分支或其他工作流的产物无效。"""
    head, base = pr["head"], pr["base"]
    if (base["repo"]["full_name"] != repo or base["ref"] != "release"
            or head["repo"]["full_name"] != repo or head["ref"] not in ("develop", "release-test")
            or run["event"] != "pull_request" or run["path"] != ".github/workflows/release-candidate.yml"
            or run["head_repository"]["full_name"] != repo
            or run["head_branch"] != head["ref"] or run["head_sha"] != head["sha"]):
        raise ValueError("签名请求与发版 PR 的来源仓库、工作流或提交不符")
    if (event != "workflow_dispatch" or actor != "github-actions[bot]"
            or pr["state"] != "open" or pr["draft"] or base["sha"] != sha
            or run["status"] != "in_progress"
            or not any(item["number"] == pr["number"] for item in run["pull_requests"])):
        raise ValueError("只接受当前 release 基线上的活动发版 PR 自动触发签名")
    plan = parse_release_pr(pr["title"], pr["body"])
    if not plan["android"]:
        raise ValueError("仅发 iOS 的 PR 不可申请 Android 签名")
    return plan


def main():
    """核对实际发起人、代码来源和附件，输出唯一的 GitHub 产物 ID 和预期版本。"""
    repo = os.environ["GITHUB_REPOSITORY"]
    token = os.environ["GH_TOKEN"]
    event, sha = os.environ["GITHUB_EVENT_NAME"], os.environ["GITHUB_SHA"]
    pr = api(f"repos/{repo}/pulls/{int(os.environ['PR_NUMBER'])}", token)
    run = api(f"repos/{repo}/actions/runs/{int(os.environ['SOURCE_RUN'])}", token)
    plan = validate_source(repo, pr, run, event, sha, os.environ["GITHUB_TRIGGERING_ACTOR"])
    # PR 更新或重跑时，作者、原始发起人和本次触发人都必须是团队的有效成员。
    users = {user["login"] for user in (pr["user"], run["actor"], run["triggering_actor"])}
    for user in users:
        member = api(f"orgs/{repo.split('/')[0]}/teams/multiplatform/memberships/{user}",
                     os.environ["TEAM_TOKEN"])
        if member["state"] != "active":
            raise ValueError("发版 PR 的作者或触发人未获团队授权")
    # 产物名称固定，调用方不能指定下载地址。按不可变的 ID 下载，避免重跑时串包。
    artifacts = api(f"repos/{repo}/actions/runs/{run['id']}/artifacts?name=android-sign-input", token)
    ids = [item["id"] for item in artifacts["artifacts"] if item["name"] == "android-sign-input" and not item["expired"]]
    if len(ids) != 1:
        raise ValueError("待签名 APK 缺失、过期或不唯一")
    with open(os.environ["GITHUB_OUTPUT"], "a") as out:
        print(f"artifact_id={ids[0]}", file=out)
        print(f"tag={plan['tag']}", file=out)


if __name__ == "__main__":
    main()
