package com.cyxbs.functions.update.service.source

import com.cyxbs.components.config.serializable.defaultJson
import com.cyxbs.functions.update.api.UpdateInfo
import com.cyxbs.functions.update.bean.GithubUpdateInfo

private val releaseTagPattern = Regex("""v(\d+\.\d+\.\d+)-([1-9]\d*)""")

/** 静态附件不可用时，从 GitHub Release API 查询更新，兼容没有 JSON 的旧版。 */
internal class GithubReleaseApiSource : UpdateSource {
  /** 从 v主版本.次版本.补丁-构建号 标签和 APK 附件还原更新信息，兼容发版使用的 .Apk 后缀。 */
  override suspend fun request(fetch: suspend (String) -> String): UpdateInfo {
    val body = fetch("https://api.github.com/repos/$GITHUB_REPO/releases/latest")
    val release = defaultJson.decodeFromString<GithubUpdateInfo>(body)
    val (versionName, versionCode) = releaseTagPattern.matchEntire(release.tag)?.destructured
      ?: error("GitHub Release 缺少有效版本标签")
    val apk = release.assets.firstOrNull { it.downloadUrl.endsWith(".apk", ignoreCase = true) }
      ?: error("GitHub Release 中缺少 APK")
    return UpdateInfo(
      apkUrl = apk.downloadUrl,
      updateContent = release.body,
      versionCode = versionCode.toLong(),
      versionName = versionName,
    )
  }
}
