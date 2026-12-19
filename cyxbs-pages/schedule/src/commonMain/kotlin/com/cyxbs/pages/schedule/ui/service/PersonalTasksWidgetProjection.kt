package com.cyxbs.pages.schedule.ui.service

import com.cyxbs.components.config.time.MinuteTimeDate
import com.cyxbs.components.config.time.toDate
import com.cyxbs.components.config.time.toLocalDate
import com.cyxbs.pages.schedule.api.PersonalTasksWidgetItem
import com.cyxbs.pages.schedule.api.PersonalTasksWidgetSnapshot
import com.cyxbs.pages.schedule.domain.model.OccurrenceStatus
import com.cyxbs.pages.schedule.domain.model.Schedule
import com.cyxbs.pages.schedule.domain.model.ScheduleOccurrenceAdjustment
import com.cyxbs.pages.schedule.domain.model.ScheduleTiming
import com.cyxbs.pages.schedule.domain.recurrence.RecurrenceEngine
import com.cyxbs.pages.schedule.domain.time.LocalDateTimeResolution
import com.cyxbs.pages.schedule.domain.time.ScheduleDstResolver
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** 复用 Schedule 的重复、改期与取消规则，只返回日期明确且未结束的本人事项，不依赖课表关联状态。 */
internal fun projectPersonalTasksWidget(
  expectedAccountId: String,
  snapshotAccountId: String?,
  schedules: List<Schedule>,
  adjustments: List<ScheduleOccurrenceAdjustment>,
  now: Instant,
  viewerTimeZone: TimeZone,
): PersonalTasksWidgetSnapshot? {
  if (expectedAccountId.isBlank() || snapshotAccountId != expectedAccountId) return null

  val today = now.toLocalDateTime(viewerTimeZone).date.toDate()
  val validUntil = now + 12.hours
  // 如果租约跨到明天，预取明天展示所需的上界；扩展每次仍只展示自己的七日窗口。
  val lastDayExclusive = validUntil.toLocalDateTime(viewerTimeZone).date.toDate().plusDays(7)
  val cutoff = lastDayExclusive.toLocalDate().atStartOfDayIn(viewerTimeZone)
  // 展开器使用各事项的墙上时间。先留出跨时区缓冲，再按精确瞬时过滤。
  val rangeStart = MinuteTimeDate(today.minusDays(2), hour = 0, minute = 0)
  val rangeEnd = MinuteTimeDate(lastDayExclusive.plusDays(2), hour = 0, minute = 0)
  val adjustmentsBySchedule = adjustments.groupBy { it.scheduleId }
  val nowMillis = now.toEpochMilliseconds()
  val cutoffMillis = cutoff.toEpochMilliseconds()

  val items = schedules.asSequence()
    .filter { it.timing != ScheduleTiming.Unscheduled }
    .flatMap { schedule ->
      RecurrenceEngine.expandInRange(
        schedule,
        adjustmentsBySchedule[schedule.id].orEmpty(),
        rangeStart,
        rangeEnd,
      ).asSequence()
    }
    .filter { it.status == OccurrenceStatus.ACTIVE }
    .mapNotNull { occurrence -> occurrence.timing.toWidgetItem(occurrence.title, viewerTimeZone) }
    .filter { (it.endAtMillis ?: it.startAtMillis) > nowMillis && it.startAtMillis < cutoffMillis }
    .sortedWith(compareBy<PersonalTasksWidgetItem> { it.startAtMillis }.thenBy { it.title })
    .take(20)
    .toList()

  return PersonalTasksWidgetSnapshot(
    schemaVersion = 1,
    generatedAtMillis = nowMillis,
    validUntilMillis = validUntil.toEpochMilliseconds(),
    items = items,
  )
}

private fun ScheduleTiming.toWidgetItem(
  title: String,
  viewerTimeZone: TimeZone,
): PersonalTasksWidgetItem? {
  val text = title.trim().take(120).trimEnd { it.isHighSurrogate() }.ifBlank { "未命名事项" }
  return when (this) {
    is ScheduleTiming.Timed -> {
      val startAt = start.resolveWidgetInstant(timeZoneId) ?: return null
      PersonalTasksWidgetItem(
        title = text,
        startAtMillis = startAt.toEpochMilliseconds(),
        endAtMillis = (startAt + durationMinutes.minutes).toEpochMilliseconds(),
        allDay = false,
      )
    }
    is ScheduleTiming.Deadline -> {
      val dueAt = due.resolveWidgetInstant(timeZoneId) ?: return null
      PersonalTasksWidgetItem(text, dueAt.toEpochMilliseconds(), null, allDay = false)
    }
    is ScheduleTiming.AllDay -> PersonalTasksWidgetItem(
      title = text,
      startAtMillis = date.toLocalDate().atStartOfDayIn(viewerTimeZone).toEpochMilliseconds(),
      endAtMillis = date.plusDays(1).toLocalDate().atStartOfDayIn(viewerTimeZone).toEpochMilliseconds(),
      allDay = true,
    )
    ScheduleTiming.Unscheduled -> null
  }
}

private fun MinuteTimeDate.resolveWidgetInstant(timeZoneId: String): Instant? =
  (ScheduleDstResolver.resolve(this, timeZoneId) as? LocalDateTimeResolution.Resolved)?.instant
