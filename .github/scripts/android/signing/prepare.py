"""为日常与发版 PR 生成 Gradle 配置。编译机始终只持有仓库自带的测试证书。"""

import argparse
import json
import os
from pathlib import Path
import shutil


def create_secret(mode):
    """候选包注入客户端 SDK 配置，日常包使用空值。禁止覆盖开发者已有的本地签名。"""
    directory = Path("build-logic/secret")
    directory.mkdir(parents=True)
    # VasDolly 和独立测试 APK 都沿用现有 Gradle 任务；正式签名在另一台机器完成。
    shutil.copyfile("cyxbs-applications/test/debug.keystore", directory / "key-cyxbs")
    # 正式候选缺少 SDK 配置时立即停止，避免发布一个无法正常使用推送或地图的包。
    sdk = os.environ if mode == "candidate" else {}
    fields = ("BUGLY_APP_ID", "UM_APP_KEY", "UM_PUSH_SECRET")
    if mode == "candidate":
        for name in (*fields, "AMAP_APIKEY"):
            if not sdk.get(name):
                raise ValueError(f"缺少客户端 SDK 配置 {name}")
    values = {
        "buildConfigField": {name: json.dumps(sdk.get(name, "")) for name in fields},
        "manifestPlaceholders": {"amap_apikey": json.dumps(sdk.get("AMAP_APIKEY", ""))},
        "sign": {
            "RELEASE_KEY_ALIAS": "androiddebugkey",
            "RELEASE_KEY_PASSWORD": "android",
            "RELEASE_STORE_PASSWORD": "android",
        },
    }
    (directory / "secret.json").write_text(json.dumps(values), encoding="utf-8")
    (directory / "secret.gradle").write_text(
        "def config = new File(buildscript.sourceFile.parentFile, 'secret.json')\n"
        "ext.secret = new groovy.json.JsonSlurper().parse(config, 'UTF-8')\n",
        encoding="utf-8",
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("test", "candidate"))
    create_secret(parser.parse_args().mode)
