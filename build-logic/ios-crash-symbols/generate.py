#!/usr/bin/env python3
"""从当前 iOS 应用的 dSYM 提取项目 Compose 源码的精确指令区间。"""

import argparse
import json
import re
import struct
import subprocess
import tempfile
import zlib
from collections import defaultdict
from functools import lru_cache
from itertools import chain
from pathlib import Path


COMPOSABLE_ANNOTATION = re.compile(r"@(?:androidx\.compose\.runtime\.)?Composable\b")


def image_metadata(dwarf):
    """读取同一份 DWARF 的 UUID 和 __TEXT 链接地址，与运行时加载的镜像对齐。"""
    commands = subprocess.check_output(["xcrun", "otool", "-arch", "arm64", "-l", dwarf], text=True)
    uuid = re.search(r"^\s*uuid ([\da-fA-F-]{36})$", commands, re.M)
    segment = re.search(r"^\s*segname __TEXT\n\s*vmaddr (0x[\da-fA-F]+)", commands, re.M)
    if not uuid or not segment:
        raise ValueError("找不到 arm64 镜像的 UUID 或 __TEXT")
    return uuid[1].upper(), int(segment[1], 16)


def project_file(directory, name, root):
    """只为含 @Composable 的项目 Kotlin 文件返回模块路径和文件名。"""
    if not name.endswith(".kt"):
        return None
    path = Path(directory) / name
    if not path.is_relative_to(root):
        return None
    parts = path.relative_to(root).parts
    for i in range(len(parts) - 3):
        if parts[i] == "src" and parts[i + 2] == "kotlin":
            if path.is_file() and COMPOSABLE_ANNOTATION.search(path.read_text(encoding="utf-8")):
                return Path(*parts[:i]).as_posix(), path.name
            break
    return None


def source_ranges(lines, root, base):
    """收录整个 Compose 文件的指令区间，包括其中 effect 和 lambda 的行号。"""
    # 同一个源文件会出现在多个 DWARF 编译单元，生成一张表时只读取一次源码。
    cached_project_file = lru_cache(maxsize=None)(project_file)
    directories, files = {}, {}
    previous = None
    file_id = None
    name = ""
    ranges = defaultdict(list)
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
                files[file_id] = cached_project_file(directories.get(int(match[1]), ""), name, root)
                file_id = None
        elif text.startswith("0x"):
            address, line, _, file_index, *_ = text.split()
            offset = int(address, 16) - base
            if previous and previous[0] < offset:
                start, (module, file), number = previous
                ranges[module].append((start, offset, file, number))
            file, number = files.get(int(file_index)), int(line)
            previous = (offset, file, number) if (
                offset >= 0 and file and number > 0 and "end_sequence" not in text
            ) else None
    return ranges


def pack_ranges(uuid, ranges):
    """合并连续地址，按块和列压缩，供 Swift 解压后直接查询。"""
    merged = []
    for start, end, file, line in sorted(ranges):
        if merged and start <= merged[-1][1] and (file, line) == merged[-1][2:]:
            merged[-1] = (merged[-1][0], max(end, merged[-1][1]), file, line)
        elif merged and start < merged[-1][1]:
            raise ValueError(f"DWARF 行表在偏移 {start:#x} 有冲突")
        else:
            merged.append((start, end, file, line))
    files = sorted({file for _, _, file, _ in merged})
    indices = {file: i for i, file in enumerate(files)}
    # arm64 指令通常四字节对齐，按指令计数更紧凑。遇到未对齐的边界仍保留精确字节地址。
    unit = 4 if all((start | end) & 3 == 0 for start, end, _, _ in merged) else 1
    blocks = bytearray()
    starts, widths, file_ids, lines = [], [], [], []
    block_start = block_row = 0
    for row, (start, end, file, line) in enumerate(merged):
        address = start // unit
        if row == 0 or row - block_row == 64 or address - block_start > 0xffff:
            block_start, block_row = address, row
            blocks.extend(struct.pack("<II", block_start, block_row))
        starts.append(address - block_start)
        widths.append((end - start) // unit)
        file_ids.append(indices[file])
        lines.append(line)

    columns = (starts, widths, file_ids, lines)
    column_widths = [max(1, (max(column, default=0).bit_length() + 7) // 8) for column in columns]
    header = json.dumps({
        "version": 2, "uuid": uuid, "files": files, "unit": unit,
        "blockCount": len(blocks) // 8, "rowCount": len(merged), "columnWidths": column_widths,
    }, separators=(",", ":")).encode()
    raw = bytearray(header + b"\n") + blocks
    # 一列内按低字节到高字节分组，重复数值更容易压缩，也能按行直接读取。
    for column, width in zip(columns, column_widths):
        for byte_index in range(width):
            raw.extend((value >> (8 * byte_index)) & 255 for value in column)
    return struct.pack("<I", len(raw)) + zlib.compress(raw, 9)


def is_module_of(path, module):
    """模块路径匹配自身和子模块，避免同名前缀的其他模块受影响。"""
    return path == module or path.startswith(module + "/")


def fit_ranges(uuid, ranges_by_module, budget):
    """按压缩后的整表大小裁剪。优先保留配置中的功能模块及其子模块。"""
    limit = budget["maxBytes"]
    full = pack_ranges(uuid, chain.from_iterable(ranges_by_module.values()))
    if len(full) <= limit:
        return full, []

    def order(path):
        """子模块继承功能模块的优先级，同一优先级按路径排序。"""
        priority = budget["priority"]
        rank = next((i for i, module in enumerate(priority) if is_module_of(path, module)), len(priority))
        return rank, path

    kept, dropped = [], []
    table = pack_ranges(uuid, [])
    if len(table) > limit:
        raise ValueError("行号表预算不足以保存表头")
    for path in sorted(ranges_by_module, key=order):
        candidate = pack_ranges(uuid, chain.from_iterable(ranges_by_module[module] for module in [*kept, path]))
        if len(candidate) <= limit:
            kept.append(path)
            table = candidate
        else:
            dropped.append(path)
    return table, dropped


def generate(dwarf, root, output):
    """从链接产物生成行号资源；完整写出后再替换，失败时不发布半张表。"""
    root = root.resolve()
    budget = json.loads((root / "build-logic/crash-lines-budget.json").read_text())
    uuid, base = image_metadata(dwarf)
    with subprocess.Popen(["xcrun", "dwarfdump", "--arch=arm64", "--debug-line", dwarf],
                          stdout=subprocess.PIPE, text=True) as process:
        with process.stdout:
            ranges = source_ranges(process.stdout, root, base)
        if process.wait():
            raise RuntimeError("dwarfdump 读取行表失败")
    if not ranges:
        raise ValueError("未找到项目 Compose 源码行号，请检查 dSYM、源码根目录和调试路径映射")
    packed, dropped = fit_ranges(uuid, ranges, budget)
    with tempfile.NamedTemporaryFile(dir=output.parent, delete=False) as temporary:
        temporary.write(packed)
    Path(temporary.name).chmod(0o644)
    Path(temporary.name).replace(output)
    print(f"iOS 业务行号表 {uuid}，{len(packed):,} 字节，上限 {budget['maxBytes']:,} 字节")
    if dropped:
        print(f"因体积上限跳过模块：{', '.join(dropped)}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for option in ("--dwarf", "--root", "--output"):
        parser.add_argument(option, required=True, type=Path)
    args = parser.parse_args()
    generate(args.dwarf, args.root, args.output)
