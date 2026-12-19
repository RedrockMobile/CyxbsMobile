package com.cyxbs.functions.update.service.source

import com.cyxbs.functions.update.api.UpdateInfo
import java.net.URI

/** 从掌邮官网查询更新，保留官网下发的 CDN 下载地址。 */
internal class WebsiteUpdateSource : UpdateSource {
  /** 读取官网的更新 JSON，下载地址无效或指向 ZIP 时交给下一节点。 */
  override suspend fun request(fetch: suspend (String) -> String): UpdateInfo {
    val info = parseManifest(fetch("https://app.redrock.team/cyxbsAppUpdate.json"))
    val apk = URI(info.apkUrl)
    require(apk.scheme == "https" && !apk.host.isNullOrBlank()) { "官网 APK 地址无效" }
    // 浏览器无法直接安装 CI 压缩包。只检查路径，避免查询参数影响后缀判断。
    require(!apk.path.endsWith(".zip", ignoreCase = true)) { "官网下发的是 ZIP 压缩包" }
    return info
  }
}
