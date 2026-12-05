# 发版 PR 的 iOS 自动检查

`develop → release` PR 的文案通过后，GitHub Actions 启动 Xcode Cloud，同时继续原有 Android 构建。Android 产物和模拟器检查都通过后，`check_ios_test` 才读取 Cloud 结果。它只接受同一个 PR 提交的成功 Test action。在 Actions 的 job 日志里可以看到出错原因，成功时运行摘要也会显示 Cloud 构建编号。

## 首次配置

1. 在正式 iOS 项目的 Xcode Cloud 中建立一个测试 workflow。使用 `CyxbsMockTests` scheme，添加 iOS 模拟器的 Test action 并设为 Required to Pass，开启 `develop` 的手动启动。该 workflow 只做测试。Scheme 的测试配置已设为 Release。
2. 在该 Cloud workflow 设置环境变量 `CYXBS_MOCK_TEST_BASE_URL=http://127.0.0.1:8765` 和 `CYXBS_MOCK_TEST_STUDENT=2099210001`。Cloud 会把它们传给 XCTest。
3. 在 GitHub 仓库配置变量 `CYXBS_XCODE_CLOUD_TEST_WORKFLOW_ID`，填入该测试 workflow 的 ID。配置 Actions Secrets `XCODE_CLOUD_KEY_ID`、`XCODE_CLOUD_ISSUER_ID` 与 `XCODE_CLOUD_PRIVATE_KEY`。私钥值是 App Store Connect 团队 API 密钥下载得到的完整 `.p8` 文件内容。
4. 真正的发版 PR 跑通一次后，在 `release` 的分支保护中把 `check_ios_test` 加为必需检查。

Android 失败时，GitHub 会跳过读取 Cloud 结果。TestFlight 上传和 App Store 发布使用各自的流程。

Apple 从正式 iOS workspace 旁边的 `ci_scripts` 发现启动脚本。运行测试时 Cloud 不提供完整仓库，于是用符号链接把双端共用的 [HTTP 服务](../ci/mock-test/run.py) 和 [课表数据](../ci/mock-test/fixtures/course.json) 带到测试执行环境。双端都从同一份课表 JSON 取数据。
