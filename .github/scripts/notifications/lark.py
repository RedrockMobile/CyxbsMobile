"""飞书通知日常 PR 的开始状态、分项结果和下载地址。"""

import json
import os
from pathlib import Path
import sys
from urllib import request


CHAT_ID = "oc_8648209479f03f44c878f642c73d64d1"
CHECKS = {
    "build_android_download": "Android test 下载包",
    "build_android_pro": "Android pro 自动化测试包",
    "android_test": "Android 自动化",
    "ios_test": "iOS 自动化",
}
STATUS = {
    "success": "通过", "failure": "失败", "cancelled": "已取消", "skipped": "已跳过",
    "abandoned": "任务未能执行，请查看运行记录",
}


def post(path, payload, token=None):
    """调用飞书 API，失败时只记录错误码，避免在日志中暴露凭据。"""
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = request.Request(f"https://open.feishu.cn/open-apis/{path}",
                          data=json.dumps(payload).encode(), headers=headers)
    with request.urlopen(req, timeout=20) as response:
        result = json.load(response)
    if result["code"] != 0:
        raise RuntimeError(f"飞书接口 {path} 返回错误码 {result['code']}")
    return result


def build_message(pr, run_url, results):
    """开始时展示 PR 信息，结束时即使测试失败也保留可用的真机包链接。"""
    title = "掌邮 CI 开始检查"
    lines = [[{"tag": "a", "text": "查看 CI 运行记录", "href": run_url}]]
    if pr:
        lines.append([{"tag": "a", "text": pr["title"], "href": pr["html_url"]}])
        if pr.get("body"):
            lines.append([{"tag": "text", "text": pr["body"]}])
    if results is not None:
        passed = all(results[key]["result"] == "success" for key in CHECKS)
        title = "掌邮 CI 全部通过" if passed else "掌邮 CI 未通过"
        for key, name in CHECKS.items():
            state = results[key]["result"]
            # 未识别的状态保留 GitHub 原值，避免某一项异常导致整条通知丢失。
            lines.append([{"tag": "text", "text": f"{name}  {STATUS.get(state, state)}"}])
        apk_url = results["build_android_download"]["outputs"].get("apk_url")
        if apk_url:
            lines.append([{"tag": "a", "text": "下载 Android 测试包（15 天内有效）", "href": apk_url}])
    return {"post": {"zh_cn": {"title": title, "content": lines}}}


def main():
    """从 Actions 事件读取 PR，手动运行和未配置飞书的仓库也可执行检查。"""
    app_id = os.environ.get("LARK_BOT_APP_ID")
    secret = os.environ.get("LARK_BOT_APP_SECRET")
    if not app_id or not secret:
        print("未配置飞书机器人，跳过通知")
        return

    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text(encoding="utf-8"))
    url = f"{os.environ['GITHUB_SERVER_URL']}/{os.environ['GITHUB_REPOSITORY']}/actions/runs/{os.environ['GITHUB_RUN_ID']}"
    results = json.loads(os.environ["RESULTS"]) if sys.argv[1] == "finish" else None
    message = build_message(event.get("pull_request"), url, results)
    auth = post("auth/v3/tenant_access_token/internal/", {"app_id": app_id, "app_secret": secret})
    post("message/v4/send/", {"chat_id": CHAT_ID, "msg_type": "post", "content": message},
         auth["tenant_access_token"])


if __name__ == "__main__":
    main()
