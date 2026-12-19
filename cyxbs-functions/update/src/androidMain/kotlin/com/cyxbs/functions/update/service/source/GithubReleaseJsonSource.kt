package com.cyxbs.functions.update.service.source

import com.cyxbs.functions.update.api.UpdateInfo

/** 读取最新 Release 的静态更新附件，避免消耗 GitHub API 的匿名请求额度。 */
internal class GithubReleaseJsonSource : UpdateSource {
  /** 通过 [fetch] 获取与官网同格式的 JSON，核对 APK 与声明的版本是否一致。 */
  override suspend fun request(fetch: suspend (String) -> String): UpdateInfo {
    val body = fetch("$GITHUB_RELEASES/latest/download/cyxbsAppUpdate.json")
    return parseManifest(body).checkGithubApk()
  }
}
