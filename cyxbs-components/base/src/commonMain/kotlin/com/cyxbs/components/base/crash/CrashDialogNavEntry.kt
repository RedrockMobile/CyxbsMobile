package com.cyxbs.components.base.crash

import androidx.compose.runtime.Composable
import androidx.navigation3.scene.DialogSceneStrategy
import com.cyxbs.components.navigation.AppNav
import com.cyxbs.components.navigation.AppNavArgument
import com.cyxbs.components.navigation.AppNavEntry
import com.cyxbs.components.navigation.NAV_DIALOG_CRASH
import kotlinx.serialization.Serializable

/** 携带完整报告，供 AppNav 展示、恢复和链接解析。 */
@Serializable
class CrashDialogNavArgument(
  val report: String,
) : AppNavArgument

/** 交给现有 AppNavDisplay 的 DialogSceneStrategy 展示，未登录时同样可用。 */
@AppNav(route = NAV_DIALOG_CRASH)
class CrashDialogNavEntry : AppNavEntry<CrashDialogNavArgument>() {
  override fun isNeedLogin(argument: CrashDialogNavArgument) = false

  override fun buildMetadata(argument: CrashDialogNavArgument) = DialogSceneStrategy.dialog()

  @Composable
  override fun Content(argument: CrashDialogNavArgument) {
    val report = argument.report
    CrashReportContent(report, onDismiss = argument::popBackStack)
  }
}
