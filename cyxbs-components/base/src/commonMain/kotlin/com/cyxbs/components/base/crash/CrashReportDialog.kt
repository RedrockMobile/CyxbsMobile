package com.cyxbs.components.base.crash

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyxbs.components.config.Platform
import com.cyxbs.components.config.appPlatform
import com.cyxbs.components.config.compose.theme.LocalAppColors
import com.cyxbs.components.config.compose.theme.LocalAppDark
import com.cyxbs.components.utils.extensions.toast
import com.cyxbs.components.utils.utils.Clipboard
import com.cyxbs.components.utils.utils.Jump2QQHelper

/** 复用旧 Android 双按钮弹窗的布局尺寸，显示版本和精简堆栈，复制带版本的完整报告。 */
@Composable
internal fun CrashReportContent(
  report: String,
  onDismiss: () -> Unit,
  copyText: (String, (Boolean) -> Unit) -> Unit = Clipboard::copy,
) {
  val colors = LocalAppColors.current
  val preview = remember(report) { crashReportPreview(report, appPlatform) }
  val background = if (LocalAppDark.current) Color(0xFF2C2C2C) else Color.White
  Box(Modifier.size(320.dp, 500.dp).clip(RoundedCornerShape(16.dp)).background(background)) {
    // 原布局给正文预留 64dp，按钮底边距 30dp；正文再按自身边距排版。
    Column(Modifier.fillMaxSize().padding(bottom = 64.dp).padding(start = 8.dp, end = 16.dp, top = 15.dp, bottom = 15.dp)) {
      SelectionContainer(Modifier.padding(start = 10.dp)) {
        BasicText(preview.title, style = TextStyle(color = colors.tvDefault, fontSize = 12.sp))
      }
      CrashStackTrace(preview, background, Modifier.fillMaxWidth().weight(1f).padding(top = 10.dp))
    }
    Row(
      Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 30.dp),
      horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
      CrashButton("关闭", colors.negative, 15, onDismiss)
      CrashButton("复制信息", colors.positive, 14) {
        copyText(preview.reportForCopy(report)) { copied ->
          toast(if (copied) "已复制异常信息" else "复制失败，可长按报告选择文字")
        }
      }
    }
    Box(Modifier.align(Alignment.BottomCenter).height(30.dp), contentAlignment = Alignment.Center) {
      val feedback = buildAnnotatedString {
        withStyle(SpanStyle(color = Color(0xFFABBCDB))) {
          append(if (appPlatform == Platform.Web || appPlatform == Platform.Desktop) "点击复制QQ反馈群：" else "点击跳转QQ反馈群：")
        }
        withStyle(SpanStyle(color = Color(0xFF0BCCF0))) { append(Jump2QQHelper.FEED_BACK_QQ_GROUP) }
      }
      BasicText(feedback, Modifier.clickable(onClick = Jump2QQHelper::onFeedBackClick), style = TextStyle(fontSize = 10.sp))
    }
  }
}

/** 原生双按钮的宽高和圆角相同，关闭与复制分别使用 15sp 和 14sp。 */
@Composable
private fun CrashButton(label: String, color: Color, fontSize: Int, onClick: () -> Unit) {
  Box(
    Modifier.size(110.dp, 38.dp).clip(RoundedCornerShape(26.dp)).background(color).clickable(onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    BasicText(label, style = TextStyle(color = Color.White, fontSize = fontSize.sp, fontWeight = FontWeight.Medium))
  }
}

/** Android 栈帧和 iOS 追加的 Kotlin 源码位置都标红。 */
private val sourceLocation = Regex("""[^\s()/:\\]+\.kt:\d+""")
private const val stackHint = "异常信息（双指支持放大缩小）\n截图请尽量包含红色的源码行号\n"

/** 在黄字说明下显示版本和堆栈。日志区域支持拖动或缩放，行号只跟随纵向移动。 */
@Composable
private fun CrashStackTrace(preview: CrashReportPreview, background: Color, modifier: Modifier) {
  val colors = LocalAppColors.current
  val annotated = remember(preview) {
    buildAnnotatedString {
      withStyle(SpanStyle(color = Color(0xFFFF8800))) { append(stackHint) }
      appendLine(preview.versionLine)
      val stackStart = length
      append(preview.stack)
      sourceLocation.findAll(preview.stack).forEach {
        addStyle(SpanStyle(color = Color.Red), stackStart + it.range.first, stackStart + it.range.last + 1)
      }
    }
  }
  val numbers = remember(annotated) { (1..(1 + annotated.count { it == '\n' })).joinToString("\n") }
  var size by remember { mutableFloatStateOf(10f) }
  val vertical = rememberScrollState()
  val horizontal = rememberScrollState()
  val textStyle = TextStyle(fontSize = size.sp, color = colors.tvDefault)
  Row(modifier.clipToBounds().pointerInput(vertical, horizontal) {
    // 在子滚动区和文字选择之前识别触摸，横拖后再放下第二根手指也能立即切换到缩放。
    awaitEachGesture {
      val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
      if (down.type != PointerType.Touch) return@awaitEachGesture
      var dragging = false
      do {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val fingers = event.changes.count { it.pressed }
        val first = event.changes.first()
        if (!dragging && fingers == 1 && first.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) {
          break // 静止长按交给文字选择。
        }
        if (fingers >= 2 || (first.position - down.position).getDistance() > viewConfiguration.touchSlop) dragging = true
        if (dragging && fingers > 0) {
          val pan = event.calculatePan()
          vertical.dispatchRawDelta(-pan.y)
          horizontal.dispatchRawDelta(-pan.x)
          if (fingers >= 2) size = (size * event.calculateZoom()).coerceIn(5f, 80f)
          event.changes.forEach { it.consume() }
        }
      } while (event.changes.any { it.pressed })
    }
  }.verticalScroll(vertical)) {
    BasicText(
      numbers, Modifier.background(background).padding(start = 10.dp, end = 3.dp, top = 4.dp, bottom = 4.dp),
      style = textStyle.copy(color = if (LocalAppDark.current) Color(0xFFDFDFDF) else Color(0xFF595959), textAlign = TextAlign.End),
      softWrap = false,
    )
    SelectionContainer(Modifier.weight(1f).padding(start = 6.dp).horizontalScroll(horizontal).padding(top = 4.dp, end = 10.dp)) {
      BasicText(annotated, style = textStyle, softWrap = false)
    }
  }
}
