## 仓库开发规则

- Android 日常开发、调试和装机统一使用 `:cyxbs-applications:test`。需要打包并装机时，使用 `:cyxbs-applications:test:buildDebugAndInstall`。
- `:cyxbs-applications:pro` 只在发版流程中触发打包，需要密钥等文件，由每届副站或部长持有。`buildDebugAndInstall` 仅由 `test` 模块提供。
- iOS 正式项目在 [cyxbs-applications/pro/iosApp](cyxbs-applications/pro/iosApp)，`:cyxbs-applications:multiplatform` 下 `iosApp` 仅临时测试使用。
