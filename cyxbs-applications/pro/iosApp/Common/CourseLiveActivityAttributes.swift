import ActivityKit
import Foundation

/// 仅在系统内传递本次课堂的展示信息；不包含账号、学号或定位。
@available(iOS 16.2, *)
struct CourseLiveActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        let courseName: String
        let classroom: String
        let startsAt: Date
        let endsAt: Date
        let isFinished: Bool
    }
}
