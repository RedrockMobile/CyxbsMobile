@file:OptIn(InternalComposeUiApi::class)

package com.cyxbs.components.config.compose.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalPlatformWindowInsets
import androidx.compose.ui.platform.PlatformInsets
import androidx.compose.ui.platform.PlatformWindowInsets
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 从 Insets 数据源统一限制 iOS CMP 页面看到的底部导航栏安全区高度。
 *
 * Compose 1.13 起，直接读取 `WindowInsets.navigationBars` 和使用
 * `navigationBarsPadding()` 等快捷修饰符都会读取 [LocalPlatformWindowInsets]。
 * 覆盖这一个数据源即可让两种用法读取相同的底部高度。
 *
 * 这里只限制导航栏与系统栏的底部值，手势安全区仍保留系统原值；需要完整避让
 * Home Indicator 手势区域的组件仍可显式读取并消费该 Insets。使用上限而不是固定高度，
 * 原始安全区不足 [maxBottom] 或为 0 时不会额外制造空白。
 *
 * [LocalPlatformWindowInsets] 属于 Compose Multiplatform 内部 API，升级 Compose 后需要
 * 复查该入口是否仍然存在。
 *
 * @param maxBottom iOS 页面可读取到的导航栏和系统栏底部 Insets 上限。
 * @param content 应用该 Insets 数据源的 Compose 子树。
 */
@Composable
fun IOSNavigationBarInsets(
  maxBottom: Dp = 12.dp,
  content: @Composable () -> Unit,
) {
  val source = LocalPlatformWindowInsets.current
  val maxBottomPx = with(LocalDensity.current) { maxBottom.roundToPx() }
  val adjustedInsets = remember(source, maxBottomPx) {
    source.limitNavigationBarBottom(maxBottomPx)
  }

  CompositionLocalProvider(LocalPlatformWindowInsets provides adjustedInsets) {
    Box { content() }
  }
}

/**
 * 将导航栏和系统栏底部 Insets 限制在 [maxBottomPx] 内。
 *
 * 返回对象保留源 Insets 的动态 getter，因此旋转、窗口变化或键盘状态更新时仍能读取最新值；
 * 未覆盖的状态栏、显示缺口和手势区域完全沿用系统数据。
 */
private fun PlatformWindowInsets.limitNavigationBarBottom(
  maxBottomPx: Int,
): PlatformWindowInsets {
  val source = this
  val sourceNavigationBars = navigationBars
  val sourceSystemBars = systemBars
  return object : PlatformWindowInsets by source {
    override val navigationBars: PlatformInsets = PlatformInsets(
      getLeft = { sourceNavigationBars.left },
      getTop = { sourceNavigationBars.top },
      getRight = { sourceNavigationBars.right },
      getBottom = { minOf(sourceNavigationBars.bottom, maxBottomPx) },
    )

    override val systemBars: PlatformInsets = PlatformInsets(
      getLeft = { sourceSystemBars.left },
      getTop = { sourceSystemBars.top },
      getRight = { sourceSystemBars.right },
      getBottom = { minOf(sourceSystemBars.bottom, maxBottomPx) },
    )
  }
}
