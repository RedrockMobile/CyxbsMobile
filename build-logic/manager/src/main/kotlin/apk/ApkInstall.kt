package apk

import org.gradle.api.GradleException
import org.gradle.api.logging.Logger
import org.gradle.api.provider.ProviderFactory
import org.gradle.process.ExecOutput
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** 从 VasDolly 产物目录取最新的 official Release APK，跳过已改成分享后缀的旧包。 */
fun File.findOfficialReleaseApk(): File = listFiles()
  ?.filter { it.isFile && it.name.contains("-official-release-") && it.extension == "apk" }
  ?.maxByOrNull(File::lastModified)
  ?: error("未找到 official 渠道的 Release APK：$this")

/**
 * 用 adb 覆盖安装并启动应用，同时提供可分享的 `.Apk` 文件。
 *
 * @param apk 已构建完成的 APK，准备好分享文件后用该文件安装。
 * @param adb 当前 Android SDK 中的 adb，目标设备可通过环境变量 ANDROID_SERIAL 指定。
 * @param applicationId 实际安装的构建变体的应用 ID，用于启动应用。
 * @param logger 输出分享包路径的任务日志。
 * @throws GradleException adb 安装或启动失败，异常包含已生成的分享文件路径。
 */
fun ProviderFactory.installAndShareApk(
  apk: File,
  adb: File,
  applicationId: String,
  logger: Logger,
) {
  // 先准备分享文件，adb 本身无法启动时也能在异常里给出可用的路径。
  val shareApk = if (apk.extension == "Apk") apk else renameApkForSharing(apk)
  val apkLocation = "APK 分享文件：${shareApk.absolutePath}"
  try {
    runAdb(adb, "install", "-r", shareApk.absolutePath).checkedOutput("APK 安装失败")
    // Debug 包还有 LeakCanary 的桌面入口，显式启动掌邮主页，避免弹出系统选择器。
    val component = "$applicationId/com.cyxbs.pages.home.ui.main.MainActivity"
    val launch = runAdb(
      adb, "shell", "am", "start", "-W", "-n", component,
      "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
    ).checkedOutput("应用启动失败")
    // 系统报告启动超时时，am 的退出码也可能为零。
    if (launch.lineSequence().none { it.trim() == "Status: ok" }) {
      throw GradleException("应用启动失败。\n$launch")
    }
  } catch (failure: GradleException) {
    throw GradleException("${failure.message}\n$apkLocation", failure)
  }
  logger.lifecycle(apkLocation)
}

/** 执行 adb 并保留输出，由调用方按安装、解析或启动阶段报告错误。 */
private fun ProviderFactory.runAdb(adb: File, vararg arguments: String): ExecOutput = exec {
  commandLine(adb, *arguments)
  isIgnoreExitValue = true
}

/** 返回成功命令的标准输出，失败时用阶段说明和 adb 的实际输出报错。 */
private fun ExecOutput.checkedOutput(message: String): String {
  val exitCode = result.get().exitValue
  val output = standardOutput.asText.get().trim()
  if (exitCode != 0) {
    val detail = standardError.asText.get().trim().ifEmpty { output }
    throw GradleException("$message（退出码 $exitCode）。\n$detail")
  }
  return output
}

/** 在同一目录中修改 APK 后缀的大小写并返回新路径，第二次移动失败时恢复原文件名。 */
private fun renameApkForSharing(apk: File): File {
  val original = apk.toPath()
  val temporary = original.resolveSibling("${apk.name}.tmp")
  val shareApk = original.resolveSibling("${apk.nameWithoutExtension}.Apk")
  // 大小写不敏感的文件系统会把直接改后缀视为原路径，先移到不同的文件名。
  Files.move(original, temporary)
  try {
    Files.move(temporary, shareApk, REPLACE_EXISTING)
  } catch (failure: IOException) {
    runCatching { Files.move(temporary, original) }.exceptionOrNull()?.let(failure::addSuppressed)
    throw failure
  }
  return shareApk.toFile()
}
