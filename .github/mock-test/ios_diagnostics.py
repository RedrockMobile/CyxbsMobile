"""在 GitHub 的 macOS 测试机上采集卡顿现场，不依赖被测应用的主线程响应。"""

from contextlib import contextmanager
from pathlib import Path
import subprocess
from threading import Event, Thread
import time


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
