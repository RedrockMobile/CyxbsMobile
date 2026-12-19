package com.cyxbs.functions.update.service.source

internal const val GITHUB_REPO = "RedrockMobile/CyxbsMobile"
internal const val GITHUB_RELEASES = "https://github.com/$GITHUB_REPO/releases"

private const val GH_PROXY = "https://gh-proxy.com/"

/** 任意仓库的 GitHub 下载链接都沿用查询时的代理，其他域名和已加代理的链接原样保留。 */
internal fun UpdateSource.viaGhProxy(): UpdateSource = UpdateSource { fetch ->
  val info = request { url -> fetch(GH_PROXY + url) }
  if (info.apkUrl.startsWith("https://github.com/", ignoreCase = true)) {
    info.copy(apkUrl = GH_PROXY + info.apkUrl)
  } else {
    info
  }
}
