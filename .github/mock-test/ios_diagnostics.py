"""在 GitHub 的 macOS 测试机上采集卡顿现场，并恢复一次首次启动超时。"""

from contextlib import contextmanager
import json
from pathlib import Path
import subprocess
from threading import Event, Thread
import time


def export_failure_attachments(bundle, directory):
    """导出截图等失败附件，仅在结果明确标记首次启动超时时返回 True。"""
    if not bundle.is_dir():
        return False
    try:
        subprocess.run(
            ["xcrun", "xcresulttool", "export", "attachments", "--only-failures",
             "--path", str(bundle), "--output-path", str(directory)],
            check=True,
        )
        manifest = json.loads((directory / "manifest.json").read_text(encoding="utf-8"))
    except (OSError, subprocess.SubprocessError, json.JSONDecodeError) as error:
        print(f"无法导出 iOS 失败附件：{error}", flush=True)
        return False
    return any(
        attachment["suggestedHumanReadableName"].startswith("first-launch-timeout_")
        for test in manifest for attachment in test["attachments"]
    )


def run_ios_test(command, workdir, env, derived_data):
    """执行一组 iOS CI 测试。保存首次启动超时的附件后复跑一次，最终失败时抛出测试错误。"""
    root = Path(env["RUNNER_TEMP"])
    failure = root / "ios-failure"

    def attempt(name):
        """每轮使用独立结果包，失败时先导出附件，再决定是否重试。"""
        bundle = derived_data / f"{name}.xcresult"
        with watch_stalls(env["DEVICE_ID"], root):
            result = subprocess.run(
                [*command, "-resultBundlePath", str(bundle), "test-without-building"],
                cwd=workdir, env=env,
            )
        return result, result.returncode != 0 and export_failure_attachments(bundle, failure)

    result, startup_timeout = attempt("ios-test")
    if startup_timeout:
        startup_failure = failure.rename(root / "ios-startup-failure")
        hang = root / "ios-hang"
        if hang.is_dir():
            hang.rename(startup_failure / hang.name)
        # 首轮日志仍在 tee 的原始日志中，第二轮的 XCUIApplication.launch 会重启同一个 App。
        print("::warning::iOS 首次启动超时，已保存现场，将重启 App 后复跑本组一次。", flush=True)
        result, _ = attempt("ios-retry")
    result.check_returncode()


def app_pid(device):
    """按模拟器 UUID 和可执行文件路径定位主应用，排除同机其他模拟器、Widget 和测试进程。"""
    processes = subprocess.check_output(["ps", "-axo", "pid=,comm="], text=True, timeout=5)
    for line in processes.splitlines():
        if f"/CoreSimulator/Devices/{device}/" in line and line.endswith("/掌上重邮.app/掌上重邮"):
            return line.split()[0]
    return None


def capture(device, pid, directory):
    """先采样所有线程，再从目标模拟器导出近两分钟的应用和系统生命周期日志。"""
    directory.mkdir(parents=True, exist_ok=True)
    predicate = (
        f'processIdentifier == {pid} OR (process IN {{"SpringBoard", "runningboardd", "backboardd", "launchd_sim"}} '
        'AND eventMessage CONTAINS "com.mredrock.cyxbs")'
    )
    # 两条命令相互独立，进程已退出或无法采样时仍可从系统日志排查启动和终止原因。
    commands = [
        ["sample", pid, "2", "10", "-file", str(directory / "threads.txt")],
        ["xcrun", "simctl", "spawn", device, "log", "show", "--last", "2m",
         "--style", "compact", "--predicate", predicate],
    ]
    with (directory / "system.log").open("w") as log:
        for command in commands:
            try:
                subprocess.run(command, stdout=log, stderr=log, timeout=15, check=True)
            except (OSError, subprocess.SubprocessError) as error:
                print(error, file=log, flush=True)


@contextmanager
def watch_stalls(device, runner_temp):
    """监控 tee 写入的原始测试日志。每段停顿只采一次，应用重启后重新识别 PID。"""
    root = Path(runner_temp)
    log = root / "ios-test.log"
    stop = Event()

    def watch():
        """采样在后台进行，不改变 XCTest 的超时、重试或退出状态。"""
        captured = None
        while not stop.wait(2):
            try:
                modified = log.stat().st_mtime
                if modified == captured or time.time() - modified < 30:
                    continue
                pid = app_pid(device)
                if pid and log.stat().st_mtime == modified:
                    captured = modified
                    capture(device, pid, root / "ios-hang" / f"{int(time.time())}-{pid}")
            except subprocess.TimeoutExpired:
                # runner 繁忙时 ps 可能先超时，继续监控，避免应用真正卡住时采样已退出。
                continue
            except (OSError, subprocess.SubprocessError) as error:
                print(f"iOS 卡顿采集异常：{error}", flush=True)
                return

    worker = Thread(target=watch, daemon=True)
    worker.start()
    try:
        yield
    finally:
        stop.set()
        worker.join()
