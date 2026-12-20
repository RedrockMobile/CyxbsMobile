#import <XCTest/XCTest.h>

/// 测试入口和共用操作。Runner 接收本次场景计划，日程状态由临时后端维护。
@interface CyxbsMobile2019_iOSUITests : XCTestCase
@property(nonatomic, strong) XCUIApplication *app;
@property(nonatomic, copy) NSDictionary *plan;
- (XCUIElement *)element:(NSString *)name type:(XCUIElementType)type;
- (XCUIElement *)button:(NSString *)name;
- (XCUIElement *)text:(NSString *)name;
- (void)gone:(XCUIElement *)element;
- (void)tapX:(CGFloat)x y:(CGFloat)y;
- (NSDictionary *)request:(NSString *)action;
- (void)expectTitle:(NSString *)title note:(NSString *)note;
- (void)waitForHomeNav;
- (void)openWeek;
- (void)closeWeek;
@end

/// 按下发节次、周次和重叠关系检查网格。
@interface CyxbsMobile2019_iOSUITests (Courses)
- (void)verifyCourses;
@end

/// 事务与清单共用编辑弹层；离线场景会终止并重启 App。
@interface CyxbsMobile2019_iOSUITests (Schedules)
- (void)verifyAffair;
- (void)verifyTodo;
- (void)verifySync;
@end
