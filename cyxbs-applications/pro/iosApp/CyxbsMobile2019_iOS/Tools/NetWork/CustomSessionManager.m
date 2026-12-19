//
//  CustomSessionManager.m
//  CyxbsMobile2019_iOS
//
//  Created by 潘申冰 on 2023/9/20.
//  Copyright © 2023 Redrock. All rights reserved.
//

#import "CustomSessionManager.h"
#import "ReduceAFSecurityPolicy.h"

@implementation CustomSessionManager

- (instancetype)init
{
    self = [super init];
    if (self) {
        self.securityPolicy = [ReduceAFSecurityPolicy policyWithPinningMode:AFSSLPinningModeNone];
    }
    return self;
}

/// 按本次任务的域名验证证书，避免主站和备用站请求并发时读到其他请求的 Host。
- (void)URLSession:(NSURLSession *)session task:(NSURLSessionTask *)task didReceiveChallenge:(NSURLAuthenticationChallenge *)challenge completionHandler:(void (^)(NSURLSessionAuthChallengeDisposition, NSURLCredential *_Nullable))completionHandler {
    if (!challenge) {
        return;
    }
    NSURLSessionAuthChallengeDisposition disposition = NSURLSessionAuthChallengePerformDefaultHandling;
    NSURLCredential *credential = nil;
    
    // HTTPDNS 把请求 URL 改为 IP，其余请求沿用 TLS 握手的目标主机。
    NSString *host = [task.currentRequest valueForHTTPHeaderField:@"Host"] ?: challenge.protectionSpace.host;
    
    if ([challenge.protectionSpace.authenticationMethod isEqualToString:NSURLAuthenticationMethodServerTrust]) {
        if ([self.securityPolicy evaluateServerTrust:challenge.protectionSpace.serverTrust forDomain:host]) {
            disposition = NSURLSessionAuthChallengeUseCredential;
            credential = [NSURLCredential credentialForTrust:challenge.protectionSpace.serverTrust];
        } else {
            disposition = NSURLSessionAuthChallengePerformDefaultHandling;
        }
    } else {
        disposition = NSURLSessionAuthChallengePerformDefaultHandling;
    }
    // 对于其他的challenges直接使用默认的验证方案
    completionHandler(disposition, credential);
}

@end
