package com.cyxbs.pages.widget.service

import com.cyxbs.components.account.api.IAccountService
import com.cyxbs.components.config.serializable.defaultJson
import com.cyxbs.components.config.service.impl
import com.cyxbs.components.init.InitialService
import com.cyxbs.components.init.appCoroutineScope
import com.cyxbs.pages.schedule.api.IPersonalTasksWidgetService
import com.cyxbs.pages.schedule.api.PersonalTasksWidgetSnapshot
import com.cyxbs.pages.widget.IosMainBuildConfig
import com.g985892345.provider.api.annotation.ImplProvider
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.create
import platform.Foundation.writeToURL
import platform.UIKit.UIApplicationDidBecomeActiveNotification

/** 正式 App 负责跨进程快照；扩展无日程仓库、网络或账号依赖。 */
@ImplProvider(clazz = InitialService::class, name = "IosPersonalTasksWidgetPublisher")
object IosPersonalTasksWidgetPublisher : InitialService {
  private const val SnapshotFile = "personal_tasks_widget.json"
  private const val ChangedNotification = "PersonalTasksWidgetSnapshotDidChange"
  private val foreground = MutableStateFlow(0)
  private var lifecycleObserver: Any? = null

  override fun onMainProcess() {
    // 冷启动时先失效此前快照；登录分区和隐私授权确认后再发布新内容。
    replace(null)
  }

  @OptIn(ExperimentalCoroutinesApi::class, ExperimentalForeignApi::class)
  override fun onPrivacyAgreed() {
    if (lifecycleObserver != null) return
    lifecycleObserver = NSNotificationCenter.defaultCenter.addObserverForName(
      name = UIApplicationDidBecomeActiveNotification,
      `object` = null,
      queue = NSOperationQueue.mainQueue,
    ) { _ -> foreground.value++ }

    val sessions = IAccountService::class.impl().session
    val source = IPersonalTasksWidgetService::class.impl()
    appCoroutineScope.launch(Dispatchers.Main) {
      sessions.collectLatest { session ->
        replace(null)
        val accountId = session.accountId ?: return@collectLatest
        foreground.flatMapLatest { source.observe(accountId) }.collect { snapshot ->
          // flatMapLatest 可能还在移交旧值；发布前须检查精确会话（含同学号重新登录）。
          if (sessions.value === session) {
            replace(snapshot)
            if (sessions.value !== session) replace(null)
          }
        }
      }
    }
  }

  @OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
  private fun replace(snapshot: PersonalTasksWidgetSnapshot?) {
    val fileManager = NSFileManager.defaultManager
    val container = fileManager.containerURLForSecurityApplicationGroupIdentifier(IosMainBuildConfig.APP_GROUP_ID)
      ?: return
    val file = container.URLByAppendingPathComponent(SnapshotFile) ?: return
    val path = file.path ?: return
    if (snapshot == null && !fileManager.fileExistsAtPath(path)) return
    // 从 Widget 视角，JSON null、文件缺失及失效一律是无可展示的数据。写盘失败时删除旧文件。
    val bytes = (if (snapshot == null) "null" else defaultJson.encodeToString(snapshot)).encodeToByteArray()
    val data = bytes.usePinned { pinned -> NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong()) }
    if (!data.writeToURL(file, atomically = true)) {
      fileManager.removeItemAtURL(file, error = null)
    }
    NSNotificationCenter.defaultCenter.postNotificationName(aName = ChangedNotification, `object` = null)
  }
}
