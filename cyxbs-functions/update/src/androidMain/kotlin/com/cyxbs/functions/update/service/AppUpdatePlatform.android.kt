package com.cyxbs.functions.update.service

import android.content.Intent
import androidx.core.net.toUri
import com.cyxbs.components.init.appTopActivity
import com.cyxbs.components.utils.network.HttpClientNoToken
import com.cyxbs.components.utils.utils.get.getAppVersionCode
import com.cyxbs.components.utils.utils.get.getAppVersionName
import com.cyxbs.functions.update.api.UpdateInfo
import com.cyxbs.functions.update.service.source.GhProxyReleaseApiSource
import com.cyxbs.functions.update.service.source.GhProxyReleaseJsonSource
import com.cyxbs.functions.update.service.source.GithubReleaseApiSource
import com.cyxbs.functions.update.service.source.GithubReleaseJsonSource
import com.cyxbs.functions.update.service.source.WebsiteUpdateSource
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText

/** Android 通过公开更新源检查版本，在外部浏览器中下载安装包。 */
actual object AppUpdatePlatform {
  // 官网失败后先尝试所有代理的静态清单，再尝试代理 API，最后直连 GitHub。成功即停止。
  internal val updateChain = WebsiteUpdateSource()
    .orElse(GhProxyReleaseJsonSource())
    .orElse(GhProxyReleaseApiSource())
    .orElse(GithubReleaseJsonSource())
    .orElse(GithubReleaseApiSource())

  /** 匿名查询公开更新源，全部失败时将最后一次异常交给共享检查器。 */
  actual suspend fun requestUpdateInfo(): UpdateInfo = updateChain.request { url ->
    // Release 附件可能以二进制类型返回，统一按文本读取，不依赖 Content-Type。
    HttpClientNoToken.get(url).bodyAsText()
  }

  actual fun isNewVersion(info: UpdateInfo): Boolean {
    val appVersionCode = getAppVersionCode()
    return when {
      info.versionCode == appVersionCode -> {
        val name = getAppVersionName()
        // 名字不相等，说明安装的版本有问题，可能是测试版
        name != info.versionName
      }
      info.versionCode < appVersionCode -> false
      else -> true
    }
  }

  actual fun clickDownload(downloadUrl: String) {
    /*
    * 22-8-30
    * 因为应用内更新有很多毛病，所以采用浏览器下载
    * */
    runCatching {
      appTopActivity.get()?.startActivity(
        Intent(Intent.ACTION_VIEW, downloadUrl.toUri())
      )
    }.onFailure {
      // 如果 activity 找不到，可能链接存在问题，重定向到官网
      appTopActivity.get()?.startActivity(
        Intent(Intent.ACTION_VIEW, "https://app.redrock.team/#/download".toUri())
      )
    }
  }
}
