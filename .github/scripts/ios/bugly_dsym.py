"""从当前 Xcode Cloud 真机归档中取出主应用符号，上传到 iOS Bugly 产品。"""

import os
import plistlib
import subprocess
import tempfile
from pathlib import Path

from release.bugly import download_tool, upload_symbols


def image_uuids(binary: Path) -> set[str]:
    """读取各架构的镜像 UUID，避免相同版本号的其他构建误用本次符号。"""
    result = subprocess.check_output(["xcrun", "dwarfdump", "--uuid", str(binary)], text=True)
    return {line.split()[1] for line in result.splitlines() if line.startswith("UUID: ")}


def prepare_symbols(archive: Path, directory: Path) -> tuple[Path, dict]:
    """解开 Apple 归档，核对主应用与 dSYM，返回仅含主应用符号的目录及包内版本信息。"""
    # macOS 自带的 bsdtar 可识别 ZIP 和 tar 归档。解压到独立临时目录，不上传 App 或 Widget。
    extracted = directory / "archive"
    extracted.mkdir()
    subprocess.run(["tar", "-xf", str(archive), "-C", str(extracted)], check=True)
    apps = list(extracted.glob("**/Products/Applications/*.app"))
    if len(apps) != 1:
        raise ValueError("归档中没有唯一的 iOS 主应用")
    app = apps[0]
    info = plistlib.loads((app / "Info.plist").read_bytes())
    if info["CFBundleIdentifier"] != "com.mredrock.cyxbs":
        raise ValueError("归档中的 Bundle ID 与掌上重邮不符")
    executable = info["CFBundleExecutable"]
    dsym = app.parents[2] / "dSYMs" / (app.name + ".dSYM")
    expected = image_uuids(app / executable)
    if not expected or expected != image_uuids(dsym / "Contents/Resources/DWARF" / executable):
        raise ValueError("主应用与 dSYM 的 UUID 不匹配")
    symbols = directory / "symbols"
    symbols.mkdir()
    dsym.rename(symbols / dsym.name)
    return symbols, info


def main() -> None:
    """上传当前归档，密钥只从 GitHub 发布环境读取，失败由独立任务告警。"""
    with tempfile.TemporaryDirectory(prefix="cyxbs-ios-bugly-") as temp:
        directory = Path(temp)
        symbols, info = prepare_symbols(Path(os.environ["RUNNER_TEMP"]) / "ios.archive", directory)
        version = info["CFBundleShortVersionString"]
        upload_symbols(directory, download_tool(directory), app_id=os.environ["BUGLY_IOS_APP_ID"],
                       app_key=os.environ["BUGLY_IOS_APP_KEY"], bundle=info["CFBundleIdentifier"],
                       version=version, platform="IOS", source=symbols)
        print(f"Bugly dSYM 上传成功：iOS {version} ({info['CFBundleVersion']})")


if __name__ == "__main__":
    main()
