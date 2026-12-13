package com.cyxbs.ci.mock

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnitRunner

/** 为被测 App 配置临时 HTTP 后端，普通 App 启动不会进入此 Runner。 */
class MockTestRunner : AndroidJUnitRunner() {
  /** 在 [app] 初始化前设置临时后端地址，UI 用例通过已重置的模拟器完成首次登录。 */
  override fun callApplicationOnCreate(app: Application) {
    val arguments = InstrumentationRegistry.getArguments()
    val baseUrl = requireNotNull(arguments.getString("mockTestBaseUrl")) { "请通过 .github/mock-test/run.py 启动临时后端" }
    System.setProperty("CYXBS_MOCK_TEST_BASE_URL", baseUrl)
    super.callApplicationOnCreate(app)
  }
}
