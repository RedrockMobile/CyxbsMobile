@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.cyxbs.components.base.crash

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.ComponentUpdater
import androidx.compose.ui.util.setIcon
import androidx.compose.ui.util.setPositionSafely
import androidx.compose.ui.util.setSizeSafely
import androidx.compose.ui.util.setUndecoratedSafely
import androidx.compose.ui.window.WindowDecorationDefaults
import androidx.compose.ui.window.WindowLocationTracker
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.WindowConstants
import kotlin.coroutines.CoroutineContext

/**
 * 在 EDT 上用 Compose 的窗口规则管理原生窗口，同步 [WindowState] 并清理关闭时的监听。
 *
 * 底层 SwingWindow 工厂可注入协程上下文。这里复用 Compose Desktop 1.11.1 的窗口内部实现，升级时需复核。
 */
@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopWindowBinding(
  private val state: () -> WindowState,
  private val onCloseRequest: () -> Unit,
) {
  private val updater = ComponentUpdater()
  private var size: DpSize? = null
  private var position: WindowPosition? = null
  private var placement: WindowPlacement? = null
  private var minimized: Boolean? = null

  private val closeListener = object : WindowAdapter() {
    override fun windowClosing(event: WindowEvent) = onCloseRequest()
  }

  private val boundsListener = object : ComponentAdapter() {
    override fun componentResized(event: ComponentEvent) {
      val window = event.component as ComposeWindow
      size = DpSize(window.width.dp, window.height.dp).also { state().size = it }
      // 全屏切换也可能只发出尺寸变化事件。
      placement = window.placement.also { state().placement = it }
    }

    override fun componentMoved(event: ComponentEvent) {
      val window = event.component
      position = WindowPosition(window.x.dp, window.y.dp).also { state().position = it }
    }
  }

  private val stateListener = object : WindowAdapter() {
    override fun windowStateChanged(event: WindowEvent) {
      val window = event.window as ComposeWindow
      placement = window.placement.also { state().placement = it }
      minimized = window.isMinimized.also { state().isMinimized = it }
    }
  }

  /** 在官方跟踪器选定的显示器上创建窗口，[context] 中包含 Effect 的监督层。 */
  fun create(context: CoroutineContext): ComposeWindow = ComposeWindow(
    graphicsConfiguration = WindowLocationTracker.lastActiveGraphicsConfiguration,
    coroutineContext = context,
  ).apply {
    defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
    addWindowListener(closeListener)
    addWindowStateListener(stateListener)
    addComponentListener(boundsListener)
    WindowLocationTracker.onWindowCreated(this)
  }

  /** 注销窗口位置跟踪和状态回调，再释放原生窗口资源。 */
  fun dispose(window: ComposeWindow) {
    WindowLocationTracker.onWindowDisposed(window)
    window.removeWindowListener(closeListener)
    window.removeWindowStateListener(stateListener)
    window.removeComponentListener(boundsListener)
    window.dispose()
  }

  /** 以官方 Window 的顺序应用窗口属性和状态，重组时只更新变化的值。 */
  fun update(
    window: ComposeWindow,
    title: String,
    icon: Painter?,
    undecorated: Boolean,
    transparent: Boolean,
    resizable: Boolean,
    enabled: Boolean,
    focusable: Boolean,
    alwaysOnTop: Boolean,
  ) {
    updater.update {
      set(title, window::setTitle)
      set(icon) { window.setIcon(it) }
      set(undecorated) { window.setUndecoratedSafely(it) }
      set(transparent, window::isTransparent::set)
      set(resizable, window::setResizable)
      set(enabled, window::setEnabled)
      set(focusable, window::setFocusableWindowState)
      set(alwaysOnTop, window::setAlwaysOnTop)
      set(WindowDecorationDefaults.ResizerThickness, window::undecoratedResizerThickness::set)
    }

    val state = state()
    if (size != state.size) {
      window.setSizeSafely(state.size, state.placement)
      size = state.size
    }
    if (position != state.position) {
      window.setPositionSafely(state.position, state.placement) {
        WindowLocationTracker.getCascadeLocationFor(window)
      }
      position = state.position
    }
    if (placement != state.placement) {
      window.placement = state.placement
      placement = state.placement
    }
    if (minimized != state.isMinimized) {
      window.isMinimized = state.isMinimized
      minimized = state.isMinimized
    }
  }
}
