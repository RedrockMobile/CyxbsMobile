package com.cyxbs.functions.update.service.source

import com.cyxbs.functions.update.api.UpdateInfo

internal const val GITHUB_REPO = "RedrockMobile/CyxbsMobile"
internal const val GITHUB_RELEASES = "https://github.com/$GITHUB_REPO/releases"
private const val GH_PROXY = "https://gh-proxy.com/"
internal val releaseTagPattern = Regex("""v(\d+\.\d+\.\d+)-(\d+)""")
private val apkName = Regex("""[\w.-]+\.apk""", RegexOption.IGNORE_CASE)

/** 校验原始下载链接，只接受掌邮仓库对应版本下的 APK，避免代理把浏览器引向站外。 */
internal fun UpdateInfo.checkGithubApk(): UpdateInfo {
  val tag = "v$versionName-$versionCode"
  val prefix = "$GITHUB_RELEASES/download/$tag/"
  require(
    versionCode > 0 && releaseTagPattern.matches(tag) && apkUrl.startsWith(prefix) &&
      apkName.matches(apkUrl.removePrefix(prefix))
  ) { "GitHub Release 的 APK 地址与版本不匹配" }
  return this
}

/** 让查询和下载都经过 GH-Proxy。先由原节点解析并校验 GitHub 原始链接，再加下载前缀。 */
internal fun UpdateSource.viaGhProxy(): UpdateSource = UpdateSource { fetch ->
  val info = request { url -> fetch(GH_PROXY + url) }
  info.copy(apkUrl = GH_PROXY + info.apkUrl)
}
