"""验证共享快照失效和删除范围，不访问 GitHub。"""

import json
import os
import unittest
from unittest.mock import patch

from keys import native_versions
from shared import ANDROID, IOS, REF, main, missing, obsolete


def entry(key, number=1, ref=REF, size=100):
    """构造按编号先后写入的缓存记录。"""
    return dict(key=key, id=number, ref=ref, size_in_bytes=size, created_at=number)


class SharedCacheTest(unittest.TestCase):
    """覆盖独立失效、精确命中以及清理不能越过的分支边界。"""

    def test_toolchain_and_dependency_updates(self):
        """Android 库不影响原生快照，升级 Ktor 也不需要重新保存 LLVM。"""
        catalog = 'kotlin = "2.5"\nktor = "3"\nagp = "9"'
        tools, libraries = native_versions(catalog)
        self.assertEqual((tools, libraries), native_versions(catalog.replace("9", "10")))
        self.assertEqual(tools, native_versions(catalog.replace("3", "4"))[0])
        self.assertNotEqual(libraries, native_versions(catalog.replace("3", "4"))[1])
        self.assertNotEqual(tools, native_versions(catalog.replace("2.5", "2.6"))[0])

    def test_missing_platform(self):
        """仅刷新输入变化或缺失的平台，其他 PR 的条目不可充当共享缓存。"""
        entries = [entry(key) for key in (
            "cyxbs-wrapper|Linux-X64|w|1.1", "cyxbs-gradle|Linux-X64|w|a|1.1",
            "cyxbs-wrapper|macOS-ARM64|w|1.1", "cyxbs-gradle|macOS-ARM64|w|a|1.1",
            "gradle-home-v2|Linux-X64|android[hash]-sha", "gradle-home-v2|macOS-ARM64|build[hash]-sha",
            "cyxbs-konan|ARM64|k|1.1", "cyxbs-native|ARM64|xcode|k|l|1.1",
            "cyxbs-pods|ARM64|p|1.1", "cyxbs-compiler|ARM64|xcode|c|1.1",
        )]
        keys = dict(wrapper="w", dependencies="a", kotlin="k", libraries="l", pods="p", compiler="c")
        self.assertEqual(missing(entries, keys), dict(android=False, ios=False))
        self.assertEqual(missing(entries, dict(keys, dependencies="b")), dict(android=True, ios=True))
        self.assertEqual(missing(entries, dict(keys, kotlin="new")), dict(android=False, ios=True))
        self.assertEqual(missing(entries[1:], keys), dict(android=True, ios=False))
        entries[-1]["ref"] = "refs/pull/123/merge"
        self.assertEqual(missing(entries, keys), dict(android=False, ios=True))

    def test_cleanup_requires_confirmed_replacement(self):
        """保留空上传对应的旧条目、其他架构、PR、新版本和 Gradle 管理的缓存。"""
        entries = [
            entry("cyxbs-native|ARM64|old|1.1", 1),
            entry("cyxbs-native|ARM64|new|2.1", 2),
            entry("cyxbs-native|ARM64|future|3.1", 3),
            entry("cyxbs-native|ARM64|old|1.1", ref="refs/pull/7/merge"),
            entry("cyxbs-native|X64|old|1.1"),
            entry("cyxbs-pods|ARM64|old|1.1"),
            entry("cyxbs-pods|ARM64|new|2.1", 2, size=0),
            entry("gradle-build-cache-v2-old"),
        ]
        self.assertEqual(obsolete(entries, "2.1", IOS), [1])
        self.assertEqual(obsolete(entries, "2.2", IOS), [])
        self.assertEqual(obsolete(entries, "2.1", set()), [])

    def test_only_successful_platform_can_replace_gradle_cache(self):
        """Android 成功、iOS 失败时，即使两边都可查到新记录，也只删 Android 的旧快照。"""
        entries = [
            entry("cyxbs-gradle|Linux-X64|w|a|1.1", 1),
            entry("cyxbs-gradle|macOS-ARM64|w|a|1.1", 2),
            entry("cyxbs-gradle|Linux-X64|w|b|2.1", 3),
            entry("cyxbs-gradle|macOS-ARM64|w|b|2.1", 4),
        ]
        self.assertEqual(obsolete(entries, "2.1", ANDROID), [1])
        self.assertEqual(obsolete(entries, "2.1", IOS), [2])
        self.assertEqual(obsolete(entries, "2.1", ANDROID | IOS), [1, 2])

    def test_retried_cleanup_uses_each_build_attempt(self):
        """单独重跑清理时只认各平台成功预热的编号，没有成功输出则跳过该平台。"""
        entries = [
            entry("cyxbs-gradle|Linux-X64|w|a|1.1", 1),
            entry("cyxbs-gradle|macOS-ARM64|w|a|1.1", 2),
            entry("cyxbs-gradle|Linux-X64|w|b|2.1", 3),
            entry("cyxbs-gradle|macOS-ARM64|w|b|2.2", 4),
        ]
        data = "\n".join(map(json.dumps, entries))
        for ios, deleted in [("2.2", ["1", "2"]), ("", ["1"])]:
            with patch.dict(os.environ, GITHUB_REPOSITORY="team/app", ANDROID_GENERATION="2.1", IOS_GENERATION=ios), \
                    patch("sys.argv", ["shared.py", "cleanup"]), \
                    patch("subprocess.check_output", return_value=data), patch("subprocess.run") as run:
                main()
                self.assertEqual([call.args[0][-1].split("/")[-1] for call in run.call_args_list], deleted)
