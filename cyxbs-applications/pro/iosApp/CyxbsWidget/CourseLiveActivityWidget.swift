import ActivityKit
import Foundation
import SwiftUI
import WidgetKit

@available(iOS 16.2, *)
struct CourseLiveActivityWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: CourseLiveActivityAttributes.self) { context in
            // 用户已主动开启教室展示；锁屏不提供课程名或完整时段。
            VStack(alignment: .leading, spacing: 4) {
                if let status = endStatus(of: context) {
                    Label(status.title, systemImage: status.symbol)
                        .font(.headline)
                } else {
                    Label("课表提醒", systemImage: "calendar")
                        .font(.headline)
                    Text("教室 \(classroom(context.state.classroom))")
                        .lineLimit(2)
                        .privacySensitive()
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding()
        } dynamicIsland: { context in
            let state = context.state
            let status = endStatus(of: context)

            return DynamicIsland {
                DynamicIslandExpandedRegion(.bottom) {
                    if let status {
                        Label(status.title, systemImage: status.symbol)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    } else {
                        expandedDetails(state)
                    }
                }
            } compactLeading: {
                if let status {
                    Image(systemName: status.symbol)
                        .accessibilityLabel(Text(status.title))
                } else {
                    let time = Self.campusTime.string(from: state.startsAt)
                    Text(verbatim: time)
                        .monospacedDigit()
                        .privacySensitive()
                        .accessibilityLabel(Text("开课时间 \(time)"))
                }
            } compactTrailing: {
                if let status {
                    Text(status.shortTitle)
                        .lineLimit(1)
                        .accessibilityHidden(true)
                } else {
                    let room = classroom(state.classroom)
                    Text(verbatim: room)
                        .lineLimit(1)
                        .truncationMode(.tail)
                        .frame(maxWidth: 70, alignment: .trailing)
                        .privacySensitive()
                        .accessibilityLabel(Text("教室 \(room)"))
                }
            } minimal: {
                Image(systemName: status?.symbol ?? "calendar")
                    .accessibilityLabel(Text(status?.title ?? "有课表提醒"))
            }
        }
    }

    private func expandedDetails(
        _ state: CourseLiveActivityAttributes.ContentState
    ) -> some View {
        let start = Self.campusTime.string(from: state.startsAt)
        let end = Self.campusTime.string(from: state.endsAt)
        let room = classroom(state.classroom)
        let course = state.courseName.trimmingCharacters(in: .whitespacesAndNewlines)
        return VStack(alignment: .leading, spacing: 4) {
            if !course.isEmpty {
                Text(verbatim: course)
                    .font(.headline)
                    .privacySensitive()
                    .lineLimit(1)
            }
            Text(verbatim: "\(start)–\(end)")
                .monospacedDigit()
                .privacySensitive()
                .accessibilityLabel(Text("上课时间 \(start) 到 \(end)"))
            Text(verbatim: room)
                .lineLimit(1)
                .privacySensitive()
                .accessibilityLabel(Text("教室 \(room)"))
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }

    private func classroom(_ value: String) -> String {
        let room = value.trimmingCharacters(in: .whitespacesAndNewlines)
        return room.isEmpty ? "待定" : room
    }

    private func endStatus(
        of context: ActivityViewContext<CourseLiveActivityAttributes>
    ) -> EndStatus? {
        if context.state.isFinished || context.state.endsAt <= Date() {
            return .finished
        }
        return context.isStale ? .stale : nil
    }

    private enum EndStatus {
        case finished
        case stale

        var title: String {
            switch self {
            case .finished: return "课程已结束"
            case .stale: return "课表提醒已过期"
            }
        }

        var shortTitle: String {
            switch self {
            case .finished: return "已结束"
            case .stale: return "已过期"
            }
        }

        var symbol: String {
            switch self {
            case .finished: return "checkmark"
            case .stale: return "clock"
            }
        }
    }

    private static let campusTime: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(identifier: "Asia/Shanghai")
        formatter.dateFormat = "HH:mm"
        return formatter
    }()
}
