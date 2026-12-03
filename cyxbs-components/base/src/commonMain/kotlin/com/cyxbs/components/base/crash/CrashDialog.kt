package com.cyxbs.components.base.crash

import com.cyxbs.components.init.appCoroutineScope
import kotlinx.coroutines.launch

/** 多平台异常弹窗。业务层传入异常，读取过往崩溃记录的调用方也可直接传入报告原文。 */
object CrashDialog {
  /** 在调用线程记录异常和触发位置，再由平台展示弹窗。 */
  fun show(throwable: Throwable) = Builder(throwable).show()

  /** 在已建立的 AppNav 中展示报告原文；后台线程调用时由应用作用域切回主线程。 */
  fun show(report: String) {
    appCoroutineScope.launch { CrashDialogNavArgument(report).navigate() }
  }

  /** 保留已有的调用方式，在创建时捕获触发弹窗的调用栈。 */
  class Builder(throwable: Throwable) {
    internal val report = throwable.stackTraceToString() + dialogOriginSeparator +
      Throwable().stackTraceToString().substringAfter('\n')

    fun show() = CrashDialog.show(report)
  }
}
