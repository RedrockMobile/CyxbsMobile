"""日常 CI 在构建机上复用 Release 产物，并行运行两组独立的模拟器测试。"""

from concurrent.futures import ThreadPoolExecutor, wait
import os
from pathlib import Path
import re
import subprocess
import sys
import time


SUITES = {"courses": "登录和课表", "schedules": "事务和清单"}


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


def run_suite(root, suite):
    """只共享已编译的 Products。每组独立设备、Mock 服务、结果包、启动恢复和诊断目录。"""
    start = time.monotonic()
    logs = root / f"ios-{suite}"
    logs.mkdir()
    derived = root / f"DerivedData-{suite}"
    (derived / "Build").mkdir(parents=True)
    (derived / "Build/Products").symlink_to(root / "DerivedData/Build/Products", target_is_directory=True)
    device = subprocess.check_output(["xcrun", "simctl", "create", f"Cyxbs-{suite}",
                                      "com.apple.CoreSimulator.SimDeviceType.iPhone-17"], text=True).strip()
    print(f"[{suite}] 启动模拟器 {device}")
    try:
        # 首次开机前设置中文，防止两组修改宿主机的全局偏好。
        prefs = Path.home() / "Library/Developer/CoreSimulator/Devices" / device / "data/Library/Preferences/.GlobalPreferences.plist"
        subprocess.run(["plutil", "-replace", "AppleLanguages", "-json", '["zh-Hans-CN"]', prefs], check=True)
        subprocess.run(["plutil", "-replace", "AppleLocale", "-string", "zh_CN", prefs], check=True)
        subprocess.run(["xcrun", "simctl", "bootstatus", device, "-b"], check=True)
        for key, expected in (("AppleLanguages", "zh-Hans-CN"), ("AppleLocale", "zh_CN")):
            value = subprocess.check_output(["xcrun", "simctl", "spawn", device, "defaults", "read",
                                             "NSGlobalDomain", key], text=True)
            if expected not in value:
                raise RuntimeError(f"{suite} 模拟器的 {key} 未生效")
        env = dict(os.environ, DEVICE_ID=device, RUNNER_TEMP=str(logs), NSUnbufferedIO="YES")
        print(f"[{suite}] 开始 UI 测试")
        with (logs / "ios-test.log").open("w") as log:
            result = subprocess.run([
                sys.executable, "-u", ".github/mock-test/run.py", "ios", "--action", "test-without-building",
                "--suite", suite, "--destination", f"id={device}", "--derived-data", derived,
            ], stdout=log, stderr=subprocess.STDOUT, env=env)
        return result.returncode, round(time.monotonic() - start)
    finally:
        # 先完成的一组立即释放模拟器资源，只关闭自己创建的设备。
        subprocess.run(["xcrun", "simctl", "shutdown", device], check=False)


def main():
    """编译完成后才启动两组。等待两边都结束再汇总，任何一组失败都让 CI 失败。"""
    root = Path(os.environ["RUNNER_TEMP"])
    report("### iOS 单机并行测试")
    release_memory()
    start = time.monotonic()
    samples = []
    failed = False
    with ThreadPoolExecutor(max_workers=len(SUITES)) as pool:
        tasks = {pool.submit(run_suite, root, suite): suite for suite in SUITES}
        pending = set(tasks)
        while pending:
            # 采样能力取决于系统镜像。指标缺失时保留测试结果，不误报业务失败。
            try:
                samples.append(memory_sample())
            except (OSError, subprocess.SubprocessError, KeyError, TypeError, ValueError) as error:
                print(f"内存采样失败：{error}")
            done, pending = wait(pending, timeout=10)
            for task in done:
                suite = tasks[task]
                try:
                    code, seconds = task.result()
                except (OSError, subprocess.SubprocessError, RuntimeError) as error:
                    report(f"- {SUITES[suite]} 启动异常，{error}")
                    failed = True
                    continue
                report(f"- {SUITES[suite]} {'失败' if code else '通过'}，耗时 {seconds} 秒")
                if code:
                    print(f"::error::{suite} 测试失败，详见 ios-simulator-{suite}/ios-test.log")
                    failed = True
    report(f"- 两组总耗时 {time.monotonic() - start:.0f} 秒，含模拟器启动和关闭")
    if samples:
        report(f"- 系统内存估算峰值 {max(m for m, _ in samples)} MiB，"
               f"交换空间用量 {samples[0][1]:.0f} MiB，峰值 {max(s for _, s in samples):.0f} MiB")
    return int(failed)


if __name__ == "__main__":
    sys.exit(main())
