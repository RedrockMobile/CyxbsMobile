#import "AppFlow.h"

static NSString *const LoginAgreementTimeout = @"等待隐私确认按钮超时";

@interface CyxbsMobile2019_iOSUITests ()
/// 仅覆盖冷启动到首次看到隐私确认按钮，退出重登不会重新开启。
@property(nonatomic) BOOL waitingForFirstLaunch;
/// 截图和查询层级也可能触发 XCTest 错误，采集期间不再递归采集。
@property(nonatomic) BOOL collectingFailure;
@end

@implementation CyxbsMobile2019_iOSUITests

/// 在 XCTest 结束测试并关闭应用前，把失败时的屏幕和应用无障碍树附到原始错误上。
- (void)recordIssue:(XCTIssue *)issue {
#if TARGET_OS_SIMULATOR
    if (issue.isFailure && self.app) {
        if (self.collectingFailure) {
            // 只记录采集自身的故障。向 XCTest 再提交一次失败会提前结束用例，丢掉首个错误。
            NSLog(@"采集 iOS 失败现场时发生错误：%@", issue.compactDescription);
            return;
        }
        self.collectingFailure = YES;
        XCTMutableIssue *failure = [issue mutableCopy];
        NSString *description = issue.compactDescription;
        NSLog(@"iOS UI 测试原始失败：%@", description);
        if (self.waitingForFirstLaunch && ([description containsString:LoginAgreementTimeout] ||
            [description localizedCaseInsensitiveContainsString:@"timed out"])) {
            // 通过失败附件标记可恢复的超时，让 CI 无需根据日志猜测用例执行到了哪里。
            XCTAttachment *timeout = [XCTAttachment attachmentWithString:description];
            timeout.name = @"first-launch-timeout";
            [failure addAttachment:timeout];
        }
        XCUIScreenshot *screenshot = XCUIScreen.mainScreen.screenshot;
        if (screenshot) {
            XCTAttachment *screen = [XCTAttachment attachmentWithScreenshot:screenshot];
            screen.name = @"failure-screen";
            [failure addAttachment:screen];
        }
        // 应用崩溃后无法查询控件，仍然保留系统截图和原始错误。
        if (self.app.state == XCUIApplicationStateRunningForeground) {
            XCTAttachment *tree = [XCTAttachment attachmentWithString:self.app.debugDescription];
            tree.name = @"failure-hierarchy";
            [failure addAttachment:tree];
        }
        issue = failure;
        self.collectingFailure = NO;
    }
#endif
    [super recordIssue:issue];
}

/// 只允许模拟器使用此入口，真机 Release 没有 Mock 地址注入能力。
- (void)testAppFlows {
#if TARGET_OS_SIMULATOR
    self.continueAfterFailure = NO;
    NSDictionary *environment = NSProcessInfo.processInfo.environment;
    NSString *url = environment[@"CYXBS_MOCK_TEST_BASE_URL"];
    XCTAssertTrue([url hasPrefix:@"http://127.0.0.1:"], @"需要本地测试服务");
    // 计划只供测试进程断言课表和选区，应用内的数据仍由临时服务返回。
    NSData *planData = [environment[@"CYXBS_MOCK_TEST_PLAN"] dataUsingEncoding:NSUTF8StringEncoding];
    XCTAssertNotNil(planData, @"缺少本次 UI 测试计划");
    self.plan = [NSJSONSerialization JSONObjectWithData:planData options:0 error:NULL];
    XCTAssertTrue([self.plan isKindOfClass:NSDictionary.class] && [self.plan[@"cases"] count] > 0,
                  @"无有效 UI 测试场景");
    self.app = [[XCUIApplication alloc] init];
    self.app.launchEnvironment = @{@"CYXBS_MOCK_TEST_BASE_URL": url};
    self.waitingForFirstLaunch = YES;
    [self.app launch];
    [self login];
    for (NSString *name in self.plan[@"cases"]) {
        [XCTContext runActivityNamed:name block:^(id<XCTActivity> activity) {
            if ([name isEqualToString:@"relogin"]) [self relogin];
            else if ([name isEqualToString:@"courses"]) [self verifyCourses];
            else if ([name isEqualToString:@"affair"]) [self verifyAffair];
            else if ([name isEqualToString:@"todo"]) [self verifyTodo];
            else if ([name isEqualToString:@"sync"]) [self verifySync];
            else XCTFail(@"未知场景 %@", name);
        }];
    }
#else
    XCTSkip(@"真机不允许使用模拟账号");
#endif
}

/// 完整测试从这里退出并重新登录，后续课表和日程场景共用重登后的会话。
- (void)relogin {
    [self tapWhenReady:[self element:@"home_nav_mine" type:XCUIElementTypeAny]];
    // 共用「我的」页标识，避免用固定坐标点到转场前的页面。
    [self tapWhenReady:[self element:@"mine_settings" type:XCUIElementTypeAny]];
    [self tapWhenReady:[self element:@"退出登录" type:XCUIElementTypeAny]];
    XCUIElement *dialog = [self element:@"是否退出登录？" type:XCUIElementTypeAny];
    [self tapWhenReady:[self element:@"确定" type:XCUIElementTypeAny]];
    [self gone:dialog];
    [self login];
}

/// 首次安装和退出后均从登录页操作，通过同一份 fixture 校验账号是否正确。
- (void)login {
    NSString *student = NSProcessInfo.processInfo.environment[@"CYXBS_MOCK_TEST_STUDENT"];
    XCTAssertTrue(student.length > 0);
    // 冷启动首次取控件树可能耗时一整轮查询，用一个原生等待覆盖弹窗和登录页两种入口。
    NSString *consentTitle = @"同意并继续";
    NSArray *agreementNames = @[consentTitle, @"同意用户协议和隐私政策"];
    NSPredicate *agreementQuery = [NSPredicate predicateWithFormat:@"label IN %@ OR identifier IN %@",
                                    agreementNames, agreementNames];
    XCUIElement *agreement = [self.app.buttons matchingPredicate:agreementQuery].firstMatch;
    XCTAssertTrue([agreement waitForExistenceWithTimeout:self.waitingForFirstLaunch ? 60 : AppFlowTimeout], @"%@", LoginAgreementTimeout);
    self.waitingForFirstLaunch = NO;
    BOOL showsDialog = [agreement.label isEqualToString:consentTitle];
    [self tapWhenReady:agreement];
    if (showsDialog) [self gone:self.app.buttons[consentTitle]];
    XCUIElement *number = [self focusField:@"login_student"];
    [number typeText:student];
    XCUIElement *password = [self focusField:@"login_password"];
    [password typeText:@"000000"];
    [self tapWhenReady:[self text:@"登录"]];
    [self tapWhenReady:[self button:@"登 录"]];
    [self gone:self.app.buttons[@"登 录"]];
    NSPredicate *loaded = [NSPredicate predicateWithFormat:@"label MATCHES %@ OR label == %@", @"样例课程 [0-9]{2}", @"今天和明天都没课咯～"];
    // 模拟器首次加载首页时，单次无障碍查询就可能耗尽 30 秒。只延长数据等待，不重复提交登录。
    XCUIElement *summary = [[self.app descendantsMatchingType:XCUIElementTypeAny] matchingPredicate:loaded].firstMatch;
    XCTAssertTrue([summary waitForExistenceWithTimeout:120], @"登录后未出现样例课程或无课提示");
}

/// Runner 从临时后端查询或改变服务端状态，不通过应用内部接口更改测试数据。
- (NSDictionary *)request:(NSString *)action {
    NSString *base = self.app.launchEnvironment[@"CYXBS_MOCK_TEST_BASE_URL"];
    NSURL *url = [NSURL URLWithString:[base stringByAppendingFormat:@"/__test/%@", action]];
    NSMutableURLRequest *request = [NSMutableURLRequest requestWithURL:url];
    request.HTTPMethod = @"POST";
    request.timeoutInterval = 10;
    XCTestExpectation *done = [[XCTestExpectation alloc] initWithDescription:action];
    __block NSDictionary *result;
    [[[NSURLSession sharedSession] dataTaskWithRequest:request completionHandler:^(NSData *data, NSURLResponse *response, NSError *error) {
        if (data && [(NSHTTPURLResponse *)response statusCode] == 200) {
            result = [NSJSONSerialization JSONObjectWithData:data options:0 error:NULL];
        }
        [done fulfill];
    }] resume];
    XCTAssertEqual([XCTWaiter waitForExpectations:@[done] timeout:request.timeoutInterval], XCTWaiterResultCompleted,
                   @"等待后端请求 %@ 超时", action);
    XCTAssertNotNil(result, @"后端请求失败 %@", action);
    return result;
}

/// 轮询实际服务端快照。传入空标题表示必须没有遗留记录。
- (void)expectTitle:(NSString *)title note:(NSString *)note {
    NSDate *deadline = [NSDate dateWithTimeIntervalSinceNow:AppFlowTimeout];
    NSArray *records;
    do {
        records = [self request:@"state"][@"records"];
        if (!title && records.count == 0) return;
        NSDictionary *row = records.firstObject;
        if (records.count == 1 && [row[@"title"][@"data"] isEqual:title] &&
            (!note || [row[@"description"][@"data"] isEqual:note])) return;
        [NSThread sleepForTimeInterval:0.3];
    } while (deadline.timeIntervalSinceNow > 0);
    XCTFail(@"服务端预期 %@ / %@ 实际 %@", title, note, records);
}

/// 按无障碍名称等待控件，超时时报告目标名称。
- (XCUIElement *)element:(NSString *)name type:(XCUIElementType)type {
    XCUIElement *element = [[self.app descendantsMatchingType:type] matchingIdentifier:name].firstMatch;
    // 已经呈现的网格、编辑页元素无需每次都等待一轮 XCTest 轮询。
    XCTAssertTrue(element.exists || [element waitForExistenceWithTimeout:AppFlowTimeout], @"找不到 %@", name);
    return element;
}

/// 定位可点击控件，避免误点同名的下层文字。
- (XCUIElement *)button:(NSString *)name { return [self element:name type:XCUIElementTypeButton]; }

/// 定位 Compose 静态文字节点。
- (XCUIElement *)text:(NSString *)name { return [self element:name type:XCUIElementTypeStaticText]; }

/// 连续两次采样允许边缘有 1 pt 的布局偏差。点击前才检查目标是否能接收触摸。
- (BOOL)waitForStableElement:(XCUIElement *)element requireHittable:(BOOL)requireHittable timeout:(NSTimeInterval)timeout {
    NSDate *deadline = [NSDate dateWithTimeIntervalSinceNow:timeout];
    CGRect previous = CGRectNull;
    // 繁忙的模拟器一次查询可能超过整个等待窗口，至少给出两次采样的机会。
    for (NSUInteger sample = 0; sample < 2 || deadline.timeIntervalSinceNow > 0; sample++) {
        if (sample > 0) [NSThread sleepForTimeInterval:0.2];
        // 逐个访问 exists、enabled 和 frame 会反复跨进程查询，改为从同一份快照读取。
        id<XCUIElementSnapshot> snapshot = [element snapshotWithError:NULL];
        CGRect frame = snapshot ? snapshot.frame : CGRectNull;
        if (!CGRectIsEmpty(previous) && !CGRectIsEmpty(frame) &&
            CGRectContainsRect(CGRectInset(previous, -1, -1), frame) &&
            CGRectContainsRect(CGRectInset(frame, -1, -1), previous) &&
            (!requireHittable || (snapshot.enabled && element.hittable))) return YES;
        previous = frame;
    }
    return NO;
}

/// 位置参照只需要可见且稳定，不能用其他按钮的点击状态推断它的位置。
- (void)waitForLayout:(XCUIElement *)element {
    XCTAssertTrue([self waitForStableElement:element requireHittable:NO timeout:AppFlowTimeout], @"布局未停稳：%@", element);
}

/// 对将要接收手势的控件等待布局稳定，保留原来的点击区域和手势类型。
- (XCUIElement *)readyToTap:(XCUIElement *)element {
    XCTAssertTrue([self waitForStableElement:element requireHittable:YES timeout:AppFlowTimeout], @"控件未停稳或不可点击：%@", element);
    return element;
}

/// 等触摸目标就绪后只点击一次，业务结果由调用方检查。
- (void)tapWhenReady:(XCUIElement *)element {
    [[self readyToTap:element] tap];
}

/// 转场可能吞掉首次聚焦，只在输入前允许重新点同一输入框，不重复输入或提交。
- (XCUIElement *)focusField:(NSString *)tag {
    XCUIElement *field = self.app.textViews[tag];
    NSPredicate *focused = [NSPredicate predicateWithFormat:@"identifier == %@ AND hasKeyboardFocus == YES", tag];
    XCUIElement *target = [self.app.textViews matchingPredicate:focused].firstMatch;
    [self tapWhenReady:field];
    if (![target waitForExistenceWithTimeout:5]) {
        [self tapWhenReady:field];
        XCTAssertTrue([target waitForExistenceWithTimeout:AppFlowTimeout], @"输入框未获得键盘焦点：%@", tag);
    }
    return field;
}

/// Compose 将拦截穿透的底部面板暴露为按钮。按内部控件找面板，不能把内部控件自身当作弹窗边界。
- (void)dismissSheetContaining:(NSString *)identifier type:(XCUIElementType)type {
    XCUIElement *sheet = [self.app.buttons containingType:type identifier:identifier].firstMatch;
    [self waitForLayout:sheet];
    CGRect screen = self.app.frame;
    CGRect panel = CGRectIntersection(screen, sheet.frame);
    XCTAssertFalse(CGRectIsEmpty(panel), @"未找到弹窗可见区域：%@", identifier);
    CGPoint point = CGPointMake(CGRectGetMidX(screen), (CGRectGetMinY(screen) + CGRectGetMinY(panel)) / 2);
    XCTAssertTrue(CGRectContainsPoint(screen, point) && !CGRectContainsPoint(panel, point),
                  @"弹窗外没有可点击区域：%@", identifier);
    XCUICoordinate *origin = [self.app coordinateWithNormalizedOffset:CGVectorMake(0, 0)];
    [[origin coordinateWithOffset:CGVectorMake(point.x - screen.origin.x, point.y - screen.origin.y)] tap];
    [self gone:sheet];
}

/// 等待旧弹层退出，避免事件落在动画中的控件上。
- (void)gone:(XCUIElement *)element {
    XCTAssertTrue([element waitForNonExistenceWithTimeout:AppFlowTimeout], @"控件未消失 %@", element);
}

/// 转场时首页可能已出现在无障碍树里，等到底栏可以响应触摸再继续。
- (void)waitForHomeNav {
    XCUIElement *bar = [self.app descendantsMatchingType:XCUIElementTypeAny][@"home_bottom_nav"];
    NSPredicate *ready = [NSPredicate predicateWithFormat:@"exists == YES AND hittable == YES"];
    XCTestExpectation *visible = [self expectationForPredicate:ready evaluatedWithObject:bar handler:nil];
    [self waitForExpectations:@[visible] timeout:AppFlowTimeout];
}

/// 先确认课表已展开，再按实际标题决定是否回到测试计划的本周。
- (void)openWeek {
    [self waitForHomeNav];
    XCUIElement *header = [self readyToTap:[self element:@"home_course_header" type:XCUIElementTypeAny]];
    // 折叠时网格仍在无障碍树中。完整匹配内层标题，排除首页的「第六周 周六」等日期。
    NSArray<NSString *> *titles = [self weekTitles];
    NSString *current = titles[[self.plan[@"current"] unsignedIntegerValue]];
    NSPredicate *week = [NSPredicate predicateWithFormat:@"label IN %@", titles];
    XCUIElement *title = [self.app.staticTexts matchingPredicate:week].firstMatch;
    CGFloat collapsedY = CGRectGetMinY(header.frame);
    [header tap];
    if (![title waitForExistenceWithTimeout:8]) {
        // 只有标题栏仍停在收起位置时才补点一次，避免在展开动画中误触其他控件。
        [self readyToTap:header];
        if (fabs(CGRectGetMinY(header.frame) - collapsedY) <= 1 && !title.exists) {
            NSLog(@"课表仍收起，重新点击标题栏");
            [header tap];
        }
    }
    XCTAssertTrue([self waitForStableElement:title requireHittable:NO timeout:AppFlowTimeout],
                  @"课表未展开或周次标题未停稳");
    if (![title.label isEqualToString:current]) [self tapWhenReady:[self button:@"回到本周"]];
    [self text:current];
    [self waitForLayout:[self text:@"周三"]];
}

/// 从标题栏拖到课表下半部，使拖动距离跟随实际课表高度，避免短滑动后抽屉回弹。
- (void)closeWeek {
    XCUIElement *header = [self readyToTap:[self element:@"home_course_header" type:XCUIElementTypeAny]];
    XCUIElement *pager = [self element:@"course_week_pager" type:XCUIElementTypeAny];
    XCUICoordinate *start = [header coordinateWithNormalizedOffset:CGVectorMake(0.5, 0.5)];
    XCUICoordinate *end = [pager coordinateWithNormalizedOffset:CGVectorMake(0.5, 0.8)];
    [start pressForDuration:0.05 thenDragToCoordinate:end];
    // 抽屉展开时底栏仍有一小部分可触摸，要确认被遮挡的首页内容已经恢复。
    [self waitForLayout:[self element:@"schedule_feed_title" type:XCUIElementTypeAny]];
    [self waitForHomeNav];
}
@end
