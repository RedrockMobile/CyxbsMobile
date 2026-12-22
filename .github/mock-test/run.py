#!/usr/bin/env python3
"""构建和运行模拟器测试。仅 Android 更新组访问官网，其余分组使用临时 HTTP 后端。"""

import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
from tempfile import TemporaryDirectory
from threading import Thread
from urllib.parse import urlsplit

from scenarios import SUITES, make_plan
from schedules import Schedules


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
IOS_WORKSPACE = ROOT / "cyxbs-applications/pro/iosApp/CyxbsMobile2019_iOS.xcworkspace"
ANDROID_TEST_PROJECT = HERE / "android"


def request_handler(responses, plan):
    """把 fixture 按 HTTP 方法和路径提供给原有客户端，检查配置的表单字段。"""

    schedules = Schedules()

    class MockRequestHandler(BaseHTTPRequestHandler):
        """在同一端口处理应用请求和测试进程的场景指令。"""

        def respond(self):
            """日程变更走有状态的模拟后端，其他请求按方法和路径读取固定响应。"""
            path = urlsplit(self.path).path
            route = responses.get(f"{self.command} {path}")
            content = self.rfile.read(int(self.headers.get("Content-Length", "0")))
            if path == "/__test/plan" and self.command == "GET":
                status, body = 200, plan
            elif path.startswith("/__test/") and self.command == "POST":
                action = path.split("/")[-1]
                status, body = 200, schedules.control(action)
            elif (path == "/magipoke-todo/schedule" and self.command in ("POST", "PUT", "DELETE")) or (
                path == "/magipoke-todo/schedule/sync" and self.command == "POST"
            ):
                status, body = schedules.respond(json.loads(content), path.endswith("/sync"))
            elif path == "/health" and self.command == "GET":
                status, body = 200, {"status": "ok"}
            elif route is None:
                status, body = 404, {"info": f"Mock 未配置该请求：{self.command} {path}"}
            else:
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
        do_PUT = respond
        do_DELETE = respond

    return MockRequestHandler


def run_android_phase(adb, phase, extras=()):
    """按方法名运行一次 instrumentation，只有 Mock 组才传入临时后端和测试账号。"""
    print(f"Android UI · {phase}", flush=True)
    result = subprocess.run(
        [
            *adb, "shell", "am", "instrument", "-w",
            *extras,
            "-e", "class", f"com.cyxbs.ci.mock.AppFlowTest#{phase}",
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


def run_android(args, base_url=None, port=None, student=None, cases=()):
    """在独立模拟器安装同签名 APK，清空应用数据后启动线上更新或 Mock 测试。"""
    serial, app_apk, test_apk = args.serial, args.app_apk, args.test_apk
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

    if args.suite == "update":
        return run_android_phase(adb, "update")

    extras = ("-e", "mockTestBaseUrl", base_url, "-e", "mockTestStudent", student)
    endpoint = f"tcp:{port}"
    subprocess.run([*adb, "reverse", "--no-rebind", endpoint, endpoint], check=True)
    try:
        # Android 的 instrumentation 与 App 共进程。重新启动 Runner 保留 Room 和账号，模拟恢复联网后冷启动。
        phases = ("exercise", "recover", "merge") if "sync" in cases else ("exercise",)
        for phase in phases:
            run_android_phase(adb, phase, extras)
    finally:
        subprocess.run([*adb, "reverse", "--remove", endpoint], check=False)


def run_ios(args, derived_data, base_url=None, student=None, plan=None):
    """构建 Release 测试包，或把本次 Mock 服务地址、学号和场景计划传给 XCUITest。"""
    env = os.environ.copy()
    # 日志会作为 CI 附件保存，隐藏脚本环境变量。构建时保留各项耗时供排查。
    build_options = ["-hideShellScriptEnvironment"]
    if args.action != "test-without-building":
        build_options.append("-showBuildTimingSummary")
    if args.action == "build-for-testing" and env.get("GITHUB_ACTIONS") == "true":
        # 模拟器架构由主工程和 Podfile 统一指定，CI 额外开启编译缓存和耗时统计。
        build_options.extend([
            "COMPILATION_CACHE_ENABLE_CACHING=YES",
            "COMPILATION_CACHE_ENABLE_DIAGNOSTIC_REMARKS=YES",
            "CYXBS_GRADLE_PROFILE=YES",
            # 模拟器预热和 PR 构建共用 iOS 目标，避免为 Web 和 Desktop 解析依赖。
            "GRADLE_OPTS=-Dorg.gradle.project.kotlin.native.binary.enableReleaseBinaryCache=true "
            "-Dorg.gradle.project.kotlin.internal.native.enableReleaseBinaryCache=true "
            "-Dorg.gradle.project.cyxbs.multiplatform.ios=true "
            "-Dorg.gradle.project.cyxbs.multiplatform.web=false "
            "-Dorg.gradle.project.cyxbs.multiplatform.desktop=false",
        ])
        # 显式传给 Xcode 的 Kotlin 构建阶段，避免脚本环境过滤掉宿主机的只读依赖目录。
        if env.get("GRADLE_RO_DEP_CACHE"):
            build_options.append(f"GRADLE_RO_DEP_CACHE={env['GRADLE_RO_DEP_CACHE']}")
    if args.action != "build-for-testing":
        # Xcode 将这些参数传给测试进程。测试计划在宿主机生成，避免模拟器冷启动时再请求一次。
        env["TEST_RUNNER_CYXBS_MOCK_TEST_BASE_URL"] = base_url
        env["TEST_RUNNER_CYXBS_MOCK_TEST_STUDENT"] = student
        env["TEST_RUNNER_CYXBS_MOCK_TEST_PLAN"] = json.dumps(plan, separators=(",", ":"))
    if args.action == "test-without-building":
        # 构建机和测试机路径不同，xctestrun 使用相对于 Build/Products 的测试宿主和应用。
        workdir = Path(derived_data).resolve() / "Build/Products"
        test_run, = workdir.glob("CyxbsMockTests_*.xctestrun")
        target = ["-xctestrun", str(test_run)]
    else:
        workdir = IOS_WORKSPACE.parent
        target = ["-workspace", str(IOS_WORKSPACE), "-scheme", "CyxbsMockTests",
                  "-configuration", "Release", "-derivedDataPath", str(Path(derived_data).resolve())]
    command = ["xcodebuild", *target, "-destination", args.destination,
               "-parallel-testing-enabled", "NO", *build_options]
    if args.action == "test-without-building" and env.get("GITHUB_ACTIONS") == "true":
        from ios_diagnostics import run_ios_test
        return run_ios_test(command, workdir, env, Path(derived_data).resolve())
    subprocess.run([*command, args.action], cwd=workdir, env=env, check=True)


def main():
    """选择构建或测试动作，仅在执行用例时启动临时后端。"""
    parser = argparse.ArgumentParser(description=__doc__)
    platform = parser.add_subparsers(dest="platform", required=True)
    android = platform.add_parser("android", help="使用 pro Release 包在 Android 模拟器运行 UI 测试")
    android.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"))
    android.add_argument("--app-apk", type=Path, help="复用已构建的 pro Release APK")
    android.add_argument("--test-apk", type=Path, help="复用已构建的独立测试 APK")
    ios = platform.add_parser("ios", help="用正式 target 的 Release 模拟器包运行 UI 测试")
    ios.add_argument("--destination", required=True, help="xcodebuild 测试目标，例如 id=<模拟器 UUID>")
    ios.add_argument("--action", choices=("test", "build-for-testing", "test-without-building"),
                     default="test", help="默认构建并测试，CI 分两步执行")
    ios.add_argument("--derived-data", help="构建输出目录或测试包解压后的 DerivedData 目录")
    for command in (android, ios):
        suites = [*SUITES, "update"] if command is android else SUITES
        command.add_argument("--suite", choices=suites, default="all", help="默认运行全部 Mock 场景，Android 线上更新单独指定 update")
        command.add_argument("--seed", type=int, help="复现课表长按选区")
    args = parser.parse_args()

    if args.platform == "ios" and args.action != "test":
        if not args.derived_data:
            ios.error("分步执行时须通过 --derived-data 指定构建产物目录")
        # 构建阶段不需要测试数据或 HTTP 服务，直接生成应用和 UI 测试包。
        if args.action == "build-for-testing":
            return run_ios(args, args.derived_data)

    # 更新检查必须在加载 fixture、启动临时服务前分流，不传账号和网络配置。
    if args.platform == "android" and args.suite == "update":
        return run_android(args)

    fixture = json.loads((HERE / "fixtures/course.json").read_text(encoding="utf-8"))
    plan = make_plan(fixture["responses"], args.seed if args.seed is not None else secrets.randbits(32), args.suite)
    with ThreadingHTTPServer(("127.0.0.1", 0), request_handler(fixture["responses"], plan)) as server:
        worker = Thread(target=server.serve_forever, daemon=True)
        worker.start()
        host, port = server.server_address
        base_url = f"http://{host}:{port}"
        student = fixture["studentNumber"]
        try:
            if args.platform == "android":
                run_android(args, base_url, port, student, plan["cases"])
            elif args.derived_data:
                run_ios(args, args.derived_data, base_url, student, plan)
            else:
                with TemporaryDirectory(prefix="cyxbs-mock-test-") as path:
                    run_ios(args, path, base_url, student, plan)
        finally:
            server.shutdown()
            worker.join()


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as error:
        raise SystemExit(error.returncode) from None
