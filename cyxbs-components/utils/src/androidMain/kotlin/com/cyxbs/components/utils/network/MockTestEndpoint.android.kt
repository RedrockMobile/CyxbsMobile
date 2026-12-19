package com.cyxbs.components.utils.network

import com.g985892345.provider.api.annotation.ImplProvider

/** 读取测试 Runner 为当前 Android 进程设置的临时后端地址。 */
@ImplProvider
internal object AndroidMockTestEndpoint : MockTestEndpoint {
  override val baseUrl: String?
    get() = System.getProperty("CYXBS_MOCK_TEST_BASE_URL")
}
