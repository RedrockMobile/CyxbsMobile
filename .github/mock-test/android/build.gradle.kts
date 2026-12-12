plugins {
  alias(libs.plugins.androidApplication)
}

android {
  namespace = "com.cyxbs.ci.mock"
  compileSdk = libs.versions.android.compileSdk.get().toInt()

  defaultConfig {
    applicationId = "com.mredrock.cyxbs.mocktest"
    minSdk = libs.versions.android.minSdk.get().toInt()
    targetSdk = libs.versions.android.targetSdk.get().toInt()
  }

  compileOptions {
    val javaVersion = JavaVersion.toVersion(libs.versions.javaTarget.get())
    sourceCompatibility = javaVersion
    targetCompatibility = javaVersion
  }
}

dependencies {
  // 仅保留 Runner 和 UI Automator，避免测试 APK 带入 App 已有的协程实现。
  implementation(libs.androidx.test.runner)
  implementation("androidx.test.uiautomator:uiautomator:2.3.0")
}

// Android 要求跨 APK 的 instrumentation 与被测 Release 应用使用同一证书。
val releaseSigning = rootDir.resolve("../../../build-logic/secret/secret.gradle")
if (releaseSigning.isFile) {
  apply(from = releaseSigning)
  val secret = extensions.extraProperties["secret"] as Map<*, *>
  val signing = secret["sign"] as Map<*, *>
  android.signingConfigs.named("debug") {
    storeFile = releaseSigning.resolveSibling("key-cyxbs")
    storePassword = signing["RELEASE_STORE_PASSWORD"] as String
    keyAlias = signing["RELEASE_KEY_ALIAS"] as String
    keyPassword = signing["RELEASE_KEY_PASSWORD"] as String
  }
}
