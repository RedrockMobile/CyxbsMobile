# 移动端发版流程

[CI 总览](README.md) · [发版 PR 流程](#发版-pr-流程) · [失败时怎么处理](#失败时怎么处理) · [配置与维护](#配置与维护)

## 发版者先看

1. 从 [创建发版 PR](https://github.com/RedrockMobile/CyxbsMobile/compare/release...develop?quick_pull=1&template=release.md&title=vX.Y.Z-N) 进入，GitHub 会预选 `develop → release` 和发版模板。填写实际版本号、构建号和更新文案。
2. 等待所选平台的检查。Android APK 可从 PR 评论下载，iOS 测试与归档通过后分发到 TestFlight。两端结果都在 PR 检查中查看。
3. 检查通过后审批并合入 PR。Android 发布 GitHub Release 并同步下一版版本号。iOS 用 TestFlight 的同一 Build 提交 App Store 审核，审核通过后自动发布。
4. 如果本次发 Android，将 GitHub Release 上传的 `.Apk` 发到**掌上重邮交流群**，并删除群文件中的旧版本。

| PR 标题 | 发版平台 |
| --- | --- |
| `v7.0.0-94` | Android 和 iOS |
| `v7.0.0-94-android` | 仅 Android |
| `v7.0.0-94-ios` | 仅 iOS |

PR 标题填写版本号、构建号和可选的平台后缀。发 Android 时，标题中的构建号须等于官网当前 `versionCode` 加 1，GitHub Release 标题和 tag 例如 `v7.0.1-95`。

发 iOS 时，先把正式工程中 App 和 Widget 的 `MARKETING_VERSION` 都设为标题中的 `X.Y.Z`。GitHub 会在启动 Xcode Cloud 前核对这两个版本号。标题中的构建号仍须填写，TestFlight 的实际构建号由 Xcode Cloud 分配。例如标题为 `v7.0.1-95-ios` 时，TestFlight 可能显示 `7.0.1 (42)`。

模板依次包含全端发版文案、Android 单独发版文案、iOS 单独发版文档及标题说明。CI 只检查标题选中的平台。每个选中的平台优先使用专属文案，留空时使用全端文案，两处都为空则检查失败。未选中的平台文案会被忽略。

每个发版平台最终使用的文案须为 30～4000 个字符。标题说明和模板里的 HTML 提示会在 CI 提取文案时过滤掉。直接填写一份正文也可以，用于所有选中的平台。

模板随默认分支上的 [release.md](PULL_REQUEST_TEMPLATE/release.md) 生效。从 GitHub 的发版链接进入时才会选择这个专用模板。

### 发版联调

从本仓库的 `release-test` 向 `release` 发起 PR。标题不加平台后缀时，CI 会同时检查 Android 和 iOS，并在检查通过后分发到 TestFlight。远端必需检查 `check_source` 会拦住测试 PR 的合入。正式发版仍从本仓库的 `develop` 发起，联调结束后关闭测试 PR。

> 版本号 `X.Y.Z` 规则：
> `X` 是大版本，仅在涉及较大功能性或 UI 改动时加 1  
> `Y` 在中需求合入后的一般性发版时加 1  
> `Z` 在对应 `Y` 版本的 bugfix 或者小需求合入发版时加 1

## 发版 PR 流程

```mermaid
flowchart TD
    PR["向 release 发起 PR"] --> CHECK["检查来源、标题和发版文案"]
    CHECK -->|含 Android| VERSION["检查 Android 线上版本"]
    VERSION --> ARM["构建 ARM64 正式包和同签名的 UI 测试 APK"]
    ARM --> APK["校验正式 APK 和 mapping"]
    ARM --> ANDROID["Android 更新弹窗、下载、登录和课表测试"]
    CHECK -->|含 iOS| IOS["iOS 模拟器登录和课表测试"]
    ANDROID --> DONE{"所选平台的检查全部通过？"}
    APK --> DONE
    IOS --> DONE
    DONE -->|失败| FAIL["报告失败，停止发版"]
    DONE -->|通过且含 iOS| CLOUD["Xcode Cloud 正式归档并上传"]
    CLOUD --> TF["分发到 TestFlight 内部组"]
    DONE -->|通过且仅 Android| REPORT["PR 评论汇总检查、发版文案和下载链接"]
    TF --> REPORT
    REPORT -->|release-test| STOP["仅联调，禁止合入"]
    REPORT -->|develop 审批通过| MERGE["合入 release"]
    MERGE -->|含 Android| AP["发布 ARM64 正式包到官网和 GitHub Release"]
    MERGE -->|含 iOS| IP["复用同一 Build 提交 Apple 审核"]
    IP --> STORE["审核通过后自动上架"]
```

PR 检查失败时不会提交版本文件。合并后的核心步骤失败会停止后续步骤，并保留已经成功的提交或外部发布结果；按下文的重跑规则处理。最后的 Bugly mapping 补传属于可选步骤，失败只警告，发布结果保持成功。

## PR 阶段：候选包与自动检查

[Release Candidate](workflows/release-candidate.yml) 按标题选择平台。双端发版时，Android 版本检查和 iOS 模拟器测试同时开始。任一所选平台的检查失败，GitHub 就不会启动 Xcode Cloud 归档。

日常和发版 PR 共用同一套双端测试。两端都使用同一份模拟数据登录，查看整学期和第 1、2、6、7 周的课表，再打开课程详情。详见 [README 中的测试流程和本地复现命令](README.md#双端自动化测试)。

Android 正式签名构建只缓存下载的依赖和 Gradle 发行包。每次构建都会重新生成签名配置，`secret.gradle`、`secret.json` 和密钥文件均不进入 GitHub 缓存。

iOS 模拟器的构建和测试日志在 Actions 的 **Artifacts → ios-simulator-logs** 中保留 7 天。正式归档由 Xcode Cloud 执行，GitHub 每 30 秒查询一次，只在状态变化时打印进度。归档的详细日志请在 Xcode Cloud 中查看。

下表和发布步骤中的脚本路径均相对于 [scripts](scripts) 目录。

| Job | 调用与通过条件 |
| --- | --- |
| `check_candidate_source` | 允许本仓库的 `develop` 和 `release-test` 运行候选检查，要求 PR 已就绪。 |
| `check_source` | release 的必需检查。只有来源检查通过的 `develop` PR 可以合入。 |
| `check_title` | 接受 `vX.Y.Z-N`、`vX.Y.Z-N-android` 或 `vX.Y.Z-N-ios`，`N` 是正整数构建号。 |
| `check_notes` | 拆出所选平台的更新文案，各自去掉首尾空白后为 30～4000 个字符。 |
| `check_version` | `release/prepare_candidate.sh` 调用 `release/version.py online` 无令牌读取 `https://app.redrock.team/cyxbsAppUpdate.json`，再调用 `prepare`。线上 `version_code` 必须是正整数；候选 `versionCode = 线上 code + 1`，且不能达到 Android 版本号上限。若线上 `version_name` 是合法 `X.Y.Z`，PR 标题版本必须严格更高；若线上名字非法，发出警告并允许以 PR 标题覆盖。`gradle.properties` 中两个版本键必须各出现一次，但**不比较 develop 当前的数值**。检查通过后输出线上快照、候选元数据和 release 基线供候选包构建使用。 |
| `build_release` | 通过 `channelRelease` 生成 ARM64 正式包和 mapping，再单独编译同签名的 UI 测试 APK。产物校验和模拟器测试并行使用同一份正式包。 |
| `check_artifact` | `release/verify.py artifact` 要求候选版本名、code、tag 和 PR head SHA 匹配；APK 与 mapping 存在、非空且 SHA256 正确；APK 中的原生 `.so` 只能是 `arm64-v8a`。 |
| `android_test` → `check_update_dialog` | 在 16 KB 模拟器上通过转译运行 ARM64 正式包。先通过真实接口核对更新弹窗和下载地址，再清空应用数据，用 UI Automator 测试登录和课表。两步都成功才通过。 |
| `ios_test` → `check_ios_test` | GitHub 的 macOS 运行器使用正式工程的 `CyxbsMockTests` Scheme，在 iPhone 模拟器上运行 Release 版 XCUITest，验证登录和课表。 |
| `archive_ios` | 所选平台的检查全部成功后，触发并等待 Cloud 正式归档，核对来源提交和归档结果。 |
| `distribute_ios_testflight` | 使用该归档的 Build ID 分发给指定的内部组，并保存提审清单。 |
| `comment_artifacts` | 更新 PR 评论，展示平台、版本、文案、各项检查结果及可用的下载链接。 |

### 在哪里核对发版文案和下载产物

CI 完成后，PR 下的 **发版候选确认** 评论显示发版 PR 标题、各端实际使用的版本和完整更新文案，以及所选平台的检查结果。Android 发布标题包含候选包的 `versionCode`，iOS 显示 TestFlight 实际接收的构建号。选中 Android 时，评论同时提供三个产物的独立下载入口。后续重跑更新同一条评论，旧提交或旧 PR 文案的运行不会覆盖当前结果。

也可以打开候选 CI 运行页，在 **Summary → 正式 ARM64 产物** 点击 APK 或 mapping 的独立下载入口，或在底部 **Artifacts** 选择以下三个下载项：

- `CyxbsMobile-vX.Y.Z-code.Apk`：ARM64 正式安装包，内部群测试使用这项。
- `proguardMapping-vX.Y.Z-code.txt`：ARM64 对应的混淆文件，同时保存 CI 发布校验信息（版本号、文案、来源提交和 SHA256），不另设下载项。
- `android-ui-test-vX.Y.Z-code`：独立的 UI 测试 APK 及校验信息，保留一天，不含正式应用。

GitHub Actions 会把每个下载项分别包装成 ZIP，下载后解压即可获得文件。GitHub Release 的 APK 与 mapping 则是可以分别下载的原始附件。

`comment_artifacts` 仅接受候选来源检查通过的 PR，通过 sparse checkout 只取同一来源提交的 `.github/scripts/notifications/release_comment.cjs`，关闭凭据持久化，再由 `github-script` 调用。脚本使用工作流自带的 `GITHUB_TOKEN` 读取本次运行的产物并更新评论，无需新增 Secret。

> 产物检查目前**没有单独解析 APK Manifest 中的版本号，也没有再次独立验签**。它依赖同一 CI 工作区注入的 Gradle 构建输入、正式 release 构建成功，以及之后的产物哈希校验。

### iOS 归档与 TestFlight 分发

只有标题选中 iOS 且所选平台的检查全部通过，GitHub 才会启动归档。

1. `archive_ios` 调用 [Xcode Cloud 归档脚本](scripts/ios/xcode_cloud_candidate.cjs)，等待正式归档上传到 App Store Connect，核对来源提交并记录 Cloud 运行 ID。
2. `distribute_ios_testflight` 等待 Apple 处理完本次构建，再按 Build ID 分发给指定的 TestFlight 内部组。可在 Actions 摘要查看版本、实际构建号和测试组。
3. GitHub 将 Build ID、构建号、版本、PR 编号、来源提交、文案摘要和 Cloud 运行 ID 保存到 `ios-release-candidate`。合入后，提审工作流会用这份记录选中同一个构建。

## 合入条件

正式发版从本仓库 `develop` 向 `release` 发起非草稿 PR，至少 1 人审批后使用 **Create a merge commit** 合入。发布脚本会校验合并提交的两个父节点。新提交会重新跑 CI，但不会自动撤销已有审批。

| 范围 | 在 `release` 分支规则中设置的必需检查 |
| --- | --- |
| 所有发版 PR | `check_source`、`check_title`、`check_notes` |
| Android | `check_version`、`build_release`、`check_artifact`、`check_update_dialog` |
| iOS | 联调跑通后，将 `check_ios_test`、`distribute_ios_testflight` 加入必需检查 |

未选中的平台会跳过对应任务。联调时，`check_source` 会单独阻止 `release-test` 合入。合入后，两端发布工作流可以并行执行，按 PR 标题选择各自的发布步骤。

## 合入后 Android 发布

合并产生的 `release` push 触发 [Android Release Publish](workflows/android-publish.yml)。专用 App 自己推送的正式版本与下一版本提交不会重复触发发布。发布步骤按下列顺序执行：

1. **找回并复核候选产物。**按合并提交找到唯一的 `develop → release` PR，再按 PR head SHA 定位最新候选工作流，在该次运行中分别找回唯一、版本标题匹配且尚未过期的 ARM64 APK 和同版本 mapping 两个 artifact，并恢复到同一个目录。其来源必须是 PR 工作流，七项必需检查必须全部成功。发布只使用通过测试的 ARM64 包和对应的 mapping。产物展示名不再携带 SHA，包内的来源 SHA 仍由 `release/verify.py merge` 核对，同时继续核对 APK、mapping、PR 标题和正文、仓库与分支、合并提交的两个父节点，以及候选版本相对线上快照的递进关系。
2. **第一次提交：正式发布版本。**`release/version.py prepare` 用保存的快照和 PR 文案回写 `gradle.properties`、`build-logic/release-notes.txt`，结果必须与候选元数据一致。由专用 App 提交到 `release`，例如 `:bookmark: 发布7.1.1版本（versionCode 95）`。重跑时 `release/verify.py commit` 核对父提交、标题、版本与文案后复用，不再生成另一份正式版本提交。
3. **发布掌邮官网。**`android/publish/update_service.py` 读取候选 artifact 里的**同一份 arm64 `.Apk`**；为兼容既有官网上传接口，multipart 文件名仍使用小写 `.apk`，文件内容不变，也不会另建一份 APK。上传前，公开版本 JSON 必须仍与候选检查时保存的线上 code/name 一致，且本次 code 恰好连续；上传后重新下载校验 SHA256，再写入 `apk_url`、`update_content`、`version_code`、`version_name`。`RELEASE_TOKEN` 只用于上传和写入。若失败重跑时线上已是同一 code，只有版本名、文案和 APK 内容也完全一致才视为已完成。
4. **创建 GitHub Release。**标题和 tag 都为 `vX.Y.Z-versionCode`，目标固定为**第一次正式版本提交**，正文取 PR 的 Android 文案，附件为同一份 arm64 `.Apk` 和 mapping。若同名 Release 已存在，`release/verify.py github-release` 会核对 tag、目标提交、标题、正文、附件名称和 SHA256；全部一致才复用。应用内的 GitHub Release 更新兜底也识别 `.Apk` 附件。
5. **第二次提交：下一开发版本。**官网和 GitHub Release 均成功后，`release/version.py bump` 要求当前仍是本次正式版，再将 code 加 1、版本名的 z 位加 1 并追加 `-alpha`，仅提交 `gradle.properties`，更新文案保持已发布内容。例如 `:bookmark: 预备7.1.2-alpha版本（versionCode 96）`。重跑时 `release/verify.py next` 核对它是正式版提交的直接子节点、标题和版本值正确、没有夹带其他配置修改。
6. **同步 develop。**先确认 `release` 仍在第二次提交。若 `develop` 已经包含该提交，检查下一版号后结束；若它仍是 `release` 的祖先，直接快进，不产生第三次 CI 提交；若已有新开发提交，尝试正常合并并核对下一版号，遇到冲突或版本不一致即停止。同步使用专用 GitHub App，`develop` 已允许该 App 绕过普通 PR 要求。
7. **最后补传 Bugly mapping（可选）。**前六步全部成功后，`android/publish/bugly_mapping.py` 从 [Bugly 官网](https://bugly.qq.com/v2/sdk?id=d796e9d7-0423-422f-9eb9-63b6e16ef4f9) 下载 3.3.5 上传工具，校验固定 SHA256。再次核对候选产物的来源和哈希，将 GitHub Release 中的同一份 ARM64 mapping 上传到 `com.mredrock.cyxbs`，版本名取候选元数据中的正式版，例如 `7.1.1`，不读取此时工作区内的 `7.1.2-alpha`。SDK 未设置构建号，因此上传不传 `buildNo`。Java 环境准备和上传均设置 `continue-on-error: true`；缺少密钥、工具下载或哈希异常、上传失败、超时均只产生中文警告，不影响官网、GitHub Release、版本提交和 develop 同步。工具退出码为 0 时还必须含最终成功提示，才能判定上传成功；日志中的 App ID、App Key 会脱敏。

## 合入后 iOS 提审

[iOS App Store Publish](workflows/ios-publish.yml) 只处理本仓库 `develop` 已合入 `release` 且选中 iOS 的 PR。直接关闭 PR 或 Android 回写版本号都不会触发提审。

1. [提审脚本](scripts/ios/publish.cjs) 比对合并后的源码树和候选包的来源提交，确认该提交最新一次候选检查已成功，再读取候选记录，核对 PR 编号、版本、iOS 文案和 Apple 返回的 Build ID。
2. 脚本在 App Store Connect 创建或复用商店版本，选用已分发到 TestFlight 的同一个构建，并写入商店主语言的更新文案。
3. GitHub 提交 Apple 审核，并将发布方式设为**审核通过后自动发布**。Apple 要求补充资料或拒审时，需要发版者介入。

## 失败时怎么处理

| 失败位置或情况 | 当前处理 | 发版者需要做什么 |
| --- | --- | --- |
| PR 检查失败 | 不提交到 `release` 或 `develop`，后续检查跳过。 | 查看失败 job 的中文错误与原始日志，修改 PR 内容或代码并等待重跑。 |
| iOS 归档或 TestFlight 分发失败 | `distribute_ios_testflight` 会失败。 | 先查 `archive_ios` 日志中的版本、来源提交和归档结果，再核对 App Store Connect 的构建处理状态及内部组配置，修正后重跑候选检查。 |
| iOS 提审失败 | Actions 会显示 Apple 返回的原因。重跑时可复用已关联的构建和审核草稿。 | 在 App Store Connect 补齐资料或处理协议后，重跑原合并任务。如果已提审或上架，脚本会核对 Build ID 后结束。需要修改代码时，重新走发版 PR。 |
| 合并后找不到候选产物，或产物与合并 PR 不符 | 发布立即停止，**不会重新构建 APK**。 | 核对原 PR head、候选 CI 和 artifact 保留状态；不能直接拿其他 APK 替代。 |
| 第一次正式版本提交成功，但官网或 GitHub 发布失败 | 已提交的正式版本保留；第二次提交和 develop 同步尚未进行。 | 排查失败原因后，重跑**原合并提交**的 `Android Release Publish`，由校验逻辑复用该提交和候选 APK。 |
| GitHub Release 已存在，但 tag、目标提交、正文、`.Apk` 附件或哈希不符 | `verify_github_release` 报错停止；**不会自动覆盖、删除或替换**已存在的 Release，也不会继续下一版提交与同步。 | 先核对该 Release 是否已经对外发布及差异来源；由维护者处理冲突后重跑原合并提交。不要直接用同一 code 新开 PR 覆盖。 |
| 官网已是同一 code | 仅当 name、文案和从官网重新下载的 APK 哈希都一致时安全复用；否则报错。 | 核对线上记录和候选产物；差异未查明前不要覆盖线上信息。 |
| 第二次提交或 develop 同步失败 | 已成功的官网、GitHub Release 和正式版本提交保留；重跑会校验并复用已有提交。 | 查看分支是否出现新提交或合并冲突，处理后重跑原合并提交。 |
| 最后的 Bugly mapping 补传失败 | Actions 日志和摘要显示中文警告，`publish` 仍成功；不回滚已完成的发版。 | 检查上传密钥、工具下载及上传日志，可从本次 GitHub Release 下载 mapping 后手动补传，无需重新打包或再次发布 APK。 |

## 配置与维护

### Android 发布配置

专用 GitHub App 需要能向 `release` 写入两次版本提交并同步 `develop`。在分支规则中只给该 App 配置所需的绕过权限，保留普通成员的 PR、禁止强推和删除分支等限制。

- GitHub Actions Variable `RELEASE_APP_CLIENT_ID` 和 Secret `RELEASE_APP_PRIVATE_KEY` 用于签发组织专用 App 的短期令牌；无需个人 `RELEASE_GITHUB_TOKEN`。`RELEASE_TOKEN` 只供掌邮官网写入。正式包构建还依赖仓库现有的签名、第三方服务相关 Secrets，以及 `KEY_CYXBS_URL`。公开版本 JSON 的读取不需要 token。
- Bugly 补传复用 Secret `BUGLY_APP_ID`，需新增同一 Bugly 应用的 Secret `BUGLY_APP_KEY`（Bugly 应用设置中的 App Key）。密钥仅用于合并后最后的上传步骤；不影响 PR 检查，未配置时也不阻碍核心发布。工具使用已核实的官方 3.3.5 JAR，SHA256 为 `351273b825254d2c2a83bcb5761ef908b1a1b278f54ee018d9555b5381e15f68`；升级工具时需同步核对命令参数、哈希和成功日志。
- 正式候选 APK 和 mapping 按仓库的 GitHub Actions artifact 保留策略保存，供合并后的工作流复用。

### iOS 发布配置

首次连接仓库、配置自动签名和检查真机依赖见正式工程的 [Xcode Cloud 构建配置](../cyxbs-applications/pro/iosApp/XCODE_CLOUD.md)。候选工作流保存在 Apple 后台，需要单独创建。

1. 在 Xcode Cloud 创建独立工作流，允许从 `develop` 和 `release-test` 手动启动。只保留 `CyxbsMobile2019_iOS` 的 iOS Archive 动作，选择 **TestFlight and App Store**。模拟器测试已在 GitHub 上执行，无需在 Cloud 添加 Test 动作。
2. 由 GitHub 控制分发时，关闭 Cloud 自动分发，并在 App Store Connect 选择一个不会自动接收所有构建的内部测试组。若其他 Cloud 工作流监听 `develop` 推送，可在 Apple 后台关闭对应触发器，避免日常合入时重复构建。
3. 请 App Store Connect 账户持有人或管理员为团队创建 App 管理（App Manager）权限的 API 密钥。将以下配置填入 GitHub 仓库的 **Settings → Secrets and variables → Actions**。

| 类型 | 名称 | 内容 |
| --- | --- | --- |
| Variable | `CYXBS_XCODE_CLOUD_CANDIDATE_WORKFLOW_ID` | 上述 Cloud 归档工作流的 ID |
| Variable | `CYXBS_TESTFLIGHT_BETA_GROUP_ID` | TestFlight 内部测试组 ID |
| Secret | `XCODE_CLOUD_KEY_ID` | 团队 API 密钥的 Key ID |
| Secret | `XCODE_CLOUD_ISSUER_ID` | 团队 API 密钥的 Issuer ID |
| Secret | `XCODE_CLOUD_PRIVATE_KEY` | 下载的完整 `.p8` 私钥内容 |
