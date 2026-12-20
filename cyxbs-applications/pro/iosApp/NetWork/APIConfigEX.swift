//
//  APIConfigEX.swift
//  CyxbsMobile2019_iOS
//
//  Created by SSR on 2023/10/7.
//  Copyright © 2023 Redrock. All rights reserved.
//

import Foundation

extension APIConfig {
    
    // 用于存储IP地址和主机的字典
    private static var ipToHost: [String: String] = [:]
    
    // 用于控制对ipToHost字典的访问的信号量
    private static let ipToHostSemaphore = DispatchSemaphore(value: 1)
    
    /// 地址与 HTTPDNS 所需的 Host 一起传递，避免构造请求期间切换地址导致两者不一致。
    struct Endpoint {
        let url: String
        let hostHeader: String?
    }

    /// 按接口路径生成本次请求地址。备用站使用完整 HTTPS 地址，交给系统处理端口和证书。
    func api(_ api: String) -> Endpoint {
        // 直接使用测试后端的地址，保留原 API 路径和参数。
        if let mockTestBaseURL { return Endpoint(url: mockTestBaseURL + api, hostHeader: nil) }
        let url = environment.url + api
        if let backup = SwiftToOC.backupURL(for: url) {
            return Endpoint(url: backup, hostHeader: nil)
        }

        // IP 直连
        let host = environment.host
        if let ip = AliyunConfig.ip(byHost: host) {
            DispatchQueue.global().async {
                // 在访问ipToHost字典之前等待信号量
                APIConfig.ipToHostSemaphore.wait()
                APIConfig.ipToHost[ip] = host
                // 在完成对ipToHost字典的访问后释放信号量
                APIConfig.ipToHostSemaphore.signal()
            }
            return Endpoint(url: "https://" + ip + api, hostHeader: host)
        }
        
        // 原URL请求
        return Endpoint(url: url, hostHeader: nil)
    }
}
