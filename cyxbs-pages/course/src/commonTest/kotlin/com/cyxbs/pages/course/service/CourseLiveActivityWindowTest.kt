package com.cyxbs.pages.course.service

import com.cyxbs.components.config.time.Date
import com.cyxbs.components.config.time.MinuteTime
import kotlinx.datetime.DayOfWeek
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class CourseLiveActivityWindowTest {
  @Test
  fun courseUsesSelectedOccurrenceAndChongqingTimeEvenBeforeUtcMidnight() {
    val window = assertNotNull(resolve(now = "2026-09-13T23:55:00Z"))
    assertEquals(Instant.parse("2026-09-14T00:00:00Z"), window.start)
    assertEquals(Instant.parse("2026-09-14T01:40:00Z"), window.end)
    assertEquals(window, resolve(now = "2026-09-14T00:56:00Z"))
  }

  @Test
  fun rejectsMissingCalendarWrongWeekAndFinishedCourse() {
    assertNull(resolve(firstMonday = null))
    assertNull(resolve(firstMonday = Date(2026, 9, 6)))
    assertNull(resolve(week = 0))
    assertNull(resolve(week = 1))
    assertNull(resolve(week = 3))
    assertNull(resolve(now = "2026-09-14T01:40:00Z"))
    assertNull(resolve(now = "2026-09-15T00:00:00Z"))
  }

  @Test
  fun rejectsOutOfOrderTimesAndAnActivityThatWouldEndAfterEightHours() {
    assertNull(resolve(end = MinuteTime(7, 59)))
    assertNull(resolve(end = MinuteTime(8, 0)))
    assertNull(resolve(end = MinuteTime(17, 0)))
    assertNotNull(resolve(now = "2026-09-13T23:55:00Z", end = MinuteTime(15, 55)))
  }

  private fun resolve(
    now: String = "2026-09-14T00:00:00Z",
    firstMonday: Date? = Date(2026, 9, 7),
    week: Int = 2,
    end: MinuteTime = MinuteTime(9, 40),
  ): CourseLiveActivityWindow? = resolveCourseLiveActivityWindow(
    firstMonday = firstMonday,
    selectedWeek = week,
    courseWeeks = listOf(2, 3),
    dayOfWeek = DayOfWeek.MONDAY,
    begin = MinuteTime(8, 0),
    end = end,
    now = Instant.parse(now),
  )
}
