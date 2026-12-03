"""检查业务路径过滤和 DWARF 区间边界，避免给相邻指令标错行号。"""

import json
import struct
import tempfile
import unittest
import zlib
from pathlib import Path

from generate import fit_ranges, pack_ranges, source_ranges


def unpack_table(packed):
    """独立解码块索引和字节列，还原半开地址区间用于断言。"""
    raw = zlib.decompress(packed[4:])
    header_data, rows = raw.split(b"\n", 1)
    header = json.loads(header_data)
    blocks_end = header["blockCount"] * 8
    blocks = list(struct.iter_unpack("<II", rows[:blocks_end]))
    count = header["rowCount"]
    columns = []
    offset = blocks_end
    for width in header["columnWidths"]:
        columns.append([
            sum(rows[offset + plane * count + row] << (8 * plane) for plane in range(width))
            for row in range(count)
        ])
        offset += count * width
    unit = header["unit"]
    ranges = []
    for i, (block_start, first) in enumerate(blocks):
        last = blocks[i + 1][1] if i + 1 < len(blocks) else count
        for row in range(first, last):
            relative, width, file, line = (column[row] for column in columns)
            start = (block_start + relative) * unit
            ranges.append((start, start + width * unit, header["files"][file], line))
    return header, ranges


class SourceLinesTest(unittest.TestCase):
    """以同名库文件、行号零和序列空隙覆盖最容易误报的地址。"""

    def test_project_intervals(self):
        """合并相邻源码行。非 Compose 文件、库文件、零行号及编译单元之间不补行号。"""
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name).resolve()
        sources = root / "page/src/mobileMain/kotlin/demo"
        sources.mkdir(parents=True)
        (sources / "Home.kt").write_text("@Composable fun Home() { LaunchedEffect(Unit) { update() } }\n")
        (sources / "Presenter.kt").write_text("fun update() = Unit\n")
        lines = f'''debug_line[0]
include_directories[ 1] = "{sources}"
include_directories[ 2] = "/library/src/commonMain/kotlin/demo"
file_names[ 1]:
 name: "Home.kt"
 dir_index: 1
file_names[ 2]:
 name: "Home.kt"
 dir_index: 2
file_names[ 3]:
 name: "Presenter.kt"
 dir_index: 1
0x1000 192 1 1 0 is_stmt
0x1004 192 2 1 0
0x1008 193 1 2 0
0x100c 193 1 3 0
0x1010 0 1 1 0
0x1018 194 1 1 0
0x101c 194 1 1 0 end_sequence
0x1020 195 1 1 0
0x1024 195 1 1 0 end_sequence
debug_line[1]
0x1028 196 1 1 0
0x1030 196 1 1 0 end_sequence'''.splitlines()
        ranges = source_ranges(lines, root, 0x1000)
        self.assertEqual(list(ranges), ["page"])
        packed = pack_ranges("uuid", ranges["page"])
        raw = zlib.decompress(packed[4:])
        self.assertEqual(struct.unpack_from("<I", packed)[0], len(raw))
        header, decoded = unpack_table(packed)
        self.assertEqual(header["uuid"], "uuid")
        self.assertEqual(header["files"], ["Home.kt"])
        self.assertEqual(header["unit"], 4)
        self.assertEqual(decoded, [(0, 8, "Home.kt", 192), (24, 28, "Home.kt", 194), (32, 36, "Home.kt", 195)])

    def test_block_boundaries_and_unaligned_range(self):
        """行数和地址跨度都能触发分块，未对齐区间按字节保留。"""
        ranges = [(row * 8, row * 8 + 4, "A.kt", row + 1) for row in range(65)]
        ranges.append((70_001, 70_005, "B.kt", 300))
        header, decoded = unpack_table(pack_ranges("uuid", ranges))
        self.assertEqual(header["blockCount"], 3)
        self.assertEqual(header["unit"], 1)
        self.assertEqual(decoded, ranges)

    def test_conflicting_locations(self):
        """同一指令有互相矛盾的源码位置时拒绝生成表。"""
        with self.assertRaisesRegex(ValueError, "冲突"):
            pack_ranges("uuid", [(0, 16, "Page.kt", 1), (12, 20, "Page.kt", 2)])

    def test_module_budget(self):
        """子模块继承优先级，affair 子模块和其他普通模块在预算允许时照常收录。"""
        config = Path(__file__).resolve().parents[1] / "crash-lines-budget.json"
        budget = json.loads(config.read_text())
        modules = {
            "cyxbs-components/base": [(40, 44, "BaseScreen.kt", 20)],
            "cyxbs-pages/schedule": [(30, 34, "SchedulePage.kt", 42)],
            "cyxbs-pages/home/mobile": [(20, 24, "HomePage.kt", 64)],
            "cyxbs-pages/login": [(10, 14, "LoginPage.kt", 86)],
            "cyxbs-pages/affair/archive": [(50, 54, "AffairPage.kt", 108)],
            "cyxbs-pages/course/api": [(0, 4, "CoursePage.kt", 130)],
        }
        expected = ["cyxbs-pages/course/api", "cyxbs-pages/login", "cyxbs-pages/home/mobile", "cyxbs-pages/schedule",
                    "cyxbs-components/base", "cyxbs-pages/affair/archive"]
        for count in range(1, len(expected) + 1):
            with self.subTest(keep=count):
                ranges = [row for module in expected[:count] for row in modules[module]]
                target = pack_ranges("uuid", ranges)
                budget["maxBytes"] = len(target)
                actual, skipped = fit_ranges("uuid", modules, budget)
                self.assertEqual(actual, target)
                self.assertEqual(skipped, expected[count:])
