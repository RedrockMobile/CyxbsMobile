package com.cyxbs.pages.course.home.dialog

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.cyxbs.components.account.api.IAccountService
import com.cyxbs.components.config.service.impl
import com.cyxbs.components.config.service.implOrNull
import com.cyxbs.components.config.time.SchoolCalendar
import com.cyxbs.components.utils.extensions.toast
import com.cyxbs.pages.course.api.ILessonService2
import com.cyxbs.pages.course.api.LessonByWeeks
import com.cyxbs.pages.course.service.CourseIosPlatform
import com.cyxbs.pages.course.service.resolveCourseLiveActivityWindow
import kotlin.time.Clock

@Composable
internal fun CourseLiveActivityActions(lesson: LessonByWeeks, week: Int) {
  val platform = CourseIosPlatform::class.implOrNull() ?: return
  if (!platform.supportsCourseLiveActivity()) return

  Row(modifier = Modifier.padding(top = 8.dp)) {
    TextButton(onClick = {
      val accountId = IAccountService::class.impl().session.value.accountId
      if (accountId == null) {
        toast("请登录后从自己的课表开启实时活动")
        return@TextButton
      }
      // 切换账号后弹窗可能尚未重组；用当前账号的缓存确认课程仍属于本人课表。
      val currentLessons = ILessonService2::class.impl().getCacheLesson(accountId)?.data
      if (currentLessons == null || lesson !in currentLessons) {
        toast("课表已更新，请重新打开课程详情")
        return@TextButton
      }
      val window = resolveCourseLiveActivityWindow(
        firstMonday = SchoolCalendar.getFirstMonDay(),
        selectedWeek = week,
        courseWeeks = lesson.week,
        dayOfWeek = lesson.dayOfWeek,
        begin = lesson.beginTime,
        end = lesson.finalTime,
        now = Clock.System.now(),
      )
      if (window == null) {
        toast("仅支持今天未结束且距下课不超过 8 小时的课程")
        return@TextButton
      }
      platform.startCourseLiveActivity(
        courseName = lesson.course,
        classroom = lesson.classroom,
        startsAtEpochMillis = window.start.toEpochMilliseconds(),
        endsAtEpochMillis = window.end.toEpochMilliseconds(),
      )
    }) {
      Text("灵动岛／锁屏显示教室")
    }
    TextButton(onClick = { platform.endCourseLiveActivities(showFeedback = true) }) {
      Text("结束实时活动")
    }
  }
}
