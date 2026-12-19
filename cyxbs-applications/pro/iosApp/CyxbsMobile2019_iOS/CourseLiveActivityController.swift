import ActivityKit
import UIKit

/// 课程实时活动只能在前台主动开始。staleDate 由系统标记过期，再次进入前台时移除。
@available(iOS 16.2, *)
@MainActor
final class CourseLiveActivityController {
    static let shared = CourseLiveActivityController()

    private typealias CourseActivity = Activity<CourseLiveActivityAttributes>
    private var revision: UInt64 = 0

    private init() {}

    func start(courseName: String, classroom: String, startsAt: Date, endsAt: Date) async -> String? {
        guard UIApplication.shared.applicationState == .active else {
            return "请在掌邮前台开启实时活动"
        }
        guard ActivityAuthorizationInfo().areActivitiesEnabled else {
            return "实时活动不可用，请检查掌邮的系统设置"
        }
        guard startsAt < endsAt, endsAt > Date() else { return "这节课已结束" }

        let state = CourseLiveActivityAttributes.ContentState(
            courseName: displayText(courseName, fallback: "课程"),
            classroom: displayText(classroom, fallback: "教室待定"),
            startsAt: startsAt,
            endsAt: endsAt,
            isFinished: false
        )
        revision &+= 1
        let requestRevision = revision
        let activities = CourseActivity.activities
        if activities.count == 1, activities.first?.content.state == state {
            return "本节课实时活动已开启"
        }
        for activity in activities {
            await finish(activity)
        }

        // 等待旧卡关闭时用户可能已切换课程、手动停止或注销；不重新创建已被取代的活动。
        guard requestRevision == revision else { return nil }
        guard UIApplication.shared.applicationState == .active else {
            return "请在掌邮前台开启实时活动"
        }
        guard endsAt > Date() else { return "这节课已结束" }

        do {
            _ = try CourseActivity.request(
                attributes: CourseLiveActivityAttributes(),
                content: ActivityContent(state: state, staleDate: endsAt),
                pushType: nil
            )
            return "课程实时活动已开启"
        } catch {
            return "开启实时活动失败，请稍后再试"
        }
    }

    func endAll() async -> Bool {
        revision &+= 1
        let activities = CourseActivity.activities
        for activity in activities {
            await finish(activity)
        }
        return !activities.isEmpty
    }

    func removeExpired() async {
        let now = Date()
        for activity in CourseActivity.activities where activity.content.state.endsAt <= now {
            await finish(activity)
        }
    }

    private func finish(_ activity: CourseActivity) async {
        let old = activity.content.state
        let ended = CourseLiveActivityAttributes.ContentState(
            courseName: "",
            classroom: "",
            startsAt: old.startsAt,
            endsAt: old.endsAt,
            isFinished: true
        )
        await activity.end(ActivityContent(state: ended, staleDate: nil), dismissalPolicy: .immediate)
    }

    private func displayText(_ value: String, fallback: String) -> String {
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty { return fallback }
        // 以 Unicode scalar 为单位限长，使异常长文本也能满足 ActivityKit 4KB 限制。
        return String(trimmed.unicodeScalars.prefix(120))
    }
}
