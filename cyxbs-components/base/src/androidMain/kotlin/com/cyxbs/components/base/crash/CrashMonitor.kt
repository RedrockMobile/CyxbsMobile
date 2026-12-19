package com.cyxbs.components.base.crash

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Window
import androidx.activity.ComponentDialog
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.WindowRecomposerPolicy
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import com.cyxbs.components.base.crash.CrashActivity.Companion.NetworkApiResult
import com.cyxbs.components.base.pages.SecretActivity
import com.cyxbs.components.config.compose.theme.AppTheme
import com.cyxbs.components.config.isDebug
import com.cyxbs.components.init.appTopActivity
import com.cyxbs.components.utils.extensions.toast
import com.cyxbs.components.utils.extensions.toastLong
import com.g985892345.provider.api.annotation.ImplProvider
import io.reactivex.rxjava3.plugins.RxJavaPlugins
import kotlinx.coroutines.CoroutineExceptionHandler
import java.lang.Thread.UncaughtExceptionHandler
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 统一处理线程崩溃与 Compose 协程异常；effects 异常独立展示，不进入 Looper 恢复循环。
 *
 * @author 985892345
 * @date 2024/12/25
 */
@ImplProvider // 提供给其他模块使用，比如 ApiGenerator 中的 OkHttp Dispatcher
object CrashMonitor : UncaughtExceptionHandler {

  // 主线程在隐私授权后安装上报回调，已启动的后台线程也需要读到最新值。
  @Volatile
  var crashReport: ((Throwable) -> Unit)? = null

  private var lastThrowableTime = 0L

  private val mainThread = Looper.getMainLooper().thread

  private val mainHandler = Handler(Looper.getMainLooper())
  private val composeDialogPending = AtomicBoolean(false)

  /** 在 Application 初始化时安装；窗口工厂必须早于首个 Compose 页面创建。 */
  fun install() {
    installThreadHandler()
    installRxjavaErrorHandler()
    installComposeExceptionHandler()
  }

  /** 保留默认窗口生命周期，只在 effects 上下文中插入一次监督层和异常展示入口。 */
  @OptIn(InternalComposeUiApi::class)
  private fun installComposeExceptionHandler() {
    val handler = CoroutineExceptionHandler { _, throwable ->
      handleComposeException(throwable)
    }
    WindowRecomposerPolicy.setFactory { rootView ->
      // 同时提供 dispatcher 和 frame clock，避免默认入口从右侧 fold 展开并丢掉包装。
      val context = ComposeEffectCoroutineContext(AndroidUiDispatcher.CurrentThread + handler)
      rootView.createLifecycleAwareWindowRecomposer(coroutineContext = context).also {
        if (context.supervisor == null && isDebug()) {
          // 升级 Compose 后若构造顺序发生变化，保留默认行为并明确记录，不能误改其他 Job。
          // 如果后续发现无法有效的找到更好的 hook 点，那可以考虑移除掉这个 compose 异常拦截器
          Log.e("crash", "Compose effects 监督层未安装，请检查 Recomposer 构造顺序")
          toast("Compose effects 监督层未安装，请检查 Recomposer 构造顺序")
        }
      }
    }
  }

  /**
   * 上报并投递原生弹窗；失败的任务已结束，但不能在异常处理器中嵌套 Looper.loop。
   * 可从任意线程调用；无有效前台窗口时仅记录异常，合并同一批待展示的错误。
   */
  private fun handleComposeException(throwable: Throwable) {
    Log.e("crash", "Compose 协程执行失败", throwable)
    reportCrash(throwable)
    if (!composeDialogPending.compareAndSet(false, true)) return
    mainHandler.post {
      try {
        val activity = appTopActivity.get()
        if (activity != null && !activity.isFinishing && !activity.isDestroyed
          && activity.window.decorView.isShown
        ) {
          showUncaughtCrashWindow(throwable)
        }
      } catch (error: Throwable) {
        // 错误展示不能再次把主线程带入异常恢复循环。
        Log.e("crash", "Compose 异常弹窗展示失败", error)
      } finally {
        composeDialogPending.set(false)
      }
    }
  }

  /** 上报原始异常，避免 SDK 回调自身失败打断弹窗或主循环恢复。 */
  private fun reportCrash(throwable: Throwable) {
    runCatching { crashReport?.invoke(throwable) }
      .onFailure { Log.e("crash", "异常上报失败", it) }
  }

  private fun installThreadHandler() {
    // 这里的 ExceptionHandler 优先级会高于 DefaultUncaughtExceptionHandler
    mainThread.setUncaughtExceptionHandler(this)
    Thread.setDefaultUncaughtExceptionHandler(this)
    Looper.getMainLooper().queue.addIdleHandler {
      // 我们需要确保 DefaultUncaughtExceptionHandler 没有被其他 sdk 覆盖掉
      if (Thread.getDefaultUncaughtExceptionHandler() !== this) {
        Thread.setDefaultUncaughtExceptionHandler(this)
      }
      true
    }
  }

  /** RxJava 的全局异常可能早于应用配置初始化，直接记录原始异常。 */
  private fun installRxjavaErrorHandler() {
    RxJavaPlugins.setErrorHandler { throwable ->
      Log.e("crash", "RxJava 未处理异常", throwable)
      if (isDebug()) {
        toastLong("RxJava 触发异常，日志筛选 tag:crash 查看")
      }
    }
  }

  /** 主循环尚在处理消息时把弹窗排到下一条消息，退出时才恢复消息分发。 */
  private fun handleMainThread(throwable: Throwable) {
    // 协程库可以直接调用异常处理器。只有当前调用栈能区分这种情况和已退出 Looper 的崩溃。
    if (mainThread.stackTrace.any { it.className == Looper::class.java.name && it.methodName == "loop" }) {
      mainHandler.post { showUncaughtCrashWindow(throwable) }
    } else {
      showUncaughtCrashWindow(throwable)
      lastThrowableTime = SystemClock.elapsedRealtime()
      tryLoop(throwable)
    }
  }

  private fun tryLoop(originThrowable: Throwable) {
    // 主线程崩溃后 loop 会停掉，这里重启 loop
    try {
      Looper.loop()
    } catch (e: Throwable) {
      Log.e("crash", "主线程恢复后再次异常", e)
      if (SystemClock.elapsedRealtime() - lastThrowableTime < 1000) {
        // 短时间内再次崩溃，则直接打开 CrashActivity
        startCrashActivity(originThrowable)
      } else {
        showUncaughtCrashWindow(e)
        lastThrowableTime = SystemClock.elapsedRealtime()
        tryLoop(e)
      }
    }
  }

  override fun uncaughtException(t: Thread, e: Throwable) {
    // 异常可能被当前处理器接住，系统的 crash 缓冲区不一定有记录。
    Log.e("crash", "线程 ${t.name} 未处理异常", e)
    // 默认异常处理器也会收到后台线程异常。所有线程都上报，只有主线程需要恢复消息循环。
    reportCrash(e)
    if (t === mainThread) {
      if (isDebug()) {
        toastLong("触发异常，日志筛选 tag:crash 查看")
      }
      handleMainThread(e) // 内部可能会 tryLoop，需要保证在最后一步
    }
  }

  private fun startCrashActivity(throwable: Throwable) {
    CrashActivity.start(
      throwable = throwable,
      netWorkApiResults = if (SecretActivity.sSpPandoraIsOpen) {
        // 如果当前用户值得信任，则可以传递 apiResultList
        CrashNetworkConfigService.apiResultList.mapTo(ArrayList()) {
          // 因为 CrashActivity 是在另一个进程中启动，所以只能以 String 的形式传过去
          NetworkApiResult(it.request.toString(), it.response.toString(), it.throwable)
        }
      } else null
    )
  }

  /** 未处理的主线程异常可能已终止根组合，由独立窗口兜底；调用方须处于主线程。 */
  fun showUncaughtCrashWindow(throwable: Throwable) {
    val activity = appTopActivity.get() ?: return
    if (activity.isFinishing || activity.isDestroyed) return
    val report = CrashDialog.Builder(throwable).report
    val dialog = ComponentDialog(activity)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    dialog.setContentView(ComposeView(dialog.context).apply {
      setContent { AppTheme { CrashReportContent(report, onDismiss = dialog::dismiss) } }
    })
    dialog.show()
  }
}
