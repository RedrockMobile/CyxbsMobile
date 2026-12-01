"""检查业务路径过滤和 DWARF 区间边界，避免给相邻指令标错行号。"""

import json
import struct
import unittest
import zlib
from pathlib import Path

from generate import pack_ranges, source_ranges


class SourceLinesTest(unittest.TestCase):
    """以同名库文件、行号零和序列空隙覆盖最容易误报的地址。"""

    def test_project_intervals(self):
        """相邻同一业务行合并，库文件、零行号及两个编译单元之间不补行号。"""
        lines = '''debug_line[0]
include_directories[ 1] = "/repo/page/src/mobileMain/kotlin/demo"
include_directories[ 2] = "/library/src/commonMain/kotlin/demo"
file_names[ 1]:
 name: "Home.kt"
 dir_index: 1
file_names[ 2]:
 name: "Home.kt"
 dir_index: 2
0x1000 192 1 1 0 is_stmt
0x1004 192 2 1 0
0x1008 193 1 2 0
0x1010 0 1 1 0
0x1018 194 1 1 0
0x101c 194 1 1 0 end_sequence
0x1020 195 1 1 0
0x1024 195 1 1 0 end_sequence
debug_line[1]
0x1028 196 1 1 0
0x1030 196 1 1 0 end_sequence'''.splitlines()
        packed = pack_ranges("uuid", source_ranges(lines, Path("/repo"), 0x1000))
        raw = zlib.decompress(packed[4:])
        self.assertEqual(struct.unpack_from("<I", packed)[0], len(raw))
        header, rows = raw.split(b"\n", 1)
        self.assertEqual(json.loads(header), {"uuid": "uuid", "files": ["Home.kt"]})
        self.assertEqual(list(struct.iter_unpack("<IIHH", rows)),
                         [(0, 8, 0, 192), (16, 4, 0, 194), (4, 4, 0, 195)])

    def test_conflicting_locations(self):
        """同一指令有互相矛盾的源码位置时拒绝生成表。"""
        with self.assertRaisesRegex(ValueError, "冲突"):
            pack_ranges("uuid", [(0, 16, "Page.kt", 1), (12, 20, "Page.kt", 2)])
