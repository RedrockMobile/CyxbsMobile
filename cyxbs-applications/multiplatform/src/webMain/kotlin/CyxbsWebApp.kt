import androidx.compose.ui.window.ComposeViewport
import com.cyxbs.components.config.compose.theme.AppTheme
import com.cyxbs.components.config.init.InitialManager
import com.cyxbs.components.config.initDebugMode
import com.cyxbs.components.navigation.AppNavDisplay
import com.cyxbs.components.navigation.AppSnackbarCompose
import com.cyxbs.components.utils.extensions.PlatformToastCompose

/**
 * Web 端保持调试功能开启，再注册服务并显示应用。
 *
 * @author 985892345
 * @date 2024/12/29
 */
fun main() {
  initDebugMode(debug = true)
  initKtProvider()
  InitialManager.init(isMainProcess = true)
  ComposeViewport(viewportContainerId = "composeContainer") {
    AppTheme {
      AppNavDisplay()
      AppSnackbarCompose()
      PlatformToastCompose()
    }
  }
}

expect fun initKtProvider()

/**
 * 日程预览通过 `TimeZone.of("Asia/Shanghai")` 解析上海时区。
 * Web 入口导入此包，给 kotlinx-datetime 使用的 js-joda 注册 IANA 时区规则。
 */
@OptIn(ExperimentalWasmJsInterop::class)
@JsModule("@js-joda/timezone")
external object JsJodaTimeZoneModule

// 保留模块引用，让 Kotlin 生成导入并执行时区包的注册代码。
private val jsJodaTimeZone = JsJodaTimeZoneModule
