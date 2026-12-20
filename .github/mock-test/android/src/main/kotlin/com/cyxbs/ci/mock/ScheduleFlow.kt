package com.cyxbs.ci.mock

import androidx.test.uiautomator.By
import java.util.regex.Pattern

/** 沿用课表和邮子清单的编辑页，场景结束时只删除本场景创建的记录。 */
internal class ScheduleFlow(private val phone: Phone) {
  private val fields = By.clazz("android.widget.EditText")
  private val edit = By.desc("编辑")
  private val timeRange = By.text(Pattern.compile(".*[0-9]{1,2}:[0-9]{2}-[0-9]{1,2}:[0-9]{2}"))
  private val add = By.desc("新建事项")

  /** 从空闲星期和节次定位，长按拖动后点击草稿，禁止退化为单击的一小时草稿。 */
  fun create(case: String, title: String) = with(phone) {
    openWeek()
    val slot = plan.getJSONObject("slots").getJSONObject(case)
    val x = find(By.text(slot.getString("day"))).visibleCenter.x
    val start = find(By.text(slot.getInt("first").toString())).visibleCenter.y
    val end = find(By.text(slot.getInt("last").toString())).visibleCenter.y
    check(device.drag(x, start, x, end, 70))
    tapDesc("点击添加事务")
    fill(title, "Original")
    dismiss()
    find(By.desc("$title，Original"))
    Unit
  }

  /** 标题和备注是两个独立字段；保存后等详情切回只读状态。 */
  private fun fill(title: String, note: String? = null, link: Boolean = false, newTodo: Boolean = false) = with(phone) {
    // 只读详情也会暴露两个输入框，必须等编辑页出现才允许写入。
    find(By.desc("保存"))
    fillField("schedule_title", title)
    if (note != null) fillField("schedule_note", note)
    // 保存会收起编辑层，先确认输入已反映到两个字段，不能只依赖输入动作已发送。
    find(By.clazz("android.widget.EditText").text(title))
    if (note != null) find(By.clazz("android.widget.EditText").text(note))
    if (link) {
      tap(By.textContains("关联清单"))
      find(By.textContains("已关联清单"))
      editTimeAndRepeat()
    }
    val time = find(timeRange).text
    android.util.Log.i("MockFlow", "日程 $title 时间 $time")
    tapDesc("保存")
    // 新建清单后直接回到列表，只有事务和编辑已有清单会停留在只读详情。
    if (newTodo) gone(fields) else find(edit)
    find(By.text(title))
    if (note != null) find(By.textContains(note))
    if (link) find(By.text(time))
    Unit
  }

  /** 验证每周重复切换后恢复单次，拖动结束小时滚轮，保存时核对时间确实发生变化。 */
  private fun editTimeAndRepeat() = with(phone) {
    tap(By.textContains("仅一次"))
    tapText("周")
    find(By.text("按次数"))
    find(By.textContains("每周"))
    tapText("仅一次")
    // 停止重复后弹窗会缩短，等结束条件消失且时间入口停稳，再打开滚轮。
    gone(By.text("按次数"))
    val time = settledObject(timeRange)
    val before = time.text
    time.click()
    // 滚轮宽度和位置随布局变化，手势只在结束小时列内部移动。
    val wheel = boundsOf("schedule_end_hour")
    check(device.swipe(
      wheel.centerX(), wheel.top + wheel.height() * 70 / 100,
      wheel.centerX(), wheel.top + wheel.height() * 35 / 100, 75,
    ))
    gone(By.text(before))
    settledObject(timeRange)
    tapDesc("返回")
    goneTag("schedule_end_hour")
  }

  /** 关闭只读详情，等待宿主完成动画。 */
  private fun dismiss() = with(phone) {
    device.pressBack()
    gone(edit)
    device.waitForIdle()
  }

  /** 调整已有事务。同步冲突测试不能改备注，否则会覆盖模拟远端写入。 */
  fun edit(old: String, title: String, link: Boolean = false) = with(phone) {
    tap(By.descStartsWith("$old，"))
    tapDesc("编辑")
    fill(title, if (link) "Updated" else null, link)
    dismiss()
    find(By.descStartsWith("$title，"))
    gone(By.descStartsWith("$old，"))
  }

  /** 编辑并关联清单，必须同时保留课表身份和清单可操作性。 */
  fun affair() = with(phone) {
    create("affair", "Meeting")
    awaitServer("Meeting", "Original")
    edit("Meeting", "Linked", link = true)
    awaitServer("Linked", "Updated")
    find(By.desc("Linked，Updated"))
    device.pressBack()
    // openList 等底栏归位后再点击，收起的课表仍可能保留星期文字。
    openList()
    openCard("Linked")
    find(By.textContains("已关联清单"))
    delete()
    closeList()
  }

  /** 标题所在卡片会随临期横幅移动，始终打开标题对应的清单入口。 */
  private fun openList() = with(phone) {
    waitForHomeNav()
    tapTag("schedule_feed_title")
    settledObject(add)
    Unit
  }

  /** 首页摘要也有同名标题，等带备注的清单卡片完成布局后再操作卡片，避开左侧勾选框。 */
  private fun openCard(title: String) = with(phone) {
    tap(By.clickable(true).hasDescendant(By.text(title)).hasDescendant(By.textStartsWith("备注：")))
    find(edit)
    Unit
  }

  /** 点击返回图标返回首页，避免退出应用。 */
  private fun closeList() = with(phone) {
    tapDesc("返回")
    gone(add)
  }

  /** 清单独立创建、重新打开后编辑，完成和恢复后再删除。 */
  fun todo() = with(phone) {
    openList()
    tapDesc("新建事项")
    fill("Task", "Before", newTodo = true)
    awaitServer("Task", "Before")
    openCard("Task")
    tapDesc("编辑")
    fill("Finished", "After")
    awaitServer("Finished", "After")
    dismiss()
    tapDesc("标记完成")
    tapDesc("恢复未完成")
    find(By.desc("标记完成"))
    openCard("Finished")
    delete()
    closeList()
  }

  /** 确认删除后等待服务端和页面共同收敛。 */
  fun delete() = with(phone) {
    tapDesc("删除")
    find(By.text("删除日程"))
    tapText("删除")
    gone(By.text("删除日程"))
    gone(edit)
    awaitServer()
  }
}
