"""日常 CI 在构建机上启动一台模拟器，依次运行课表和日程测试。"""

import os
from pathlib import Path
import re
import subprocess
import sys
from threading import Event, Thread
import time


def report(line):
    """同一份结果写入步骤日志和 GitHub 摘要，便于对比机器排队和测试耗时。"""
    print(line)
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
        print(line, file=summary)


def daemon_memory():
    """统计 Gradle 和 Kotlin 编译守护进程的总 RSS。只记录数字，不输出含参数的进程列表。"""
    processes = subprocess.check_output(["ps", "-axww", "-o", "rss=,command="], text=True)
    names = {"org.gradle.launcher.daemon.bootstrap.GradleDaemon", "org.jetbrains.kotlin.daemon.KotlinCompileDaemon"}
    return sum(int(line.split()[0]) for line in processes.splitlines() if names.intersection(line.split())) // 1024


def release_memory():
    """托管机只执行当前任务。停止同版本 Gradle，给 Kotlin 守护进程留出随客户端退出的时间。"""
    before = daemon_memory()
    subprocess.run(["./gradlew", "--stop"], check=True, timeout=60)
    for _ in range(10):
        if not daemon_memory():
            break
        time.sleep(1)
    report(f"- 编译守护进程 RSS {before} → {daemon_memory()} MiB")


def memory_sample():
    """按系统页大小估算匿名、内核锁定及压缩内存总量，另读系统交换空间使用量。"""
    stats = subprocess.check_output(["vm_stat"], text=True)
    page = int(re.search(r"page size of (\d+) bytes", stats)[1])
    pages = dict(re.findall(r"^([^:\n]+):\s+(\d+)", stats, re.M))
    used = sum(int(pages[key]) for key in ("Anonymous pages", "Pages wired down", "Pages occupied by compressor"))
    swap = subprocess.check_output(["sysctl", "-n", "vm.swapusage"], text=True)
    return used * page // (1024 ** 2), float(re.search(r"used\s*=\s*([\d.]+)M", swap)[1])


def sample_memory(stop, samples):
    """后台采样直到测试结束，采样失败不改变测试结果。"""
    while not stop.is_set():
        try:
            samples.append(memory_sample())
        except (OSError, subprocess.SubprocessError, KeyError, TypeError, ValueError) as error:
            print(f"内存采样失败：{error}")
        stop.wait(10)


def boot_simulator(device):
    """首次开机前设置简体中文，等设备就绪后核对语言和地区。"""
    prefs = Path.home() / "Library/Developer/CoreSimulator/Devices" / device / "data/Library/Preferences/.GlobalPreferences.plist"
    subprocess.run(["plutil", "-replace", "AppleLanguages", "-json", '["zh-Hans-CN"]', prefs], check=True)
    subprocess.run(["plutil", "-replace", "AppleLocale", "-string", "zh_CN", prefs], check=True)
    subprocess.run(["xcrun", "simctl", "bootstatus", device, "-b"], check=True)
    for key, expected in (("AppleLanguages", "zh-Hans-CN"), ("AppleLocale", "zh_CN")):
        value = subprocess.check_output(["xcrun", "simctl", "spawn", device, "defaults", "read",
                                         "NSGlobalDomain", key], text=True)
        if expected not in value:
            raise RuntimeError(f"模拟器的 {key} 未生效")


def run_tests(root, device):
    """一次 XCUITest 执行完整计划，重登后沿用同一账号和 Mock 后端，离线同步放在最后。"""
    logs = root / "ios-all"
    logs.mkdir()
    env = dict(os.environ, DEVICE_ID=device, RUNNER_TEMP=str(logs), NSUnbufferedIO="YES")
    print("开始串行测试登录、课表、清单、事务和离线同步")
    with (logs / "ios-test.log").open("w") as log:
        return subprocess.run([
            sys.executable, "-u", ".github/mock-test/run.py", "ios", "--action", "test-without-building",
            "--suite", "all", "--destination", f"id={device}", "--derived-data", root / "DerivedData",
        ], stdout=log, stderr=subprocess.STDOUT, env=env).returncode


def main():
    """释放构建占用后启动一台模拟器，记录启动与执行耗时，并返回完整测试的退出码。"""
    root = Path(os.environ["RUNNER_TEMP"])
    report("### iOS 单模拟器串行测试")
    release_memory()
    start = time.monotonic()
    samples = []
    device = subprocess.check_output(["xcrun", "simctl", "create", "CyxbsTests",
                                      "com.apple.CoreSimulator.SimDeviceType.iPhone-17"], text=True).strip()
    stop = Event()
    sampler = Thread(target=sample_memory, args=(stop, samples), daemon=True)
    sampler.start()
    try:
        print(f"启动模拟器 {device}")
        boot_simulator(device)
        report(f"- 模拟器启动耗时 {time.monotonic() - start:.0f} 秒")
        started = time.monotonic()
        code = run_tests(root, device)
        report(f"- UI 测试{'失败' if code else '通过'}，耗时 {time.monotonic() - started:.0f} 秒")
        if code:
            print("::error::UI 测试失败，详见 ios-simulator-all/ios-test.log")
    finally:
        stop.set()
        sampler.join()
        # 只清理本次创建的临时设备，不接触本机已有的模拟器。
        subprocess.run(["xcrun", "simctl", "shutdown", device], check=False)
        subprocess.run(["xcrun", "simctl", "delete", device], check=False)
    report(f"- 总耗时 {time.monotonic() - start:.0f} 秒，含模拟器启动和清理")
    if samples:
        report(f"- 系统内存估算峰值 {max(m for m, _ in samples)} MiB，"
               f"交换空间用量 {samples[0][1]:.0f} MiB，峰值 {max(s for _, s in samples):.0f} MiB")
    return code


if __name__ == "__main__":
    sys.exit(main())
