package com.cyxbs.pages.schedule.ui.service

import com.cyxbs.components.config.time.Date
import com.cyxbs.components.config.time.MinuteTimeDate
import com.cyxbs.pages.schedule.domain.model.FieldPatch
import com.cyxbs.pages.schedule.domain.model.OccurrencePatch
import com.cyxbs.pages.schedule.domain.model.OccurrenceStatus
import com.cyxbs.pages.schedule.domain.model.RecurrenceEnd
import com.cyxbs.pages.schedule.domain.model.RecurrenceFrequency
import com.cyxbs.pages.schedule.domain.model.RecurrenceId
import com.cyxbs.pages.schedule.domain.model.RecurrenceRule
import com.cyxbs.pages.schedule.domain.model.Schedule
import com.cyxbs.pages.schedule.domain.model.ScheduleId
import com.cyxbs.pages.schedule.domain.model.ScheduleKind
import com.cyxbs.pages.schedule.domain.model.ScheduleOccurrenceAdjustment
import com.cyxbs.pages.schedule.domain.model.ScheduleTiming
import com.cyxbs.pages.schedule.domain.model.ScheduleTodoState
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

class PersonalTasksWidgetProjectionTest {
  private val now = Instant.parse("2026-10-02T03:00:00Z")
  private val zone = "Asia/Shanghai"

  @Test
  fun onlyShowsActiveDatedItemsEvenWhenNotLinkedToCourse() {
    val affairs = listOf(
      schedule(1, "个人事务", timed(day = 1, hour = 23, duration = 13 * 60))
        .copy(kind = ScheduleKind.AFFAIR, linkedToCourse = true, todoState = null),
      schedule(2, "到期提交", ScheduleTiming.Deadline(at(3, 8), zone)),
      schedule(3, "全天", ScheduleTiming.AllDay(Date(2026, 10, 2))),
      schedule(4, "未排期", ScheduleTiming.Unscheduled),
      schedule(5, "已经结束", timed(2, 8, 30)),
      schedule(6, "已完成", timed(3, 9, 30)).copy(todoState = ScheduleTodoState.COMPLETED),
      schedule(7, "超出七天", timed(9, 9, 30)),
    )
    val snapshot = assertNotNull(project(affairs))
    assertEquals(listOf("个人事务", "全天", "到期提交"), snapshot.items.map { it.title })
    assertEquals(true, snapshot.items[1].allDay)
    assertNull(snapshot.items[2].endAtMillis)
    assertEquals(12.hours.inWholeMilliseconds, snapshot.validUntilMillis - snapshot.generatedAtMillis)
  }

  @Test
  fun recurrenceUsesMovedOccurrenceAndHidesCancelledAndCompletedOnes() {
    val plan = schedule(1, "重复事项", timed(2, 14, 90)).copy(
      recurrence = RecurrenceRule(RecurrenceFrequency.DAILY, end = RecurrenceEnd.Count(3)),
    )
    val adjustments = listOf(
      exception(plan, 2, OccurrenceStatus.COMPLETED),
      exception(plan, 3, OccurrenceStatus.CANCELLED),
      exception(
        plan, 4, OccurrenceStatus.ACTIVE,
        OccurrencePatch(
          title = FieldPatch.Replace("改期后的事项"),
          date = FieldPatch.Replace(Date(2026, 10, 5)),
        ),
      ),
    )
    val row = assertNotNull(project(listOf(plan), adjustments = adjustments)).items.single()
    assertEquals("改期后的事项", row.title)
    assertEquals(Instant.parse("2026-10-05T06:00:00Z").toEpochMilliseconds(), row.startAtMillis)
  }

  @Test
  fun failsClosedForAnOldAccountAndDoesNotSerializeIdentifiersOrNotes() {
    val rows = listOf(schedule(1, "显示标题", timed(2, 14, 20)))
    assertNull(project(rows, snapshotAccount = "old-session"))
    assertNull(project(rows, snapshotAccount = null))
    val json = Json.encodeToString(assertNotNull(project(rows)))
    for (privateValue in listOf("test-account", "only-for-app-note", rows.single().id.value)) {
      assertFalse(json.contains(privateValue))
    }
  }

  @Test
  fun allDayUsesTheLocalDayLengthAndPrefetchSpansMidnight() {
    val fallback = assertNotNull(project(
      listOf(schedule(1, "夏令时回拨", ScheduleTiming.AllDay(Date(2026, 11, 1)))),
      time = Instant.parse("2026-11-01T15:00:00Z"),
      viewerTimeZone = TimeZone.of("America/Los_Angeles"),
    )).items.single()
    assertEquals(25.hours.inWholeMilliseconds, assertNotNull(fallback.endAtMillis) - fallback.startAtMillis)
    val afterMidnight = assertNotNull(project(
      listOf(schedule(2, "明天进入七天窗口", timed(9, 9, 30))),
      time = Instant.parse("2026-10-02T12:00:00Z"),
    )).items.single()
    assertEquals("明天进入七天窗口", afterMidnight.title)
  }

  private fun at(day: Int, hour: Int) = MinuteTimeDate(2026, 10, day, hour, 0)

  private fun timed(day: Int, hour: Int, duration: Int) = ScheduleTiming.Timed(at(day, hour), duration, zone)

  private fun schedule(id: Int, title: String, timing: ScheduleTiming) = Schedule(
    id = ScheduleId("00000000-0000-7000-8000-" + id.toString().padStart(12, '0')),
    revision = 0,
    title = title,
    description = "only-for-app-note",
    categoryId = null,
    timing = timing,
    recurrence = null,
    reminder = null,
    todoState = ScheduleTodoState.PENDING,
    createdAt = now,
    updatedAt = now,
  )

  private fun exception(
    schedule: Schedule,
    day: Int,
    status: OccurrenceStatus,
    patch: OccurrencePatch? = null,
  ) = ScheduleOccurrenceAdjustment(
    scheduleId = schedule.id,
    recurrenceId = RecurrenceId(at(day, 14), zone, false),
    revision = 0,
    status = status,
    patch = patch,
    createdAt = now,
    updatedAt = now,
  )

  private fun project(
    schedules: List<Schedule>,
    snapshotAccount: String? = "test-account",
    adjustments: List<ScheduleOccurrenceAdjustment> = emptyList(),
    time: Instant = now,
    viewerTimeZone: TimeZone = TimeZone.of(zone),
  ) = projectPersonalTasksWidget("test-account", snapshotAccount, schedules, adjustments, time, viewerTimeZone)
}
