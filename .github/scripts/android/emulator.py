"""选择稳定 Android 镜像，检查当前模拟器的页大小和转译能力。"""

import argparse
from pathlib import Path
import re
import subprocess


PACKAGE = "com.mredrock.cyxbs"


def select_emulator_api(sdk_list: str) -> str:
    """从 sdkmanager 稳定通道选择最新 Android 主版本可用的 16 KB Google APIs 镜像。

    只匹配远端列表里的数字版本，保留 37.0 等原始包名供 sdkmanager 安装。
    同一主版本的 SDK 和模拟器镜像可能不同步，缺少整个主版本的镜像时停止检查。
    """
    platforms: set[str] = set()
    images: set[str] = set()
    available = False
    for line in sdk_list.splitlines():
        stripped = line.strip()
        if stripped == "Available Packages:":
            available = True
            continue
        if not available:
            continue
        if stripped.endswith(":"):
            break
        package = line.split("|", 1)[0].strip()
        platform = re.fullmatch(r"platforms;android-([0-9]+(?:\.[0-9]+)?)", package)
        image = re.fullmatch(r"system-images;android-([0-9]+(?:\.[0-9]+)?);google_apis_ps16k;x86_64", package)
        if platform:
            platforms.add(platform.group(1))
        if image:
            images.add(image.group(1))
    if not platforms:
        raise ValueError("SDK 稳定通道未返回正式 Android 平台，请检查 SDK 查询结果")
    # 平台和镜像可能不同步，按数字比较共同的小版本，确保 37.10 高于 37.2。
    major = max(int(version.split(".")[0]) for version in platforms)
    versions = [v for v in platforms & images if int(v.split(".")[0]) == major]
    if not versions:
        raise ValueError(f"最新稳定 Android API {major} 暂无 16 KB Google APIs x86_64 镜像，请待镜像就绪后重跑")
    return max(versions, key=lambda version: tuple(map(int, version.split("."))))


def adb(*args: str, timeout: int = 30) -> str:
    """执行 adb 命令并返回输出；设备或命令失败时立即终止发布检查。"""
    try:
        result = subprocess.run(
            ("adb", *args), capture_output=True, text=True, timeout=timeout, check=True
        )
    except subprocess.CalledProcessError as error:
        raise RuntimeError(
            f"adb 命令失败：{' '.join(args)}\n{error.stdout}\n{error.stderr}"
        ) from error
    return result.stdout


def verify_16kb_emulator() -> None:
    """各分组独立开机，分别验证设备实际页大小和 ARM64 转译能力。"""
    page_size = adb("shell", "getconf", "PAGE_SIZE").strip()
    supported = adb("shell", "getprop", "ro.product.cpu.abilist").strip()
    if page_size != "16384" or "arm64-v8a" not in supported.split(","):
        raise RuntimeError(f"模拟器须支持 16 KB 和 ARM64，实际 PAGE_SIZE={page_size}，ABI={supported}")
    print(f"模拟器 PAGE_SIZE={page_size}，ABI={supported}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk-list", type=Path, required=True)
    args = parser.parse_args()
    print(select_emulator_api(args.sdk_list.read_text(encoding="utf-8")))
