import Foundation
import SwiftUI
import UIKit
import WidgetKit

struct PersonalTasksWidget: Widget {
    static let kind = "CyxbsPersonalTasksWidget"

    var body: some WidgetConfiguration {
        StaticConfiguration(kind: Self.kind, provider: PersonalTasksTimelineProvider()) { entry in
            PersonalTasksWidgetView(entry: entry)
        }
        .configurationDisplayName("自定义事项")
        .description("查看接下来七天内的自定义事项和时间。")
        .supportedFamilies([.systemSmall, .systemMedium])
    }
}

/// 只将当前尺寸能显示的条目交给 WidgetKit，不归档整个快照。
private struct PersonalTasksEntry: TimelineEntry {
    let date: Date
    let validUntil: Date?
    let rows: [PersonalTasksRow]

    static func empty(on date: Date) -> Self {
        Self(date: date, validUntil: nil, rows: [])
    }
}

private struct PersonalTasksRow: Equatable {
    let title: String
    let time: String
}

private struct PersonalTasksTimelineProvider: TimelineProvider {
    func placeholder(in context: Context) -> PersonalTasksEntry {
        .empty(on: Date())
    }

    func getSnapshot(in context: Context, completion: @escaping (PersonalTasksEntry) -> Void) {
        let now = Date()
        // 组件选择器不读个人事项；桌面已添加的组件才展示真实内容。
        guard !context.isPreview, let snapshot = PersonalTasksWidgetSnapshot.load() else {
            completion(.empty(on: now))
            return
        }
        completion(project(snapshot, on: now, limit: rowLimit(context.family), calendar: widgetCalendar()))
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<PersonalTasksEntry>) -> Void) {
        let now = Date()
        guard let snapshot = PersonalTasksWidgetSnapshot.load() else {
            completion(Timeline(entries: [.empty(on: now)], policy: .never))
            return
        }
        let expiry = date(snapshot.validUntilMillis)
        guard now < expiry else {
            completion(Timeline(entries: [.empty(on: now)], policy: .never))
            return
        }

        let calendar = widgetCalendar()
        let limit = rowLimit(context.family)
        var dates = Set<Date>()
        // 有结束时间时于结束点移出；单时间点事项到点即移出。
        for item in snapshot.items {
            let end = date(item.endAtMillis ?? item.startAtMillis)
            if now < end && end < expiry {
                dates.insert(end)
            }
        }
        // 到午夜时刷新「今天」「明天」标签，并纳入进入七天范围的事项。
        let today = calendar.startOfDay(for: now)
        for day in 1...7 {
            if let midnight = calendar.date(byAdding: .day, value: day, to: today), midnight < expiry {
                dates.insert(midnight)
            }
        }

        var entries = [project(snapshot, on: now, limit: limit, calendar: calendar)]
        for change in dates.sorted() {
            let entry = project(snapshot, on: change, limit: limit, calendar: calendar)
            if entry.rows != (entries.last?.rows ?? []) {
                entries.append(entry)
            }
        }
        // 无论是否再启动应用，快照到期都安排一个不包含标题的时间线条目。
        entries.append(.empty(on: expiry))
        completion(Timeline(entries: entries, policy: .never))
    }

    private func project(
        _ snapshot: PersonalTasksWidgetSnapshot, on day: Date, limit: Int, calendar: Calendar
    ) -> PersonalTasksEntry {
        let expiry = date(snapshot.validUntilMillis)
        guard day < expiry,
              let horizon = calendar.date(byAdding: .day, value: 7, to: calendar.startOfDay(for: day))
        else { return .empty(on: day) }

        let timeFormat = DateFormatter()
        timeFormat.locale = Locale(identifier: "en_US_POSIX")
        timeFormat.timeZone = calendar.timeZone
        timeFormat.dateFormat = "HH:mm"
        let rows = snapshot.items
            .filter {
                let start = date($0.startAtMillis)
                let end = date($0.endAtMillis ?? $0.startAtMillis)
                return end >= start && day < end && start < horizon
            }
            .sorted { $0.startAtMillis < $1.startAtMillis }
            .prefix(limit)
            .map {
                PersonalTasksRow(
                    title: $0.title,
                    time: timeLabel($0, on: day, calendar: calendar, clock: timeFormat)
                )
            }
        return PersonalTasksEntry(date: day, validUntil: expiry, rows: rows)
    }

    private func timeLabel(
        _ item: PersonalTasksWidgetItem, on now: Date, calendar: Calendar, clock: DateFormatter
    ) -> String {
        let start = date(item.startAtMillis)
        let label = dayLabel(start, relativeTo: now, calendar: calendar)
        if item.allDay { return "\(label) · 全天" }

        let startTime = clock.string(from: start)
        guard let endMillis = item.endAtMillis, endMillis > item.startAtMillis else {
            return "\(label) \(startTime) 截止"
        }
        let end = date(endMillis)
        let endTime = clock.string(from: end)
        if calendar.isDate(start, inSameDayAs: end) {
            return "\(label) \(startTime)–\(endTime)"
        }
        let endLabel = dayLabel(end, relativeTo: now, calendar: calendar)
        return "\(label) \(startTime)–\(endLabel) \(endTime)"
    }

    private func dayLabel(_ day: Date, relativeTo now: Date, calendar: Calendar) -> String {
        if calendar.isDate(day, inSameDayAs: now) { return "今天" }
        if let tomorrow = calendar.date(byAdding: .day, value: 1, to: now),
           calendar.isDate(day, inSameDayAs: tomorrow) { return "明天" }
        return "\(calendar.component(.month, from: day))月\(calendar.component(.day, from: day))日"
    }

    private func date(_ millis: Int64) -> Date {
        Date(timeIntervalSince1970: Double(millis) / 1_000)
    }

    private func widgetCalendar() -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .current
        return calendar
    }

    private func rowLimit(_ family: WidgetFamily) -> Int {
        family == .systemSmall ? 1 : 3
    }
}

private struct PersonalTasksWidgetView: View {
    let entry: PersonalTasksEntry

    @Environment(\.widgetFamily) private var family

    @ViewBuilder
    var body: some View {
        if #available(iOS 17.0, *) {
            content.containerBackground(Color(uiColor: .systemBackground), for: .widget)
        } else {
            content.padding(12).background(Color(uiColor: .systemBackground))
        }
    }

    private var content: some View {
        let isFresh = entry.validUntil.map { $0 > Date() } ?? false
        return VStack(alignment: .leading, spacing: 8) {
            Label("自定义事项", systemImage: "list.bullet.rectangle")
                .font(.caption.weight(.semibold))
                .accessibilityAddTraits(.isHeader)
                .lineLimit(1)

            if isFresh && !entry.rows.isEmpty {
                ForEach(entry.rows.indices, id: \.self) { index in
                    row(entry.rows[index])
                }
            } else {
                Text(isFresh ? "暂无接下来七天的事项" : "打开掌邮课表或事项页")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
            }
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        // 不设置 widgetURL：点击由系统打开主应用，不在 URL 中传输内容。
    }

    private func row(_ row: PersonalTasksRow) -> some View {
        Group {
            if family == .systemSmall {
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: row.title)
                        .font(.body.weight(.semibold))
                        .lineLimit(3)
                    time(row.time)
                }
            } else {
                // 一行一个事项，保持三条在较矮的中号组件内也能展示。
                HStack(spacing: 8) {
                    Text(verbatim: row.title)
                        .font(.subheadline.weight(.semibold))
                        .lineLimit(1)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    time(row.time)
                        .layoutPriority(1)
                }
            }
        }
        .accessibilityElement(children: .combine)
        .privacySensitive()
    }

    private func time(_ value: String) -> some View {
        Text(verbatim: value)
            .font(.caption2)
            .foregroundStyle(.secondary)
            .monospacedDigit()
            .lineLimit(1)
            .minimumScaleFactor(0.85)
    }
}
