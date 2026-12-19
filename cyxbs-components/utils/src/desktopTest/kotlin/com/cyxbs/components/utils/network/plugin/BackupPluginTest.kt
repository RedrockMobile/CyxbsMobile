package com.cyxbs.components.utils.network.plugin

import com.cyxbs.components.config.serializable.defaultJson
import com.cyxbs.components.utils.network.BASE_NORMAL_BACKUP_GET
import com.cyxbs.components.utils.network.END_POINT_REDROCK_DEV
import com.cyxbs.components.utils.network.END_POINT_REDROCK_PROD
import io.ktor.client.HttpClient
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.timeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.parametersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** 用内存引擎走真实 Ktor Send 流程，记录最终请求地址，不访问配置和课表服务。 */
class BackupPluginTest {
  private val primary = END_POINT_REDROCK_PROD
  private val course = "/magipoke-jwzx/kebiao?week=3"
  private val backup = "https://192.0.2.10:8443/api"

  /** 同域配置查询失败不能再次触发自己。只有成功响应中的独立备用地址才允许重试课表。 */
  @Test
  fun discoveryReadsCloudManagerResponseWithoutRecursing() = runBlocking {
    withTimeout(5_000) {
      lateinit var client: HttpClient
      val state = BackupState(this) { client.loadBackupAddress() }
      val sends = mutableListOf<String>()
      var config: String? = null
      client = HttpClient(RecordingHttpClientEngine { request ->
        val url = request.url.toString()
        sends += url
        when (url) {
          primary + course -> throw UnknownHostException("primary")
          BASE_NORMAL_BACKUP_GET -> jsonResponse(config ?: throw UnknownHostException("config"))
          backup + course -> jsonResponse("{}")
          else -> error("请求了意外地址 $url")
        }
      }) {
        install(ContentNegotiation) { json(defaultJson) }
        install(createBackupPlugin(state) { primary })
      }
      try {
        for (response in listOf(
          null,
          """{"status":200,"info":"success","data":{"base_url":"be-prod.redrock.team"}}""",
          """{"status":200,"info":"success","data":{}}""",
          """{"status":500,"info":"error","data":{"base_url":"$backup"}}""",
          """{"base_url":"$backup"}""",
        )) {
          config = response
          sends.clear()
          assertEquals("primary", assertFailsWith<UnknownHostException> { client.get(primary + course) }.message)
          assertEquals(listOf(primary + course, BASE_NORMAL_BACKUP_GET), sends)
          assertNull(state.current)
        }
        config = """{"status":200,"info":"success","data":{"base_url":"192.0.2.10:8443/api"}}"""
        sends.clear()
        client.get(primary + course)
        client.get(primary + course)
        assertEquals(listOf(primary + course, BASE_NORMAL_BACKUP_GET, backup + course, backup + course), sends)
        assertEquals(backup + course, state.nativeBackupUrl(primary + course))
      } finally { client.close() }
    }
  }

  /** 主站正常时不查配置；模拟 DNS 失败后重放原表单，随后不带 token 的刷新接口共用该地址。 */
  @Test
  fun retryPreservesFormAndSharesAddressAcrossClients() = runBlocking {
    var lookups = 0
    val state = BackupState(this) { lookups++; "192.0.2.10:8443/api/" }
    val plugin = createBackupPlugin(state) { primary }
    val sends = mutableListOf<String>()
    val tokenClient = HttpClient(RecordingHttpClientEngine { request ->
      sends += request.url.toString()
      if (request.url.encodedPath != "/ping") {
        assertEquals("Bearer test", request.headers[HttpHeaders.Authorization])
        assertEquals("stu_num=123", (request.body as FormDataContent).bytes().decodeToString())
        if (request.url.toString() == primary + course) throw UnknownHostException()
      }
      jsonResponse("{}")
    }) { install(plugin) }
    val anonymousClient = HttpClient(RecordingHttpClientEngine { request ->
      sends += request.url.toString()
      assertNull(request.headers[HttpHeaders.Authorization])
      jsonResponse("{}")
    }) { install(plugin) }
    try {
      tokenClient.get("$primary/ping")
      assertEquals(0, lookups)
      tokenClient.post(primary + course) {
        bearerAuth("test")
        setBody(FormDataContent(parametersOf("stu_num", "123")))
      }
      anonymousClient.post("$primary/magipoke/token/refresh")
      assertEquals(1, lookups)
      assertEquals(listOf("$primary/ping", primary + course, backup + course, "$backup/magipoke/token/refresh"), sends)
    } finally {
      tokenClient.close()
      anonymousClient.close()
    }
  }

  /** 备用站沿用默认或请求指定的超时，拒绝连接时直接返回异常。 */
  @Test
  fun backupRespectsTimeoutsAndPropagatesConnectionRefused() = runBlocking {
    val sends = mutableListOf<String>()
    val client = HttpClient(RecordingHttpClientEngine { request ->
      sends += request.url.toString()
      val timeout = request.getCapabilityOrNull(HttpTimeoutCapability)
      assertEquals(10_000L, timeout?.requestTimeoutMillis)
      assertEquals(if (sends.size <= 2) 6_000L else 3_000L, timeout?.connectTimeoutMillis)
      when (sends.size) {
        1 -> throw ConnectTimeoutException("主站连接超时")
        3 -> throw ConnectException("备用站拒绝连接")
      }
      jsonResponse("{}")
    }) {
      install(createBackupPlugin(BackupState(this@runBlocking) { backup }) { primary })
      install(HttpTimeout) {
        requestTimeoutMillis = 10_000
        // 故意与生产默认值不同，验证备用地址插件不会单独改写连接超时。
        connectTimeoutMillis = 6_000
      }
    }
    try {
      client.post(primary + course)
      assertFailsWith<ConnectException> {
        client.post(primary + course) { timeout { connectTimeoutMillis = 3_000 } }
      }
      assertEquals(listOf(primary + course, backup + course, backup + course), sends)
    } finally { client.close() }
  }

  /** 备用站连续解析失败也不重查配置，Ktor 和原生继续使用同一地址。 */
  @Test
  fun repeatedDnsFailuresKeepActiveBackup() = runBlocking {
    val sends = mutableListOf<String>()
    var lookups = 0
    val state = BackupState(this) { lookups++; backup }
    val client = HttpClient(RecordingHttpClientEngine { request ->
      sends += request.url.toString()
      if (sends.size in listOf(1, 3, 4)) throw UnknownHostException()
      jsonResponse("{}")
    }) { install(createBackupPlugin(state) { primary }) }
    try {
      client.get(primary + course)
      repeat(2) {
        assertFailsWith<UnknownHostException> { client.get(primary + course) }
        assertEquals(backup + course, state.nativeBackupUrl(primary + course))
      }
      client.get(primary + course)
      assertEquals(1, lookups)
      assertEquals(listOf(primary + course) + List(4) { backup + course }, sends)
    } finally { client.close() }
  }

  /** 未开启、配置故障或备用站 502 均不锁定进程，之后可以重新拉取。 */
  @Test
  fun failedDiscoveryOrBadResponseDoesNotStick() = runBlocking {
    var lookups = 0
    val client = HttpClient(RecordingHttpClientEngine { request ->
      if (request.url.toString() == primary + course) throw UnknownHostException("primary")
      jsonResponse("{}", if (lookups == 3) HttpStatusCode.BadGateway else HttpStatusCode.OK)
    }) {
      val state = BackupState(this@runBlocking) {
        when (++lookups) {
          1 -> null
          2 -> throw UnknownHostException("config")
          else -> backup
        }
      }
      install(createBackupPlugin(state) { primary })
    }
    try {
      repeat(2) {
        assertEquals("primary", assertFailsWith<UnknownHostException> { client.get(primary + course) }.message)
      }
      assertEquals(HttpStatusCode.BadGateway, client.get(primary + course).status)
      assertEquals(HttpStatusCode.OK, client.get(primary + course).status)
      assertEquals(4, lookups)
    } finally { client.close() }
  }

  /** 并发故障共用一次正在进行的远程查询，调用方之间不共用响应体。 */
  @Test
  fun concurrentFailuresShareLookup() = runBlocking {
    var lookups = 0
    val address = CompletableDeferred<String>()
    val client = HttpClient(RecordingHttpClientEngine { request ->
      if (request.url.toString().startsWith(primary)) throw UnknownHostException()
      jsonResponse("{}")
    }) {
      val state = BackupState(this@runBlocking) { lookups++; address.await() }
      install(createBackupPlugin(state) { primary })
    }
    try {
      val first = async { client.get(primary + course) }
      val second = async { client.get("$primary/token") }
      kotlinx.coroutines.yield()
      address.complete(backup)
      assertEquals(backup + course, first.await().call.request.url.toString())
      assertEquals("$backup/token", second.await().call.request.url.toString())
      assertEquals(1, lookups)
    } finally { client.close() }
  }

  /** 非正式环境、第三方地址、读写超时和 HTTP 错误均原样返回，不触发应急配置。 */
  @Test
  fun unrelatedRequestsNeverDiscoverBackup() = runBlocking {
    var lookups = 0
    var environment = primary
    val client = HttpClient(RecordingHttpClientEngine { request ->
      when (request.url.encodedPath) {
        "/timeout" -> throw SocketTimeoutException()
        "/502" -> jsonResponse("{}", HttpStatusCode.BadGateway)
        else -> throw UnknownHostException()
      }
    }) { install(createBackupPlugin(BackupState(this@runBlocking) { lookups++; backup }) { environment }) }
    try {
      assertFailsWith<SocketTimeoutException> { client.get("$primary/timeout") }
      assertEquals(HttpStatusCode.BadGateway, client.get("$primary/502").status)
      for (url in listOf(BASE_NORMAL_BACKUP_GET, "https://other.test/", "$primary:8443/test")) {
        assertFailsWith<UnknownHostException> { client.get(url) }
      }
      environment = END_POINT_REDROCK_DEV
      assertFailsWith<UnknownHostException> { client.get(primary + course) }
      assertEquals(0, lookups)
    } finally { client.close() }
  }
}
