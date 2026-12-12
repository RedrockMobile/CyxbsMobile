//
//  CyxbsMobile2019_iOSUITests.m
//  CyxbsMobile2019_iOSUITests
//
//  Created by 方昱恒 on 2019/10/22.
//  Copyright © 2019 Redrock. All rights reserved.
//

#import <XCTest/XCTest.h>

@interface CyxbsMobile2019_iOSUITests : XCTestCase

@end

@implementation CyxbsMobile2019_iOSUITests

/// 通过启动环境传入完整的临时后端地址，再操作登录、课表和课程详情。
- (void)testLoginAndBrowseCourses {
    self.continueAfterFailure = NO;
    NSDictionary<NSString *, NSString *> *environment = NSProcessInfo.processInfo.environment;
    // 本地由启动脚本传入随机端口和 fixture 学号，Cloud 默认使用回环服务和固定测试学号。
    NSString *baseURL = environment[@"CYXBS_MOCK_TEST_BASE_URL"] ?: @"http://127.0.0.1:8765";
    NSString *studentNumber = environment[@"CYXBS_MOCK_TEST_STUDENT"] ?: @"2099210001";
    XCTAssertTrue(baseURL.length > 0, @"请通过 ci/mock-test/run.py 启动临时后端");
    XCTAssertTrue(studentNumber.length > 0);

    XCUIApplication *app = [[XCUIApplication alloc] init];
    app.launchEnvironment = @{@"CYXBS_MOCK_TEST_BASE_URL": baseURL};
    [app launch];

    XCUIElement *consent = app.staticTexts[@"同意并继续"];
    if ([consent waitForExistenceWithTimeout:5]) {
        [consent tap];
    } else {
        [[self elementWithLabel:@"同意用户协议和隐私政策" type:XCUIElementTypeButton inApp:app] tap];
    }
    XCUIElement *studentField = [self elementWithLabel:@"请输入学号" type:XCUIElementTypeTextView inApp:app];
    [studentField tap];
    [studentField typeText:studentNumber];
    XCUIElement *passwordField = [self elementWithLabel:@"默认统一认证码后六位" type:XCUIElementTypeTextView inApp:app];
    [passwordField tap];
    [passwordField typeText:@"000000"];
    // 点击页面标题收起软键盘，露出登录按钮。
    [app.staticTexts[@"登录"] tap];
    [[self elementWithLabel:@"登 录" type:XCUIElementTypeButton inApp:app] tap];

    // 摘要只显示课程名，网格里的卡片还会读出教室，避免滑到网格卡片上。
    NSPredicate *summaryLabel = [NSPredicate predicateWithFormat:@"label MATCHES %@ OR label == %@", @"样例课程 [0-9]{2}", @"今天和明天都没课咯～"];
    XCUIElement *summary = [[app descendantsMatchingType:XCUIElementTypeAny] matchingPredicate:summaryLabel].firstMatch;
    XCTAssertTrue([summary waitForExistenceWithTimeout:20]);
    XCUICoordinate *header = [summary coordinateWithNormalizedOffset:CGVectorMake(0.5, 0.5)];
    XCUICoordinate *top = [app coordinateWithNormalizedOffset:CGVectorMake(0.5, 0.3)];
    [header pressForDuration:0.05 thenDragToCoordinate:top];
    // 冷启动可能先显示整学期，直接走界面上的「回到本周」。
    if (![app.staticTexts[@"第六周"] waitForExistenceWithTimeout:2]) {
        [[self elementWithLabel:@"回到本周" type:XCUIElementTypeButton inApp:app] tap];
    }
    [self elementWithLabel:@"第六周" type:XCUIElementTypeStaticText inApp:app];

    // 同名课程的另一堂是周三的常规课，连同教室定位周五的双周课。
    NSPredicate *evenWeekLabel = [NSPredicate predicateWithFormat:@"label CONTAINS %@ AND label CONTAINS %@", @"样例课程 05", @"教学楼 109"];
    XCUIElement *evenWeekCourse = [app.buttons matchingPredicate:evenWeekLabel].firstMatch;
    for (NSString *page in @[@"第五周", @"第四周", @"第三周", @"第二周", @"第一周", @"整学期"]) {
        [self swipeCoursePage:page earlier:YES inApp:app];
        if ([page isEqualToString:@"第二周"]) {
            XCTAssertTrue([evenWeekCourse waitForExistenceWithTimeout:20]);
        } else if ([page isEqualToString:@"第一周"]) {
            [self courseCard:@"样例课程 03" inApp:app];
            NSPredicate *hidden = [NSPredicate predicateWithFormat:@"exists == NO"];
            XCTNSPredicateExpectation *expectation = [[XCTNSPredicateExpectation alloc] initWithPredicate:hidden object:evenWeekCourse];
            XCTAssertEqual([XCTWaiter waitForExpectations:@[expectation] timeout:10], XCTWaiterResultCompleted, @"第一周不应出现双周课程");
        } else if ([page isEqualToString:@"整学期"]) {
            XCTAssertTrue([evenWeekCourse waitForExistenceWithTimeout:20]);
            // 这门课从第九周开始，确认整学期也包含未抽查周的课程。
            [self courseCard:@"样例课程 09" inApp:app];
        }
    }

    [[self elementWithLabel:@"回到本周" type:XCUIElementTypeButton inApp:app] tap];
    [self elementWithLabel:@"第六周" type:XCUIElementTypeStaticText inApp:app];
    [self courseCard:@"样例课程 01" inApp:app];
    [self swipeCoursePage:@"第七周" earlier:NO inApp:app];
    [[self courseCard:@"样例课程 01" inApp:app] tap];
    [self elementWithLabel:@"教学楼 101" type:XCUIElementTypeAny inApp:app];
    // 同名课程分周更换教师，通过教师字段核对详情来自第七周。
    [self elementWithLabel:@"测试教师 03" type:XCUIElementTypeStaticText inApp:app];
}

/// 滑动一页并确认目标周次标题，防止连续手势跳过抽查页。
- (void)swipeCoursePage:(NSString *)expectedTitle earlier:(BOOL)earlier inApp:(XCUIApplication *)app {
    XCUICoordinate *left = [app coordinateWithNormalizedOffset:CGVectorMake(0.2, 0.5)];
    XCUICoordinate *right = [app coordinateWithNormalizedOffset:CGVectorMake(0.8, 0.5)];
    [(earlier ? left : right) pressForDuration:0.05 thenDragToCoordinate:(earlier ? right : left)];
    [self elementWithLabel:expectedTitle type:XCUIElementTypeStaticText inApp:app];
}

/// 课表卡片的无障碍名称可以合并课程名和教室，按课程名匹配可点击的卡片。
- (XCUIElement *)courseCard:(NSString *)name inApp:(XCUIApplication *)app {
    NSPredicate *courseLabel = [NSPredicate predicateWithFormat:@"label CONTAINS %@", name];
    XCUIElement *card = [app.buttons matchingPredicate:courseLabel].firstMatch;
    XCTAssertTrue([card waitForExistenceWithTimeout:20], @"找不到课程卡片：%@", name);
    return card;
}

/// 通过现有界面文字和类型定位控件，超时时在报告中标明相应文字。
- (XCUIElement *)elementWithLabel:(NSString *)label type:(XCUIElementType)type inApp:(XCUIApplication *)app {
    XCUIElement *element = [[app descendantsMatchingType:type] matchingIdentifier:label].firstMatch;
    XCTAssertTrue([element waitForExistenceWithTimeout:20], @"等待控件超时：%@", label);
    return element;
}

@end
