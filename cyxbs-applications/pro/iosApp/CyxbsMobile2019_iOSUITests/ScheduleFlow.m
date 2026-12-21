#import "AppFlow.h"

@implementation CyxbsMobile2019_iOSUITests (Schedules)

/// 从本周的实际星期、节次坐标计算长按和拖动落点，不受屏幕尺寸影响。
- (void)create:(NSString *)title slot:(NSString *)name {
    [self openWeek];
    NSDictionary *slot = self.plan[@"slots"][name];
    XCUIElement *day = [self text:slot[@"day"]];
    XCUIElement *first = [self text:[slot[@"first"] stringValue]];
    XCUIElement *last = [self text:[slot[@"last"] stringValue]];
    // 课表空白格没有独立节点，从星期列平移到实际起止节次的交点。
    XCUICoordinate *column = [day coordinateWithNormalizedOffset:CGVectorMake(0.5, 0.5)];
    CGFloat headerY = CGRectGetMidY(day.frame);
    XCUICoordinate *start = [column coordinateWithOffset:CGVectorMake(0, CGRectGetMidY(first.frame) - headerY)];
    XCUICoordinate *end = [column coordinateWithOffset:CGVectorMake(0, CGRectGetMidY(last.frame) - headerY)];
    [start pressForDuration:0.85 thenDragToCoordinate:end];
    [self tapWhenReady:[self button:@"点击添加事务"]];
    [self fillTitle:title note:@"Original" link:NO];
    [self dismissDetail];
    [self button:[title stringByAppendingString:@"，Original"]];
}

/// 按稳定标识替换标题或备注，不依赖输入框在页面中的顺序。
- (void)replaceField:(NSString *)tag value:(NSString *)value {
    // 键盘挡住备注时，先用标题的“下一项”将备注移入可见范围。
    if ([tag isEqualToString:@"schedule_note"] && self.app.keyboards.firstMatch.exists &&
        ![self waitForStableElement:self.app.textViews[tag] requireHittable:YES timeout:6]) {
        [self.app.textViews[@"schedule_title"] typeText:@"\n"];
    }
    XCUIElement *field = [self focusField:tag];
    // 标题会自动获得焦点，但 showKeyboardOnFocus 为 false。只有光标时还不能输入，
    // 允许在输入前再点一次标题唤起键盘，不能重发按键或重复提交。
    if ([tag isEqualToString:@"schedule_title"]) {
        XCUIElement *keyboard = self.app.keyboards.firstMatch;
        if (!keyboard.exists && ![keyboard waitForExistenceWithTimeout:5]) {
            [self tapWhenReady:field];
            XCTAssertTrue([keyboard waitForExistenceWithTimeout:AppFlowTimeout], @"标题输入键盘未出现");
        }
    }
    NSString *old = field.value;
    NSString *deletes = [@"" stringByPaddingToLength:old.length withString:XCUIKeyboardKeyDelete startingAtIndex:0];
    [field typeText:[deletes stringByAppendingString:value]];
    // 按键发送结束时 Compose 可能还没更新无障碍树，等同一输入框的完整值再继续。
    NSPredicate *updated = [NSPredicate predicateWithFormat:@"identifier == %@ AND value == %@", tag, value];
    XCUIElement *result = [self.app.textViews matchingPredicate:updated].firstMatch;
    XCTAssertTrue(result.exists || [result waitForExistenceWithTimeout:AppFlowTimeout], @"%@未完整替换，预期 %@，实际 %@", tag, value, field.value);
}

/// 保存前核对关联状态；新建清单直接回列表，其余路径保留详情。
- (void)fillTitle:(NSString *)title note:(NSString *)note link:(BOOL)link {
    [self button:@"保存"];
    [self replaceField:@"schedule_title" value:title];
    if (note) [self replaceField:@"schedule_note" value:note];
    if (link) {
        [self tapWhenReady:[self button:@"relation"]];
        XCTAssertTrue([[self button:@"relation"].label containsString:@"已关联清单"]);
        [self editTimeAndRepeat];
    }
    NSLog(@"日程 %@ 时间 %@", title, [self button:@"time"].label);
    [self tapWhenReady:[self button:@"保存"]];
    [self gone:self.app.buttons[@"保存"]];
}

/// 只读详情和编辑页共用输入框。先等弹层入场，再通过保存按钮确认已进入编辑状态。
- (void)beginEditing {
    XCUIElement *edit = self.app.buttons[@"编辑"];
    XCTAssertTrue([edit waitForExistenceWithTimeout:AppFlowTimeout]);
    [self tapWhenReady:edit];
}

/// 切换每周后还原为单次。慢速拖动结束小时，避免惯性滚动跨天。
- (void)editTimeAndRepeat {
    [self tapWhenReady:[self button:@"repeat"]];
    [self tapWhenReady:[self button:@"周"]];
    [self element:@"按次数" type:XCUIElementTypeAny];
    XCTAssertTrue([[self button:@"repeat"].label containsString:@"每周"]);
    // 展开每周规则后整个面板向上移动，等新行出现并完成布局再点击。
    XCUIElement *once = self.app.buttons[@"仅一次"];
    XCTAssertTrue([once waitForExistenceWithTimeout:AppFlowTimeout]);
    [self tapWhenReady:once];
    [self gone:self.app.buttons[@"按次数"]];
    XCTAssertTrue([[self button:@"repeat"].label containsString:@"仅一次"]);
    NSString *before = [self button:@"time"].label;
    [self tapWhenReady:[self button:@"time"]];
    // 只在结束小时列内拖动一格，不借助分隔线或屏幕宽度推算位置。
    XCUIElement *wheel = [self element:@"schedule_end_hour" type:XCUIElementTypeAny];
    [self waitForLayout:wheel];
    XCUICoordinate *start = [wheel coordinateWithNormalizedOffset:CGVectorMake(0.5, 0.7)];
    XCUICoordinate *end = [wheel coordinateWithNormalizedOffset:CGVectorMake(0.5, 0.35)];
    [start pressForDuration:0.15 thenDragToCoordinate:end withVelocity:100 thenHoldForDuration:0.3];
    [self tapWhenReady:[self button:@"返回"]];
    [self gone:wheel];
    XCTAssertNotEqualObjects(before, [self button:@"time"].label);
}

/// 保存后回到只读详情，此时才有编辑按钮。
- (void)dismissDetail {
    [self dismissSheetContaining:@"编辑" type:XCUIElementTypeButton];
    [self gone:self.app.buttons[@"编辑"]];
}

/// 从课表打开已有事务。离线修改标题时刻意保留旧备注，验证合并不会覆盖远端字段。
- (void)edit:(NSString *)title link:(BOOL)link {
    [self tapWhenReady:[self button:[title stringByAppendingString:@"，Original"]]];
    [self beginEditing];
    [self fillTitle:link ? @"Linked" : @"Revised" note:link ? @"Updated" : nil link:link];
    [self dismissDetail];
    [self button:link ? @"Linked，Updated" : @"Revised，Original"];
}

/// 直接点首页清单标题，避免误开卡片里的具体事项。
- (void)openList {
    [self waitForHomeNav];
    [self tapWhenReady:[self element:@"schedule_feed_title" type:XCUIElementTypeAny]];
    // 页面转场时下层课表摘要也可能包含同名按钮。进入列表后只点卡片内的标题文字。
    XCTAssertTrue([self.app.buttons[@"新建事项"] waitForExistenceWithTimeout:AppFlowTimeout]);
}

/// 仅删除当前测试创建的日程，等待后端收到删除请求后再返回首页。
- (void)deleteDetail {
    XCTAssertTrue([self.app.buttons[@"删除"] waitForExistenceWithTimeout:AppFlowTimeout]);
    [self tapWhenReady:self.app.buttons[@"删除"]];
    XCUIElement *dialog = [self element:@"删除日程" type:XCUIElementTypeAny];
    // 确认弹窗的文字按钮和详情页的删除图标同名，只点最上层弹窗的操作。
    [self tapWhenReady:[[[self.app descendantsMatchingType:XCUIElementTypeAny] matchingIdentifier:@"删除"] allElementsBoundByIndex].lastObject];
    [self gone:dialog];
    [self gone:self.app.buttons[@"编辑"]];
    [self expectTitle:nil note:nil];
}

/// 清单退出动画中首页已可见，但上滑会落到清单上。先等旧页面退出再切换场景。
- (void)closeList {
    // 后端已收到删除请求时，详情层可能仍在退出。等清单返回键可点击后只点一次。
    [self tapWhenReady:[self button:@"返回"]];
    [self gone:self.app.buttons[@"新建事项"]];
}

/// 验证关联后同时出现在课表和清单。
- (void)verifyAffair {
    [self create:@"Meeting" slot:@"affair"];
    [self expectTitle:@"Meeting" note:@"Original"];
    [self edit:@"Meeting" link:YES];
    [self expectTitle:@"Linked" note:@"Updated"];
    [self closeWeek];
    [self openList];
    [self tapWhenReady:[self text:@"Linked"]];
    NSPredicate *linked = [NSPredicate predicateWithFormat:@"label CONTAINS %@", @"已关联清单"];
    XCTAssertTrue([[[self.app descendantsMatchingType:XCUIElementTypeAny] matchingPredicate:linked].firstMatch waitForExistenceWithTimeout:AppFlowTimeout]);
    [self deleteDetail];
    [self closeList];
}

/// 清单创建、改名、改备注、完成、恢复、删除必须连贯执行。
- (void)verifyTodo {
    [self openList];
    [self tapWhenReady:[self button:@"新建事项"]];
    [self fillTitle:@"Task" note:@"Before" link:NO];
    [self expectTitle:@"Task" note:@"Before"];
    [self tapWhenReady:[self text:@"Task"]];
    [self beginEditing];
    [self fillTitle:@"Finished" note:@"After" link:NO];
    [self expectTitle:@"Finished" note:@"After"];
    [self dismissDetail];
    [self tapWhenReady:[self button:@"标记完成"]];
    // 勾选时卡片会在未完成和已完成之间移动，过早点击会落在移动中的正文上。
    XCUIElement *restore = self.app.buttons[@"恢复未完成"];
    XCTAssertTrue([restore waitForExistenceWithTimeout:AppFlowTimeout]);
    [self tapWhenReady:restore];
    XCTAssertTrue([self.app.buttons[@"标记完成"] waitForExistenceWithTimeout:AppFlowTimeout]);
    [self tapWhenReady:[self text:@"Finished"]];
    [self deleteDetail];
    [self closeList];
}

/// 确认离线写入失败后重启应用。调用方应先确认恢复同步，再展开课表。
- (void)restoreService {
    NSDate *deadline = [NSDate dateWithTimeIntervalSinceNow:AppFlowTimeout];
    while ([[self request:@"state"][@"failed"] integerValue] == 0) {
        XCTAssertGreaterThan(deadline.timeIntervalSinceNow, 0, @"未观察到离线写入");
        [NSThread sleepForTimeInterval:0.3];
    }
    [self.app terminate];
    [self request:@"online"];
    [self.app launch];
}

/// 保持同一份本地数据库和服务端数据，验证离线新增及不同字段冲突的整合。
- (void)verifySync {
    [self request:@"offline"];
    [self create:@"Local" slot:@"offline"];
    [self restoreService];
    // 冷启动时同步和首页加载同时进行，等服务端收到补传后再操作课表。
    [self expectTitle:@"Local" note:@"Original"];
    [self openWeek];
    [self request:@"offline"];
    [self request:@"remote"];
    [self edit:@"Local" link:NO];
    [self restoreService];
    [self expectTitle:@"Revised" note:@"RemoteNote"];
    [self openWeek];
    [self tapWhenReady:[self button:@"Revised，RemoteNote"]];
    [self button:@"编辑"];
    XCTAssertEqualObjects(self.app.textViews[@"schedule_note"].value, @"RemoteNote");
    [self deleteDetail];
}
@end
