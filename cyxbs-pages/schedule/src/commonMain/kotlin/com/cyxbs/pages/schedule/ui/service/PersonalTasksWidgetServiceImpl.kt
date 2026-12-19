package com.cyxbs.pages.schedule.ui.service

import com.cyxbs.pages.schedule.api.IPersonalTasksWidgetService
import com.cyxbs.pages.schedule.api.PersonalTasksWidgetSnapshot
import com.cyxbs.pages.schedule.data.repository.ScheduleRepositoryProvider
import com.cyxbs.pages.schedule.domain.repository.ScheduleRepositoryStatus
import com.g985892345.provider.api.annotation.ImplProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.datetime.TimeZone

@ImplProvider(clazz = IPersonalTasksWidgetService::class)
internal object PersonalTasksWidgetServiceImpl : IPersonalTasksWidgetService {
  @OptIn(ExperimentalCoroutinesApi::class)
  override fun observe(accountId: String): Flow<PersonalTasksWidgetSnapshot?> =
    ScheduleRepositoryProvider.initializedRepository.flatMapLatest { repository ->
      repository?.snapshot?.map { snapshot ->
        if (snapshot.status is ScheduleRepositoryStatus.Loading ||
          snapshot.status is ScheduleRepositoryStatus.Corrupted
        ) return@map null

        // 领域数据不可解析时不保留旧 Widget 快照，也不输出用户日程内容到日志。
        runCatching {
          projectPersonalTasksWidget(
            expectedAccountId = accountId,
            snapshotAccountId = snapshot.accountId,
            schedules = snapshot.schedules,
            adjustments = snapshot.occurrenceAdjustments,
            now = ScheduleRepositoryProvider.clock.now(),
            viewerTimeZone = TimeZone.currentSystemDefault(),
          )
        }.getOrNull()
      } ?: flowOf(null)
    }.flowOn(Dispatchers.Default)
}
