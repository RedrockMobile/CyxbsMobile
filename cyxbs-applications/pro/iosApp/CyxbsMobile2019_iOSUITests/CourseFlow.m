#import "AppFlow.h"

@implementation CyxbsMobile2019_iOSUITests (Courses)

/// 与模拟课表的 16 个教学周对应，数组下标就是课表页码。
- (NSArray<NSString *> *)weekTitles {
    return @[@"整学期", @"第一周", @"第二周", @"第三周", @"第四周", @"第五周", @"第六周",
        @"第七周", @"第八周", @"第九周", @"第十周", @"第十一周", @"第十二周", @"第十三周", @"第十四周", @"第十五周", @"第十六周"];
}

/// 检查整学期和每一周，含单双周、同名异地、完全重叠与部分重叠。
- (void)verifyCourses {
    [self openWeek];
    NSArray *titles = [self weekTitles];
    NSInteger current = [self.plan[@"current"] integerValue];
    NSDictionary *weeks = self.plan[@"weeks"];
    for (NSInteger i = current - 1; i >= 0; i--) [self swipeTo:titles[i] earlier:YES];
    [self button:@"样例课程 05，教学楼 109"];
    [self button:@"样例课程 09，教学楼 108"];
    for (NSInteger i = 1; i <= weeks.count; i++) {
        [self swipeTo:titles[i] earlier:NO];
        [self checkRows:weeks[@(i).stringValue] week:i];
        if (i == current) [self checkOverlap];
        if (i == 7) {
            [self tapWhenReady:[self button:@"样例课程 01，教学楼 101"]];
            [self element:@"教学楼 101" type:XCUIElementTypeAny];
            [self text:@"测试教师 03"];
            [self closeCourse];
        }
    }
    [self tapWhenReady:[self button:@"回到本周"]];
    [self text:titles[current]];
    [self waitForLayout:[self text:@"周三"]];
    [self closeWeek];
}

/// 用一次快照比对整周，避免每张课程卡片都重新请求一次层级。
- (void)checkRows:(NSArray *)rows week:(NSInteger)week {
    NSMutableDictionary *positions = [NSMutableDictionary dictionary];
    NSMutableArray<id<XCUIElementSnapshot>> *cards = [NSMutableArray array];
    id<XCUIElementSnapshot> root = [self.app snapshotWithError:NULL];
    XCTAssertNotNil(root);
    NSMutableArray *nodes = root.children.mutableCopy;
    while (nodes.count) {
        id<XCUIElementSnapshot> node = nodes.lastObject;
        [nodes removeLastObject];
        [nodes addObjectsFromArray:node.children];
        if (node.elementType == XCUIElementTypeStaticText) positions[node.label] = [NSValue valueWithCGRect:node.frame];
        if (node.elementType == XCUIElementTypeButton && [node.label hasPrefix:@"样例课程 "] &&
            [node.label containsString:@"教学楼"]) [cards addObject:node];
    }
    NSMutableDictionary<NSString *, NSMutableArray *> *groups = [NSMutableDictionary dictionary];
    for (NSDictionary *row in rows) {
        NSString *key = [NSString stringWithFormat:@"%@/%@/%@", row[@"day"], row[@"first"], row[@"last"]];
        if (!groups[key]) groups[key] = [NSMutableArray array];
        [groups[key] addObject:row];
    }
    XCTAssertEqual(groups.count, cards.count, @"第 %ld 周的课程卡片数量异常", (long)week);
    CGFloat width = CGRectGetWidth([positions[@"周一"] CGRectValue]);
    for (NSArray *variants in groups.allValues) {
        NSDictionary *row = variants.firstObject;
        CGFloat x = CGRectGetMidX([positions[row[@"day"]] CGRectValue]);
        NSArray *labels = [variants valueForKey:@"label"];
        id<XCUIElementSnapshot> found = nil;
        for (id<XCUIElementSnapshot> card in cards) {
            if ([labels containsObject:card.label] && fabs(CGRectGetMidX(card.frame) - x) < width) found = card;
        }
        XCTAssertNotNil(found, @"第 %ld 周 %@ %@", (long)week, row[@"day"], labels);
        NSInteger visible = 0;
        for (NSInteger n = 1; n <= 12; n++) {
            NSValue *line = positions[@(n).stringValue];
            XCTAssertNotNil(line, @"缺少第 %ld 节", (long)n);
            CGFloat y = CGRectGetMidY(line.CGRectValue);
            BOOL covered = CGRectGetMinY(found.frame) <= y && y <= CGRectGetMaxY(found.frame);
            BOOL expected = [row[@"first"] integerValue] <= n && n <= [row[@"last"] integerValue];
            // 部分遮挡的节次应由同一列另一张卡片覆盖。
            if (covered) {
                visible++;
                XCTAssertTrue(expected, @"%@ 多出了第 %ld 节", labels, (long)n);
            } else if (expected) {
                BOOL shared = NO;
                for (NSDictionary *other in rows) {
                    if (![variants containsObject:other] && [other[@"day"] isEqual:row[@"day"]] &&
                        [other[@"first"] integerValue] <= n && n <= [other[@"last"] integerValue]) shared = YES;
                }
                XCTAssertTrue(shared, @"%@ 缺少第 %ld 节", labels, (long)n);
            }
        }
        XCTAssertGreaterThan(visible, 0);
    }
}

/// 完全重叠卡片只能看到上层，滑动底部详情检查另一堂课。
- (void)checkOverlap {
    XCUIElement *upper = self.app.buttons[@"样例课程 10，教学楼 110"];
    [self tapWhenReady:(upper.exists ? upper : [self button:@"样例课程 11，教学楼 111"])];
    [self text:@"课程类型"];
    NSString *first = self.app.staticTexts[@"测试教师 30"].exists ? @"测试教师 30" : @"测试教师 31";
    [self waitForLayout:[self text:first]];
    // 与 Android 共用的两门重叠样例都是必修课，跨整行拖动切换详情。
    XCUIElement *value = [self text:@"必修"];
    XCUIElement *label = [self text:@"课程类型"];
    [value pressForDuration:0.05 thenDragToElement:label];
    [self waitForLayout:[self text:[first isEqual:@"测试教师 30"] ? @"测试教师 31" : @"测试教师 30"]];
    [self closeCourse];
}

/// 按课程类型所在面板的实际边界关闭详情。
- (void)closeCourse {
    [self dismissSheetContaining:@"课程类型" type:XCUIElementTypeStaticText];
    [self gone:self.app.staticTexts[@"课程类型"]];
}

/// 在课表分页器上逐页滑动，等标题变化后再读取网格。
- (void)swipeTo:(NSString *)title earlier:(BOOL)earlier {
    XCUIElement *pager = [self readyToTap:[self element:@"course_week_pager" type:XCUIElementTypeAny]];
    // 系统短滑依赖松手时的速度。和 Android 一样拖过分页器宽度的六成，慢帧下也能越过半页。
    XCUICoordinate *left = [pager coordinateWithNormalizedOffset:CGVectorMake(0.2, 0.5)];
    XCUICoordinate *right = [pager coordinateWithNormalizedOffset:CGVectorMake(0.8, 0.5)];
    XCUICoordinate *start = earlier ? left : right;
    XCUICoordinate *end = earlier ? right : left;
    [start pressForDuration:0.05 thenDragToCoordinate:end];
    // 翻页动画时相邻两周会同时在无障碍树中，等目标周落位后再取快照。
    XCTAssertTrue([self.app.staticTexts[title] waitForExistenceWithTimeout:AppFlowTimeout], @"未到达 %@", title);
    [self waitForLayout:[self text:@"周三"]];
}
@end
