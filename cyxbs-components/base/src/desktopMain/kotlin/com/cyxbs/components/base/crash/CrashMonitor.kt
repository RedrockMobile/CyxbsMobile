package com.cyxbs.components.base.crash

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ComposableOpenTarget
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.awt.SwingWindow
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.rememberDialogState
import androidx.compose.ui.window.rememberWindowState
import com.cyxbs.components.config.compose.theme.AppTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.flow.MutableStateFlow

/** 收集 Desktop 未处理的异常，由独立窗口显示共用的崩溃报告。 */
object CrashMonitor : Thread.UncaughtExceptionHandler {

  private val pendingReport = MutableStateFlow<String?>(null)
  private var previousHandler: Thread.UncaughtExceptionHandler? = null
  private val effectHandler = CoroutineExceptionHandler { _, throwable -> capture(throwable) }

  /**
   * 创建可隔离 Effect 异常的主窗口，参数和默认值对齐 Compose Desktop 1.11.1 的稳定版
   * [androidx.compose.ui.window.Window]。升级 Compose 时，对照官方 Window 和 SwingWindow 源码，
   * 复核窗口行为及 [DesktopWindowBinding] 复用的内部接口。
   * [state] 与原生窗口同步，[onCloseRequest] 决定如何响应关闭请求，崩溃报告由应用层的独立窗口显示。
   */
  @Composable
  @ComposableOpenTarget(index = -1)
  fun Window(
    onCloseRequest: () -> Unit,
    state: WindowState = rememberWindowState(),
    visible: Boolean = true,
    title: String = "Untitled",
    icon: Painter? = null,
    undecorated: Boolean = false,
    transparent: Boolean = false,
    resizable: Boolean = true,
    enabled: Boolean = true,
    focusable: Boolean = true,
    alwaysOnTop: Boolean = false,
    onPreviewKeyEvent: (KeyEvent) -> Boolean = { false },
    onKeyEvent: (KeyEvent) -> Boolean = { false },
    content: @Composable FrameWindowScope.() -> Unit,
  ) {
    val context = rememberCoroutineScope().coroutineContext
    val closeRequest by rememberUpdatedState(onCloseRequest)
    val currentState by rememberUpdatedState(state)
    val binding = remember { DesktopWindowBinding(state = { currentState }, onCloseRequest = { closeRequest() }) }
    SwingWindow(
      visible = visible,
      onPreviewKeyEvent = onPreviewKeyEvent,
      onKeyEvent = onKeyEvent,
      create = {
        // 普通 Window 会自己创建 ComposeWindow，工厂重载允许在创建时传入 Effect 监督层。
        binding.create(ComposeEffectCoroutineContext(context, effectHandler))
      },
      dispose = binding::dispose,
      update = { window ->
        binding.update(window, title, icon, undecorated, transparent, resizable, enabled, focusable, alwaysOnTop)
      },
      content = content,
    )
    // 弹窗与主窗口同属应用组合，避开主窗口内容的 Recomposer。
    Dialog()
  }

  /** 在入口安装 JVM 异常处理器，并保留已有处理器的调用链。 */
  fun installThreadHandler() {
    val handler = Thread.getDefaultUncaughtExceptionHandler()
    if (handler === this) return
    previousHandler = handler
    Thread.setDefaultUncaughtExceptionHandler(this)
  }

  /** 从发生异常的线程记录报告，再转交原有 JVM 处理器。 */
  override fun uncaughtException(thread: Thread, throwable: Throwable) {
    capture(throwable)
    previousHandler?.uncaughtException(thread, throwable)
  }

  /** 在应用层显示独立报告窗口，供 Compose 协程和 JVM 线程共用。 */
  @Composable
  @ComposableOpenTarget(index = -1)
  private fun Dialog() {
    val report = pendingReport.collectAsState().value ?: return
    val onDismiss: () -> Unit = {
      pendingReport.compareAndSet(report, null)
    }
    DialogWindow(
      onCloseRequest = onDismiss,
      state = rememberDialogState(size = DpSize(Dp.Unspecified, Dp.Unspecified)),
      title = "应用异常",
      resizable = false,
    ) {
      AppTheme {
        CrashReportContent(report, onDismiss)
      }
    }
  }

  /** 记录完整堆栈。同一弹窗打开期间保留第一份报告。 */
  private fun capture(throwable: Throwable) {
    if (throwable is CancellationException) return
    throwable.printStackTrace()
    pendingReport.compareAndSet(null, throwable.stackTraceToString())
  }
}
