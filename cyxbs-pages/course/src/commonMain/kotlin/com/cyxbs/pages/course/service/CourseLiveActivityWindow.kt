package com.cyxbs.pages.course.service

import com.cyxbs.components.config.time.Date
import com.cyxbs.components.config.time.MinuteTime
import com.cyxbs.components.config.time.toLocalDate
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

internal data class CourseLiveActivityWindow(val start: Instant, val end: Instant)

private val campusTimeZone = TimeZone.of("Asia/Shanghai")

/** 学校上课时间以重庆为准。只展示所选周中今天的一次课程，且不超过系统实时活动时限。 */
internal fun resolveCourseLiveActivityWindow(
  firstMonday: Date?,
  selectedWeek: Int,
  courseWeeks: List<Int>,
  dayOfWeek: DayOfWeek,
  begin: MinuteTime,
  end: MinuteTime,
  now: Instant,
): CourseLiveActivityWindow? {
  if (firstMonday?.dayOfWeek != DayOfWeek.MONDAY || selectedWeek !in 1..60 ||
    selectedWeek !in courseWeeks || begin >= end
  ) {
    return null
  }
  val day = firstMonday.plusWeeks(selectedWeek - 1).plusDays(dayOfWeek.ordinal)
  if (day.toLocalDate() != now.toLocalDateTime(campusTimeZone).date) {
    return null
  }
  val startAt = LocalDateTime(day.year, day.monthNumber, day.dayOfMonth, begin.hour, begin.minute)
    .toInstant(campusTimeZone)
  val endAt = LocalDateTime(day.year, day.monthNumber, day.dayOfMonth, end.hour, end.minute)
    .toInstant(campusTimeZone)
  if (endAt <= now || endAt - now > 8.hours) return null
  return CourseLiveActivityWindow(startAt, endAt)
}
