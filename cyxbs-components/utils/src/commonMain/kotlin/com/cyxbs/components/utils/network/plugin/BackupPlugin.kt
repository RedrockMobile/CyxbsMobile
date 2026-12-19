package com.cyxbs.components.utils.network.plugin

import com.cyxbs.components.init.appCoroutineScope
import com.cyxbs.components.utils.network.ApiWrapper
import com.cyxbs.components.utils.network.BASE_NORMAL_BACKUP_GET
import com.cyxbs.components.utils.network.END_POINT_REDROCK_PROD
import com.cyxbs.components.utils.network.HttpClientNoToken
import com.cyxbs.components.utils.network.getBaseUrl
import com.cyxbs.components.utils.network.shouldTryBackup
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.api.ClientPlugin
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.get
import io.ktor.http.Url
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile

/**
 * # 🚨 正式服备用地址下发指南（Android / iOS）👇
 *
 * **预留配置接口**　`GET https://be-prod.redrock.team/cloud-manager/check`（无需登录，外网部署待确认）
 * **后端响应**　HTTP 200，`Content-Type: application/json`
 * ```json
 * {"status":200,"info":"success","data":{"base_url":"backup.example.com"}}
 * ```
 * 运维需将 `data.base_url` 指向可用的备用站。当前主站是 `be-prod.redrock.team`，
 * 下发主站本身不会切换。要覆盖主站 DNS 故障，配置入口也要使用独立域名。
 *
 * **`base_url` 常见写法**
 * - 纯域名或带协议  `backup.example.com`、`https://backup.example.com`
 * - 域名加端口  `backup.example.com:8443`
 * - 多级路径前缀  `https://backup.example.com:8443/api/v2`（客户端会在其后追加原接口路径）
 * - IP 加端口，也可带路径  `192.0.2.10:8443/api`、`[2001:db8::10]:8443`
 *
 * 统一使用 HTTPS，默认端口 443，证书须匹配域名或 IP。更多格式见 [parseBackupAddress]。
 * - **启用**　主站 DNS 解析或建连失败 1 次即查配置，HTTP 502 不触发。
 *   Android 默认连接超时 5 秒，iOS 不支持单独设置连接超时。两端请求总超时默认 15 秒。
 *   Ktor 向备用站重试 1 次，返回 2xx 后，Ktor 和原生共用该地址直到进程退出。
 * - **停用**　下发主站地址即可停止新切换，已切换的进程重启后回主站。客户端只读配置，不调用 /switch。
 */
private val sharedBackupState = BackupState(appCoroutineScope) {
  HttpClientNoToken.loadBackupAddress()
}

internal val BackupPlugin = createBackupPlugin(sharedBackupState)

/**
 * 原生客户端发包时传入完整的 [originalUrl]。只有正式站已切换时才返回新地址，
 * 其余情况返回 null，原生保留原请求。读取不发起网络请求，也不将备用地址写入本地配置。
 */
fun nativeBackupUrl(originalUrl: String): String? = sharedBackupState.nativeBackupUrl(originalUrl)

/** cloud-manager 的 data 内容，未配置地址时不重试。 */
@Serializable
private data class BackupConfig(@SerialName("base_url") val baseUrl: String? = null)

/** 用无登录态客户端读取 /check 的 data.base_url，仅接受业务状态 200，网络与解析错误由 [BackupState] 处理。 */
internal suspend fun HttpClient.loadBackupAddress(): String? {
  val response = get(BASE_NORMAL_BACKUP_GET).body<ApiWrapper<BackupConfig>>()
  return response.takeIf { it.status == 200 }?.rawData?.baseUrl
}

/**
 * 只在正式服务解析域名或建立连接失败时尝试备用地址。登录和业务客户端共用 [state]，
 * 切换成功后本进程只请求备用站。[baseUrl] 按请求读取以排除开发和模拟环境。
 */
internal fun createBackupPlugin(
  state: BackupState,
  baseUrl: () -> String = ::getBaseUrl,
): ClientPlugin<Unit> {
  val production = Url(END_POINT_REDROCK_PROD)
  val configUrl = Url(BASE_NORMAL_BACKUP_GET)
  return createClientPlugin("BackupPlugin") {
    on(Send) { request ->
      val primary = request.url.build()
      // 配置接口也走无登录态客户端。同域时必须绕过切换，否则查询失败后会等待自己完成。
      if (primary == configUrl) return@on proceed(request)
      if (baseUrl() != END_POINT_REDROCK_PROD || primary.protocol != production.protocol ||
        primary.host != production.host || primary.port != production.port
      ) return@on proceed(request)

      val cached = state.current
      if (cached != null) {
        // 备用站失败直接交给调用方，避免短暂断网导致全局回切和重复查询配置。
        request.switchServiceAddress(cached, cached.withPath(primary))
        return@on proceed(request)
      }
      try {
        return@on proceed(request)
      } catch (failure: Exception) {
        if (!failure.shouldTryBackup()) throw failure
        val backup = state.lookup() ?: throw failure
        request.switchServiceAddress(backup, backup.withPath(primary))
        val call = proceed(request)
        // Ktor 在 Send 返回后才校验 HTTP 状态，不能让一次 404 或 502 锁定全进程。
        if (call.response.status.isSuccess()) state.activate(backup)
        return@on call
      }
    }
  }
}

/** [scope] 托管共享的 [loadAddress] 查询，只有业务请求成功后才保留地址，不持久化到磁盘。 */
internal class BackupState(
  private val scope: CoroutineScope,
  private val loadAddress: suspend () -> String?,
) {
  private val mutex = Mutex()
  private var pending: Deferred<Url?>? = null

  @Volatile
  var current: Url? = null
    private set

  /** 只替换正式站的完整前缀，保留原生已编码的路径和参数，避免误改相似域名和第三方接口。 */
  fun nativeBackupUrl(originalUrl: String): String? {
    val backup = current ?: return null
    if (!originalUrl.startsWith("$END_POINT_REDROCK_PROD/")) return null
    return backup.toString().trimEnd('/') + originalUrl.removePrefix(END_POINT_REDROCK_PROD)
  }

  /** 锁只保护任务选择，网络等待在锁外完成；查询失败后下一次连接故障可重新查询。 */
  suspend fun lookup(): Url? {
    val task = mutex.withLock {
      current?.let { return it }
      pending?.takeUnless { it.isCompleted } ?: scope.async {
        try {
          parseBackupAddress(loadAddress())
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          // 配置接口不可达或响应无法解析，保留原业务请求的连接异常。
          null
        }
      }.also { pending = it }
    }
    return task.await()
  }

  /** 并发切换时保留最先成功的地址，Ktor 和原生请求共用到进程退出。 */
  suspend fun activate(address: Url) = mutex.withLock {
    if (current == null) current = address
  }
}

/** 只拼接一次服务前缀，保留业务路径的编码、末尾斜杠及原请求上的查询参数。 */
private fun Url.withPath(original: Url): String =
  encodedPath.trimEnd('/') + "/" + original.encodedPath.trimStart('/')

/**
 * 将配置接口下发的 `base_url` 解析为备用服务的 HTTPS 基础地址。
 *
 * 支持以下写法，主机、端口和路径前缀可以组合使用。
 * - 域名可直接写成 `backup.example.com`，也可写成 `//backup.example.com` 或 `https://backup.example.com`。
 * - IPv4 可直接带端口，如 `192.0.2.10:8443`。IPv6 地址要用方括号包住，如 `[2001:db8::10]:8443`。
 * - 协议前缀不区分大小写。`http://` 也会转成 HTTPS。端口由 Ktor 解析，默认使用 443。
 *   例如 `http://backup.example.com:8080` 要求服务端在 8080 端口提供 HTTPS。
 * - 路径可包含多级前缀，末尾的斜杠可省略。只填写各接口共用的前缀，业务路径由 [withPath] 追加。
 *
 * 例如，配置为 `https://192.0.2.10:8443/app/v2/` 时，原课表请求 `/magipoke-jwzx/kebiao?week=3`
 * 会发往 `https://192.0.2.10:8443/app/v2/magipoke-jwzx/kebiao?week=3`。查询参数沿用原请求。
 *
 * @param value 后端返回的地址字符串。解析前会去掉首尾空白，地址内部不能包含空白或反斜杠。
 * @return 解析成功时返回 [Url]。未下发、空白、缺少主机、主机为 `localhost` 或 `null`、
 * 包含用户凭据、查询参数或片段，指向当前主站本身或 Ktor 解析失败时均返回 `null`，
 * 调用方保留原请求的连接异常。本函数不检查服务能否访问。
 */
internal fun parseBackupAddress(value: String?): Url? {
  val input = value?.trim() ?: return null
  val address = when {
    input.startsWith("https://", ignoreCase = true) || input.startsWith("http://", ignoreCase = true) ->
      input.substringAfter("://")
    else -> input.removePrefix("//")
  }
  // Ktor 可能将缺少主机的地址补成 localhost，先检查配置是否提供了主机。
  val authority = address.substringBefore('/')
  if (authority.isBlank() || "://" in address || '@' in authority ||
    address.any { it.isWhitespace() || it in "?#\\" }
  ) return null
  val url = runCatching { Url("https://$address") }.getOrNull() ?: return null
  if (url.host.equals("localhost", true) || url.host.equals("null", true)) return null
  // 下发主站根地址表示无需切换，同域的其他端口或路径前缀仍可作为备用入口。
  val host = url.host.trimEnd('.')
  val production = Url(END_POINT_REDROCK_PROD)
  if (host.equals(production.host, ignoreCase = true) && url.port == production.port &&
    url.encodedPath.trimEnd('/').isEmpty()
  ) return null
  return url
}
