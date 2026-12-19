"""在同一台 CI 模拟器上依次检查线上更新和 Mock UI 场景，失败时在关机前保存现场。"""

import os
from pathlib import Path
import subprocess
import sys

from verify_update_dialog import PACKAGE


def capture(*args: str) -> bytes:
    """单项诊断限时执行；设备无响应时继续其他采集，保留原测试的退出码。"""
    try:
        return subprocess.check_output(["adb", *args], timeout=15, stderr=subprocess.PIPE)
    except (subprocess.CalledProcessError, subprocess.TimeoutExpired) as error:
        print(f"诊断命令未完成：{error}", file=sys.stderr)
        return b""


def save_failure(directory: Path, stage: str) -> None:
    """保存失败画面和前台窗口。用例进程已退出时优先取回 JUnit 在断言失败时留下的文件。"""
    print(f"Android {stage} 检查失败，诊断附件见 android-emulator-failure", flush=True)
    (directory / "stage.txt").write_text(stage, encoding="utf-8")
    screen = capture("exec-out", "screencap", "-p")
    activities = capture("shell", "dumpsys", "activity", "activities")
    windows = capture("shell", "dumpsys", "window", "displays")
    foreground = [line.strip() for line in (activities + windows).splitlines()
                  if any(key in line for key in (b"ResumedActivity", b"mCurrentFocus", b"mFocusedApp"))]
    hierarchy = b""
    if stage == "mock":
        # 用例启动前已清空应用数据，文件只可能来自本次运行。
        cache = f"/sdcard/Android/data/{PACKAGE}/cache"
        # shell -T 保留二进制内容与远端退出码，避免把文件不存在的错误当作截图。
        screen = capture("shell", "-T", "cat", f"{cache}/failure.png") or screen
        hierarchy = capture("shell", "-T", "cat", f"{cache}/failure.xml")
        activity = capture("shell", "-T", "cat", f"{cache}/failure.txt")
        if activity:
            foreground.insert(0, b"JUnit: " + activity)
    if not hierarchy:
        # 全屏层级包含系统弹窗和浏览器，不能只筛选掌邮的包名。
        path = "/sdcard/cyxbs-failure.xml"
        capture("shell", "uiautomator", "dump", path)
        hierarchy = capture("shell", "-T", "cat", path)
    if screen:
        (directory / "screenshot.png").write_bytes(screen)
    if hierarchy:
        (directory / "hierarchy.xml").write_bytes(hierarchy)
    (directory / "foreground.txt").write_bytes(b"\n".join(foreground))
    (directory / "exit-info.txt").write_bytes(capture("shell", "dumpsys", "activity", "exit-info", PACKAGE))


def main() -> int:
    """从安装前开始记录跨进程日志，按顺序运行两项检查，返回首个失败命令的退出码。"""
    serial = subprocess.check_output(["adb", "get-serialno"], text=True).strip()
    if not serial.startswith("emulator-"):
        raise SystemExit("Android CI 只允许在模拟器上采集诊断信息")
    os.environ["ANDROID_SERIAL"] = serial
    directory = Path(os.environ["RUNNER_TEMP"]) / "android-emulator-failure"
    directory.mkdir(exist_ok=True)
    apk = "ui-test-artifacts/pro-release.apk"
    checks = {
        "update": [".github/scripts/android/verify_update_dialog.py", "--apk", apk, "--require-16kb"],
        "mock": [".github/mock-test/run.py", "android", "--app-apk", apk,
                 "--test-apk", "ui-test-artifacts/course-mock-test.apk"],
    }
    # 应用进程可能重启或切换到 :crash，不能按 PID 过滤。
    with (directory / "logcat.txt").open("wb") as output:
        logcat = subprocess.Popen([
            "adb", "logcat", "-T", "1", "-v", "threadtime", "-b", "main", "-b", "system", "-b", "crash",
            "MockFlow:I", "crash:V", "AndroidRuntime:V", "System.err:V", "DEBUG:V", "libc:W", "linker:W",
            "ActivityManager:I", "ActivityTaskManager:I", "WindowManager:W", "ndk_translation:V", "*:S",
        ], stdout=output)
        try:
            for stage, command in checks.items():
                result = subprocess.run([sys.executable, "-u", *command])
                if result.returncode:
                    save_failure(directory, stage)
                    return result.returncode
            return 0
        finally:
            logcat.terminate()
            logcat.wait()


if __name__ == "__main__":
    sys.exit(main())
