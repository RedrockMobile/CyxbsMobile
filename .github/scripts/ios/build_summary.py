"""从 iOS 构建日志和 Gradle 耗时报告生成 GitHub Actions 摘要。"""

from collections import Counter
import os
from pathlib import Path
import xml.etree.ElementTree as ET


def summarize_gradle(report: Path) -> None:
    """按任务统计模拟器 Kotlin 编译和链接，跳过没有源码的模块。"""
    counts = Counter()
    for row in ET.parse(report).iter("tr"):
        cells = row.findall("td")
        if len(cells) != 3 or cells[0].get("class") != "indentPath":
            continue
        task, duration, result = (cell.text or "" for cell in cells)
        if task.endswith(":linkReleaseFrameworkIosSimulatorArm64"):
            print(f"- Kotlin/Native Release 链接耗时 {duration}（{result or '执行'}）")
        if task.endswith(":compileKotlinIosSimulatorArm64") and result not in ("NO-SOURCE", "SKIPPED"):
            counts[result] += 1
    if counts:
        print(f"- Kotlin 模拟器编译共 {sum(counts.values())} 个任务，"
              f"{counts['FROM-CACHE']} 个从缓存恢复，{counts['UP-TO-DATE']} 个已是最新，"
              f"{counts['']} 个重新编译")


def main() -> None:
    """显示编译器实际复用情况。构建提前失败时只汇总已生成的日志。"""
    temp = Path(os.environ["RUNNER_TEMP"])
    print("### iOS Release 模拟器构建")
    if os.environ.get("IOS_APP_SIZE"):
        print(f"- 模拟器应用大小（含 Widget） {os.environ['IOS_APP_SIZE']}")
    log = temp / "ios-build.log"
    if log.is_file():
        with log.open(encoding="utf-8", errors="replace") as lines:
            for line in lines:
                if line.startswith(("BUILD SUCCESSFUL in ", "BUILD FAILED in ")) or " actionable tasks:" in line:
                    print(f"- `{line.strip()}`")
                # 使用 Xcode 的总计，避免把每个任务的多条缓存诊断重复计入。
                if line.startswith("note: ") and " cacheable tasks (" in line:
                    print(f"- Xcode 编译缓存 {line[6:].strip()}")
    for report in (temp / "gradle-profile").glob("profile-*.html"):
        summarize_gradle(report)


if __name__ == "__main__":
    main()
