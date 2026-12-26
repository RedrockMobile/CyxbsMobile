#import <XCTest/XCTest.h>

/// 页面和同步就绪后立即继续，慢速模拟器共用这段等待上限。
static const NSTimeInterval AppFlowTimeout = 30;

/// 测试入口和共用操作。Runner 接收本次场景计划，日程状态由临时后端维护。
@interface CyxbsMobile2019_iOSUITests : XCTestCase
@property(nonatomic, strong) XCUIApplication *app;
@property(nonatomic, copy) NSDictionary *plan;
- (XCUIElement *)element:(NSString *)name type:(XCUIElementType)type;
- (XCUIElement *)button:(NSString *)name;
- (XCUIElement *)text:(NSString *)name;
/// 在指定时间内等待布局稳定，触摸目标额外检查可用性和命中区域。
- (BOOL)waitForStableElement:(XCUIElement *)element requireHittable:(BOOL)requireHittable timeout:(NSTimeInterval)timeout;
/// 读取位置或取快照前只等待布局稳定，静态文本不必接收触摸。
- (void)waitForLayout:(XCUIElement *)element;
/// 等点击目标停稳，超时直接报告测试失败。
- (XCUIElement *)readyToTap:(XCUIElement *)element;
/// 只在目标停稳后点击一次。
- (void)tapWhenReady:(XCUIElement *)element;
/// 按输入框标识获取键盘焦点，返回后才允许调用 typeText。
- (XCUIElement *)focusField:(NSString *)tag;
/// 从弹窗内的唯一控件定位面板，只在面板上方有可用区域时点击背景。
- (void)dismissSheetContaining:(NSString *)identifier type:(XCUIElementType)type;
- (void)gone:(XCUIElement *)element;
- (NSDictionary *)request:(NSString *)action;
- (void)expectTitle:(NSString *)title note:(NSString *)note;
- (void)waitForHomeNav;
- (void)openWeek;
- (void)closeWeek;
@end

/// 按下发节次、周次和重叠关系检查网格。
@interface CyxbsMobile2019_iOSUITests (Courses)
/// 课表页标题按页码排列，第 0 页是整学期。展开判断与翻页校验共用。
- (NSArray<NSString *> *)weekTitles;
- (void)verifyCourses;
@end

/// 事务与清单共用编辑弹层；离线场景会终止并重启 App。
@interface CyxbsMobile2019_iOSUITests (Schedules)
- (void)verifyAffair;
- (void)verifyTodo;
- (void)verifySync;
@end
