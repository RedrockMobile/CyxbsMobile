//
//  CyxbsWidgetBundle.swift
//  CyxbsWidget
//
//  Created by SSR on 2023/9/28.
//  Copyright © 2023 Redrock. All rights reserved.
//

import WidgetKit
import SwiftUI

/// 按系统版本分派到两个固定的 WidgetBundle，旧系统维持原有 kind。
@main
struct CyxbsWidgetBundle {
    @MainActor
    static func main() {
        if #available(iOS 16.2, *) {
            CourseActivityWidgetBundle.main()
        } else {
            ScheduleOnlyWidgetBundle.main()
        }
    }
}

@available(iOS 16.2, *)
private struct CourseActivityWidgetBundle: WidgetBundle {
    @WidgetBundleBuilder
    var body: some Widget {
        ScheduleWidget()
        CourseLiveActivityWidget()
    }
}

private struct ScheduleOnlyWidgetBundle: WidgetBundle {
    var body: some Widget {
        ScheduleWidget()
    }
}
