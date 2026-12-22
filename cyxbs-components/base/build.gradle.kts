plugins {
  id("manager.lib")
  id("kmp.compose")
}

useNetwork() // 网络请求
useKtProvider() // api 模块服务提供
useNavigation() // navigation 跳转
useUnitTest(androidReturnDefaultValues = true) // Host Test 中 Compose 的 Android Trace 使用空实现

kotlin {
  sourceSets {
    // 仅当 Desktop 目标存在时注册它的整组测试依赖。
    findByName("desktopTest")?.dependencies {
      implementation(libs.compose.ui.test.junit4)
      implementation(kotlin("test"))
      implementation(libs.kotlinx.coroutines.test)
    }
    commonMain.dependencies {
      api(projects.cyxbsComponents.init)
      implementation(projects.cyxbsComponents.utils)
      implementation(projects.cyxbsComponents.config)
      implementation(projects.cyxbsComponents.view)
      implementation(projects.cyxbsComponents.account.api)
      implementation(projects.cyxbsPages.login.api)
      implementation(libs.multiweb.compose)
    }
    androidMain.dependencies {
      implementation(libs.bundles.projectBase)
      implementation(libs.bundles.views)
      implementation(libs.photoView)
      implementation(libs.slideShow)
      implementation(libs.glide)
    }
  }
}
