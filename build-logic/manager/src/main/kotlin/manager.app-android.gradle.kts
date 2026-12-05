import com.android.build.api.artifact.SingleArtifact
import crash.AndroidCrashLinesTask
import nav.AppNavReportTask
import rule.ModuleNamespaceCheckRule

plugins {
  id("com.android.application")
}

ProjectChecker.config(project) // 项目检查工具

android {
  namespace = ModuleNamespaceCheckRule.getCorrectNamespace(project)
  // 通过 AGP 的次版本配置选择 Compose 依赖所需的 37.1 SDK。
  compileSdk {
    version = release(libsEx.versions.`android-compileSdk`.toInt()) {
      minorApiLevel = libsEx.versions.`android-compileSdkMinor`.toInt()
    }
  }
  defaultConfig {
    applicationId = Config.getApplicationId(project)
    minSdk = libsEx.versions.`android-minSdk`.toInt()
    targetSdk = libsEx.versions.`android-targetSdk`.toInt()
    versionCode = Config.versionCode(project)
    versionName = Config.versionName(project)
  }
  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        rootDir.resolve("build-logic")
          .resolve("manager")
          .resolve("proguard-rules.pro")
      )

      ndk {
        abiFilters += Config.releaseAbiFilters(project)
      }
    }
    debug {
      isMinifyEnabled = false
      proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        rootDir.resolve("build-logic")
          .resolve("manager")
          .resolve("proguard-rules.pro")
      )

      ndk {
        abiFilters += Config.debugAbiFilters
      }
    }
  }
  compileOptions {
    val javaVersion = libsEx.versions.javaTarget
    sourceCompatibility = JavaVersion.toVersion(javaVersion)
    targetCompatibility = JavaVersion.toVersion(javaVersion)
  }
  lint {
    abortOnError = false // 编译遇到错误不退出，可以一次检查多个错误，并且已执行的 task 下次执行会直接走缓存
  }
  // 命名规范设置，因为多模块相同资源名在打包时会合并，所以必须强制开启
  val paths = project.path.split(":").drop(1)
  if (paths.size == 1) {
    resourcePrefix = project.name.substringAfter("_")
  } else if (paths.first().contains("cyxbs-")) {
    resourcePrefix = project.name
  } else {
    resourcePrefix = paths[paths.size - 2] + "_" + paths.last()
  }
  packaging {
    jniLibs.excludes += Config.jniExclude
    resources.excludes += Config.resourcesExclude
  }
  buildFeatures {
    buildConfig = true
  }
  androidResources {
    // 行号表由生成任务先压缩，原样入包才能用同一个字节数判断 1 MiB 上限。
    noCompress += "r8lines"
  }
}

// 混淆文件提取任务，用于从混淆文件中提取出关键堆栈在崩溃弹窗中进行还原，便于用户直接截图反馈崩溃
// 因为我们小作坊没有专门的崩溃查看平台，所以采取这种原始的方式
androidComponents {
  onVariants(selector().withBuildType("release")) { variant ->
    if (!variant.isMinifyEnabled) return@onVariants
    val variantName = variant.name.replaceFirstChar { it.uppercaseChar() }
    val composeSources = rootProject.fileTree(rootProject.projectDir) {
      include("**/src/*Main/kotlin/**/*.kt", "**/src/main/kotlin/**/*.kt")
      include("**/src/*Main/java/**/*.kt", "**/src/main/java/**/*.kt")
      exclude("**/build/**", "**/.gradle/**")
    }
    val task = tasks.register<AndroidCrashLinesTask>("generate${variantName}AndroidCrashLineTable") {
      mappingFile.set(variant.artifacts.get(SingleArtifact.OBFUSCATION_MAPPING_FILE))
      budgetFile.set(rootProject.layout.projectDirectory.file("build-logic/crash-lines-budget.json"))
      checkout.set(rootProject.layout.projectDirectory)
      kotlinSources.from(composeSources)
    }
    // 资产合并依赖本任务，本任务再依赖本次 R8 映射，保证打包和签名前写入同一构建的结果。
    variant.sources.assets?.addGeneratedSourceDirectory(task, AndroidCrashLinesTask::assets)
  }
}

// 在 assembleDebug/assembleRelease 后自动聚合当前 app 依赖模块的 MainNav 报告到 <app>/MainNav.md
AppNavReportTask.register(project)
