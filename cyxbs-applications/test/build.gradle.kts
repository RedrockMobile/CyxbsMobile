import apk.findOfficialReleaseApk
import apk.installAndShareApk
import com.android.build.api.artifact.SingleArtifact

plugins {
  id("manager.app-android")
  alias(libs.plugins.vasdolly) // 腾讯打包插件 https://github.com/Tencent/VasDolly
}

useKtProvider()

// 测试使用，设置 test 暂时不依赖的模块
val excludeList = mutableListOf<String>(

)

dependencies {
  // 根 gradle 中包含的所有子模块
  project.rootProject.subprojects.filter {
    it.name !in excludeList
        && it != project
        && it.name != "debug" // lib_debug 单独依赖
        && !it.path.contains("cyxbs-applications")
        && !it.path.contains("cyxbs-compiler")
        && !it.name.startsWith("cyxbs-")
        && it.name != "lib_common" // lib_common 由其他模块间接依赖
  }.forEach {
    api(it)
  }

  implementation(libs.bundles.projectBase)

  debugImplementation(projects.cyxbsFunctions.debug)
}

android {
  signingConfigs {
    create("config") {
      keyAlias = "androiddebugkey"
      keyPassword = "android"
      storePassword = "android"
      storeFile = projectDir.resolve("debug.keystore") // 使用官方的默认密钥
    }
  }

  buildTypes {
    release {
      signingConfig = signingConfigs.getByName("config")
    }
    debug {
      signingConfig = signingConfigs.getByName("config")
    }
  }
}

// channel 闭包，这是腾讯的多渠道打包，输出文件在 test 模块的 build/chanel 文件夹下
// ./gradlew channelRelease
channel {
  //指定渠道文件
  channelFile = rootDir.resolve("build-logic").resolve("channel.txt")
  //多渠道包的输出目录，默认为new File(project.buildDir,"channel")
  outputDir = project.layout.buildDirectory.get().asFile.resolve("channel")
  //多渠道包的命名规则，默认为：${appName}-${versionName}-${versionCode}-${flavorName}-${buildType}-${buildTime}
  apkNameFormat = "掌上重邮-\${versionName}-\${flavorName}-\${buildType}-\${buildTime}"
  //快速模式：生成渠道包时不进行校验（速度可以提升10倍以上，默认为false）
  fastMode = false
  //buildTime的时间格式，默认格式：yyyyMMdd-HHmmss
  buildTimeDateFormat = "yyyyMMdd-HHmm"
  //低内存模式（仅针对V2签名，默认为false）：只把签名块、中央目录和EOCD读取到内存，不把最大头的内容块读取到内存，在手机上合成APK时，可以使用该模式
  lowMemory = false
}

// 快速构建 test 模块的 Debug 包并安装
androidComponents.onVariants(androidComponents.selector().withName("debug")) { variant ->
  // 让 AGP 用分享后缀生成 APK，产物元数据也会记录相同的文件名。
  variant.outputs.single().outputFileName.set("test-debug.Apk")
  val adb = androidComponents.sdkComponents.adb
  val apkDirectory = variant.artifacts.get(SingleArtifact.APK)
  val apkLoader = variant.artifacts.getBuiltArtifactsLoader()
  val applicationId = variant.applicationId
  val processProviders = providers

  tasks.register("buildDebugAndInstall") {
    group = "com.tencent.vasdolly"
    description = "打包、覆盖安装并启动 test Debug 应用，同时生成 APK 分享文件。"
    dependsOn("assembleDebug")
    notCompatibleWithConfigurationCache("安装时需要加载 AGP 生成的 APK 元数据")
    doLast {
      val apk = apkLoader.load(apkDirectory.get())?.elements?.singleOrNull()
        ?: error("安装需要 test 模块生成一个 Debug APK。")
      processProviders.installAndShareApk(
        apk = File(apk.outputFile),
        adb = adb.get().asFile,
        applicationId = applicationId.get(),
        logger = logger,
      )
    }
  }
}

// 快速构建 test 模块的 Release 包并安装
androidComponents.onVariants(androidComponents.selector().withName("release")) { variant ->
  val adb = androidComponents.sdkComponents.adb
  val applicationId = variant.applicationId
  val processProviders = providers

  tasks.register("buildReleaseAndInstall") {
    group = "com.tencent.vasdolly"
    description = "打包 official 渠道的 Release APK，覆盖安装并启动应用。"
    dependsOn("channelRelease")
    notCompatibleWithConfigurationCache("安装时需要读取 VasDolly 的渠道产物目录")
    doLast {
      processProviders.installAndShareApk(
        apk = channel.outputDir.findOfficialReleaseApk(),
        adb = adb.get().asFile,
        applicationId = applicationId.get(),
        logger = logger,
      )
    }
  }
}

tasks.all {
  if (name == "channelRelease" || name == "wasmJsBrowserDevelopmentRun") {
    // 抑制 channelRelease 不能缓存的报错
    notCompatibleWithConfigurationCache("suppres configuration cache")
  }
}
