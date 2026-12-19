//
//  CyxbsWidgetBundle.swift
//  CyxbsWidget
//
//  Created by SSR on 2023/9/28.
//  Copyright © 2023 Redrock. All rights reserved.
//

import WidgetKit
import SwiftUI

/// 课表沿用原 kind，自定义事项为独立可添加的组件。
@main
struct CyxbsWidgetBundle: WidgetBundle {
    @WidgetBundleBuilder
    var body: some Widget {
        ScheduleWidget()
        PersonalTasksWidget()
    }
}
