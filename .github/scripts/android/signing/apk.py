"""在独立 Runner 上重签 Android 双包。输入只当作数据，绝不运行候选提交中的代码。"""

import argparse
import base64
import os
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

# 与已发布的 v7.0.0-94 证书比对，防止把编译用的测试证书带到正式发布。
CERTIFICATE = "35ffc76cbce50dfa8ad5e3e6d6f4177333339a44f7766f2c3b6bd688ab75782e"
APP = "pro-release.apk"
TEST = "android-ui-test.apk"


def sdk(tool, *args, env=None):
    """使用 Runner 自带的固定 Android Build Tools，避免执行来自构建附件的同名工具。"""
    binary = Path(os.environ["ANDROID_HOME"]) / "build-tools" / "36.0.0" / tool
    return subprocess.check_output([binary, *args], text=True, env=env)


def check_certificate(path, expected):
    """同时验证 APK 签名有效且签名者唯一。正式发布前再次独立执行。"""
    result = sdk("apksigner", "verify", "--print-certs", path)
    if re.findall(r"^Signer #\d+ certificate SHA-256 digest: (\w+)$", result, re.M) != [expected]:
        raise ValueError("APK 证书不匹配，禁止发布")


def check_inputs(root, tag):
    """签名前限定包名、版本、ABI 和 instrumentation 目标，禁止签发其他应用。"""
    version, code = tag.removesuffix("-android").removeprefix("v").split("-")
    app = sdk("aapt", "dump", "badging", root / APP)
    if (not app.startswith(f"package: name='com.mredrock.cyxbs' versionCode='{code}' versionName='{version}' ")
            or "native-code: 'arm64-v8a'" not in app.splitlines() or "application-debuggable" in app):
        raise ValueError("应用包名、版本或 ARM64 Release 配置不匹配")
    ui = sdk("aapt", "dump", "badging", root / TEST)
    manifest = sdk("aapt", "dump", "xmltree", root / TEST, "AndroidManifest.xml")
    if (not ui.startswith("package: name='com.mredrock.cyxbs.mocktest' ") or "testOnly='-1'" not in ui
            or re.findall(r'android:targetPackage\(.*?\)="([^"]+)"', manifest) != ["com.mredrock.cyxbs"]
            or '"com.cyxbs.ci.mock.MockTestRunner"' not in manifest):
        raise ValueError("UI 测试包或 instrumentation 目标异常")


def sign_pair(archive, output, tag, jar, expected=CERTIFICATE):
    """只读取固定的两个 APK，替换编译证书，恢复 official 渠道并核对最终签名。"""
    keystore = base64.b64decode(os.environ.pop("ANDROID_KEYSTORE_BASE64"), validate=True)
    alias = os.environ.pop("ANDROID_RELEASE_KEY_ALIAS")
    passwords = {key: os.environ.pop(key) for key in ("ANDROID_RELEASE_STORE_PASSWORD", "ANDROID_RELEASE_KEY_PASSWORD")}
    output.mkdir()
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        with zipfile.ZipFile(archive) as package:
            if sorted(package.namelist()) != sorted([APP, TEST]):
                raise ValueError("待签名附件只能包含两份 APK")
            for name in (APP, TEST):
                (root / name).write_bytes(package.read(name))
        check_inputs(root, tag)
        # 密码只传给 apksigner，不放入命令行、构建缓存或产物目录。
        key = root / "signing.keystore"
        key.write_bytes(keystore)
        for name in (APP, TEST):
            sdk("apksigner", "sign", "--ks", key, "--ks-key-alias", alias,
                "--ks-pass", "env:ANDROID_RELEASE_STORE_PASSWORD", "--key-pass", "env:ANDROID_RELEASE_KEY_PASSWORD",
                "--v4-signing-enabled", "false", "--out", output / name, root / name, env={**os.environ, **passwords})
    # 重签会覆盖原签名块。使用与项目相同的 VasDolly 版本恢复渠道，检查实际读回值。
    app = (output / APP).resolve()
    command = ["java", "-jar", jar]
    subprocess.run([*command, "put", "-c", "official", app, app], check=True, stdout=subprocess.DEVNULL)
    if "Channel: official,len=8" not in subprocess.check_output([*command, "get", "-c", app], text=True).splitlines():
        raise ValueError("official 渠道写入失败")
    for name in (APP, TEST):
        check_certificate(output / name, expected)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--verify", type=Path, help="只校验 APK 正式证书，不读取私钥")
    args = parser.parse_args()
    if args.verify:
        check_certificate(args.verify, CERTIFICATE)
    else:
        temp = Path(os.environ["RUNNER_TEMP"])
        sign_pair(temp / "input.zip", temp / "signed", os.environ["RELEASE_TAG"], temp / "VasDolly.jar")
