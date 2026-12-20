package com.cyxbs.components.utils.network.plugin

import com.cyxbs.components.utils.network.END_POINT_REDROCK_PROD
import io.ktor.http.URLProtocol
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Android、iOS 使用同一套应急地址解析规则。 */
class BackupAddressTest {
  /** 迁移后仅忽略与主站等价的根地址，同域的独立端口和网关前缀仍可使用。 */
  @Test
  fun ignoresPrimaryRootButPreservesAlternateRoutes() {
    assertNull(parseBackupAddress(END_POINT_REDROCK_PROD))
    assertNull(parseBackupAddress("$END_POINT_REDROCK_PROD:443/"))
    assertNull(parseBackupAddress("${END_POINT_REDROCK_PROD.uppercase()}./"))
    assertEquals(8443, parseBackupAddress("$END_POINT_REDROCK_PROD:8443")?.port)
    assertEquals("/gateway", parseBackupAddress("$END_POINT_REDROCK_PROD/gateway")?.encodedPath)
  }

  /** 允许显式端口和多级服务前缀，兼容省略协议的 IPv4 和带方括号的 IPv6。 */
  @Test
  fun acceptsServiceAddressesAndAlwaysUsesHttps() {
    for (input in listOf("backup.test", "//backup.test/", " https://backup.test ", "http://backup.test",
      "backup.test:0", "backup.test:")) {
      val url = assertNotNull(parseBackupAddress(input))
      assertEquals(URLProtocol.HTTPS, url.protocol)
      assertEquals("backup.test", url.host)
      assertEquals(443, url.port)
    }
    for (host in listOf("backup.test", "192.0.2.10", "[2001:db8::10]")) {
      val url = assertNotNull(parseBackupAddress("$host:8443/app/v2/"))
      assertEquals(host, url.host)
      assertEquals(8443, url.port)
      assertEquals("/app/v2/", url.encodedPath)
    }
  }

  /** 不允许空地址退化成 localhost，也不接受凭据、非法端口或混入业务查询参数的配置。 */
  @Test
  fun rejectsMissingOrInvalidServiceAddresses() {
    for (value in listOf(null, "", " ", "null", "//", "https://", "/api", "https:///api", "bad host",
      "ftp://backup.test", "user@backup.test", "backup.test:65536", "backup.test:bad",
      "backup.test?query=1", "backup.test/#fragment")) {
      assertNull(parseBackupAddress(value), value)
    }
  }
}
