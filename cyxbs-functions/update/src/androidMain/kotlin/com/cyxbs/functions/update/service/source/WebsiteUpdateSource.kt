package com.cyxbs.functions.update.service.source

import com.cyxbs.functions.update.api.UpdateInfo

/** 从掌邮官网查询更新，保留官网下发的 CDN 下载地址。 */
internal class WebsiteUpdateSource : UpdateSource {
  /** 通过 [fetch] 读取官网更新清单，保留下发的下载地址。 */
  override suspend fun request(fetch: suspend (String) -> String): UpdateInfo {
    return parseManifest(fetch("https://app.redrock.team/cyxbsAppUpdate.json"))
  }
}
