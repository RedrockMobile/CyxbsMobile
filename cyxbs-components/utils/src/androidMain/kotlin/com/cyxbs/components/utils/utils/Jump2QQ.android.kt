package com.cyxbs.components.utils.utils

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import com.cyxbs.components.init.appTopActivity

/** 点击后优先打开 QQ，无法打开时才复制。 */
internal actual val platformFeedbackActionLabel: String = "点击跳转QQ反馈群："

/** 从当前窗口发起 QQ 官网生成的加群链接，系统找不到处理程序或拒绝启动时回调。 */
/****************
 *
 * 发起添加群流程。群号：掌上重邮反馈群(570919844) 的 key 为： DXvamN9Ox1Kthaab1N_0w7s5N3aUYVIf
 * 调用 joinQQGroup(DXvamN9Ox1Kthaab1N_0w7s5N3aUYVIf) 即可发起手Q客户端申请加群 掌上重邮反馈群(570919844)
 */
internal actual fun tryOpenFeedbackGroup(onUnavailable: () -> Unit) {
  val activity = appTopActivity.get() ?: return onUnavailable()
  val url = Uri.parse("mqqopensdkapi://bizAgent/qm/qr?url=http%3A%2F%2Fqm.qq.com%2Fcgi-bin%2Fqm%2Fqr%3Ffrom%3Dapp%26p%3Dandroid%26k%3DDXvamN9Ox1Kthaab1N_0w7s5N3aUYVIf")
  try {
    activity.startActivity(Intent(Intent.ACTION_VIEW, url))
  } catch (_: ActivityNotFoundException) {
    onUnavailable()
  } catch (_: SecurityException) {
    onUnavailable()
  }
}
