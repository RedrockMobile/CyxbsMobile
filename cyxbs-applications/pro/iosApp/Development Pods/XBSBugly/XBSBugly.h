//
//  XBSBugly.h
//  XBSBugly
//
//  Created by SSR on 2024/9/11.
//

#import <Foundation/Foundation.h>

FOUNDATION_EXPORT NSString * const XBSBuglyAppID;

@interface XBSBugly : NSObject

+ (void)buglyInit;

/// 在异常线程提交 Kotlin 的原始堆栈。是否终止进程仍由 Kotlin 调用方决定。
+ (void)reportKotlinExceptionFrom:(NSString * _Nonnull)source
                            name:(NSString * _Nonnull)name
                          reason:(NSString * _Nonnull)reason
                           stack:(NSString * _Nonnull)stack
    NS_SWIFT_NAME(reportKotlinException(source:name:reason:stack:));

@end

