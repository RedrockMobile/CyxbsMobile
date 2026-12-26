import org.gradle.api.Project

/**
 * 读取 settings.gradle.kts 扫描应用入口时确定的平台，保证模块和源集使用同一组开关。
 *
 * @author 985892345
 * @date 2024/12/21
 */
object Multiplatform {
  /** 预编译插件生成 Kotlin DSL 访问器时会创建临时工程，它没有执行主工程的 settings。 */
  private fun optionalTargets(project: Project): List<*> {
    val extra = project.gradle.extensions.extraProperties
    val key = "cyxbs.multiplatform.targets"
    return if (extra.has(key)) extra[key] as List<*> else emptyList<String>()
  }

  fun androidOnly(project: Project) = optionalTargets(project).isEmpty()

  fun enableIOS(project: Project) = "ios" in optionalTargets(project)

  fun enableWeb(project: Project) = "web" in optionalTargets(project)

  fun enableDesktop(project: Project) = "desktop" in optionalTargets(project)

  // 运行 Android 的任务
  fun runAndroid(project: Project): Boolean {
    return project.gradle.startParameter.taskNames.any {
      it.contains("assembleRelease")
          || it.contains("assembleDebug")
          || it == "channelRelease"
          || it == "channelDebug"
          || it == "cyxbsRelease"
    }
  }

  // 运行 Desktop 的任务
  fun runDesktop(project: Project): Boolean {
    return project.gradle.startParameter.taskNames.any {
      it.contains("desktop")
          || it.contains("package")
    }
  }

  // 运行 WasmJs 的任务
  fun runWasmJs(project: Project): Boolean {
    return project.gradle.startParameter.taskNames.any {
      it.contains("wasmJs")
    }
  }

}
