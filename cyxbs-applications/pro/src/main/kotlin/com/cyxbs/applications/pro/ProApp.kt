package com.cyxbs.applications.pro

import com.cyxbs.components.base.BaseApp
import com.g985892345.provider.cyxbsmobile.cyxbsapplications.pro.ProKtProviderInitializer

/**
 * 正式应用的调试模式跟随当前构建类型。
 *
 * Created By jay68 on 2018/8/8.
 */
class ProApp : BaseApp(debug = BuildConfig.DEBUG) {
  override fun initProvider() {
    ProKtProviderInitializer.tryInitKtProvider()
  }
}
