#!/usr/bin/env python3
"""构建 iOS 测试包，或启动临时 HTTP 后端执行 Android、iOS 模拟器测试。"""

import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
from threading import Thread
from urllib.parse import urlsplit


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
IOS_WORKSPACE = ROOT / "cyxbs-applications/pro/iosApp/CyxbsMobile2019_iOS.xcworkspace"
ANDROID_TEST_PROJECT = HERE / "android"


def request_handler(responses):
    """把 fixture 按 HTTP 方法和路径提供给原有客户端，检查配置的表单字段。"""

    class MockRequestHandler(BaseHTTPRequestHandler):
        """按场景数据响应 GET 和 POST 请求。"""

        def respond(self):
            """返回匹配的固定 JSON，缺少路由或请求参数时返回对应错误。"""
            path = urlsplit(self.path).path
            route = responses.get(f"{self.command} {path}")
            if path == "/health" and self.command == "GET":
                status, body = 200, {"status": "ok"}
            elif route is None:
                status, body = 404, {"info": f"Mock 未配置该请求：{self.command} {path}"}
            else:
                content = self.rfile.read(int(self.headers.get("Content-Length", "0")))
                fields = route.get("requestContains", [])
                if any(field.encode() not in content for field in fields):
                    status, body = 400, {"info": "Mock 请求参数不匹配"}
                else:
                    status, body = 200, route["body"]

            encoded = json.dumps(body, ensure_ascii=False).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(encoded)))
            self.end_headers()
            self.wfile.write(encoded)

        do_GET = respond
        do_POST = respond

    return MockRequestHandler


def run_android(base_url, port, student, serial, app_apk, test_apk):
    """安装 pro Release 和独立测试 APK，然后在重置的模拟器上执行用例。"""
    adb = ["adb", "-s", serial] if serial else ["adb"]
    serial = subprocess.check_output([*adb, "get-serialno"], text=True).strip()
    if not serial.startswith("emulator-"):
        raise SystemExit("请指定 Android 测试模拟器，此命令会清空 pro App 的数据")
    adb = ["adb", "-s", serial]
    if app_apk is None:
        subprocess.run(
            [
                "./gradlew",
                ":cyxbs-applications:pro:assembleRelease",
                "--no-configuration-cache",
            ],
            cwd=ROOT,
            check=True,
        )
        app_apk = ROOT / "cyxbs-applications/pro/build/outputs/apk/release/pro-release.apk"
    if test_apk is None:
        subprocess.run(
            ["./gradlew", "-p", str(ANDROID_TEST_PROJECT), "assembleDebug"],
            cwd=ROOT,
            check=True,
        )
        test_apk = ANDROID_TEST_PROJECT / "build/outputs/apk/debug/cyxbs-mock-android-debug.apk"

    if app_apk.suffix == ".apk":
        subprocess.run([*adb, "install", "-r", str(app_apk)], check=True)
    else:
        # 发版 CI 的下载产物使用 .Apk 扩展名，adb install 需要小写扩展名。
        with TemporaryDirectory(prefix="cyxbs-mock-apk-") as directory:
            install_path = Path(directory) / "pro-release.apk"
            shutil.copyfile(app_apk, install_path)
            subprocess.run([*adb, "install", "-r", str(install_path)], check=True)
    subprocess.run([*adb, "install", "-r", "-t", str(test_apk)], check=True)
    subprocess.run([*adb, "shell", "pm", "clear", "com.mredrock.cyxbs"], check=True)

    endpoint = f"tcp:{port}"
    subprocess.run([*adb, "reverse", "--no-rebind", endpoint, endpoint], check=True)
    try:
        result = subprocess.run(
            [
                *adb, "shell", "am", "instrument", "-w",
                "-e", "mockTestBaseUrl", base_url,
                "-e", "mockTestStudent", student,
                "-e", "class", "com.cyxbs.ci.mock.CourseFlowTest",
                "com.mredrock.cyxbs.mocktest/com.cyxbs.ci.mock.MockTestRunner",
            ],
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            # 进程异常退出时也要先输出 instrumentation 的原始错误。
            check=False,
        )
        print(result.stdout, end="", flush=True)
        result.check_returncode()
        # adb 有时在用例失败时仍返回 0，检查 AndroidJUnitRunner 的最终结果。
        if not any(line.strip() == "OK (1 test)" for line in result.stdout.splitlines()):
            raise SystemExit(1)
    finally:
        subprocess.run([*adb, "reverse", "--remove", endpoint], check=False)


def run_ios(args, derived_data, base_url=None, student=None):
    """按指定动作构建或测试同一 Release Scheme。分步执行时两次必须共用模拟器和 DerivedData。"""
    env = os.environ.copy()
    # 日志会作为 CI 附件保存，隐藏脚本环境变量。构建时保留各项耗时供排查。
    build_options = ["-hideShellScriptEnvironment"]
    if args.action != "test-without-building":
        build_options.append("-showBuildTimingSummary")
    if args.action == "build-for-testing" and env.get("GITHUB_ACTIONS") == "true":
        # 只覆盖 GitHub 的 ARM64 模拟器。Podfile 默认会额外编译 Intel 架构。
        build_options.extend([
            "ARCHS=arm64", "ONLY_ACTIVE_ARCH=YES",
            "COMPILATION_CACHE_ENABLE_CACHING=YES",
            "COMPILATION_CACHE_ENABLE_DIAGNOSTIC_REMARKS=YES",
            "CYXBS_GRADLE_PROFILE=YES",
        ])
    if args.action != "build-for-testing":
        # Xcode 去掉 TEST_RUNNER_ 前缀后，将本次服务地址和学号传给 XCUITest。
        env["TEST_RUNNER_CYXBS_MOCK_TEST_BASE_URL"] = base_url
        env["TEST_RUNNER_CYXBS_MOCK_TEST_STUDENT"] = student
    subprocess.run(
        [
            "xcodebuild", "-workspace", str(IOS_WORKSPACE),
            "-scheme", "CyxbsMockTests", "-configuration", "Release",
            "-destination", args.destination,
            "-derivedDataPath", derived_data, "-parallel-testing-enabled", "NO", *build_options, args.action,
        ],
        cwd=IOS_WORKSPACE.parent,
        env=env,
        check=True,
    )


def main():
    """选择构建或测试动作，仅在执行用例时启动临时后端。"""
    parser = argparse.ArgumentParser(description=__doc__)
    platform = parser.add_subparsers(dest="platform", required=True)
    android = platform.add_parser("android", help="使用 pro Release 包在 Android 测试模拟器跑课表用例")
    android.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"))
    android.add_argument("--app-apk", type=Path, help="复用已构建的 pro Release APK")
    android.add_argument("--test-apk", type=Path, help="复用已构建的独立测试 APK")
    ios = platform.add_parser("ios", help="用正式 target 的 Release 模拟器包跑课表测试")
    ios.add_argument("--destination", required=True, help="xcodebuild 测试目标，例如 id=<模拟器 UUID>")
    ios.add_argument("--action", choices=("test", "build-for-testing", "test-without-building"),
                     default="test", help="默认构建并测试，CI 分两步执行")
    ios.add_argument("--derived-data", help="分步构建和测试时共用的 DerivedData 目录")
    args = parser.parse_args()

    if args.platform == "ios" and args.action != "test":
        if not args.derived_data:
            ios.error("分步执行时须通过 --derived-data 指定同一构建目录")
        # 构建阶段不需要测试数据或 HTTP 服务，直接生成应用和 UI 测试包。
        if args.action == "build-for-testing":
            return run_ios(args, args.derived_data)

    fixture = json.loads((HERE / "fixtures/course.json").read_text(encoding="utf-8"))
    with ThreadingHTTPServer(("127.0.0.1", 0), request_handler(fixture["responses"])) as server:
        worker = Thread(target=server.serve_forever, daemon=True)
        worker.start()
        host, port = server.server_address
        base_url = f"http://{host}:{port}"
        student = fixture["studentNumber"]
        try:
            if args.platform == "android":
                run_android(base_url, port, student, args.serial, args.app_apk, args.test_apk)
            elif args.derived_data:
                run_ios(args, args.derived_data, base_url, student)
            else:
                with TemporaryDirectory(prefix="cyxbs-mock-test-") as path:
                    run_ios(args, path, base_url, student)
        finally:
            server.shutdown()
            worker.join()


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as error:
        raise SystemExit(error.returncode) from None
