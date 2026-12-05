# 移动端发版流程

## 发版者先看

1. 从 [创建发版 PR](https://github.com/RedrockMobile/CyxbsMobile/compare/release...develop?quick_pull=1&template=release.md&title=vX.Y.Z-N) 进入，GitHub 会预选 `develop → release` 和发版模板。填写实际版本号、构建号和更新文案。
2. 等待所选平台的检查。Android APK 可从 PR 评论下载，iOS 测试与归档通过后分发到 TestFlight。两端结果都在 PR 检查中查看。[iOS 候选流程](IOS_RELEASE_CANDIDATE.md)
3. 检查通过后审批并合入 PR。Android 发布 GitHub Release 并同步下一版版本号。iOS 用 TestFlight 的同一 Build 提交 App Store 审核，审核通过后自动发布。
4. 如果本次发 Android，将 GitHub Release 上传的 `.Apk` 发到**掌上重邮交流群**，并删除群文件中的旧版本。

| PR 标题 | 发版平台 |
| --- | --- |
| `v7.0.0-94` | Android 和 iOS |
| `v7.0.0-94-android` | 仅 Android |
| `v7.0.0-94-ios` | 仅 iOS |

PR 标题填写版本号、构建号和可选的平台后缀。发 Android 时，标题中的构建号须等于官网当前 `versionCode` 加 1，GitHub Release 标题和 tag 例如 `v7.0.1-95`。iOS 使用 PR 标题中的基础版本号，实际构建号由 Xcode Cloud 分配，例如 TestFlight 显示 `7.0.1 (42)`。可在 PR 的发版候选确认评论核对实际构建号。

模板依次包含全端发版文案、Android 单独发版文案、iOS 单独发版文档及标题说明。CI 只检查标题选中的平台。每个选中的平台优先使用专属文案，留空时使用全端文案，两处都为空则检查失败。未选中的平台文案会被忽略。

每个发版平台最终使用的文案须为 30～4000 个字符。标题说明和模板里的 HTML 提示会在 CI 提取文案时过滤掉。直接填写一份正文也可以，用于所有选中的平台。

模板随默认分支上的 [release.md](PULL_REQUEST_TEMPLATE/release.md) 生效。从 GitHub 的发版链接进入时才会选择这个专用模板。

### 发版联调

从本仓库的 `release-test` 向 `release` 发起 PR。使用无平台后缀的标题可同时运行 Android 和 iOS 候选检查，iOS 跑到 TestFlight 分发。远端必需检查 `check_source` 会拦住测试 PR 的合入。正式发版仍从本仓库的 `develop` 发起，联调结束后关闭测试 PR。

> 版本号 `X.Y.Z` 规则：
> `X` 是大版本，仅在涉及较大功能性或 UI 改动时加 1  
> `Y` 在中需求合入后的一般性发版时加 1  
> `Z` 在对应 `Y` 版本的 bugfix 或者小需求合入发版时加 1

## 流程图

```mermaid
flowchart TD
    PR["向 release 发起 PR"] --> CHECK["GitHub 依次检查候选来源、标题、文案"]

    subgraph CANDIDATE["合入前 · 所选平台并行"]
        direction TB
        A["Android · 核对线上版本和构建号"] --> AB["并行打包<br/>arm64 正式包 + x86_64 模拟器包"]
        AB --> AT["并行检查<br/>正式产物校验 + 模拟器自动测试"]
        I["iOS · GitHub 启动 Xcode Cloud"] --> IB["Cloud 并行执行<br/>模拟器自动测试 + 正式归档上传到 App Store Connect"]
        IB --> IW["GitHub 轮询并核对 Cloud 结果"]
        AT -. 双端发版时必须通过 .-> IW
        IW --> TF["分发同一 Build 到 TestFlight 内部组"]
    end

    CHECK -->|选了 Android| A
    CHECK -->|选了 iOS| I
    AT --> DONE["所选平台的候选流程结束"]
    TF --> DONE
    DONE --> REPORT["PR 评论汇总检查结果、文案和 Android 下载链接"]
    DONE -->|release-test| STOP["联调结束 · check_source 阻止合入"]
    DONE -->|develop · 必需检查和审批通过| MERGE["合入 release"]

    subgraph PUBLISH["合入后 · 所选平台并行发布"]
        direction TB
        AP["Android · 复用 arm64 APK<br/>发布到掌邮官网和 GitHub Release"]
        IP["iOS · 复用同一 Build<br/>自动提交 Apple 审核"]
        IP --> STORE["审核通过后自动上架 App Store"]
    end

    MERGE -->|发 Android| AP
    MERGE -->|发 iOS| IP
```

PR 检查失败时不会提交版本文件。合并后的核心步骤失败会停止后续步骤，并保留已经成功的提交或外部发布结果；按下文的重跑规则处理。最后的 Bugly mapping 补传属于可选步骤，失败只警告，发布结果保持成功。

## PR 阶段：候选包与自动检查

入口是 [Release Candidate 工作流](workflows/release-candidate.yml)。PR 来源、标题和文案依次通过后，只启动所选平台的任务。双端发版时，Android 版本检查和 iOS 测试及归档并行开始。Android 版本检查通过后，`build_release` 并行构建 arm64 和 x86_64 release 包。两种 ABI 都成功后，`check_artifact` 与 `check_update_dialog` 分别检查正式包和测试包。Android 检查保留原有名称，只有选中 Android 时才要求两个 ABI 都成功。

两个 Android 构建 Runner 各自安装 `requests`，再生成签名文件。模拟器运行在 `check_update_dialog` Runner 内。双端发版时，`check_ios_test` 等 Android 检查通过后再核对 Cloud 结果。单发 iOS 时直接核对 Cloud 结果。随后 `distribute_ios_testflight` 分发同一次 Cloud 运行的 Build。所选平台的检查结束后，`comment_artifacts` 在 PR 下更新发版确认。

| Job | 调用与通过条件 |
| --- | --- |
| `check_candidate_source` | 允许本仓库的 `develop` 和 `release-test` 运行候选检查，要求 PR 已就绪。 |
| `check_source` | release 的必需检查。只有来源检查通过的 `develop` PR 可以合入。 |
| `check_title` | 接受 `vX.Y.Z-N`、`vX.Y.Z-N-android` 或 `vX.Y.Z-N-ios`，`N` 是正整数构建号。 |
| `check_notes` | 拆出所选平台的更新文案，各自去掉首尾空白后为 30～4000 个字符。 |
| `check_version` | `prepare_release_candidate.sh` 调用 `release_version.py online` 无令牌读取 `https://app.redrock.team/cyxbsAppUpdate.json`，再调用 `prepare`。线上 `version_code` 必须是正整数；候选 `versionCode = 线上 code + 1`，且不能达到 Android 版本号上限。若线上 `version_name` 是合法 `X.Y.Z`，PR 标题版本必须严格更高；若线上名字非法，发出警告并允许以 PR 标题覆盖。`gradle.properties` 中两个版本键必须各出现一次，但**不比较 develop 当前的数值**。最后运行 `tests/` 中的 Python 回归测试，并输出线上快照、候选元数据和 release 基线供两个构建 job 共用。 |
| `build_release` | 矩阵并行运行 `arm64-v8a` 和 `x86_64`，共用 `prepare_release_candidate.sh --reuse-checked` 注入的版本快照和 PR 文案；只允许 CI 工作区中的版本号、文案因注入而变化。两个 Runner 分别生成签名文件。arm64 执行 `:cyxbs-applications:pro:channelRelease`，要求唯一 official APK 和非空 mapping，分别上传 `CyxbsMobile-vX.Y.Z-code.Apk` 与 `proguardMapping-vX.Y.Z-code.txt` 两个 artifact；版本元数据、基线、来源 SHA、文案及 SHA256 随 mapping 保存。x86_64 执行 `:cyxbs-applications:pro:assembleRelease -Pcyxbs.ciReleaseX86_64=true`，再用同一签名构建 `ci/mock-test/android` 的独立课表测试 APK。第三个 artifact `CyxbsMobile-vX.Y.Z-code-x86_64.Apk` 保留一天，包含模拟器 App、课表测试 APK、版本、文案、来源 SHA 和两份 APK 的 SHA256，不进入 GitHub Release。构建命令均加 `--no-configuration-cache`。`build_release_result` 汇总两种 ABI 的结果，显示为分支保护要求的 `build_release` 检查。重跑构建会替换同一运行中的同名 artifact。 |
| `check_artifact` | `release_verify.py artifact` 要求候选版本名、code、tag 和 PR head SHA 匹配；APK 与 mapping 存在、非空且 SHA256 正确；APK 中的原生 `.so` 只能是 `arm64-v8a`。 |
| `check_update_dialog` | 构建汇总成功后，在独立 Runner 下载 x86_64 临时 artifact，核对候选版本、PR 提交、更新文案与 APK SHA256，不重新打包或创建签名文件。在最新稳定 Android 模拟器安装下载的 release 包，先正常启动并等待应用界面出现（最多 30 秒），再发送与 `ApkInstallStep` 相同的 `com.mredrock.cyxbs.action.TEST_UPDATE_DIALOG` Intent，避免冷启动导航与弹窗布局争用。测试停留在首次启动的登录页，不操作协议确认框、不进入游客模式。`MainActivity` 在容器层接收 Intent，应用经 `IAppUpdateService.debug()` 使用真实更新请求链路获取版本名、文案和下载地址，仅强制通过新版本判断并跳过弹窗频控；脚本不注入更新数据。触发后在 30 秒内检查更新标题及按钮，并逐字核对线上版本名和完整文案；随后点击“立即更新”，核对前台浏览器的完整下载 URL 及 APK 响应。真实更新检查通过后，`ci/mock-test/run.py android` 在同一模拟器清空 App 数据，用下载的两份 APK 启动课表测试。临时 HTTP 后端提供假账号和课表数据，UI Automator 检查登录、整学期、单双周与课程详情。临时 artifact 过期后需先重跑 x86_64 构建，再重跑检测。 |

`release_version.py` 的 `fetch_online_version`、`read_online_version`、`prepare` 分别负责获取线上快照、检查快照字段、注入候选版本。Gradle 的 `Config.versionCode`、`Config.versionName` 和 `Config.updateContent` 从上述两个文件读取构建输入；正常 release 包只携带 arm64 ABI，显式传入 `cyxbs.ciReleaseX86_64=true` 时只给正式应用模块构建 x86_64 测试包。`verify_release_update_dialog.py` 的 `verify` 负责 APK ABI、安装、真实更新 Intent 和 UI 文本断言；应用仍保留官网请求失败后的 GitHub Release 兜底逻辑。

### 在哪里核对发版文案和下载产物

CI 完成后，PR 下的 **发版候选确认** 评论显示发版 PR 标题、各端实际使用的版本和完整更新文案，以及所选平台的检查结果。Android 发布标题包含候选包的 `versionCode`，iOS 显示 TestFlight 实际接收的构建号。选中 Android 时，评论同时提供三个产物的独立下载入口。后续重跑更新同一条评论，旧提交或旧 PR 文案的运行不会覆盖当前结果。

也可以打开候选 CI 运行页，在 **Summary → 正式 ARM64 产物** 点击 APK 或 mapping 的独立下载入口，或在底部 **Artifacts** 选择以下三个下载项：

- `CyxbsMobile-vX.Y.Z-code.Apk`：ARM64 正式安装包，内部群测试使用这项。
- `proguardMapping-vX.Y.Z-code.txt`：ARM64 对应的混淆文件，同时保存 CI 发布校验信息（版本号、文案、来源提交和 SHA256），不另设下载项。
- `CyxbsMobile-vX.Y.Z-code-x86_64.Apk`：模拟器测试包及其校验信息，保留一天，不用于内部群安装测试。

GitHub Actions 会把每个下载项分别包装成 ZIP，下载后解压即可获得文件。GitHub Release 的 APK 与 mapping 则是可以分别下载的原始附件。

`comment_artifacts` 仅接受候选来源检查通过的 PR，通过 sparse checkout 只取同一来源提交的 `.github/scripts/comment_release_artifacts.cjs`，关闭凭据持久化，再由 `github-script` 调用。脚本使用工作流自带的 `GITHUB_TOKEN` 读取本次运行的产物并更新评论，无需新增 Secret。七项合并门禁保持原有检查名。

### 更新弹窗与下载检查

- `fetch_online_update` 独立读取公开更新 JSON，使用当前线上 `version_name`、`update_content` 和 `apk_url` 作为期望值。接口不可用或字段缺失时失败，不退化为只检查弹窗结构。
- `check_dialog_content` 逐字核对版本名和完整正文，包括换行、空格以及弹窗固定说明。例如候选包是 `7.0.1`，线上是 `7.0.0`，弹窗必须显示线上 `7.0.0` 及其文案。弹窗不展示 `versionCode`；候选 code 的线上加一规则由前面的 `check_version` 检查负责。
- `verify_download` 点击应用中唯一、可用且坐标有效的“立即更新”按钮。最多等待 30 秒，要求前台浏览器的 `ACTION_VIEW` 地址与线上 `apk_url` 完整一致，路径和查询参数均不能省略；不能凭历史浏览器任务判定成功。
- Chrome 首次启动时，脚本只跳过浏览器账号引导；不操作掌邮协议或登录页。瞬间出现的 `IntentDispatcher` 或浏览器首页不能放行。
- 浏览器跳转通过后，对该 URL 发出 Range 请求，仅读取前 4 字节并确认 APK/ZIP 文件头。404、连接失败或返回 HTML 都会失败。此检查验证按钮跳转及下载地址可用性，不要求完整下载或安装线上旧版本。
- 版本名、文案、浏览器目标、下载响应任一异常都会用中文报错；线上数据在测试期间变化也可能导致比对失败，确认后重跑即可。

> 产物检查目前**没有单独解析 APK Manifest 中的版本号，也没有再次独立验签**。它依赖同一 CI 工作区注入的 Gradle 构建输入、正式 release 构建成功，以及之后的产物哈希校验。

## 合并门禁与合并后 Android 发布

`release` 当前规则要求至少 1 人审批、上述七项严格必需检查，并只允许 merge commit；新提交会重新跑 CI，但不会自动撤销已有审批。普通成员不能删分支或强推。只有专用 GitHub App 可在原始 PR 合并后绕过审批与检查规则，直接写入两次版本提交；`publish` 是合并后运行的 job，**不是**合并前的必需检查。

合并产生的 `release` push 触发 `.github/workflows/android-publish.yml`。专用 App 自己推送的正式版本与下一版本提交不会重复触发发布。发布步骤按下列顺序执行：

1. **找回并复核候选产物。**按合并提交找到唯一的 `develop → release` PR，再按 PR head SHA 定位最新候选工作流，在该次运行中分别找回唯一、版本标题匹配且尚未过期的 ARM64 APK 和同版本 mapping 两个 artifact，并恢复到同一个目录。其来源必须是 PR 工作流，七项必需检查及两个 ABI 构建全部成功；发布不读取 x86_64 临时产物。产物展示名不再携带 SHA，包内的来源 SHA 仍由 `release_verify.py merge` 核对，同时继续核对 APK、mapping、PR 标题和正文、仓库与分支、合并提交的两个父节点，以及候选版本相对线上快照的递进关系。
2. **第一次提交：正式发布版本。**`release_version.py prepare` 用保存的快照和 PR 文案回写 `gradle.properties`、`build-logic/release-notes.txt`，结果必须与候选元数据一致。由专用 App 提交到 `release`，例如 `:bookmark: 发布7.1.1版本（versionCode 95）`。重跑时 `release_verify.py commit` 核对父提交、标题、版本与文案后复用，不再生成另一份正式版本提交。
3. **发布掌邮官网。**`publish_update_service.py publish` 读取候选 artifact 里的**同一份 arm64 `.Apk`**；为兼容既有官网上传接口，multipart 文件名仍使用小写 `.apk`，文件内容不变，也不会另建一份 APK。上传前，公开版本 JSON 必须仍与候选检查时保存的线上 code/name 一致，且本次 code 恰好连续；上传后重新下载校验 SHA256，再写入 `apk_url`、`update_content`、`version_code`、`version_name`。`RELEASE_TOKEN` 只用于上传和写入。若失败重跑时线上已是同一 code，只有版本名、文案和 APK 内容也完全一致才视为已完成。
4. **创建 GitHub Release。**标题和 tag 都为 `vX.Y.Z-versionCode`，目标固定为**第一次正式版本提交**，正文取 PR 的 Android 文案，附件为同一份 arm64 `.Apk` 和 mapping。若同名 Release 已存在，`release_verify.py github-release` 会核对 tag、目标提交、标题、正文、附件名称和 SHA256；全部一致才复用。应用内的 GitHub Release 更新兜底也识别 `.Apk` 附件。
5. **第二次提交：下一开发版本。**官网和 GitHub Release 均成功后，`release_version.py bump` 要求当前仍是本次正式版，再将 code 加 1、版本名的 z 位加 1 并追加 `-alpha`，仅提交 `gradle.properties`，更新文案保持已发布内容。例如 `:bookmark: 预备7.1.2-alpha版本（versionCode 96）`。重跑时 `release_verify.py next` 核对它是正式版提交的直接子节点、标题和版本值正确、没有夹带其他配置修改。
6. **同步 develop。**先确认 `release` 仍在第二次提交。若 `develop` 已经包含该提交，检查下一版号后结束；若它仍是 `release` 的祖先，直接快进，不产生第三次 CI 提交；若已有新开发提交，尝试正常合并并核对下一版号，遇到冲突或版本不一致即停止。同步使用专用 GitHub App，`develop` 已允许该 App 绕过普通 PR 要求。
7. **最后补传 Bugly mapping（可选）。**前六步全部成功后，`publish_bugly_mapping.py` 从 [Bugly 官网](https://bugly.qq.com/v2/sdk?id=d796e9d7-0423-422f-9eb9-63b6e16ef4f9) 下载 3.3.5 上传工具，校验固定 SHA256。再次核对候选产物的来源和哈希，将 GitHub Release 中的同一份 ARM64 mapping 上传到 `com.mredrock.cyxbs`，版本名取候选元数据中的正式版，例如 `7.1.1`，不读取此时工作区内的 `7.1.2-alpha`。SDK 未设置构建号，因此上传不传 `buildNo`。Java 环境准备和上传均设置 `continue-on-error: true`；缺少密钥、工具下载或哈希异常、上传失败、超时均只产生中文警告，不影响官网、GitHub Release、版本提交和 develop 同步。工具退出码为 0 时还必须含最终成功提示，才能判定上传成功；日志中的 App ID、App Key 会脱敏。

## 失败时怎么处理

| 失败位置或情况 | 当前处理 | 发版者需要做什么 |
| --- | --- | --- |
| PR 检查失败 | 不提交到 `release` 或 `develop`，后续检查跳过。 | 查看失败 job 的中文错误与原始日志，修改 PR 内容或代码并等待重跑。 |
| 合并后找不到候选产物，或产物与合并 PR 不符 | 发布立即停止，**不会重新构建 APK**。 | 核对原 PR head、候选 CI 和 artifact 保留状态；不能直接拿其他 APK 替代。 |
| 第一次正式版本提交成功，但官网或 GitHub 发布失败 | 已提交的正式版本保留；第二次提交和 develop 同步尚未进行。 | 排查失败原因后，重跑**原合并提交**的 `Android Release Publish`，由校验逻辑复用该提交和候选 APK。 |
| GitHub Release 已存在，但 tag、目标提交、正文、`.Apk` 附件或哈希不符 | `verify_github_release` 报错停止；**不会自动覆盖、删除或替换**已存在的 Release，也不会继续下一版提交与同步。 | 先核对该 Release 是否已经对外发布及差异来源；由维护者处理冲突后重跑原合并提交。不要直接用同一 code 新开 PR 覆盖。 |
| 官网已是同一 code | 仅当 name、文案和从官网重新下载的 APK 哈希都一致时安全复用；否则报错。 | 核对线上记录和候选产物；差异未查明前不要覆盖线上信息。 |
| 第二次提交或 develop 同步失败 | 已成功的官网、GitHub Release 和正式版本提交保留；重跑会校验并复用已有提交。 | 查看分支是否出现新提交或合并冲突，处理后重跑原合并提交。 |
| 最后的 Bugly mapping 补传失败 | Actions 日志和摘要显示中文警告，`publish` 仍成功；不回滚已完成的发版。 | 检查上传密钥、工具下载及上传日志，可从本次 GitHub Release 下载 mapping 后手动补传，无需重新打包或再次发布 APK。 |

## 配置与维护

- GitHub Actions Variable `RELEASE_APP_CLIENT_ID` 和 Secret `RELEASE_APP_PRIVATE_KEY` 用于签发组织专用 App 的短期令牌；无需个人 `RELEASE_GITHUB_TOKEN`。`RELEASE_TOKEN` 只供掌邮官网写入。正式包构建还依赖仓库现有的签名、第三方服务相关 Secrets，以及 `KEY_CYXBS_URL`。公开版本 JSON 的读取不需要 token。
- Bugly 补传复用 Secret `BUGLY_APP_ID`，需新增同一 Bugly 应用的 Secret `BUGLY_APP_KEY`（Bugly 应用设置中的 App Key）。密钥仅用于合并后最后的上传步骤；不影响 PR 检查，未配置时也不阻碍核心发布。工具使用已核实的官方 3.3.5 JAR，SHA256 为 `351273b825254d2c2a83bcb5761ef908b1a1b278f54ee018d9555b5381e15f68`；升级工具时需同步核对命令参数、哈希和成功日志。
- 模拟器每次运行时通过 `sdkmanager --list --channel=0` 查询稳定通道，自动选择最新正式 Android API，并使用对应的 **Google APIs、x86_64** 镜像；排除 Runner 已安装的预览包、命名预览和扩展 SDK。SDK 查询失败或最新 API 尚无对应镜像时，以中文错误停止检查，不降级到旧版。实际 API 会记录到 Actions 日志和摘要中，新版安装、启动或弹窗不兼容也会阻止检查通过。稳定通道参数见 [SDK 官方文档](https://developer.android.com/tools/sdkmanager)。
- 本地脚本测试：`PYTHONPATH=.github/scripts python3 -m unittest discover -s .github/scripts/tests -p 'test_*.py'`。有本地签名配置时，可用 `./gradlew :cyxbs-applications:pro:assembleRelease -Pcyxbs.ciReleaseX86_64=true` 复现模拟器测试包构建。
- 本地可以复用同一弹窗检测脚本。先启动模拟器，通过 `adb devices` 确认序列号，再执行下方命令；Apple Silicon 使用 CI 的 arm64 正式 `.Apk`，Intel/x86_64 模拟器使用临时测试包并省略 `--abi`。本地 ARM 检测与 CI 的 x86_64 检测共用 Intent 和断言，CI 默认 ABI 约束仍为 x86_64。

  ```bash
  ANDROID_SERIAL=emulator-5556 PATH="$HOME/Library/Android/sdk/platform-tools:$PATH" \
    python3 .github/scripts/verify_release_update_dialog.py \
    --apk /path/to/CyxbsMobile-vX.Y.Z-code.Apk --abi arm64-v8a
  ```

- 正式候选 APK 和 mapping 按仓库的 GitHub Actions artifact 保留策略保存，供合并后的工作流复用。`release_version.py` 负责版本状态转换，`release_verify.py` 负责候选产物和提交核验，`publish_update_service.py` 负责官网上传，`publish_bugly_mapping.py` 负责最后的可选 Bugly 补传，`verify_release_update_dialog.py` 负责模拟器检测。
