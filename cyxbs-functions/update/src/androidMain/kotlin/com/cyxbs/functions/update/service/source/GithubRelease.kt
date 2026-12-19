package com.cyxbs.functions.update.service.source

internal const val GITHUB_REPO = "RedrockMobile/CyxbsMobile"
internal const val GITHUB_RELEASES = "https://github.com/$GITHUB_REPO/releases"

// 按优先级串行尝试，交替使用两个服务的入口，避免同一服务的备用域名连续阻塞。
private val proxyPrefixes = listOf(
  "https://gh-proxy.com/",
  "https://gh.geekertao.top/",
  "https://gh-proxy.org/",
  "https://ghfile.geekertao.top/",
)

/** 为当前查询方式组装代理链。只有全部代理失败，才交给下一种查询方式。 */
internal fun UpdateSource.viaGhProxies(): UpdateSource =
  proxyPrefixes.map { prefix -> viaGhProxy(prefix) }.reduce(UpdateSource::orElse)

/** 任意仓库的 GitHub 下载链接都沿用查询时的 [prefix]，其他域名和已加代理的链接原样保留。 */
private fun UpdateSource.viaGhProxy(prefix: String): UpdateSource = UpdateSource { fetch ->
  val info = request { url -> fetch(prefix + url) }
  if (info.apkUrl.startsWith("https://github.com/", ignoreCase = true)) {
    info.copy(apkUrl = prefix + info.apkUrl)
  } else {
    info
  }
}
