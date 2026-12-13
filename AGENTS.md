## 仓库开发规则

- Android 日常开发、调试和装机统一使用 `:cyxbs-applications:test`。需要打包并装机时，使用 `:cyxbs-applications:test:buildDebugAndInstall`。
- `:cyxbs-applications:pro` 用于 PR 自动化测试和发版。日常 PR 使用测试签名的 ARM64 Release 包。发版 PR 直接测试正式签名的 ARM64 候选包，合入后复用该包发布。`buildDebugAndInstall` 仅由 `test` 模块提供。
- iOS 正式项目在 [cyxbs-applications/pro/iosApp](cyxbs-applications/pro/iosApp)，`:cyxbs-applications:multiplatform` 下 `iosApp` 仅临时测试使用。
