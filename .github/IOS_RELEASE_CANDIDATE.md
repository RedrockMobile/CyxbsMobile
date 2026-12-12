# iOS 发版候选与 TestFlight

当 [发版 PR](RELEASE.md) 选择 iOS 时，文案通过后 GitHub Actions 启动一次 Xcode Cloud，并行跑 Release 模拟器测试和正式真机归档。双端发版时，Android 构建同时运行。Android 通过后 `check_ios_test` 再核对 Cloud 结果。仅发 iOS 时直接核对 Cloud 结果。

`distribute_ios_testflight` 等 Apple 处理完本次归档，用对应的 Build ID 把候选包加入指定内部组。Actions 摘要显示版本、构建号和测试组，`ios-release-candidate` 产物记录 Build ID、版本、PR、来源提交、文案摘要和 Cloud 运行 ID，供正式提审复用。任一平台检查失败时，GitHub 跳过分发。已经上传的归档留在 App Store Connect。

## 首次配置

1. 在正式 iOS 项目的 Xcode Cloud 建立候选 workflow，为 `develop` 和 `release-test` 开启手动启动。添加两个动作：`CyxbsMockTests` 的 iOS 模拟器 Test action 设为 Required to Pass，`CyxbsMobile2019_iOS` 的 iOS Archive action 选择 **TestFlight and App Store**。关闭该 workflow 的 TestFlight 分发 post-action，由 GitHub 在所选平台的检查通过后分发。
2. 在 App Store Connect 的正式应用下选择一个内部测试组，关闭该组自动接收所有构建。将组 ID 和 Cloud workflow ID 分别填入 GitHub 仓库变量 `CYXBS_TESTFLIGHT_BETA_GROUP_ID` 和 `CYXBS_XCODE_CLOUD_CANDIDATE_WORKFLOW_ID`。
3. 请 App Store Connect 的账户持有人（Account Holder）或管理员（Admin）创建团队 API 密钥，密钥权限选 App 管理（App Manager）。在 GitHub 设置 Actions Secrets `XCODE_CLOUD_KEY_ID`、`XCODE_CLOUD_ISSUER_ID` 与 `XCODE_CLOUD_PRIVATE_KEY`。私钥值取下载的完整 `.p8` 文件内容。
4. 真正的发版 PR 跑通一次后，在 `release` 的分支保护中把 `check_ios_test` 和 `distribute_ios_testflight` 加为必需检查。

Cloud 模拟器测试默认使用 `http://127.0.0.1:8765` 和测试学号 `2099210001`，无需在 workflow 添加这两个环境变量。本地运行 `ci/mock-test/run.py` 时，脚本会分配临时端口并从共用课表数据读取学号，再把两者传给 XCTest。

发版前将 iOS 工程的 App 和 Widget 的 `MARKETING_VERSION` 都更新为 PR 标题对应的版本号。GitHub 会在启动 Cloud 前核对这两个版本号，构建号由 Cloud 递增。

Apple 从正式 iOS workspace 旁边的 `ci_scripts` 发现启动脚本。运行测试时 Cloud 不提供完整仓库，于是用符号链接把双端共用的 [HTTP 服务](../ci/mock-test/run.py) 和 [课表数据](../ci/mock-test/fixtures/course.json) 带到测试执行环境。双端都从同一份课表 JSON 取数据。

## 合入后正式提审

[iOS App Store Publish](workflows/ios-publish.yml) 在包含 iOS 的发版 PR 合入后提审。它比对合并后的源码树与候选包的来源提交，核对 PR 版本与 iOS 文案，并复查 Apple 返回的正式 Build ID。随后复用或创建 App Store 版本，选择该 Build，更新商店主语言的版本说明并提交 Apple 审核。版本设置为 **审核通过后自动发布**。

重跑时可复用已关联的 Build 和审核草稿。如果版本已送审或上架，核对同一 Build 后结束。Apple 要求补充版本资料、处理拒审或解决协议时，Actions 会显示 Apple 返回的原因。修正后重跑同一个合并任务。
