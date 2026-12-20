//
//  XBSBugly.m
//  XBSBugly
//
//  Created by SSR on 2024/9/11.
//

#import "XBSBugly.h"
#import <Bugly/Bugly.h>
#import <Bugly/BuglyLog.h>
#import <Bugly/BuglyConfig.h>

NSString * const XBSBuglyAppID = @"41e7a3c1b3";

@interface XBSBugly () <BuglyDelegate>

@property (nonatomic, class, readonly) XBSBugly *shared;

@property (nonatomic, strong) BuglyConfig *config;

@end

@implementation XBSBugly

+(instancetype)shared {
    static XBSBugly *instance = nil;
    static dispatch_once_t onceToken;
    dispatch_once(&onceToken, ^{
        // 不能再使用 alloc 方法
        // 因为已经重写了 allocWithZone 方法，所以这里要调用父类的分配空间的方法
        instance = [[super allocWithZone:NULL] init];
    });
    return instance;
}

/// 初始化崩溃与卡顿上报。只有使用临时后端的模拟器由 CI 负责卡顿采样。
+ (void)buglyInit {
    
    BuglyConfig *config = [[BuglyConfig alloc] init];
    
#if DEBUG
    config.debugMode = YES;
    config.channel = @"Cyxbs Debug";
#else
    config.debugMode = NO;
    config.channel = @"Cyxbs";
#endif
    
#if TARGET_OS_SIMULATOR
    // 模拟器卡顿时，Bugly 解析线程堆栈会与主线程加载字体争用 dyld 锁。
    // Mock 测试已由宿主机独立采样，仍保留崩溃和 Kotlin 异常上报。
    config.blockMonitorEnable = NSProcessInfo.processInfo.environment[@"CYXBS_MOCK_TEST_BASE_URL"].length == 0;
#else
    config.blockMonitorEnable = YES;
#endif
    config.blockMonitorTimeout = 5;
    config.symbolicateInProcessEnable = YES;
    config.unexpectedTerminatingDetectionEnable = YES;
    config.viewControllerTrackingEnable = YES;
    config.delegate = XBSBugly.shared;
    config.reportLogLevel = BuglyLogLevelVerbose;
    config.consolelogEnable = YES;
    
    [Bugly startWithAppId:XBSBuglyAppID config:config];
    
}

/// 使用 Bugly 的 Cocoa 自定义异常入口，保留 Kotlin 栈帧、源码位置与异常来源。
+ (void)reportKotlinExceptionFrom:(NSString *)source
                            name:(NSString *)name
                          reason:(NSString *)reason
                           stack:(NSString *)stack {
    @try {
        // Bugly 的类别 3 对应 Cocoa。Compose 和应用协程只结束当前任务，不能由 SDK 退出应用。
        [Bugly reportExceptionWithCategory:3
                                      name:name
                                    reason:reason
                                 callStack:[stack componentsSeparatedByString:@"\n"]
                                 extraInfo:@{@"source": source}
                              terminateApp:NO];
    } @catch (NSException *exception) {
        // Kotlin 的 runCatching 无法处理 Objective-C 异常，避免 SDK 故障覆盖原始错误。
        NSLog(@"Bugly 上报 Kotlin 异常失败：%@", exception.name);
    }
}

// MARK: <BuglyDelegate>

- (NSString * BLY_NULLABLE)attachmentForException:(NSException * BLY_NULLABLE)exception {
    NSString *str = [NSString stringWithFormat:@"[Bugly] attachmentForException name:%@ reason:%@ info:%@", exception.name, exception.reason, exception.userInfo.debugDescription];
    
    // 异常描述可能包含百分号，只作为日志内容传递，避免处理崩溃时再次解析格式串。
    NSLog(@"%@", str);
    
    return str;
}

- (NSString * BLY_NULLABLE)attachmentForSigkill {
    NSString *str = [NSString stringWithFormat:@"[Bugly] attachmentForSigkill"];
    
    NSLog(@"%@", str);
    
    return str;
}

- (BOOL) h5AlertForTactic:(NSDictionary *)tacticInfo {
    
    NSString *str = [NSString stringWithFormat:@"[Bugly] h5AlertForTactic: %@", tacticInfo.debugDescription];
    
    NSLog(@"%@", str);
    
    return NO;
}

@end
