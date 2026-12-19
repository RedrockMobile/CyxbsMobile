package com.cyxbs.functions.update.service.source

import com.cyxbs.components.config.serializable.defaultJson
import com.cyxbs.functions.update.api.UpdateInfo
import kotlinx.coroutines.CancellationException

/** 更新消费链中的一个节点，负责请求并校验自己的更新信息。 */
internal fun interface UpdateSource {
  /** 通过 [fetch] 获取响应，返回可直接用于下载的更新信息，失败时抛出异常。 */
  suspend fun request(fetch: suspend (String) -> String): UpdateInfo

  /** 只有当前线路失败才交给 [next]，协程取消时立即终止整条链。 */
  fun orElse(next: UpdateSource) = UpdateSource { fetch ->
    try {
      request(fetch)
    } catch (error: CancellationException) {
      throw error
    } catch (_: Exception) {
      next.request(fetch)
    }
  }
}

/** 官网和 Release 附件共用同一格式，拒绝被默认值填充的空响应。 */
internal fun parseManifest(body: String): UpdateInfo {
  val info = defaultJson.decodeFromString<UpdateInfo>(body)
  require(info.versionCode > 0 && info.versionName.isNotBlank()) { "更新版本信息不完整" }
  return info
}
