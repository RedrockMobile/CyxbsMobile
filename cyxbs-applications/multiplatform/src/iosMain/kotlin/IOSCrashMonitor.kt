import com.cyxbs.components.base.crash.CrashDialog
import com.cyxbs.components.base.crash.IOSCrashSourceLines
import com.cyxbs.components.init.iosExceptionReporter
import com.cyxbs.components.init.reportIOSException
import com.cyxbs.components.utils.utils.get.getAppVersionCode
import com.cyxbs.components.utils.utils.get.getAppVersionName
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ReportUnhandledExceptionHook
import kotlin.native.setUnhandledExceptionHook
import kotlin.native.terminateWithUnhandledException
import platform.Foundation.NSDate

/** 为待落盘的异常保留镜像信息，并在当前进程还原可用的源码位置。 */
fun formatIOSCrashReport(kind: String, stack: String): String = IOSCrashReport.format(kind, stack)

/** 将上次报告交给导航队列；返回 true 后，Swift 即可删除已读入内存的报告文件。 */
fun showIOSCrashReport(report: String): Boolean {
  return enqueueIOSNavigation { CrashDialog.show(report) }
}

/** 防止同一个进程重复安装后把自己的 hook 串联成递归调用；安装入口只在主线程启动时调用。 */
private var iosCrashMonitorInstalled = false

/**
 * 安装 Kotlin/Native 未处理异常记录入口，包括协程最终交给 Native runtime 的异常。
 *
 * [reportException] 同步接收来源、异常类型、原因与原始调用栈，覆盖致命异常和可恢复的协程异常。
 * [onUnhandledException] 仅在进程将终止时保存本地报告；之后继续调用旧 hook 并终止进程。
 */
@OptIn(ExperimentalNativeApi::class)
fun installIOSCrashMonitor(
  reportException: ((source: String, name: String, reason: String, stack: String) -> Unit)?,
  onUnhandledException: (String) -> Unit,
) {
  if (iosCrashMonitorInstalled) return
  iosCrashMonitorInstalled = true
  IOSCrashReport.prepare()
  if (reportException != null) {
    iosExceptionReporter = { source, error ->
      val name = error::class.qualifiedName ?: error::class.simpleName ?: "Throwable"
      // 首行的异常类型和原因单独传给 Bugly，其余栈帧和 cause 链保持原样。仅本地报告补充行号。
      val stack = error.stackTraceToString().substringAfter('\n', "")
      reportException(source, name, error.message ?: name, stack)
    }
  }
  var previous: ReportUnhandledExceptionHook? = null
  previous = setUnhandledExceptionHook { throwable ->
    try {
      // 诊断回调自身失败不能取代原始异常，终止函数仍会输出原始 Throwable。
      runCatching {
        onUnhandledException(formatIOSCrashReport("Kotlin/Native", throwable.stackTraceToString()))
      }
      reportIOSException("Kotlin/Native", throwable)
      previous?.invoke(throwable)
    } finally {
      terminateWithUnhandledException(throwable)
    }
  }
}

/** 统一取应用版本和共用构建号，在崩溃发生前准备报告所需的只读数据。 */
private object IOSCrashReport {
  private val version = "${getAppVersionName()} (${getAppVersionCode()})"

  /** 安装监听前初始化版本和源码行号表，避免在异常路径首次读取。 */
  fun prepare() = IOSCrashSourceLines.prepare()

  /** 将原始堆栈补充为可保存的报告，其中的地址对应当前应用镜像。 */
  fun format(kind: String, stack: String): String {
    val loadAddress = IOSCrashSourceLines.loadAddress.toString(16)
    return "类型：$kind\n版本：$version\n时间：${NSDate()}\n" +
      "主程序UUID：${IOSCrashSourceLines.imageUUID}\n主程序加载地址：0x$loadAddress\n\n" +
      IOSCrashSourceLines.annotate(stack)
  }
}
