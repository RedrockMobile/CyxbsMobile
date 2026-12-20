#import "AppFlow.h"

@implementation CyxbsMobile2019_iOSUITests (Schedules)

/// 从本周的实际星期、节次坐标计算长按和拖动落点，不受屏幕尺寸影响。
- (void)create:(NSString *)title slot:(NSString *)name {
    [self openWeek];
    NSDictionary *slot = self.plan[@"slots"][name];
    CGFloat x = CGRectGetMidX([self text:slot[@"day"]].frame) / self.app.frame.size.width;
    CGFloat y = CGRectGetMidY([self text:[slot[@"first"] stringValue]].frame) / self.app.frame.size.height;
    CGFloat end = CGRectGetMidY([self text:[slot[@"last"] stringValue]].frame) / self.app.frame.size.height;
    [[self.app coordinateWithNormalizedOffset:CGVectorMake(x, y)] pressForDuration:0.85
        thenDragToCoordinate:[self.app coordinateWithNormalizedOffset:CGVectorMake(x, end)]];
    [[self button:@"点击添加事务"] tap];
    [self fillTitle:title note:@"Original" link:NO];
    [self dismissDetail];
    [self button:[title stringByAppendingString:@"，Original"]];
}

/// 在指定秒数内连续两次读到相同位置且可点击，才允许操作转场中的控件。
- (BOOL)waitForStableElement:(XCUIElement *)element timeout:(NSTimeInterval)timeout {
    NSDate *deadline = [NSDate dateWithTimeIntervalSinceNow:timeout];
    CGRect previous = CGRectNull;
    do {
        CGRect frame = element.exists && element.hittable ? element.frame : CGRectNull;
        if (!CGRectIsEmpty(frame) && CGRectEqualToRect(frame, previous)) return YES;
        previous = frame;
        [NSThread sleepForTimeInterval:0.2];
    } while (deadline.timeIntervalSinceNow > 0);
    return NO;
}

/// 点击标题或备注输入框，替换整段内容，并在保存前确认界面接收了输入。
- (void)replaceField:(NSUInteger)index value:(NSString *)value {
    XCUIElement *field = [self.app.textViews elementBoundByIndex:index];
    if (![self waitForStableElement:field timeout:3]) {
        // 标题的输入法动作是“下一项”。让面板先把备注移到键盘上方，避免误滑下层课表。
        if (index == 1 && self.app.keyboards.firstMatch.exists) {
            [[self.app.textViews elementBoundByIndex:0] typeText:@"\n"];
        }
        XCTAssertTrue([self waitForStableElement:field timeout:7], @"%@输入框未停稳或不可点击：%@",
                      index == 0 ? @"标题" : @"备注", field);
    }
    NSString *old = field.value;
    // 测试文本都在一行内，点输入框右侧把光标放到末尾，再逐字删除，避免依赖选词手势。
    [[field coordinateWithNormalizedOffset:CGVectorMake(0.95, 0.5)] tap];
    NSString *deletes = [@"" stringByPaddingToLength:old.length withString:XCUIKeyboardKeyDelete startingAtIndex:0];
    [field typeText:[deletes stringByAppendingString:value]];
    XCTAssertEqualObjects(field.value, value, @"%@未完整替换", index == 0 ? @"标题" : @"备注");
}

/// 保存前核对关联状态；新建清单直接回列表，其余路径保留详情。
- (void)fillTitle:(NSString *)title note:(NSString *)note link:(BOOL)link {
    [self button:@"保存"];
    [self replaceField:0 value:title];
    if (note) [self replaceField:1 value:note];
    if (link) {
        // 信息栏两行的辅助触摸区域会相交，点下沿，避免系统将点击交给上一行的日期。
        [[[self button:@"relation"] coordinateWithNormalizedOffset:CGVectorMake(0.5, 0.87)] tap];
        XCTAssertTrue([[self button:@"relation"].label containsString:@"已关联清单"]);
        [self editTimeAndRepeat];
    }
    NSLog(@"日程 %@ 时间 %@", title, [self button:@"time"].label);
    [[self button:@"保存"] tap];
    [self gone:self.app.buttons[@"保存"]];
}

/// 只读详情和编辑页共用输入框。先等弹层入场，再通过保存按钮确认已进入编辑状态。
- (void)beginEditing {
    XCUIElement *edit = self.app.buttons[@"编辑"];
    XCTAssertTrue([edit waitForExistenceWithTimeout:10]);
    [edit tap];
}

/// 切换每周后还原为单次。慢速拖动结束小时，避免惯性滚动跨天。
- (void)editTimeAndRepeat {
    [[[self button:@"repeat"] coordinateWithNormalizedOffset:CGVectorMake(0.5, 0.87)] tap];
    [[self button:@"周"] tap];
    [self element:@"按次数" type:XCUIElementTypeAny];
    XCTAssertTrue([[self button:@"repeat"].label containsString:@"每周"]);
    // 展开每周规则后整个面板向上移动，等新行出现并完成布局再点击。
    XCUIElement *once = self.app.buttons[@"仅一次"];
    XCTAssertTrue([once waitForExistenceWithTimeout:5]);
    [once tap];
    [self gone:self.app.buttons[@"按次数"]];
    XCTAssertTrue([[self button:@"repeat"].label containsString:@"仅一次"]);
    NSString *before = [self button:@"time"].label;
    [[self button:@"time"] tap];
    XCUIElement *separator = self.app.staticTexts[@"—"];
    XCTAssertTrue([separator waitForExistenceWithTimeout:5]);
    XCUICoordinate *center = [separator coordinateWithNormalizedOffset:CGVectorMake(0.5, 0.5)];
    XCUICoordinate *hour = [center coordinateWithOffset:CGVectorMake(self.app.frame.size.width * 0.14, 0)];
    [hour pressForDuration:0.15 thenDragToCoordinate:[hour coordinateWithOffset:CGVectorMake(0, -36)]
              withVelocity:100 thenHoldForDuration:0.3];
    [[self button:@"返回"] tap];
    [self gone:self.app.staticTexts[@"—"]];
    XCTAssertNotEqualObjects(before, [self button:@"time"].label);
}

/// 点击弹层以外收起，避免将触摸交给尚未退出的键盘。
- (void)dismissDetail {
    [self button:@"编辑"];
    [self tapX:0.5 y:0.28];
    [self gone:self.app.buttons[@"编辑"]];
}

/// 从课表打开已有事务。离线修改标题时刻意保留旧备注，验证合并不会覆盖远端字段。
- (void)edit:(NSString *)title link:(BOOL)link {
    [[self button:[title stringByAppendingString:@"，Original"]] tap];
    [self beginEditing];
    [self fillTitle:link ? @"Linked" : @"Revised" note:link ? @"Updated" : nil link:link];
    [self dismissDetail];
    [self button:link ? @"Linked，Updated" : @"Revised，Original"];
}

/// 首页下层入口会被课表抽屉遮住无障碍节点，取有无临期条均落在清单卡片内的位置。
- (void)openList {
    // 上一个场景可能刚刚从清单返回。等首页恢复后再发送坐标点击。
    [self waitForHomeNav];
    [self tapX:0.2 y:self.app.frame.size.width * 1.35 / self.app.frame.size.height];
    // 页面转场时下层课表摘要也可能包含同名按钮。进入列表后只点卡片内的标题文字。
    XCTAssertTrue([self.app.buttons[@"新建事项"] waitForExistenceWithTimeout:10]);
}

/// 仅删除当前测试创建的日程，等待后端收到删除请求后再返回首页。
- (void)deleteDetail {
    XCTAssertTrue([self.app.buttons[@"删除"] waitForExistenceWithTimeout:8]);
    [self.app.buttons[@"删除"] tap];
    [self element:@"删除日程" type:XCUIElementTypeAny];
    // 确认弹窗的文字按钮和详情页的删除图标同名，只点最上层弹窗的操作。
    [[[[self.app descendantsMatchingType:XCUIElementTypeAny] matchingIdentifier:@"删除"] allElementsBoundByIndex].lastObject tap];
    [self gone:self.app.buttons[@"编辑"]];
    [self expectTitle:nil note:nil];
}

/// 清单退出动画中首页已可见，但上滑会落到清单上。先等旧页面退出再切换场景。
- (void)closeList {
    // 后端已收到删除请求时，详情层可能仍在退出。等清单返回键可点击后只点一次。
    XCUIElement *back = [self button:@"返回"];
    XCTAssertTrue([self waitForStableElement:back timeout:10], @"清单返回按钮未停稳或不可点击");
    [[back coordinateWithNormalizedOffset:CGVectorMake(0.5, 0.5)] tap];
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
    [[self text:@"Linked"] tap];
    NSPredicate *linked = [NSPredicate predicateWithFormat:@"label CONTAINS %@", @"已关联清单"];
    XCTAssertTrue([[[self.app descendantsMatchingType:XCUIElementTypeAny] matchingPredicate:linked].firstMatch waitForExistenceWithTimeout:8]);
    [self deleteDetail];
    [self closeList];
}

/// 清单创建、改名、改备注、完成、恢复、删除必须连贯执行。
- (void)verifyTodo {
    [self openList];
    [[self button:@"新建事项"] tap];
    [self fillTitle:@"Task" note:@"Before" link:NO];
    [self expectTitle:@"Task" note:@"Before"];
    [[self text:@"Task"] tap];
    [self beginEditing];
    [self fillTitle:@"Finished" note:@"After" link:NO];
    [self expectTitle:@"Finished" note:@"After"];
    [self dismissDetail];
    [[self button:@"标记完成"] tap];
    // 勾选时卡片会在未完成和已完成之间移动，过早点击会落在移动中的正文上。
    XCUIElement *restore = self.app.buttons[@"恢复未完成"];
    XCTAssertTrue([restore waitForExistenceWithTimeout:8]);
    [restore tap];
    XCTAssertTrue([self.app.buttons[@"标记完成"] waitForExistenceWithTimeout:8]);
    [[self text:@"Finished"] tap];
    [self deleteDetail];
    [self closeList];
}

/// 确认离线写入失败后重启应用。调用方应先确认恢复同步，再展开课表。
- (void)restoreService {
    NSDate *deadline = [NSDate dateWithTimeIntervalSinceNow:12];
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
    [[self button:@"Revised，RemoteNote"] tap];
    [self button:@"编辑"];
    XCTAssertEqualObjects([self.app.textViews elementBoundByIndex:1].value, @"RemoteNote");
    [self deleteDetail];
}
@end
