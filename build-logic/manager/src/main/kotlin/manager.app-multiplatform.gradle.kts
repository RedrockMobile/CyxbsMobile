import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType

plugins {
  id("kmp.compose")
}

if (Multiplatform.enableIOS(project)) {
  kotlin {
    listOf(
      iosArm64(),
      iosSimulatorArm64()
    ).forEach { iosTarget ->
      iosTarget.binaries.framework {
        baseName = Config.getBaseName(project)
        isStatic = true
      }
      // 导出部分项目代码让 iOS 进行引用
      NativeBuildType.DEFAULT_BUILD_TYPES.forEach { type ->
        iosTarget.binaries.getFramework(type).apply {
          // 这里导出会导出很多东西，增加头文件体积，慎重选择导出的模块，能写在 pro iosMain 就尽量不导出
//        export(projects.)
        }
      }
    }
  }
}


if (Multiplatform.enableWeb(project)) {
  kotlin {
    js {
      binaries.executable()
    }

    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
      binaries.executable()
    }
  }
}

if (Multiplatform.enableDesktop(project)) {
  // JCEF 原生窗口访问 AWT peer；JBR 21 需要显式导出这些内部包。
  val jcefJvmArgs = buildList {
    add("--add-exports=java.desktop/sun.awt=ALL-UNNAMED")
    if (System.getProperty("os.name").startsWith("Mac", ignoreCase = true)) {
      add("--add-exports=java.desktop/sun.lwawt=ALL-UNNAMED")
      add("--add-exports=java.desktop/sun.lwawt.macosx=ALL-UNNAMED")
    }
  }
  // Hot Reload 的 JavaExec 任务不继承 compose.desktop.application 的启动参数。
  tasks.withType<JavaExec>().matching {
    it.name.startsWith("hotRun") || it.name.startsWith("hotDevRun")
  }.configureEach {
    jvmArgs(jcefJvmArgs)
  }
  compose.desktop {
    application {
      mainClass = "CyxbsDesktopAppKt"
      jvmArgs += jcefJvmArgs
      nativeDistributions {
        targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
        packageName = Config.getApplicationId(project)
        packageVersion = Config.composeDesktopVersion(project)
      }
      buildTypes {
        release {
          proguard {
            isEnabled.set(true)
            // ProGuard 7.7 优化 Compose UI 时会生成 JVM 无法加载的局部变量表，桌面包保留代码裁剪。
            optimize.set(false)
            configurationFiles.from(rootDir.resolve("build-logic")
              .resolve("manager")
              .resolve("proguard-rules.pro"))
          }
        }
      }
    }
  }
}
