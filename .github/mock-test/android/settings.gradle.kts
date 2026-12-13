pluginManagement {
  repositories {
    google()
    mavenCentral()
    gradlePluginPortal()
  }
}

dependencyResolutionManagement {
  repositories {
    google()
    mavenCentral()
  }
  versionCatalogs {
    create("libs") {
      from(files("../../../gradle/libs.versions.toml"))
    }
  }
}

// 独立构建测试 APK。根工程的模块扫描会跳过带 settings 的目录。
rootProject.name = "cyxbs-mock-android"
