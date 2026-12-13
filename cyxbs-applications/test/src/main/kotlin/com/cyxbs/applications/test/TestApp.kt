package com.cyxbs.applications.test

import com.cyxbs.components.base.BaseApp
import com.g985892345.provider.cyxbsmobile.cyxbsapplications.test.TestKtProviderInitializer

/**
 * 日常测试应用始终启用调试功能，包括 CI 提供下载的 Release 包。
 *
 * @author 985892345
 * @date 2024/12/15
 */
class TestApp : BaseApp(debug = true) {
  override fun initProvider() {
    TestKtProviderInitializer.tryInitKtProvider()
  }
}
