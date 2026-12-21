package com.cyxbs.pages.course.home

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import com.cyxbs.components.config.service.implOrNull
import com.cyxbs.components.view.ui.bottomsheet.BottomSheetState
import com.cyxbs.pages.course.api.IMobileHomeCourseFrame
import com.cyxbs.pages.course.api.IMobileHomeCourseFrameFactory
import com.cyxbs.pages.course.api.courseItemWeekOrNull
import com.cyxbs.pages.course.frame.header.MobileHomeCourseHeader
import com.cyxbs.pages.course.frame.header.MobileHomeCourseOuterHeaderState
import com.cyxbs.pages.course.home.bottomsheet.MobileHomeBottomSheet
import com.cyxbs.pages.course.home.item.MobileCourseCreateItemFactory
import com.cyxbs.pages.course.home.item.MobileCourseLessonItemFactory
import com.cyxbs.pages.course.home.item.MobileCourseLinkLessonItemFactory
import com.cyxbs.pages.course.home.item.MobileScheduleItemFactory
import com.cyxbs.pages.course.view.AbstractCourseFrame
import com.cyxbs.pages.course.view.HomeCoursePageContent
import com.cyxbs.pages.course.view.decoration.impl.CreateItemPageDecoration
import com.cyxbs.pages.course.view.decoration.impl.LinkLessonPageDecoration
import com.cyxbs.pages.course.view.decoration.impl.ScheduleAffairPageDecoration
import com.cyxbs.pages.course.view.decoration.impl.ScheduleAllDayPageDecoration
import com.cyxbs.pages.course.view.decoration.impl.ScheduleDeadlinePageDecoration
import com.cyxbs.pages.course.view.decoration.impl.ScheduleTodoTimedPageDecoration
import com.cyxbs.pages.course.view.decoration.impl.SelfLessonPageDecoration
import com.cyxbs.pages.course.view.item.extension.LocalCourseItemBottomSheetDialog
import com.cyxbs.pages.course.view.item.extension.rememberCourseItemBottomSheetDialogState
import com.cyxbs.pages.widget.api.ICourseWidgetSnapshotPublisher
import com.g985892345.provider.api.annotation.ImplProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/** 引用身份用于区分连续两次相同定位请求，避免 StateFlow 按值去重。 */
internal class CourseItemOpenRequest(val itemId: String)

/**
 * 移动端主页课表框架
 *
 * 展开时：
 * 课表主体:     0.0 --------> 1.0
 * 课表头部:     0.0 -> 0.0 -> 1.0
 * 主界面头部:   1.0 -> 0.0 -> 0.0
 * 折叠时：
 * 课表主体:     1.0 --------> 0.0
 * 课表头部:     1.0 -> 0.0 -> 0.0
 * 主界面头部:   0.0 -> 0.0 -> 1.0
 *
 * @author 985892345
 * @date 2025/2/15
 */
@Stable
class HomeCourseFrame private constructor() : AbstractCourseFrame(), IMobileHomeCourseFrame {

  internal val itemDetailRequest = MutableStateFlow<CourseItemOpenRequest?>(null)

  companion object {

    /** 创建并立即登记到 [owner] 的主页课表 Frame，禁止产生无生命周期归属的实例。 */
    internal fun create(owner: ViewModel): HomeCourseFrame {
      return HomeCourseFrame().also(owner::addCloseable)
    }
  }

  // 底部抽屉状态
  override val bottomSheetState by lazy {
    BottomSheetState()
  }

  val peekHeightState = mutableStateOf(70.dp)

  val bottomBarHeightState = mutableStateOf(0.dp)

  internal val outerHeaderState = MobileHomeCourseOuterHeaderState()

  /** 校验入口参数后交给已组合的课表弹窗宿主处理，不向调用方暴露 Frame 的周数和 ItemState。 */
  override fun showCourseItemDetail(itemId: String) {
    val week = courseItemWeekOrNull(itemId) ?: return
    if (week !in 1..maxWeek || itemId.isBlank()) return
    itemDetailRequest.value = CourseItemOpenRequest(itemId)
  }

  init {
    updateCoursePageDecorations(
      ScheduleDeadlinePageDecoration(
        platformItemFactory = MobileScheduleItemFactory,
      ), // 截止时间点始终位于课表最上层
      CreateItemPageDecoration(
        platformItemFactory = MobileCourseCreateItemFactory
      ), // 长按创建事务
      SelfLessonPageDecoration(
        platformItemFactory = MobileCourseLessonItemFactory,
      ), // 自己的课程
      ScheduleTodoTimedPageDecoration(
        platformItemFactory = MobileScheduleItemFactory,
      ), // 清单时间段独立位于事务上方
      ScheduleAffairPageDecoration(
        platformItemFactory = MobileScheduleItemFactory,
      ), // Schedule 原生事务使用独立层级
      LinkLessonPageDecoration(
        platformItemFactory = MobileCourseLinkLessonItemFactory,
      ), // 关联人的课程
      ScheduleAllDayPageDecoration(
        platformItemFactory = MobileScheduleItemFactory,
      ), // 全天背景不参与重叠，固定放在最底层
      widgetSnapshotPublisher = { snapshot ->
        ICourseWidgetSnapshotPublisher::class.implOrNull()
          ?.replace(snapshot)
      },
    )
    launchInCourseFrameScope {
      outerHeaderState.observe(
        frame = this@HomeCourseFrame,
        decorationManager = decorationManager,
      )
    }
  }

  @Composable
  override fun HomeCourseContent(modifier: Modifier, bottomBarHeight: Dp) {
    CourseFrameComposition {
      MobileHomeCourseFrameContent(
        modifier = modifier,
        frame = this,
      )
    }
    SideEffect {
      bottomBarHeightState.value = bottomBarHeight
    }
  }
}

/** Provider 只暴露强制绑定 ViewModel 的工厂，不直接暴露 [HomeCourseFrame] 构造能力。 */
@ImplProvider(clazz = IMobileHomeCourseFrameFactory::class)
class MobileHomeCourseFrameFactory : IMobileHomeCourseFrameFactory {

  /** 创建主页课表 Frame，并在返回业务方之前完成生命周期登记。 */
  override fun create(owner: ViewModel): IMobileHomeCourseFrame {
    return HomeCourseFrame.create(owner)
  }
}

@Composable
private fun MobileHomeCourseFrameContent(
  modifier: Modifier,
  frame: HomeCourseFrame,
) {
  // item 点击后出现的 BottomSheetDialog
  val itemBottomSheetDialog = rememberCourseItemBottomSheetDialogState()
  CompositionLocalProvider(
    LocalCourseItemBottomSheetDialog provides itemBottomSheetDialog
  ) {
    MobileHomeBottomSheet(
      modifier = modifier.statusBarsPadding(),
      frame = frame,
      // 这里只传业务底导高度，父级未消费的系统导航栏由 BottomSheetCompose 自动补入。
      peekHeightExtra = frame.bottomBarHeightState.value,
      header = { MobileHomeCourseHeader(modifier = Modifier, frame = frame) },
    ) {
      HorizontalPager(
        modifier = Modifier.navigationBarsPadding().fillMaxSize().testTag("course_week_pager").graphicsLayer {
          alpha = frame.bottomSheetState.expansionFraction
        },
        state = frame.pagerState,
        pageContent = { page ->
          frame.HomeCoursePageContent(
            page = page,
          )
        },
      )
    }
  }
  LaunchedEffect(frame, itemBottomSheetDialog) {
    frame.itemDetailRequest.filterNotNull().collectLatest { request ->
      try {
        // 与用户直接点击 item 完全走同一入口；week 由 ID 内部解析，不再由主页单独传递。
        val itemState = frame.decorationManager.observeItemStateById(request.itemId)
          .filterNotNull()
          .first()
        frame.pagerState.scrollToPage(itemState.item.whatTime.now.value.page)
        itemBottomSheetDialog.showDialog(itemState.overlap)
      } finally {
        // 只消费自己处理的请求；期间到达的新请求会由 collectLatest 继续处理。
        frame.itemDetailRequest.compareAndSet(request, null)
      }
    }
  }
}
