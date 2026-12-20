"""Android mapping 和 iOS dSYM 共用同一版 Bugly 官方工具、文件校验和上传结果判断。"""

import shutil
import subprocess
import zipfile
from pathlib import Path
from urllib.request import Request, urlopen

from release.verify import sha256_file


# 与官网和本地说明文档配套的 3.3.5 JAR 完全一致；升级时同步核对版本、哈希和成功日志。
TOOL_URL = "https://bugly.qq.com/v2/sdk?id=d796e9d7-0423-422f-9eb9-63b6e16ef4f9"
TOOL_SHA256 = "351273b825254d2c2a83bcb5761ef908b1a1b278f54ee018d9555b5381e15f68"
SUCCESS_MESSAGE = "上传成功！您可以在异常详情页点击"


def verify_tool(tool: Path) -> None:
    """仅允许执行已核实的官方 3.3.5 JAR，本地指定工具同样需要核对哈希。"""
    if not tool.is_file() or sha256_file(tool) != TOOL_SHA256:
        raise ValueError("Bugly 上传工具缺失或 SHA256 不一致，请核对官方 3.3.5 工具")


def download_tool(directory: Path) -> Path:
    """从官网流式下载 ZIP，仅提取唯一 JAR 并验哈希，不解压其他文件或提交二进制。"""
    archive = directory / "bugly-symbol.zip"
    # 官网下载需要下载页来源与浏览器请求头，不需要账号或上传密钥。
    headers = {"User-Agent": "Mozilla/5.0", "Referer": "https://bugly.qq.com/v2/downloads"}
    with urlopen(Request(TOOL_URL, headers=headers), timeout=180) as response, archive.open("wb") as target:
        shutil.copyfileobj(response, target)
    tool = directory / "buglyqq-upload-symbol.jar"
    with zipfile.ZipFile(archive) as package:
        jars = [name for name in package.namelist() if name.endswith("/buglyqq-upload-symbol.jar")]
        if len(jars) != 1:
            raise ValueError("Bugly 工具 ZIP 必须包含唯一的 buglyqq-upload-symbol.jar")
        with package.open(jars[0]) as source, tool.open("wb") as target:
            shutil.copyfileobj(source, target)
    verify_tool(tool)
    return tool


def check_upload_result(returncode: int, output: str) -> None:
    """工具可能吞异常并返回 0，必须同时看到最终成功提示才能判定补传成功。"""
    if returncode != 0 or SUCCESS_MESSAGE not in output or "上传符号表出错" in output:
        raise RuntimeError("Bugly 符号表上传未确认成功，请查看上方脱敏日志后补传")


def upload_symbols(directory: Path, tool: Path, *, app_id: str, app_key: str,
                   bundle: str, version: str, platform: str, source: Path) -> None:
    """在临时目录执行已校验哈希的工具；Android 传 mapping 文件，iOS 传存放 dSYM 的目录。"""
    # Android SDK 只设置 appVersion，不额外传 buildNo。iOS 由工具按镜像 UUID 匹配。
    command = [
        "java", "-Dfile.encoding=UTF-8", "-jar", str(tool),
        "-appid", app_id, "-appkey", app_key, "-bundleid", bundle,
        "-version", version, "-platform", platform,
        "-inputMapping" if platform == "Android" else "-inputSymbol", str(source),
    ]
    # 工具可能回显参数。捕获标准输出和错误，异常也不能携带原始命令或凭据。
    try:
        result = subprocess.run(command, cwd=directory, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, text=True, encoding="utf-8",
                                errors="replace", timeout=900, check=False)
    except subprocess.TimeoutExpired:
        raise RuntimeError("Bugly 符号表上传超过 15 分钟，请稍后补传") from None
    output = result.stdout.replace(app_key, "***").replace(app_id, "***")
    print(output, end="" if output.endswith("\n") else "\n")
    check_upload_result(result.returncode, output)
