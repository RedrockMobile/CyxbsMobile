import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import rule.ModuleNamespaceCheckRule

plugins {
  id("com.android.kotlin.multiplatform.library")
  id("kmp.base")
}

ProjectChecker.config(project) // 项目检查工具

kotlin {
  android {
    namespace = ModuleNamespaceCheckRule.getCorrectNamespace(project)
    // KMP 的 Android 库也需要用 37.1 编译，才能消费新版 Compose 的 Android 产物。
    compileSdk {
      version = release(libsEx.versions.`android-compileSdk`.toInt()) {
        minorApiLevel = libsEx.versions.`android-compileSdkMinor`.toInt()
      }
    }
    minSdk = libsEx.versions.`android-minSdk`.toInt()
    // AGP 新 KMP Android 插件固定创建 androidDeviceTest 源集；通用依赖由 kmp.base 统一注入。
    withDeviceTest {
      instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compilerOptions {
      jvmTarget.set(JvmTarget.fromTarget(libsEx.versions.kotlinJvmTarget))
    }
    lint {
      abortOnError = false // 编译遇到错误不退出，可以一次检查多个错误，并且已执行的 task 下次执行会直接走缓存
      targetSdk = libsEx.versions.`android-targetSdk`.toInt()
    }
    androidResources {
      // 是否启动资源取决于是否还存在 /res 或 /composeResources 目录
      //noinspection WrongGradleMethod
      enable = project.projectDir.resolve("src").listFiles()
        ?.filter { it.name.lowercase().endsWith("main") && it.isDirectory }
        ?.any { it.resolve("res").exists() || it.resolve("composeResources").exists() }
        ?: false
      // 命名规范设置，因为多模块相同资源名在打包时会合并，所以必须强制开启
      val paths = project.path.split(":").drop(1)
      if (paths.size == 1) {
        resourcePrefix = project.name.substringAfter("_")
      } else if (paths.first().contains("cyxbs-")) {
        resourcePrefix = project.name
      } else {
        resourcePrefix = paths[paths.size - 2] + "_" + paths.last()
      }
    }
  }
  sourceSets {
    // withDeviceTest 创建固定的 androidDeviceTest 源集；统一注入所有 KMP Android 模块可复用的依赖。
    val androidDeviceTest by getting
    androidDeviceTest.dependencies {
      implementation(kotlin("test"))
      libsEx.bundles.`androidx-test`.forEach { implementation(it) }
    }
  }
}
