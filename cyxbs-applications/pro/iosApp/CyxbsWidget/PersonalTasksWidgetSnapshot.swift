import Foundation

struct PersonalTasksWidgetItem: Decodable {
    let title: String
    let startAtMillis: Int64
    let endAtMillis: Int64?
    let allDay: Bool
}

struct PersonalTasksWidgetSnapshot: Decodable {
    let schemaVersion: Int
    let generatedAtMillis: Int64
    let validUntilMillis: Int64
    let items: [PersonalTasksWidgetItem]

    /// App Group ID 沿用课表扩展构建时生成的配置，无额外 entitlement。
    static func load() -> Self? {
        guard let groupConfig = Bundle.main.url(forResource: "CourseWidgetAppGroup", withExtension: "plist"),
              let config = try? Data(contentsOf: groupConfig),
              let values = try? PropertyListSerialization.propertyList(from: config, format: nil) as? [String: Any],
              let groups = values["com.apple.security.application-groups"] as? [String],
              groups.count == 1,
              let container = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: groups[0])
        else { return nil }

        let url = container.appendingPathComponent("personal_tasks_widget.json")
        guard let fileSize = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize,
              fileSize <= 32_768,
              let bytes = try? Data(contentsOf: url),
              bytes.count <= 32_768,
              let snapshot = try? JSONDecoder().decode(Self.self, from: bytes),
              snapshot.isValid(at: Date())
        else { return nil }
        return snapshot
    }

    private func isValid(at time: Date) -> Bool {
        let now = Int64(time.timeIntervalSince1970 * 1000)
        // 每份数据只保留短租约，到期停止显示旧标题；避免不合法日期扩展可见期。
        guard schemaVersion == 1,
              generatedAtMillis > 0,
              generatedAtMillis <= now + 60_000,
              now < validUntilMillis,
              validUntilMillis - generatedAtMillis <= 12 * 60 * 60 * 1000,
              validUntilMillis > generatedAtMillis,
              items.count <= 20
        else { return false }
        return items.allSatisfy { item in
            !item.title.isEmpty && item.title.utf16.count <= 120 &&
              (!item.allDay || item.endAtMillis != nil) &&
              (item.endAtMillis.map { $0 > item.startAtMillis } ?? true)
        }
    }
}
