package com.cyxbs.ci.mock

import android.graphics.Rect
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Condition
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import kotlin.math.abs

/** 对照后端独立生成的预期，逐周验证课程表和重叠详情。 */
internal class CourseFlow(private val phone: Phone) {
  private val titles = listOf("整学期", "第一周", "第二周", "第三周", "第四周", "第五周", "第六周",
    "第七周", "第八周", "第九周", "第十周", "第十一周", "第十二周", "第十三周", "第十四周", "第十五周", "第十六周")

  /** 从本周回到整学期，再逐页向后滑，不跳过单双周或教师切换。 */
  fun verify() = with(phone) {
    openWeek()
    val current = plan.getInt("current")
    val weeks = plan.getJSONObject("weeks")
    for (page in current - 1 downTo 0) swipeCoursePage(titles[page], true)
    find(By.desc("样例课程 05，教学楼 109"))
    find(By.desc("样例课程 09，教学楼 108"))
    for (week in 1..weeks.length()) {
      swipeCoursePage(titles[week], false)
      checkGrid(week)
      if (week == current) checkOverlap()
      if (week == 7) {
        openDetail("样例课程 01，教学楼 101")
        find(By.text("教学楼 101"))
        find(By.text("测试教师 03"))
        closeDetail()
      }
    }
    tap(By.text("回到本周"))
    waitForWeek(titles[current])
    device.pressBack()
    waitForHomeNav()
    Unit
  }

  /** Compose 切周后会回收旧节点，立即复制文字和位置，不跨多次查询持有控件。 */
  private fun snapshot(count: Int): List<Pair<String, Rect>> = with(phone) {
    checkNotNull(device.wait(Condition<UiDevice, List<Pair<String, Rect>>?> {
      try {
        it.findObjects(By.descStartsWith("样例课程 ").clickable(true))
          .map { card -> card.contentDescription to card.visibleBounds }
          .takeIf { cards -> cards.size == count }
      } catch (_: StaleObjectException) {
        null // 只在读取中途发生重组时重新取整页，仍由下方逐项检查内容。
      }
    }, UI_TIMEOUT_MS)) { "课表未稳定显示 $count 张卡片" }
  }

  /** 用星期和首尾节次的中心点校验卡片位置，完全重叠的一组只占一个格子。 */
  private fun checkGrid(week: Int) = with(phone) {
    val rows = plan.getJSONObject("weeks").getJSONArray(week.toString())
    val expected = (0 until rows.length()).map { rows.getJSONObject(it) }
    val groups = expected.groupBy { Triple(it.getString("day"), it.getInt("first"), it.getInt("last")) }
    val cards = snapshot(groups.size)
    val left = find(By.text("周一")).visibleCenter.x
    val width = find(By.text("周二")).visibleCenter.x - left
    val lines = (1..12).associateWith { find(By.text(it.toString())).visibleCenter.y }
    for ((position, variants) in groups) {
      val (day, first, last) = position
      val column = find(By.text(day)).visibleCenter.x
      val labels = variants.map { it.getString("label") }
      val bounds = cards.singleOrNull { (label, rect) ->
        label in labels && abs(rect.centerX() - column) < width / 2
      }?.second ?: error("第 ${week} 周 $position 未找到 $labels，实际 $cards")
      // 部分覆盖时底层课程只剩未遮挡的节次，不能要求整张卡片都可见。
      val visible = lines.filterValues { it in bounds.top..bounds.bottom }.keys
      val allowed = (first..last).toSet()
      val required = allowed.filter { lesson -> groups.keys.none {
        it != position && it.first == day && lesson in it.second..it.third
      } }
      check(visible.isNotEmpty() && visible.all { it in allowed } && visible.containsAll(required)) {
        "第 ${week} 周 $day $labels 预期 $first..$last 实际 $visible"
      }
    }
  }

  /** 完全重叠时只有上层卡片可见，进入详情并翻页验证两位教师均可查看。 */
  private fun checkOverlap() = with(phone) {
    val choices = listOf("样例课程 10，教学楼 110", "样例课程 11，教学楼 111")
    openDetail(choices.first { device.hasObject(By.desc(it)) })
    val teachers = By.text(Pattern.compile("测试教师 3[01]"))
    val first = settledObject(teachers).text
    val y = settledObject(By.text("课程类型")).visibleCenter.y
    device.swipe(device.displayWidth * 4 / 5, y, device.displayWidth / 5, y, 36)
    settledObject(By.text(if (first == "测试教师 30") "测试教师 31" else "测试教师 30"))
    closeDetail()
  }

  /** 翻页收尾可能消耗第一次点击，仅在详情未打开时重试。 */
  private fun openDetail(label: String) = with(phone) {
    val card = By.desc(label).clickable(true)
    settledObject(card).click(100)
    if (!device.wait(Until.hasObject(By.text("课程类型")), 8_000L)) settledObject(card).click(100)
    find(By.text("课程类型"))
    Unit
  }

  /** 返回课表后再翻页，避免把横滑发给详情分页器。 */
  private fun closeDetail() = with(phone) {
    device.pressBack()
    gone(By.text("课程类型"))
    settledObject(By.text("周三"))
  }
}
