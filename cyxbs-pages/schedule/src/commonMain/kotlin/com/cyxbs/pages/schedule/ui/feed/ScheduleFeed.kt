package com.cyxbs.pages.schedule.ui.feed

import androidx.compose.animation.core.animate
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Icon
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyxbs.components.config.compose.theme.LocalAppColors
import com.cyxbs.components.config.res.ConfigRes
import com.cyxbs.components.utils.compose.clickableNoIndicator
import com.cyxbs.components.utils.compose.clickableSingle
import com.cyxbs.components.utils.extensions.toast
import com.cyxbs.pages.schedule.domain.model.RecurrenceId
import com.cyxbs.pages.schedule.domain.model.ScheduleId
import com.cyxbs.pages.schedule.ui.todo.main.ScheduleTodoAccentColor
import com.cyxbs.pages.schedule.ui.todo.main.ScheduleTodoCalendarLinkSelectedColor
import com.cyxbs.pages.schedule.ui.todo.main.ScheduleTodoDueSoonColor
import com.cyxbs.pages.schedule.ui.todo.main.ScheduleTodoInfoContentColor
import com.cyxbs.pages.schedule.ui.todo.main.ScheduleTodoInfoContainerColor
import com.cyxbs.pages.schedule.ui.todo.main.ScheduleTodoOnAccentColor
import com.cyxbs.pages.schedule.ui.todo.main.ScheduleTodoOverdueColor
import com.cyxbs.pages.schedule.ui.todo.main.ScheduleTodoPendingIndicatorColor
import com.cyxbs.pages.schedule.widget.rememberIcAddtodoTime
import cyxbsmobile.cyxbs_pages.schedule.generated.resources.Res
import cyxbsmobile.cyxbs_pages.schedule.generated.resources.schedule_feed_empty_notify
import cyxbsmobile.cyxbs_pages.schedule.generated.resources.schedule_feed_loading
import cyxbsmobile.cyxbs_pages.schedule.generated.resources.schedule_feed_title
import cyxbsmobile.cyxbs_pages.schedule.generated.resources.schedule_ic_feed_urgent_arrow
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/**
 * 邮子清单 feed 卡片
 *
 * 主页摘要遵循当前邮子清单设计：
 * - 顶部标题「邮子清单」
 * - 下方展示最多三张未完成卡片；临期/超期横条由 [ScheduleUrgentBanner] 在整个 Feed 区域之前独立绘制
 * - 无数据时显示“今天好好休息一下吧”，加载期间显示查询提示
 *
 * 这是纯被动 UI：数据来自 [ScheduleFeedUiState]，导航与精确实例完成命令由 ViewModel 回调注入；
 * 组件本身不观察仓库，也不再依赖旧 ScheduleService。
 *
 * @param onCardClick 点击整张卡片（跳邮子清单主页）
 * @param pendingCompletion 仍在两秒撤销窗口内的精确实例；用于驱动置灰和删除线动画。
 * @param onItemClick 点击标题后跳到该系列/实例详情，参数包含稳定的系列 ID 与 recurrence ID。
 * @param onItemCheck 请求完成精确实例，参数 identity 与 [onItemClick] 一致；实际提交由外层撤销窗口调度。
 * @param onTogglePin 左滑后切换系列的端上置顶状态，不会发起网络请求。
 * @param onDelete 左滑后删除精确事项；重复实例与普通事项的范围由 ViewModel 路由。
 * @param onToggleCourseProjection 切换系列在课表中的进程内投射状态。
 */
@Composable
fun ScheduleFeed(
  state: ScheduleFeedUiState,
  pendingCompletion: ScheduleFeedItemIdentity?,
  onCardClick: () -> Unit,
  onItemClick: (ScheduleId, RecurrenceId?) -> Unit,
  onItemCheck: (ScheduleId, RecurrenceId?) -> Unit,
  onTogglePin: (ScheduleId) -> Unit,
  onDelete: (ScheduleId, RecurrenceId?) -> Unit,
  onToggleCourseProjection: (ScheduleId) -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = LocalAppColors.current
  Column(
    modifier = modifier
      .fillMaxWidth()
      .clickableSingle { onCardClick() }
      .padding(top = 9.dp),
  ) {
    Text(
      text = stringResource(Res.string.schedule_feed_title),
      color = colors.tvLv2,
      fontSize = 18.sp,
      fontWeight = FontWeight.Bold,
      // 卡片内还有可独立打开的事项，标题始终指向清单首页。
      modifier = Modifier.padding(start = 14.dp, top = 15.dp).testTag("schedule_feed_title"),
    )
    Spacer(modifier = Modifier.height(11.dp))
    when (state) {
      ScheduleFeedUiState.Loading -> ScheduleFeedHint(stringResource(Res.string.schedule_feed_loading))
      ScheduleFeedUiState.Empty -> ScheduleFeedHint(stringResource(Res.string.schedule_feed_empty_notify))
      is ScheduleFeedUiState.Data -> Column(modifier = Modifier.fillMaxWidth()) {
        state.items.forEach { item ->
          ScheduleFeedItem(
            item = item,
            checked = pendingCompletion == ScheduleFeedItemIdentity(item.id, item.recurrenceId),
            onItemClick = onItemClick,
            onItemCheck = onItemCheck,
            onTogglePin = onTogglePin,
            onDelete = onDelete,
            onToggleCourseProjection = onToggleCourseProjection,
          )
        }
      }
    }
    Spacer(modifier = Modifier.height(15.dp))
  }
}

/**
 * 主页专用的临期/超期提醒横条，由发现页放在整个 Feed 容器上方。
 *
 * 数量来自完整未完成集合，不受 Feed 最多三张卡片的展示上限影响；点击横条或右侧箭头均进入邮子清单。
 */
@Composable
fun ScheduleUrgentBanner(
  count: Int,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = LocalAppColors.current
  val contentColor = if (MaterialTheme.colors.isLight) ScheduleTodoOnAccentColor else colors.tvLv1
  Surface(
    color = ScheduleTodoAccentColor,
    contentColor = contentColor,
    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 26.dp, bottomEnd = 26.dp),
    modifier = modifier
      .fillMaxWidth()
      .height(52.dp)
      .clickableSingle { onClick() },
  ) {
    Row(
      modifier = Modifier
        .fillMaxSize()
        // Figma 中 45dp 箭头图层右边距为 4dp；图层自身已包含约 9dp 的透明留白。
        .padding(start = 16.dp, end = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = buildAnnotatedString {
          append("你有 ")
          withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(count.toString()) }
          append(" 项待办即将到期或已超期")
        },
        color = contentColor,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.42.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      Image(
        painter = painterResource(Res.drawable.schedule_ic_feed_urgent_arrow),
        contentDescription = null,
        modifier = Modifier.size(45.dp),
      )
    }
  }
}

@Composable
private fun ScheduleFeedHint(text: String) {
  val colors = LocalAppColors.current
  Box(
    modifier = Modifier
      .fillMaxWidth()
      .padding(vertical = 39.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = text,
      color = colors.tvLv1.copy(alpha = 0.6f),
      fontSize = 15.sp,
    )
  }
}

@Composable
private fun ScheduleFeedItem(
  item: ScheduleFeedItemUi,
  checked: Boolean,
  onItemClick: (ScheduleId, RecurrenceId?) -> Unit,
  onItemCheck: (ScheduleId, RecurrenceId?) -> Unit,
  onTogglePin: (ScheduleId) -> Unit,
  onDelete: (ScheduleId, RecurrenceId?) -> Unit,
  onToggleCourseProjection: (ScheduleId) -> Unit,
) {
  val colors = LocalAppColors.current
  val actionWidth = 110.dp
  val actionWidthPx = with(LocalDensity.current) { actionWidth.toPx() }
  var dragOffsetPx by remember(item.id, item.recurrenceId) { mutableFloatStateOf(0f) }
  var settleAnimation by remember(item.id, item.recurrenceId) { mutableStateOf<Job?>(null) }
  val coroutineScope = rememberCoroutineScope()

  /** 将拖动位置平滑吸附到收起或完全展开位置；新手势会取消尚未结束的旧动画。 */
  fun settleSwipe(targetOffsetPx: Float) {
    settleAnimation?.cancel()
    settleAnimation = coroutineScope.launch {
      animate(
        initialValue = dragOffsetPx,
        targetValue = targetOffsetPx,
        animationSpec = tween(durationMillis = 180),
      ) { value, _ -> dragOffsetPx = value }
    }
  }

  val titleTargetColor = when {
    checked -> colors.tvLv3.copy(alpha = 0.45f)
    item.isOverTime -> ScheduleTodoOverdueColor
    item.isDueSoon -> ScheduleTodoDueSoonColor
    else -> colors.tvLv2
  }
  // Figma 只用标题强调临期/超期；时间和提醒始终保持统一灰蓝色，避免整行被警示色吞没。
  val timeColor = if (checked) colors.tvLv3.copy(alpha = 0.45f) else colors.tvLv4.copy(alpha = 0.52f)
  // 设计稿只用文字和时间表达临期/超期；未完成圆圈始终保持中性灰色，不能继承红黄状态色。
  val circleUncheckedColor = if (MaterialTheme.colors.isLight) {
    ScheduleTodoPendingIndicatorColor
  } else {
    colors.tvLv3.copy(alpha = 0.46f)
  }

  // Feed 事项是同一容器中的列表行，没有详情页那种独立圆角卡片底色。
  val cardColor = colors.middleBg
  Box(
    modifier = Modifier
      .fillMaxWidth()
      .padding(vertical = 4.dp),
  ) {
    Row(
      modifier = Modifier
        .align(Alignment.CenterEnd)
        .width(actionWidth)
        .height(42.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      ScheduleFeedSwipeAction(
        text = if (item.isPinned) "取消" else "置顶",
        backgroundColor = ScheduleTodoAccentColor,
        modifier = Modifier.weight(1f),
        onClick = {
          settleSwipe(0f)
          onTogglePin(item.id)
        },
      )
      ScheduleFeedSwipeAction(
        text = "删除",
        backgroundColor = ScheduleTodoOverdueColor,
        modifier = Modifier.weight(1f),
        onClick = {
          settleSwipe(0f)
          onDelete(item.id, item.recurrenceId)
        },
      )
    }

    Surface(
      color = cardColor,
      shape = RectangleShape,
      modifier = Modifier
        .fillMaxWidth()
        .offset { IntOffset(dragOffsetPx.roundToInt(), 0) }
        .pointerInput(item.id, item.recurrenceId) {
          detectHorizontalDragGestures(
            onDragStart = {
              settleAnimation?.cancel()
              settleAnimation = null
            },
            onHorizontalDrag = { change, amount ->
              change.consume()
              dragOffsetPx = (dragOffsetPx + amount).coerceIn(-actionWidthPx, 0f)
            },
            onDragEnd = {
              settleSwipe(if (dragOffsetPx <= -actionWidthPx / 2f) -actionWidthPx else 0f)
            },
            onDragCancel = { settleSwipe(0f) },
          )
        }
        .clip(RectangleShape)
        .clickableNoIndicator {
          if (dragOffsetPx != 0f) settleSwipe(0f)
          else onItemClick(item.id, item.recurrenceId)
        },
    ) {
      Box(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
          Row(
            modifier = Modifier.padding(end = 74.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            ScheduleCheckCircle(
              checked = checked,
              uncheckedColor = circleUncheckedColor,
              onClick = { onItemCheck(item.id, item.recurrenceId) },
              modifier = Modifier.padding(start = 15.dp),
            )
            Spacer(modifier = Modifier.width(13.dp))
            ScheduleFeedAnimatedTitle(
              text = item.title,
              checked = checked,
              targetColor = titleTargetColor,
              modifier = Modifier.weight(1f),
            )
          }
          if (item.timeText != null || item.reminderText != null) {
            Row(
              modifier = Modifier.padding(start = 45.dp, top = 4.dp, end = 74.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = rememberIcAddtodoTime(),
                contentDescription = null,
                tint = timeColor,
                modifier = Modifier.size(13.dp),
              )
              Spacer(modifier = Modifier.width(7.dp))
              Text(
                text = listOfNotNull(item.timeText, item.reminderText).joinToString(separator = "  "),
                color = timeColor,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
        if (item.canToggleCourseProjection) {
          val isLight = MaterialTheme.colors.isLight
          val calendarIconColor = if (isLight) {
            if (item.isProjectedToCourse) ScheduleTodoOnAccentColor else ScheduleTodoInfoContentColor
          } else {
            // 深色模式与同一行的时间、提醒文字保持相同亮度，关联态由背景色区分。
            timeColor
          }
          Box(
            modifier = Modifier
              .align(Alignment.CenterEnd)
              .padding(end = 28.dp)
              .size(34.dp)
              .clip(RoundedCornerShape(10.dp))
              .background(
                if (item.isProjectedToCourse) ScheduleTodoCalendarLinkSelectedColor
                else if (isLight) ScheduleTodoInfoContainerColor
                else colors.tvLv4.copy(alpha = 0.2f)
              )
              .clickableNoIndicator {
                onToggleCourseProjection(item.id)
                toast(if (item.isProjectedToCourse) "已取消关联到课表" else "已关联到课表")
              },
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              painter = painterResource(ConfigRes.configIcCalendarSync()),
              contentDescription = "关联到课表",
              tint = calendarIconColor,
              modifier = Modifier.size(18.dp),
            )
          }
        }
      }
    }
  }
}

/**
 * 绘制完成态标题的渐变与删除线动画。
 *
 * 动画状态只在这个最小子树中读取，避免每一帧都让包含滑动手势和操作按钮的整个 Feed 行重组。
 */
@Composable
private fun ScheduleFeedAnimatedTitle(
  text: String,
  checked: Boolean,
  targetColor: Color,
  modifier: Modifier = Modifier,
) {
  val titleColor by animateColorAsState(
    targetValue = targetColor,
    animationSpec = tween(durationMillis = 800),
  )
  val strikeProgress by animateFloatAsState(
    targetValue = if (checked) 1f else 0f,
    animationSpec = tween(durationMillis = 800),
  )
  var titleLayoutResult by remember(text) { mutableStateOf<TextLayoutResult?>(null) }

  Text(
    text = text,
    color = titleColor,
    fontSize = 15.sp,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
    onTextLayout = { titleLayoutResult = it },
    modifier = modifier.drawWithContent {
      drawContent()
      val layout = titleLayoutResult ?: return@drawWithContent
      if (strikeProgress <= 0f || layout.lineCount == 0) return@drawWithContent
      // 删除线只覆盖真实排版宽度，避免 Text 的 weight 空白也被横线贯穿。
      val startX = layout.getLineLeft(0)
      val endX = layout.getLineRight(0)
      val centerY = (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f
      drawLine(
        color = titleColor,
        start = Offset(startX, centerY),
        end = Offset(startX + (endX - startX) * strikeProgress, centerY),
        strokeWidth = 1.dp.toPx(),
        cap = StrokeCap.Round,
      )
    },
  )
}

/** Feed 左滑后使用设计稿的等宽文字动作块；它与详情页的 28dp 图标按钮属于两套独立样式。 */
@Composable
private fun ScheduleFeedSwipeAction(
  text: String,
  backgroundColor: Color,
  modifier: Modifier = Modifier,
  onClick: () -> Unit,
) {
  Surface(
    color = backgroundColor,
    contentColor = ScheduleTodoOnAccentColor,
    shape = RectangleShape,
    modifier = modifier.fillMaxSize().clickableNoIndicator(onClick = onClick),
  ) {
    Box(contentAlignment = Alignment.Center) {
      Text(
        text = text,
        color = ScheduleTodoOnAccentColor,
        fontSize = 14.sp,
      )
    }
  }
}
