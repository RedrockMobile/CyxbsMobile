//
//  APIConfig.swift
//  CyxbsMobile2019_iOS
//
//  Created by SSR on 2023/9/5.
//  Copyright © 2023 Redrock. All rights reserved.
//

import Foundation

extension APIConfig {
    
    enum Environment {
        
        case BE_PROD         // 生产环境
        
        case BE_DEV          // 测试环境
        
        var host: String {
            switch self {
            case .BE_PROD:
                return "be-prod.redrock.cqupt.edu.cn"
            case .BE_DEV:
                return "be-dev.redrock.cqupt.edu.cn"
            }
        }
        
        var url: String {
            "https://\(host)"
        }
    }
}

class APIConfig {
    
    public static let current = APIConfig()
    
    private init() { }

    /// 模拟器测试提供完整的后端地址，Swift 和 Objective-C 接口共用该地址。
    let mockTestBaseURL: String? = {
        #if targetEnvironment(simulator)
        return ProcessInfo.processInfo.environment["CYXBS_MOCK_TEST_BASE_URL"]
        #else
        return nil
        #endif
    }()
    
    var ipToHost: [String: String] = [:]
    
    /// 原生页面在启动时确定环境，备用地址仅由 Ktor 管理。
    let environment: Environment = {
        #if DEBUG
        return .BE_DEV
        #else
        return .BE_PROD
        #endif
    }()

    /// 启动时将当前环境同步给仍从 UserDefaults 读取地址的 Objective-C 接口。
    func syncBaseURLToObjectiveC() {
        UserDefaults.standard.set((mockTestBaseURL ?? environment.url) + "/", forKey: "baseURL")
    }
}
