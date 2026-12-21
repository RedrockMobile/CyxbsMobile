"""在一次 Xcode Cloud 编译期间转发公开 Maven 下载。

#667 的 Cloud 归档多次在访问 Maven Central 和 Google Maven 时发生 Connection reset。
降低 Gradle worker 数也会拖慢 Kotlin 编译，因此用本机代理单独限制同时进行的下载。
默认一次只下载一个依赖，待 Cloud 验证稳定后可调高 IOS_CLOUD_MAVEN_DOWNLOAD_CONCURRENCY。
这是项目的保守初值，社区案例没有给出并发上限，也没有证据说明 Apple 禁止并发。

Kotlin 社区讨论（同一作者先限制 worker，后改用代理）：
https://slack-chats.kotlinlang.org/t/26788882/hi-build-on-xcode-cloud-fails-with-connection-reset-by-peer-
"""

import os
import shutil
import subprocess
import sys
import threading
from http.client import HTTPException
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, Request, build_opener


# 只代理项目使用的公开仓库，不转发鉴权信息。
HOSTS = ("repo.maven.apache.org", "dl.google.com", "plugins.gradle.org",
         "central.sonatype.com", "jitpack.io", "maven.aliyun.com")


def download_limit():
    """读取 Cloud 工作流的下载并发数。拒绝零值，避免所有下载永久等待。"""
    config = Path(__file__).with_name(".maven-concurrency")
    value = config.read_text() if config.exists() else os.environ.get("IOS_CLOUD_MAVEN_DOWNLOAD_CONCURRENCY", "")
    value = value.strip() or "1"
    if not value.isdecimal() or int(value) < 1:
        sys.exit("error: IOS_CLOUD_MAVEN_DOWNLOAD_CONCURRENCY 必须是正整数")
    return int(value)


class SecureRedirect(HTTPRedirectHandler):
    """插件仓库会跳转到 CDN。只跟随 HTTPS 跳转，保留 Gradle 的 HEAD 探测。"""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        """禁止降级到明文下载。"""
        if not newurl.startswith("https://"):
            raise OSError("仓库重定向到非 HTTPS 地址")
        return Request(newurl, method=req.get_method())


class MavenDownload(BaseHTTPRequestHandler):
    """仅供本机 Gradle 读取依赖，保留仓库状态码，让 Gradle 决定是否查下一个源。"""

    def log_request(self, code="-", size="-"):
        """隐藏正常下载和缺包探测，避免 Cloud 日志被截断。"""
        if code not in (200, 404):
            super().log_request(code, size)

    def do_GET(self):
        """限流覆盖从发请求到传输结束的全过程，大文件直接流式转发。"""
        host, _, path = self.path[1:].partition("/")
        if host not in HOSTS:
            self.send_error(403)
            return
        request = Request(f"https://{host}/{path}", method=self.command)
        with self.server.downloads:
            try:
                response = build_opener(SecureRedirect).open(request, timeout=60)
            except HTTPError as error:
                response = error
            except (OSError, HTTPException) as error:
                self.log_error("仓库连接失败 %s: %s", host, error)
                self.send_error(502)
                return
            with response:
                self.send_response(response.status)
                for key in ("Content-Length", "Content-Type", "ETag", "Last-Modified", "X-Checksum-Sha1", "Retry-After"):
                    if key in response.headers:
                        self.send_header(key, response.headers[key])
                self.end_headers()
                if self.command == "GET":
                    shutil.copyfileobj(response, self.wfile)

    do_HEAD = do_GET


def run_gradle(command):
    """仅本次调用注入仓库地址，退出时关闭代理并透传 Gradle 的返回码。"""
    with ThreadingHTTPServer(("127.0.0.1", 0), MavenDownload) as server:
        # 根工程和 build-logic 使用同一个代理，共享下载名额。
        limit = download_limit()
        server.downloads = threading.BoundedSemaphore(limit)
        print(f"Xcode Cloud Maven 下载并发上限为 {limit}，Gradle 编译并发不变", flush=True)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            script = Path(__file__).with_name("cloud.init.gradle")
            return subprocess.call([*command, "--init-script", str(script),
                                    f"-Dcyxbs.maven.port={server.server_port}",
                                    f"-Dcyxbs.maven.hosts={','.join(HOSTS)}"])
        finally:
            server.shutdown()


if __name__ == "__main__":
    sys.exit(run_gradle(sys.argv[1:]))
