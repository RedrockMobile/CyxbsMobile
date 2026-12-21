//
//  AliyunConfig.m
//  CyxbsMobile2019_iOS
//
//  Created by SSR on 2023/9/14.
//  Copyright © 2023 Redrock. All rights reserved.
//

#import "AliyunConfig.h"
#import <AlicloudHttpDNS/AlicloudHttpDNS.h>
#import <掌上重邮-Swift.h>

static HttpDnsService *httpdns = nil;

@implementation AliyunConfig

/// 模拟器注入本地后端时不初始化线上 HTTPDNS，启动预解析和旧接口共用此判断。
+ (NSString *)ipByHost:(NSString *)host {
#if TARGET_OS_SIMULATOR
    if (NSProcessInfo.processInfo.environment[@"CYXBS_MOCK_TEST_BASE_URL"].length > 0) return nil;
#endif
    id res = [[AliyunConfig getHttpDNS] performSelector:@selector(getIpByHostAsyncInURLFormat:) withObject:host];
    if ([res isKindOfClass:NSString.class]) {
        return (NSString *)res;
    } else {
        return nil;
    }
}

+ (HttpDnsService *)getHttpDNS {
    if (httpdns == nil) {
        httpdns = [[HttpDnsService alloc] autoInit];
#if DEBUG
        [httpdns setLogEnabled:YES];
#endif
        [httpdns setExpiredIPEnabled:YES];
        [httpdns setPreResolveHosts:@[
            @"redrock.cqupt.edu.cn"
        ]];
    }
    return httpdns;
}

@end
