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
    # Gradle 会缓存编译后的 Groovy 脚本。签名密码只放在工作区，运行时从脚本同目录读取。
    (directory / "secret.json").write_text(json.dumps(values), encoding="utf-8")
    (directory / "secret.gradle").write_text(
        "def config = new File(buildscript.sourceFile.parentFile, 'secret.json')\n"
        "ext.secret = new groovy.json.JsonSlurper().parse(config, 'UTF-8')\n",
        encoding="utf-8",
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("signing", choices=("test", "release"))
    create_secret(parser.parse_args().signing)
