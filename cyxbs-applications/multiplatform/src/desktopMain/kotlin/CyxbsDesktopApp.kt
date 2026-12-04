import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.launchApplication
import androidx.compose.ui.window.rememberWindowState
import com.cyxbs.components.base.crash.CrashMonitor
import com.cyxbs.components.base.webview.DesktopApplicationExit
import com.cyxbs.components.base.webview.bindDesktopWebViewApplicationExit
import com.cyxbs.components.base.webview.initializeDesktopWebViewRuntime
import com.cyxbs.components.base.webview.prepareDesktopWebViewComposeInterop
import com.cyxbs.components.config.ConfigApplicationInfo
import com.cyxbs.components.config.compose.theme.AppTheme
import com.cyxbs.components.config.init.InitialManager
import com.cyxbs.components.config.res.ConfigRes
import com.cyxbs.components.init.runApp
import com.cyxbs.components.navigation.AppNavDisplay
import com.cyxbs.components.navigation.AppSnackbarCompose
import com.cyxbs.components.utils.extensions.PlatformToastCompose
import com.g985892345.provider.api.annotation.ImplProvider
import com.g985892345.provider.cyxbsmobile.cyxbsapplications.multiplatform.MultiplatformKtProviderInitializer
import io.github.vinceglb.filekit.FileKit
import org.jetbrains.compose.resources.painterResource
import java.awt.Dimension

/**
 * 启动桌面应用，分别注册 JVM 线程和 Compose effects 的异常处理入口。
 *
 * @author 985892345
 * @date 2024/12/29
 */
fun main() {
  CrashMonitor.installThreadHandler()
  prepareDesktopWebViewComposeInterop()
  runApp {
    MultiplatformKtProviderInitializer.tryInitKtProvider()
    InitialManager.init(isMainProcess = true)
    FileKit.init(appId = "com.mredrock.cyxbs")
    initializeDesktopWebViewRuntime()
    launchApplication {
      val width = 900
      val height = 600
      CrashMonitor.Window(
        onCloseRequest = DesktopApplicationExit::requestExit,
        title = "桌上重邮",
        state = rememberWindowState(width = width.dp, height = height.dp),
        icon = painterResource(ConfigRes.configIcAppLogo())
//        resizable = false,
      ) {
        SideEffect { bindDesktopWebViewApplicationExit(::exitApplication) }
        remember(window) { window.minimumSize = Dimension(300, 600) }
        AppTheme {
          AppNavDisplay()
          AppSnackbarCompose()
          PlatformToastCompose()
        }
      }
    }
  }
}

@ImplProvider
object DesktopConfigApplicationInfo : ConfigApplicationInfo {
  override fun isDebug(): Boolean {
    return true
  }
}
