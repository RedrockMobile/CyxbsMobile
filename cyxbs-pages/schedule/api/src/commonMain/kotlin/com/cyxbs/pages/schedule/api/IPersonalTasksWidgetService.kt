package com.cyxbs.pages.schedule.api

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/** 只读的小组件协议。不给跨进程渲染端暴露账号、备注或领域标识符。 */
@Serializable
data class PersonalTasksWidgetSnapshot(
  val schemaVersion: Int,
  val generatedAtMillis: Long,
  val validUntilMillis: Long,
  val items: List<PersonalTasksWidgetItem>,
)

@Serializable
data class PersonalTasksWidgetItem(
  val title: String,
  val startAtMillis: Long,
  /** null 表示一个截止点，全天事项有起止的本地日边界。 */
  val endAtMillis: Long?,
  val allDay: Boolean,
)

interface IPersonalTasksWidgetService {
  /** 只观察当前已经运行的本人日程快照；不启动仓库，不触发网络同步。 */
  fun observe(accountId: String): Flow<PersonalTasksWidgetSnapshot?>
}
