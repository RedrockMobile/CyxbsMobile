package com.cyxbs.pages.login.viewmodel

import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.snapshotFlow
import com.cyxbs.components.account.api.IAccountEditService
import com.cyxbs.components.base.BaseApp
import com.cyxbs.components.config.route.MINE_FORGET_PASSWORD
import com.cyxbs.components.config.service.impl
import com.cyxbs.components.config.service.startActivity
import com.cyxbs.components.init.appTopActivity
import com.cyxbs.components.navigation.appNavBackStack
import com.cyxbs.components.utils.extensions.logg
import com.cyxbs.components.utils.extensions.runCatchingCoroutine
import com.cyxbs.components.utils.network.HttpClient
import com.cyxbs.components.utils.utils.judge.NetworkUtil
import com.cyxbs.pages.login.api.LoginNavArgument
import com.cyxbs.pages.login.bean.LoginBean
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * .
 *
 * @author 985892345
 * @date 2024/12/31
 */
actual class LoginViewModel actual constructor(argument: LoginNavArgument) :
  CommonLoginViewModel(argument) {

  init {
    snapshotFlow { isLoginAnim.value }.collectLaunch {
      if (it) {
        hideSoftInput()
      }
    }
  }

  override suspend fun onLoginSuccess(username: String, bean: LoginBean) {
    super.onLoginSuccess(username, bean)
    postDeviceInfo()
  }

  override fun clickForgetPassword() {
    startActivity(MINE_FORGET_PASSWORD)
  }

  override fun enterTouristMode() {
    IAccountEditService::class.impl().onTouristMode()
    super.enterTouristMode()
  }

  override fun clickDisagreeUserAgreement() {
    if (appNavBackStack.size == 1) {
      // 没有上一级时就退出 activity
      appTopActivity.get()?.finish()
    } else {
      argument.popBackStack()
    }
  }

  /** 登录后异步上报设备信息，沿用登录时选定的服务地址。上报失败不影响进入首页。 */
  private fun postDeviceInfo() {
    launchByViewModelScope {
      runCatchingCoroutine {
        val device = buildJsonObject {
          put("phone", BaseApp.getAndroidID())
          put("manufacturer", BaseApp.getDeviceModel())
          // 仅在 Wi-Fi 下附带可用的 IP，保持旧接口省略空字段的行为。
          if (NetworkUtil.checkCurrentNetworkType() == false) {
            NetworkUtil.getWifiIPAddress()?.let { put("ip", it) }
          }
        }
        HttpClient.post("/magipoke/token/record") {
          contentType(ContentType.Application.Json)
          setBody(device)
        }
      }.onFailure { logg("登录设备信息上报失败，${it::class.simpleName}") }
    }
  }

  // 放下键盘
  private fun hideSoftInput() {
    val inputMethodManager =
      appContext.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    if (inputMethodManager.isActive) {
      inputMethodManager.hideSoftInputFromWindow(appTopActivity.get()?.currentFocus?.windowToken, 0)
    }
  }
}
