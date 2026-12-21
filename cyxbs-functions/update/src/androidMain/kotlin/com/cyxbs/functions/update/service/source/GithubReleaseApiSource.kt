package com.cyxbs.functions.update.service.source

import com.cyxbs.components.config.serializable.defaultJson
import com.cyxbs.functions.update.api.UpdateInfo
import com.cyxbs.functions.update.bean.GithubUpdateInfo

private const val releasesApi = "https://api.github.com/repos/$GITHUB_REPO/releases"
private const val pageSize = 30

// 双端使用无后缀标签，单发 Android 保留平台后缀。两种标签都只提取版本号和构建号。
private val releaseTagPattern = Regex("""v(\d+\.\d+\.\d+)-([1-9]\d*)(?:-android)?""")

/** 静态更新清单不可用时，从 GitHub Release API 读取最新的 Android 更新。 */
internal class GithubReleaseApiSource : UpdateSource {
  /** 优先查 Latest。仅发 iOS 或尚未上传 APK 时，沿用同一条线路从新到旧查找 Android 正式包。 */
  override suspend fun request(fetch: suspend (String) -> String): UpdateInfo {
    val latest = defaultJson.decodeFromString<GithubUpdateInfo>(fetch("$releasesApi/latest"))
    latest.androidUpdate()?.let { return it }

    var page = 1
    val lastTags = mutableSetOf<String>()
    while (true) {
      val body = fetch("$releasesApi?per_page=$pageSize&page=$page")
      val releases = defaultJson.decodeFromString<List<GithubUpdateInfo>>(body)
      releases.firstNotNullOfOrNull { it.androidUpdate() }?.let { return it }
      // 部分代理可能忽略分页参数，重复返回同一页时交给下一条线路。
      if (releases.size < pageSize || !lastTags.add(releases.last().tag)) break
      page++
    }
    error("GitHub Release 中未找到 Android 正式包")
  }

  /** 跳过无效标签、草稿、预发布和缺少 APK 的记录，避免一条不匹配的记录中断整页查找。 */
  private fun GithubUpdateInfo.androidUpdate(): UpdateInfo? {
    if (draft || prerelease) return null
    val (versionName, versionCode) = releaseTagPattern.matchEntire(tag)?.destructured ?: return null
    val apk = assets.firstOrNull { it.downloadUrl.endsWith(".apk", ignoreCase = true) } ?: return null
    // GitHub 正文可能同时包含 iOS 文案。缺少 Android 段时继续查找可用的发布记录。
    val notes = body?.androidNotes() ?: return null
    return UpdateInfo(
      apkUrl = apk.downloadUrl,
      updateContent = notes,
      versionCode = versionCode.toLongOrNull() ?: return null,
      versionName = versionName,
    )
  }

  /** 只读取独占一行的 Android 二级标题下的正文，保留列表、空行和 Emoji。 */
  private fun String.androidNotes(): String? = lineSequence()
    .dropWhile { it.trim() != "## Android" }
    .drop(1)
    .takeWhile { !it.trimStart().startsWith("## ") }
    .joinToString("\n")
    .trim()
    .ifEmpty { null }
}
