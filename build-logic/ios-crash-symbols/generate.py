#!/usr/bin/env python3
"""从当前 iOS 应用的 dSYM 提取项目 Kotlin 源码的精确指令区间。"""

import argparse
import json
import re
import struct
import subprocess
import tempfile
import zlib
from pathlib import Path


def image_metadata(dwarf):
    """读取同一份 DWARF 的 UUID 和 __TEXT 链接地址，与运行时加载的镜像对齐。"""
    commands = subprocess.check_output(["xcrun", "otool", "-arch", "arm64", "-l", dwarf], text=True)
    uuid = re.search(r"^\s*uuid ([\da-fA-F-]{36})$", commands, re.M)
    segment = re.search(r"^\s*segname __TEXT\n\s*vmaddr (0x[\da-fA-F]+)", commands, re.M)
    if not uuid or not segment:
        raise ValueError("找不到 arm64 镜像的 UUID 或 __TEXT")
    return uuid[1].upper(), int(segment[1], 16)


def project_file(directory, name, root):
    """只从仓库 src/<源集>/kotlin 下收录真实源码路径，避免同名的依赖文件被标成业务代码。"""
    if not name.endswith(".kt"):
        return None
    path = Path(directory) / name
    if not path.is_relative_to(root):
        return None
    parts = path.relative_to(root).parts
    if any(parts[i] == "src" and parts[i + 2] == "kotlin" for i in range(len(parts) - 3)):
        return path.name
    return None


def source_ranges(lines, root, base):
    """读取行表的半开区间；行号 0、非项目文件和序列结束处均中断上一个位置。"""
    directories, files = {}, {}
    previous = None
    file_id = None
    name = ""
    ranges = []
    for text in lines:
        if text.startswith("debug_line["):
            directories, files = {}, {}
            previous = file_id = None
        elif match := re.match(r'^include_directories\[\s*(\d+)\] = "(.*)"', text):
            directories[int(match[1])] = match[2]
        elif match := re.match(r'^file_names\[\s*(\d+)\]:', text):
            file_id, name = int(match[1]), ""
        elif file_id is not None:
            if match := re.match(r'\s+name: "(.*)"', text):
                name = match[1]
            elif match := re.match(r'\s+dir_index: (\d+)', text):
                files[file_id] = project_file(directories.get(int(match[1]), ""), name, root)
                file_id = None
        elif text.startswith("0x"):
            address, line, _, file_index, *_ = text.split()
            offset = int(address, 16) - base
            if previous and previous[0] < offset:
                start, file, number = previous
                ranges.append((start, offset, file, number))
            file, number = files.get(int(file_index)), int(line)
            previous = (offset, file, number) if (
                offset >= 0 and file and number > 0 and "end_sequence" not in text
            ) else None
    return ranges


def pack_ranges(uuid, ranges):
    """合并同一行的连续地址，再压缩文件名索引和每条 12 字节的定长记录。"""
    merged = []
    for start, end, file, line in sorted(ranges):
        if merged and start <= merged[-1][1] and (file, line) == merged[-1][2:]:
            merged[-1] = (merged[-1][0], max(end, merged[-1][1]), file, line)
        elif merged and start < merged[-1][1]:
            raise ValueError(f"DWARF 行表在偏移 {start:#x} 有冲突")
        else:
            merged.append((start, end, file, line))
    if not merged:
        raise ValueError("未找到项目 Kotlin 行号，请检查 dSYM、源码根目录和调试路径映射")
    files = sorted({file for _, _, file, _ in merged})
    indices = {file: i for i, file in enumerate(files)}
    header = json.dumps({"uuid": uuid, "files": files}, separators=(",", ":")).encode()
    raw = bytearray(header + b"\n")
    previous_end = 0
    for start, end, file, line in merged:
        raw.extend(struct.pack("<IIHH", start - previous_end, end - start, indices[file], line))
        previous_end = end
    if len(raw) > 32 * 1024 * 1024:
        raise ValueError("行号表超出客户端支持的 32 MiB 解压上限")
    return struct.pack("<I", len(raw)) + zlib.compress(raw, 9)


def generate(dwarf, root, output):
    """从链接产物生成行号资源；完整写出后再替换，失败时不发布半张表。"""
    uuid, base = image_metadata(dwarf)
    with subprocess.Popen(["xcrun", "dwarfdump", "--arch=arm64", "--debug-line", dwarf],
                          stdout=subprocess.PIPE, text=True) as process:
        with process.stdout:
            ranges = source_ranges(process.stdout, root.resolve(), base)
        if process.wait():
            raise RuntimeError("dwarfdump 读取行表失败")
    packed = pack_ranges(uuid, ranges)
    with tempfile.NamedTemporaryFile(dir=output.parent, delete=False) as temporary:
        temporary.write(packed)
    Path(temporary.name).chmod(0o644)
    Path(temporary.name).replace(output)
    print(f"iOS 业务行号表 {uuid}，{len(packed):,} 字节")
    if len(packed) > 1_000_000:
        print("warning: iOS 业务行号表超过 1 MB，已保留全部精确行号")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for option in ("--dwarf", "--root", "--output"):
        parser.add_argument(option, required=True, type=Path)
    args = parser.parse_args()
    generate(args.dwarf, args.root, args.output)
