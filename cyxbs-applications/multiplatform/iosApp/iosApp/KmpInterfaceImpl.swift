//
// Created by 郭祥瑞 on 2025/10/31.
//

import Foundation
import UIKit
import CyxbsApplicationsMultiplatform

class KmpInterfaceImpl: IOSKmpInterface {

    func isDebug() -> Bool {
        #if DEBUG
        return true
        #else
        return false
        #endif
    }

    func setToken(token: String) {
    }

    func enableUsePlatformToast() -> Bool {
        return false
    }

    func toast(s: String, isLong: Bool) {
    }

    // 以下跳转方法是 multiplatform 独立测试 stub 的空实现，与 pro/iosApp 的 KmpInterfaceImpl
    // 不同：这里不接 bridging-header / 业务 VC，只满足 IOSKmpInterface 协议。

    func jumpWeDate() {
    }

    func jumpTestArrange() {
    }

    func launchNotification() {
    }

    func jumpCheckIn() {
    }

    func jumpJwNewsList() {
    }

    func jumpJwNewsItem(newId: String) {
    }

    func jumpQaEntry() {
    }

    func jumpUfieldMainEntry() {
    }

    func jumpStore() {
    }

    func jumpFeedbackCenter() {
    }

    func jumpSign() {
    }

    /// 纯 CMP 示例壳不提供原生账号与安全页。
    func jumpAccountSecurity() {
    }

    func jumpActivityCenter() {
    }

    func onLessonUpdated(stuNum: String, nowWeek: Int32, stuLessonBeanJson: String) {
    }

    // 纯 CMP 测试壳未嵌入正式课表 Widget 扩展。
    func supportsCourseLiveActivity() -> Bool { false }

    func startCourseLiveActivity(courseName: String, classroom: String, startsAtEpochMillis: Int64, endsAtEpochMillis: Int64) {}

    func endCourseLiveActivities(showFeedback: Bool) {}

    func onLoginSuccess(stuNum: String) {
    }

    func jumpForgotPassword(stuNum: String) {
    }

    func jumpUserAgreement() {
    }

    func jumpPrivacyPolicy() {
    }

    func exitApp() {
        exit(0)
    }
}
