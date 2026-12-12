"""为 pro 和独立测试 APK 生成相同的 Gradle 签名配置。"""

import argparse
import json
import os
from pathlib import Path
import shutil
from urllib.request import urlopen


FIELDS = (
    "BUGLY_APP_ID", "SOPHIX_APP_ID", "SOPHIX_APP_SECRET", "SOPHIX_RSA",
    "UM_APP_KEY", "UM_PUSH_SECRET", "UM_SHARE_SINA_APP_KEY", "UM_SHARE_SINA_APP_SECRET",
    "UM_SHARE_QQ_ZONE_APP_ID", "UM_SHARE_QQ_ZONE_APP_SECRET",
)


def groovy_string(value):
    """生成 Groovy 单引号字符串，避免密码中的引号、反斜杠和美元符被解释。"""
    return "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'"


def create_secret(signing):
    """从仓库根目录生成构建文件。日常模拟器仅用测试证书，不读取线上凭据。"""
    directory = Path("build-logic/secret")
    # CI 从空目录生成签名，避免本地误执行时覆盖已有的正式密钥。
    directory.mkdir(parents=True)
    keystore = directory / "key-cyxbs"
    if signing == "test":
        shutil.copyfile("cyxbs-applications/test/debug.keystore", keystore)
        alias, password, store_password = "androiddebugkey", "android", "android"
        sdk = {}
    else:
        sdk = os.environ
        alias = sdk["RELEASE_KEY_ALIAS"]
        password = sdk["RELEASE_KEY_PASSWORD"]
        store_password = sdk["RELEASE_STORE_PASSWORD"]
        with urlopen(sdk["KEY_CYXBS_URL"], timeout=60) as response:
            keystore.write_bytes(response.read())
        if not keystore.stat().st_size:
            raise ValueError("下载的正式签名文件为空")

    # BuildConfig 需要带双引号的 Java 字面量，Gradle 中的签名字段使用原始值。
    fields = {name: json.dumps(sdk.get(name, "")) for name in FIELDS}
    signing_values = {
        "RELEASE_KEY_ALIAS": alias,
        "RELEASE_KEY_PASSWORD": password,
        "RELEASE_STORE_PASSWORD": store_password,
    }
    values = {
        "buildConfigField": fields,
        "manifestPlaceholders": {"amap_apikey": json.dumps(sdk.get("AMAP_APIKEY", ""))},
        "sign": signing_values,
    }
    lines = ["ext.secret = ["]
    for group, entries in values.items():
        lines.append(f"  {group}: [")
        lines.extend(f"    {key}: {groovy_string(value)}," for key, value in entries.items())
        lines.append("  ],")
    lines.append("]")
    (directory / "secret.gradle").write_text("\n".join(lines) + "\n", encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("signing", choices=("test", "release"))
    create_secret(parser.parse_args().signing)
