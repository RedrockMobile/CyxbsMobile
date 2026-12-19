"""为日常和发版 PR 统计原始安装包与 mapping 大小。"""

from pathlib import Path
import sys


def format_size(path: Path) -> str:
    """按十进制 MB 显示原文件大小。模拟器 .app 包含内嵌 Widget，跳过符号链接避免重复计数。"""
    if path.is_dir():
        size = sum(item.stat().st_size for item in path.rglob("*") if not item.is_symlink() and item.is_file())
    else:
        size = path.stat().st_size
    return f"{size / 1_000_000:.2f} MB"


if __name__ == "__main__":
    # 构建失败或匹配到多个文件时不猜测包大小，也不影响已有测试。
    if len(sys.argv) == 2 and Path(sys.argv[1]).exists():
        print(f"app_size={format_size(Path(sys.argv[1]))}")
