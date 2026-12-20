package com.cyxbs.ci.mock

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnitRunner

/** 只有更新检查使用线上服务，其余用例必须在 App 初始化前注入临时后端。 */
class MockTestRunner : AndroidJUnitRunner() {
  /** 只允许单独选中 update 时省略 Mock 地址，避免配置缺失时把测试账号发到线上。 */
  override fun callApplicationOnCreate(app: Application) {
    val arguments = InstrumentationRegistry.getArguments()
    if (arguments.getString("class") != "${AppFlowTest::class.java.name}#update") {
      val baseUrl = requireNotNull(arguments.getString("mockTestBaseUrl")) { "请通过 .github/mock-test/run.py 启动临时后端" }
      System.setProperty("CYXBS_MOCK_TEST_BASE_URL", baseUrl)
    }
    super.callApplicationOnCreate(app)
  }
}
