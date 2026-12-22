# Xcode Cloud 真机归档

[GitHub Actions](../../../.github/CI.md) 执行模拟器测试。仅当本仓库 PR 在合入前勾选了内测或外测、通过检查并合入 `develop` 后，GitHub 才为日常包调用 Cloud 归档、签名和上传，按 Cloud 运行 ID 核对 Build 并保留记录。内外测共用同一份归档，各组只分发最新提交的包，失败时可单独重跑。

## 构建入口

- 仓库：`RedrockMobile/CyxbsMobile`
- Workspace：`cyxbs-applications/pro/iosApp/CyxbsMobile2019_iOS.xcworkspace`
- 共享 Scheme：`CyxbsMobile2019_iOS`
- App Bundle ID：`com.mredrock.cyxbs`
- Widget Bundle ID：`com.mredrock.cyxbs.CyxbsWidget3M975`
- 当前工程 Team ID：`3M9757C25S`（App 和 Widget 从 Project 继承）
- 两个 target 的 App Group：`group.com.mredrock.cyxbs.widget.3m9757c25s`

不要选择 `cyxbs-applications/multiplatform/iosApp`，它是示例壳；不要修改 Cloud 中其他 App 的 `iosApp` 产品。
`Configuration/Config.xcconfig` 中的 `TEAM_ID` 不是当前工程使用的 `DEVELOPMENT_TEAM`，不能据此切换发布团队。

## 仓库侧配置

`ci_scripts` 位于正式 workspace 同级，Xcode Cloud 会自动发现：

1. `ci_post_clone.sh` 安装 JDK 21，必要时安装 CocoaPods，通过 `install_pods.sh` 安装锁定版本的真机依赖，并检查 Gradle Wrapper。GitHub 的 `CyxbsMockTests` 单独安装模拟器依赖。
2. Kotlin 的 Xcode Build Phase 在 Cloud 中重新 source `xcode_cloud_environment.sh`，使 `JAVA_HOME` 在实际 Gradle 进程生效。脚本之间的环境变量不会自动继承。
3. 保留现有的 `embedAndSignAppleFrameworkForXcode` 与 `syncComposeResourcesForIos`，不跳过 Kotlin 编译。
4. 提交 `Podfile.lock`，升级依赖时在本地执行 `IS_SIMULATOR=0 pod install` 并一起提交锁文件；云端不运行 `pod update`。安装失败最多重试 3 次，每次间隔 10 秒，以处理 GitHub clone 的临时 502 等下载失败；持续失败仍会终止构建。

仅 Xcode Cloud 通过本机临时代理下载 Maven 依赖。默认逐个下载，Gradle 编译仍可并行。在工作流 **GitHub Actions - iOS Distribution → Environment** 添加普通环境变量 `IOS_CLOUD_MAVEN_DOWNLOAD_CONCURRENCY`，填正整数即可调整下载上限。根工程和 `build-logic` 共用该上限。脚本从临时检出传递这个数字，编译结束就关闭代理。

CocoaPods 公共 Specs 使用 CDN，避免在每次全新 Cloud 环境克隆整个 Specs 仓库。保留阿里云 Specs 源以解析 HTTPDNS 依赖。

## 首次连接

先把上述文件提交并推送到远端，再在 Xcode 打开正式 workspace：

1. **Integrate → Create Workflow**，选择“掌上重邮”和拥有现有 App 的开发团队。
2. 连接 `RedrockMobile/CyxbsMobile`。Xcode 使用的 Apple 账号与浏览器 App Store Connect 账号必须一致，否则连接页可能提示 `Request is for another user`。
3. 如 GitHub 提示新增仓库访问权限，由仓库管理员核对并授权 Apple 的 Xcode Cloud 集成访问此仓库。
4. 使用现有 App Store Connect 记录 `974026615`，不要创建同名的新 App。

Xcode Cloud 的工作流保存在 Apple 服务端；仓库里的 shell 脚本不会自动创建、启用工作流，也不会自动上传构建。

## 由 GitHub 启动的统一工作流

日常内外测和正式发版共用 `GitHub Actions - iOS Distribution` 工作流。日常包从 `develop` 归档，归档失败或拒审后的修复包从包含补发 PR 号、版本号和 Gradle 构建号的标签归档，例如 `ios-fix-pr-43-7.0.0-94`。只添加一个 iOS **Archive** 动作，使用正式 Scheme 的 Release 配置。将「分发准备」设为 **App Store Connect**（`APP_STORE_ELIGIBLE`），把工作流 ID 填入 [GitHub 发布环境](../../../.github/CI.md#ios-发布配置) `github-ios-distribution` 的 `CYXBS_XCODE_CLOUD_WORKFLOW_ID`。

所有归档都具备商店提审资格。正式发版复用同一提交、同一版本的日常包。没有可复用包时，按固定标签（如 `ios-release-pr-42-7.1.0-95`）归档，直接提交商店审核，联调 PR 只跑模拟器测试。拒审期间暂停日常归档和内外测分发，[修复 PR](../../../.github/RELEASE_TROUBLESHOOTING.md#ios-拒审后补发) 合入后再触发 Cloud，核对修复提交后重新送审。

- 在「启动条件 → 手动启动」中保留 `develop` 分支，启用「标签 → 自定标签」，添加「开头为」`ios-release-pr-` 和 `ios-fix-pr-` 两条前缀规则。缺少对应规则时，GitHub 请求归档会收到 HTTP 409。
- 关闭分支推送、标签变更、PR 和定时自动触发，检查已有工作流是否也会构建同一提交。不要添加自动分发到测试组的 Post-action，GitHub 会先核对 Build。
- App 和 Widget 均启用自动签名，使用上面的 Team ID 和 App Group。将产品 Settings 的 **Next Build Number** 设置为高于已有构建号的值，后续由 Cloud 递增。
- Xcode 构建时从当前提交的 [gradle.properties](../../../gradle.properties) 读取 `cyxbs.versionName`，将去掉后缀的版本号写入 App 和 Widget 的构建目录。正式重打或补发时，`ci_post_clone.sh` 从 `CI_GIT_REF` 读取标签中的版本和项目构建号，仅修改本次 Cloud 临时检出。
- 不要设置 `OVERRIDE_KOTLIN_BUILD_IDE_SUPPORTED=YES`，否则会跳过 Kotlin 编译。请保留发布归档及 dSYM，供崩溃符号化使用。
- GitHub 在每次新归档后按 Cloud 归档动作 ID 下载产物，向 Bugly 上传主应用 dSYM。App Key 只放在 [GitHub 发布环境](../../../.github/CI.md#ios-发布配置)，无需写入 Xcode Cloud 或客户端。

## 本地验证

### Cloud 提示 workspace does not exist

先核对该次构建 Overview 的分支和提交。正式工程位于 `develop`，旧 `master`
分支不含上述 workspace；即使工作流的 Branch Changes 已设置为 `develop`，
Manual Start 的 Any Branches 仍允许手动误选 `master`。
重新开始构建时明确选择含正式工程和 `ci_scripts` 的分支，不要对旧 `master`
构建点击 Rebuild（它会继续使用错误的源码）。首次配置脚本也必须先提交并推送。

在 Apple 后台检查工作流的 Manual Start 分支范围，确保可从 `develop` 和修复标签启动。

### 验证编译与归档

```sh
cd cyxbs-applications/pro/iosApp
IS_SIMULATOR=0 pod install --deployment
cyxbs_derived_dir=$(mktemp -d /tmp/cyxbs-cloud-check.XXXXXX)
xcodebuild \
  -workspace CyxbsMobile2019_iOS.xcworkspace \
  -scheme CyxbsMobile2019_iOS \
  -configuration Release \
  -destination 'generic/platform=iOS' \
  -derivedDataPath "$cyxbs_derived_dir" \
  -archivePath "$cyxbs_derived_dir/CyxbsMobile.xcarchive" \
  CODE_SIGNING_ALLOWED=NO archive
```

本地无签名 Archive 只能验证编译与归档。正式分发仍需验证 Cloud 端签名、App Group profile、上传处理和测试组分发结果。

## 官方文档

- [自定义构建脚本](https://developer.apple.com/documentation/xcode/writing-custom-build-scripts)
- [准备第三方依赖](https://developer.apple.com/documentation/xcode/making-dependencies-available-to-xcode-cloud)
- [配置第一个工作流](https://developer.apple.com/documentation/xcode/configuring-your-first-xcode-cloud-workflow)
- [分发 Cloud 构建至 TestFlight](https://developer.apple.com/documentation/xcode/distributing-your-xcode-cloud-builds-through-testflight)
- [设置下一次构建号](https://developer.apple.com/documentation/xcode/setting-the-next-build-number-for-xcode-cloud-builds)
