package com.cyxbs.components.utils.network

import com.g985892345.provider.api.annotation.ImplProvider
import platform.Foundation.NSProcessInfo

/** 从测试进程读取完整接口地址，适用于 Debug 与 Release 模拟器构建。 */
@ImplProvider
internal object IosSimulatorMockTestEndpoint : MockTestEndpoint {
  override val baseUrl: String?
    get() = NSProcessInfo.processInfo.environment["CYXBS_MOCK_TEST_BASE_URL"] as? String
}
