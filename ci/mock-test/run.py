#!/usr/bin/env python3
"""启动临时 HTTP 后端，运行 Android 或 iOS 模拟器上的 Mock 测试。"""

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
                "-Pcyxbs.ciReleaseX86_64=true",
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
            check=True,
        )
        print(result.stdout, end="", flush=True)
        # adb 有时在用例失败时仍返回 0，检查 AndroidJUnitRunner 的最终结果。
        if not any(line.strip() == "OK (1 test)" for line in result.stdout.splitlines()):
            raise SystemExit(1)
    finally:
        subprocess.run([*adb, "reverse", "--remove", endpoint], check=False)


def run_ios(base_url, student, destination, derived_data):
    """通过 xcodebuild 将环境变量交给 UI 测试进程，由用例启动被测 App。"""
    subprocess.run(
        [
            "xcodebuild", "-workspace", str(IOS_WORKSPACE),
            "-scheme", "CyxbsMockTests", "-destination", destination,
            "-derivedDataPath", derived_data, "-parallel-testing-enabled", "NO", "test",
        ],
        cwd=IOS_WORKSPACE.parent,
        env={
            **os.environ,
            "TEST_RUNNER_CYXBS_MOCK_TEST_BASE_URL": base_url,
            "TEST_RUNNER_CYXBS_MOCK_TEST_STUDENT": student,
        },
        check=True,
    )


def main():
    """分配独立端口并管理测试服务生命周期，保留子进程的退出码。"""
    parser = argparse.ArgumentParser(description=__doc__)
    platform = parser.add_subparsers(dest="platform", required=True)
    android = platform.add_parser("android", help="使用 pro Release 包在 Android 测试模拟器跑课表用例")
    android.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"))
    android.add_argument("--app-apk", type=Path, help="复用已构建的 pro Release APK")
    android.add_argument("--test-apk", type=Path, help="复用已构建的独立测试 APK")
    ios = platform.add_parser("ios", help="用正式 target 的 Release 模拟器包跑课表测试")
    ios.add_argument("--destination", required=True, help="xcodebuild 测试目标，例如 id=<模拟器 UUID>")
    ios.add_argument("--derived-data", help="可选的 DerivedData 目录，便于保留日志和重复构建")
    serve = platform.add_parser("serve", help="只启动临时后端，供 Xcode Cloud 的测试阶段使用")
    serve.add_argument("--port", type=int, required=True)
    serve.add_argument("--fixture", type=Path, required=True)
    args = parser.parse_args()

    if args.platform == "serve":
        fixture = json.loads(args.fixture.read_text(encoding="utf-8"))
        with ThreadingHTTPServer(("127.0.0.1", args.port), request_handler(fixture["responses"])) as server:
            server.serve_forever()
        return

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
                run_ios(base_url, student, args.destination, args.derived_data)
            else:
                with TemporaryDirectory(prefix="cyxbs-mock-test-") as path:
                    run_ios(base_url, student, args.destination, path)
        except subprocess.CalledProcessError as error:
            raise SystemExit(error.returncode) from None
        finally:
            server.shutdown()
            worker.join()


if __name__ == "__main__":
    main()
