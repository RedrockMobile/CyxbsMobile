# 掌上重邮 CI 总览

[项目介绍与编译指南](../README.md) · [移动端发版指南](RELEASE.md) · [CI 缓存复用设计](CI_CACHE.md) · [查看 GitHub Actions 运行记录](https://github.com/RedrockMobile/CyxbsMobile/actions)

## 什么时候会触发 CI

```mermaid
flowchart LR
    PR["发起或更新 PR"] -->|目标为 develop 或 alpha/*| DAILY["生成下载包<br/>并行测试 Android 和 iOS"]
    PR -->|develop → release 且标题为 sync-release| SYNC["审批后只同步合并记录"]
    PR -->|目标为 release 且标题含版本号| RC["按标题选择平台<br/>生成候选包并测试"]
    DAILY -->|PR 已勾选内测或外测并合入 develop 后| DT["Xcode Cloud 构建并上传 TestFlight 包"]
    RC -->|develop 含 iOS| TF["检查能否复用 TestFlight 包"]
    PUSH["推送到 develop"] --> WEB["部署 GitHub Pages"]
    PUSH --> CACHE["检查共享缓存，按需预热 Android 或 iOS"]
    CLOSE["PR 合入或关闭"] --> CLEAN["清理该 PR 的缓存"]
    MERGE["develop 合入 release"] -->|含 Android| APK["发布到官网和 GitHub Release"]
    MERGE -->|含 iOS| STORE["提交 App Store 审核"]
    STORE -.-> RESULT["提审后每隔 60 分钟查审核结果，结束时通知作者和合并人"]
```

| 工作流 | 触发条件 | 用途 |
| --- | --- | --- |
| [Development PR CI](workflows/main.yml) | 向 `develop` 或 `alpha/*` 发起 PR、追加提交、重新打开 PR，或手动运行 | 生成下载包，汇总双端测试结果 |
| [CI Security Review](workflows/ci-security-review.yml) | 创建、更新、重开 PR、更换目标分支或收到评审信号 | 标记 CI 改动，维护安全提醒和当前提交的审批状态 |
| [CI Approval Event](workflows/ci-approval-event.yml) | 提交或撤销 PR 评审 | 只传 PR 编号，通知受信工作流复核 |
| [CI Team Approval](workflows/ci-team-approval.yml) | CI 改动需要核对团队审批 | 在受保护的 `release` 查询成员身份和当前提交的评审记录 |
| [Shared Build Cache](workflows/shared-cache.yml) | 推送到 `develop` 或手动运行 | 检查共享缓存，按需预热，成功后清理旧快照 |
| [Clean PR Caches](workflows/pr-cache-cleanup.yml) | 日常或发版 PR 关闭（含合入） | 仅清理该 PR 的缓存，保留构建附件 |
| [Retry Unassigned Jobs](workflows/retry-unassigned.yml) | 日常 PR、发版 PR、共享缓存预热、PR 缓存清理、Web 部署或 iOS 审核查询失败 | 仅托管机器分配失败时，自动重跑受影响的任务和下游任务，最多重试 5 次 |
| [ios-daily.yml](workflows/ios-daily.yml) | 推送到 `develop`，按合入提交查找本仓库日常 PR（跳过直接推送和 `sync/ios-fix/*` 同步） | 合入前勾选内测或外测才会触发 Xcode Cloud 归档，按勾选范围分发同一个 Build |
| [ios-release-internal.yml](workflows/ios-release-internal.yml) | iOS 发版候选检查通过后发布勾选入口，有写权限的成员勾选后启动 | 合入前复用或归档，仅加内部测试组 |
| [ios-symbols.yml](workflows/ios-symbols.yml) | 日常、正式或补发归档成功后 | 核对主应用 UUID，暂存 dSYM 并独立上传到 Bugly |
| [android-test.yml](workflows/android-test.yml) | 由日常或发版工作流调用 | 在 Android 模拟器上检查线上更新并执行 UI 测试 |
| [ios-test.yml](workflows/ios-test.yml) | 由日常或发版工作流调用 | 在 iPhone 模拟器上执行 UI 测试 |
| [release-candidate.yml](workflows/release-candidate.yml) | 向 `release` 发起 PR、追加提交、重新打开、编辑 PR 或将草稿标为就绪 | 校验文案，按需生成 Android 包、核对 iOS 日常包 |
| [android-sign.yml](workflows/android-sign.yml) | 候选工作流请求 `release` 分支签名 | 校验成员、提交和附件，在独立机器为双包签名 |
| [release-publish.yml](workflows/release-publish.yml) | 推送到 `release` 或从该分支手动恢复 | 推送时按合入提交选择同步或发布平台。手动入口只[恢复已有 iOS 归档并提审](RELEASE_TROUBLESHOOTING.md#恢复已有的-ios-归档) |
| [release-sync.yml](workflows/release-sync.yml) | `sync-release` 合入，或 iOS 单端发布工作流调用 | 将合并提交同步回 `develop`，不改版本 |
| [android-publish.yml](workflows/android-publish.yml) | 发布入口选中 Android | 复用正式 APK，发布并回写版本 |
| [ios-publish.yml](workflows/ios-publish.yml) | 发布入口选中 iOS | 复用匹配的日常包，或按标题重新归档并提审。Cloud 归档失败时自动建修复分支。补发与同步到 `develop` 并行 |
| [ios-fix-branch.yml](workflows/ios-fix-branch.yml) | 在原 PR 勾选创建修复分支 | 验证操作者写权限和拒审记录，从原归档 SHA 创建修复分支，如 `ios-fix/pr42_7.0.0_94` |
| [ios-review.yml](workflows/ios-review.yml) | 提审成功、勾选失败评论或在 `develop` [手动补查](RELEASE_TROUBLESHOOTING.md#手动补查-ios-审核结果) | 在同一条运行记录中每隔 60 分钟查询 Apple。补查跳过首次等待，通过后补充文案和 dSYM |
| [deploy-compose-wasm.yml](workflows/deploy-compose-wasm.yml) | 推送到 `develop` 或手动运行 | 每次独立构建 Compose Wasm 并部署到 [GitHub Pages](https://redrockmobile.github.io/CyxbsMobile/)，不读写 Actions 的 Gradle 缓存 |

日常和发版 PR 都没有按文件路径过滤。同一个 PR 触发新一轮检查时，GitHub 会取消上一轮尚未完成的检查。修改发版 PR 的标题或正文也会触发重跑。

仅当任务尚未执行任何步骤，且 GitHub 明确标注未分配到托管机器时，CI 才会在原工作流结束后立即重新申请机器。每次申请仍需排队，最多重试 5 次，含首次执行共 6 次。人工重跑也计入尝试次数。

重跑前会复核运行状态。已关闭或更新的 PR 跳过检查，重新打开的 PR 跳过缓存清理。共享缓存和 Web 仅重跑 `develop` 最新提交的最新运行。iOS 审核按原构建继续跟踪，不重新提审。手动取消、编译错误和业务用例失败不会触发重试。多项未分配且另有业务失败时，请在 Actions 中单独重跑对应任务。

## CI 安全审查

PR 改动 `.github/workflows/`、`.github/actions/`、`.github/scripts/`、`.github/mock-test/` 或正式 iOS 工程的 `ci_scripts/` 时，机器人会添加红色 **CI 安全审查** 标签。撤回全部相关改动后，机器人会移除标签并更新原评论。

| 合入 `develop` 或 `release` 的 PR | CI 安全审批 |
| --- | --- |
| 无 CI 改动 | 自动通过 |
| `multiplatform` 成员修改 CI | 提醒，团队身份核验通过即可 |
| 非成员修改 CI | 至少 2 名不同的团队成员在 Files changed → Review changes → Approve 批准当前提交，同一人只计一次 |

追加提交需要重新审批。撤销批准或要求修改后会重新核对。若复核未触发，在 Actions → CI Team Approval → Run workflow 中选择 `release`，输入 PR 编号。此操作只重新读取实际审批记录。原有的 CI、审批数量和绕过规则照常适用。

安全提醒通过 GitHub API 读取变更，只分析代码里引用的 Secret 名称和环境变量映射，不读取或展示对应的密钥值。评论会单独列出被修改的工作流原有的其他凭据名称。动态引用、整组传递、间接调用和缺失的差异都需要人工核对。

团队核验在受保护的 `release` 上运行，使用 `github-release-app` 环境签发的成员只读令牌。核验任务只接收 PR 编号，自行读取作者、改动和评审记录，不执行 PR 中的代码。

同仓库 PR 的任务可能在合入前就使用仓库级密钥，例如飞书通知。审查人应核对带密钥的任务会执行哪些代码，检查日志、缓存、附件和外部请求，尤其注意修改了工作流权限或发布环境的 PR。

## 日常 PR

在本仓库的 `develop` PR 评论或 Actions 摘要中找到 **构建产物**，即可下载 Android test 真机包。每次推送更新同一条评论。表中大小按原文件计算，1 MB = 1,000,000 字节，保留两位小数。iOS 统计整个模拟器 `.app`，包含 Widget，真机下载大小以 App Store 为准。

```mermaid
flowchart TD
    PR["日常 PR 或手动运行"] --> APK["Android / Build Download APK (test)<br/>ARM64 真机包"]
    PR --> START["Notify CI Start"]
    PR -->|符合条件的 develop PR| REQUEST["iOS / Post TestFlight Request"]
    PR --> ANDROID["Android / Build Release APK (pro)"]
    PR --> IOS["iOS / Build and Test Release Simulator App"]
    APK --> UPLOAD["上传下载包，保留 15 天"]
    ANDROID --> AT["3 组并行测试"]
    IOS --> IT["停止 Gradle 后，用一台模拟器串行测试全部场景"]
    UPLOAD --> RESULT["Check PR Results<br/>汇总下载包和双端测试"]
    RESULT -->|通过且合入 develop| ASK{"iOS / Check TestFlight Request<br/>合入前已勾选内测或外测？"}
    ASK -->|否| END["不启动 Cloud"]
    ASK -->|是| CLOUD["iOS / Archive for TestFlight<br/>Xcode Cloud 真机归档、签名、上传"]
    CLOUD --> BUILD["核对上传结果并保留 Build 记录"]
    BUILD --> SYMBOLS["暂存 dSYM 并上传到 Bugly"]
    BUILD --> LATEST{"仍是 develop 最新提交？"}
    LATEST -->|否| STOP["跳过旧包分发"]
    LATEST -->|是，勾选内测| INTERNAL["加入内部测试组"]
    LATEST -->|是，勾选外测| TF["加入外部测试组，按 Apple 状态申请审核"]
    AT --> RESULT
    IT --> RESULT
    RESULT --> LARK["飞书通知结果及可用的下载链接"]
```

GitHub 并行生成 Android 下载包、运行 Android 和 iOS 模拟器测试。日常 PR 检查不需要 Apple 密钥。有写权限的成员可在合入 `develop` 前在机器人评论中勾选 **发起 TestFlight 内测** 或 **发起 TestFlight 外测**。两项都选时只归档一次，内外测共用同一个 Build。两项都不选时不打包。直接推送、关闭未合入、`alpha/*`、fork 和手动运行都不触发日常上传。配置见 [iOS 发布配置](#ios-发布配置)。

内测只向 App Store Connect 内部测试组分发，外测邀请链接可供测试员自行加入。**临近发版时，必须等 `release` 发版 PR 合入并成功提交 App Store 审核后，才能勾选外测。**提前申请 TestFlight 外测可能导致正式版无法并行送审，延误发版。

连续合入时，已启动的 Cloud 归档会继续执行。CI 只分发最新提交。分发失败时，只需重跑 `iOS / Distribute via TestFlight` 中对应的 `internal` 或 `external` 任务。

成员可以从 PR 评论、飞书消息或 Actions 运行页的 **Artifacts** 直接下载真机包。文件名末尾是打包完成时的北京时间，例如 `CyxbsMobile-test-20261219-1550.apk`。日常 CI 用同一份测试证书签名 `pro` ARM64 包和独立测试 APK。这两个包通过临时附件 `android-ui` 传给模拟器，保留 1 天。

下载包构建或双端自动化测试失败、跳过或取消时，`Check PR Results` 会失败。飞书通知和 TestFlight 勾选评论不计入汇总。`develop` 要求该检查通过后才能合入，仓库管理员可绕过。发布 App 也保留绕过权限，用于自动回写。

## 发版 PR

```mermaid
flowchart TD
    PR["develop、release-test 或 ios-fix → release"] --> SOURCE["Check Release Eligibility<br/>检查来源分支和草稿状态"]
    SOURCE -->|仅 develop，标题 sync-release| SYNC["只同步代码，等待审批"]
    SOURCE -->|发版| TITLE["Check Release Title<br/>校验标题"]
    SOURCE -->|发版| BODY["Check Release Notes<br/>校验所选平台的文案"]
    TITLE --> NOTES["按标题选择平台"]
    BODY --> NOTES
    NOTES -->|含 Android| VERSION["Android / Check Release Version"]
    VERSION --> COMPILE["Android / Compile Candidate<br/>Gradle 编译一次，使用测试证书"]
    COMPILE --> REQUEST["Android / Request Signature"]
    REQUEST --> SIGN["release 独立签名<br/>核对身份、提交和双包"]
    SIGN --> ARM["Android / Build Release APK<br/>含同签名的 UI 测试 APK"]
    ARM --> FILES["Android / Check Release Artifacts<br/>校验正式 APK、mapping 和 AppNav.md"]
    ARM --> AT["Android 3 组并行测试"]
    NOTES -->|含 iOS| IT["iOS / Build Release Simulator App<br/>2 组并行测试"]
    FILES --> CHECK{"所选平台检查通过？"}
    AT --> ANDROID_RESULT["Android / Check Test Results"] --> CHECK
    NOTES -->|develop 且含 iOS| TF["iOS / Check Release Build Reuse<br/>检查能否复用 TestFlight 包"]
    IT --> IOS_RESULT["iOS / Check Test Results"] --> CHECK
    TF --> CHECK
    CHECK --> REPORT["Post Release Summary<br/>更新发版确认评论"]
    SYNC --> GATE["Check Merge Eligibility<br/>核对来源及所选平台的结果"]
    CHECK --> GATE
    SYNC --> REPORT
```

双端发版时，GitHub 并行运行 Android 检查和 iOS 模拟器测试。PR 检查不使用 Apple 密钥。模拟器按发版标题测试。版本相同才等待当前提交的日常归档，无需等待外测审核。PR 评论会列出可复用的 Build 或需要归档的原因。归档记录与来源不符时，检查失败。

只有 `develop → release` 且包含 iOS 的 PR 才会运行 `iOS / Check Release Build Reuse`。没有可复用的包时，CI 会记录合入后重新打包的计划，检查也能通过。iOS 补发和 `release-test` 联调会跳过这项检查。如果发版范围包含 iOS，模拟器测试就会照常运行。`Check Merge Eligibility` 会阻止联调分支合入。

标题决定发版平台。`Check Release Notes` 分别校验所选平台的文案，缺少任一必填段就停止。填写示例见[填写发版 PR](RELEASE.md#填写发版-pr)。

双端发版时，GitHub Release 先展示 Android 文案。iOS 通过审核后，CI 上传 dSYM，再将提审记录中的 iOS 文案追加到同一条 Release。仅发 iOS 时，审核通过后才创建 Release。官网和更新 JSON 只写 Android 正文，Android 通过 GitHub API 查更新时只读取 `## Android` 段。

### 发版内测

仅本仓库 `develop → release` 且包含 iOS 的正式 PR 可用。检查通过后，有写权限的成员可以在合入前勾选。内测不触发外测申请或正式提审。

```mermaid
flowchart TD
    CLICK["勾选发版内测"] --> CHECK["核对操作者、提交、版本和最新候选检查"]
    CHECK --> REUSE{"有可复用的日常包或本次内测包？"}
    REUSE -->|有| VERIFY["再次确认 PR 和勾选仍然有效"]
    REUSE -->|无| BUILD["固定提交和版本，Cloud 归档并保存记录"] --> VERIFY
    VERIFY -->|有效| GROUP["加入内部测试组"]
    VERIFY -->|提交或版本已变| STOP["停止分发，等新检查通过后重新勾选"]
```

勾选事件在受保护的 `develop` 上运行。核验任务可创建标签，无法读取 Apple 私钥。归档与加组任务只读仓库，Apple 凭据仅传给调用 Apple 的步骤。内测标签为 `ios-release-pr-<PR号>-internal-<提交SHA>-<版本>-<构建号>`。

更改代码、版本或构建号后，旧授权失效。GitHub 在下一次轮询时停止等待，Cloud 可能继续计费，已经分发的包不会撤回。只改文案保留勾选。合入时若同一提交正在归档，正式流程会等待并优先复用有效记录。内测未启动或无有效记录时，正式发版按原流程打包。

## 合入后发布

```mermaid
flowchart TD
    MERGE["推送到 release"] --> A["按合入 SHA 核对 PR 来源和标题"]
    A -->|sync-release| SYNC["同步 release 合并提交到 develop"]
    A -->|含 Android| APK["核对并复用 ARM64 正式包"]
    APK --> SITE["生成 GitHub 更新清单，再上传官网"]
    SITE -->|不论官网结果| GH["发布 GitHub Release"]
    SITE -.->|官网失败| WARN["在 PR 提醒作者和合并人，保留失败状态"]
    GH --> NEXT["写入下一开发版本并同步 develop"]
    NEXT --> BUGLY["补传 Bugly mapping"]
    NEXT -.->|推送到 develop| WEB["部署 GitHub Pages"]
    A -->|常规发版含 iOS| MATCH{"同提交、同版本的日常包仍有效？"}
    MATCH -->|是| BUILD["核对并复用 TestFlight 的 Build ID"]
    MATCH -->|否| ARCHIVE["Cloud 按固定标签归档，不分发外测"]
    BUILD --> REVIEW["写入更新文案并提交 Apple 审核"]
    A -->|ios-fix| FIX["核对归档失败或拒审记录和修复提交"] --> ARCHIVE --> REVIEW
    ARCHIVE -->|Cloud 报告失败| BRANCH["保留或创建 ios-fix 分支，在原 PR 通知作者和合并人"]
    ARCHIVE -->|GitHub 等待超时| WAIT["在原 PR 查看恢复参数，等 Cloud 成功"]
    WAIT --> RESUME["手动运行 Release Publish<br/>核验原 PR 和 Cloud 构建号"]
    RESUME --> REVIEW
    RESUME --> DSYM
    ARCHIVE -->|成功| DSYM["暂存新包 dSYM 并上传到 Bugly"]
    FIX --> SYNC
    A -->|常规发版仅 iOS| SYNC
    SYNC -->|冲突| MANUAL["从 release 合并提交创建独立同步分支，提醒作者和合并人处理冲突"]
    SYNC -.->|推送到 develop| WEB
    REVIEW --> STORE["审核通过后自动上架"]
    REVIEW -.-> DELAY["等待 60 分钟"]
    DELAY --> POLL["查询审核结果"]
    RETRY_REVIEW["勾选失败评论或手动补查"] --> POLL
    POLL -->|仍在审核| DELAY
    DELAY -.->|调度失败| GUIDE["查看发版排障 · 手动补查"]
    POLL -.->|请求失败| GUIDE
    POLL -->|通过| SYMBOLS["立即上传 dSYM 到 GitHub Release<br/>失败后每隔 10 秒重试，最多重试 3 次"]
    POLL -->|被拒、撤回、换包或查满 168 次| COMMENT["在原 PR 提醒作者和合并人"]
    SYMBOLS -->|成功或次数用尽| COMMENT
```

合入后由目标分支的 `push` 触发。CI 按本次提交查找同仓库已合入的 PR，双端发版时并行执行。`sync-release` 只同步合并记录。关闭未合入的 PR 不触发发布。

发布环境只允许指定的受保护分支。不要给 `refs/pull/*/merge` 开放密钥。

- **iOS 归档中断**时，按[归档失败流程图](RELEASE_TROUBLESHOOTING.md#ios-归档失败)选择复用、重跑或修复。
- **Apple 审核被拒**时，按[拒审处理流程图](RELEASE_TROUBLESHOOTING.md#ios-拒审后补发)判断是否需要换包。拒审期间暂停 `develop` 的 iOS 归档、内外测分发和提审。
- **补发后同步到 develop 冲突**时，按[同步冲突处理流程图](RELEASE_TROUBLESHOOTING.md#ios-修复同步冲突)解决冲突。Cloud 补发继续运行。

`release` 上的 `iOS / Track App Store Review` 登记 Build，触发一次 `develop` 上的 `iOS App Store Review`。自动跟踪期间只产生一条运行记录。每个构建独立等待，只有仍待审的构建才进入下一轮。

手动补查会新开一条运行记录，立即查询。仍待审时，从这次补查结束后重新计时，旧任务失效。查询 Apple 失败时，间隔 10 秒重试，最多共 3 次尝试，合计消耗一轮。每个 Build 自动和手动共用 168 次上限，超过 30 天的登记记录退出自动跟踪。手动在 Apple 后台重新提交后，请在后台跟进结果。

在 Actions 中，[`block_1` 到 `block_14`](workflows/ios-review-track.yml) 各包含 [12 轮](workflows/ios-review-block.yml) [等待和查询](workflows/ios-review-round.yml)。审核结束后剩余任务显示为跳过。

| 阶段 | 次数用完后的处理 |
| --- | --- |
| 查 Apple 审核，最多 168 次 | 在原 PR 提醒人工跟进，不撤回 Apple 提审 |
| 审核通过后立即上传符号，同一任务内最多重试 3 次 | 不再按小时重试，提示从原归档任务[手动补传](RELEASE_TROUBLESHOOTING.md#发布任务失败) |

归档时，Actions 按 Build ID 暂存主应用 dSYM，保留期设为 90 天。复用 TestFlight 包时读取原日常归档。公开仓库的 Actions 附件在审核期间也可供有读取权限的成员下载。

每次推送到 `develop` 都会触发 Web 部署，包括日常 PR 合入和 Android 发布后的版本同步。部署工作流先用 Gradle 构建 Wasm，再将构建结果上传到 GitHub Pages。

## 双端自动化测试

每端只构建一次。Android 三组始终并行，iOS 日常 PR 串行执行，发版 PR 分两组并行执行。

```mermaid
flowchart LR
    subgraph Android
        A["pro ARM64 Release<br/>+ UI 测试 APK"] --> U["线上更新弹窗和下载"]
        A --> AC["登录、重登与课表"]
        A --> AS["清单、事务与离线同步"]
    end
    subgraph iOS
        I["Release 模拟器应用<br/>+ XCUITest"] -->|日常 PR| ALL["登录、重登与课表"]
        ALL -->|沿用登录状态| NEXT["清单、事务与离线同步"]
        I -->|发版 PR| IC["登录、重登与课表"]
        I -->|发版 PR| IS["登录、清单、事务与离线同步"]
    end
```

| 平台 | 运行环境 | 构建产物如何复用 |
| --- | --- | --- |
| Android | Ubuntu，Medium Phone（1080×2400，420 dpi），Google APIs 16 KB x86_64 镜像 | 每组下载同一份 ARM64 包，[UI Automator](mock-test/android/src/main/kotlin/com/cyxbs/ci/mock/AppFlowTest.kt) 使用配套测试 APK |
| iOS | GitHub macOS，正式工程的 `CyxbsMockTests` Scheme | 日常 PR 在构建机上直接复用应用、[测试程序](../cyxbs-applications/pro/iosApp/CyxbsMobile2019_iOSUITests/) 和 `xctestrun`。发版 PR 的两台测试机通过 `ios-ui` 附件复用产物，保留 1 天 |

CI 将临时模拟器的系统语言设为简体中文，地区设为中国。Android 的 16 KB 兼容提示同时支持中英文。收起课表时，Android 使用系统返回并等待底栏停稳，iOS 从标题栏下拉并确认首页清单标题重新出现。

仅 Android 更新组访问线上更新接口。其他组从首次登录开始，各自启动[临时 HTTP 后端](mock-test/run.py)，共用[课表数据](mock-test/fixtures/course.json)。iOS 模拟器注入本地后端地址时跳过阿里云 HTTPDNS，真机和普通模拟器构建保留线上解析。关联操作在同一设备上按顺序执行。

| 场景 | 检查内容 |
| --- | --- |
| 课表 | 整学期抽查，第 1–16 周逐周对照课程、教室、星期、首尾节次，核对同名不同教师、完全和部分重叠 |
| 事务 | 在空闲日随机选取同一半天的起止节次，长按拖动、新建、编辑、关联清单，核对两处显示并删除 |
| 清单 | 新增、编辑标题与备注、完成、恢复、删除 |
| 离线与合并 | 最后单独运行。日程接口不可用时新增，恢复后检查补传。模拟远端改备注和本地改标题，重启后核对后端和页面是否同时保留两次修改 |

新增用例时，按文字、无障碍描述或 Compose `testTag` 定位控件，找不到就让测试失败。滑动和长按以实际控件或课表的星期、节次为参照。只有点弹窗外部关闭时可以用坐标，点击前须确认落点在屏幕内、弹窗实际边界外。

Android 首次离线新增会切换模拟器飞行模式，恢复网络后在原进程检查补传。iOS 通过临时后端返回 503 模拟服务中断，恢复后重启应用检查补传。

复现失败时，在下方运行命令末尾加上日志中 `UI seed=` 对应的值，例如 `--seed 5`。种子只控制拖动选区，运行时的日期取自模拟器。

Android 模拟器用例失败后，到 Actions 运行页的 **Artifacts → android-emulator-failure-分组名** 下载诊断附件，保留 7 天。日常和发版 PR 共用这套采集流程。

| 文件 | 排查用途 |
| --- | --- |
| `stage.txt` | `update` 表示线上更新或下载检查失败，`courses` 和 `schedules` 分别对应课表和日程 |
| `screenshot.png`、`hierarchy.xml` | 对照屏幕和控件树查看是否有系统弹窗。三组都优先保存断言失败时的画面 |
| `foreground.txt`、`exit-info.txt` | 确认前台 Activity、窗口焦点和应用进程退出原因 |
| `logcat.txt` | 从安装前记录应用异常、系统崩溃和进程切换。用 `crash` 标签查看 CrashMonitor 捕获的 Error 日志 |

模拟器启动失败或 adb 断开时，可能只有部分文件。此时先查看 Actions 中模拟器步骤的日志。

iOS 用 `build-for-testing` 编译一次 Release 应用和 UI 测试包，再用 `test-without-building` 运行测试。本地和 GitHub CI 的模拟器都只编译 ARM64。真机归档使用 Xcode Cloud 的环境和依赖，不读取 GitHub 缓存。

日常 CI 在构建机上执行 `./gradlew --stop`，再启动一台模拟器，使用 `--suite all` 和同一个 Mock 后端跑完全程。课表测试后直接进入清单，不重装应用。业务用例失败时停止后续场景并保存现场。Actions 摘要列出编译守护进程退出前后的内存占用、模拟器启动和测试耗时、每 10 秒采样的系统内存及交换空间峰值。

日常和发版 PR 的 Actions 摘要列出 Gradle 总耗时、Kotlin/Native 链接耗时、模拟器 Kotlin 编译任务和 Xcode 编译缓存的命中情况。到 **Artifacts** 下载构建日志 `ios-simulator-build`。日常测试日志为 `ios-simulator-all`，发版测试日志为 `ios-simulator-courses`、`ios-simulator-schedules`，均保留 7 天。构建失败时只上传已生成的部分。

| 文件 | 排查用途 |
| --- | --- |
| `gradle-profile/profile-*.html` | 解压后打开 **Task Execution**，按任务查看耗时和复用状态。并行任务的耗时不能直接相加。 |
| `ios-build.log` | 查看 Xcode 耗时和 Gradle 详细日志。搜索任务名，对比两次构建的 `Build cache key`，或查看 `Caching disabled for task` 后的原因。 |
| `ios-test.log` | 查看 XCUITest 执行结果。发生恢复时包含两轮日志。 |
| `ios-failure/` | 查看失败时的模拟器截图和应用 UI 层级。采集超时或应用已退出时，附件可能不完整，先在 `ios-test.log` 搜索「iOS UI 测试原始失败」。 |
| `ios-startup-failure/` | 查看恢复前的截图、UI 层级和已采集的线程堆栈。恢复成功后仍会上传。 |
| `ios-hang/<时间戳>-<进程号>/threads.txt` | 测试日志连续 30 秒没有新增内容时，对当前模拟器的掌上重邮进程采样 2 秒。搜索 `com.apple.main-thread` 查看主线程调用栈。 |
| `ios-hang/<时间戳>-<进程号>/system.log` | 查看采样时近两分钟的应用和系统启动、退出日志，以及采集命令报错。 |

首次启动到显示隐私确认按钮之间超时，CI 会先保存现场，再重启 App 复跑本组一次。首次看到按钮后，包括登录、退出重登和业务用例，都按原结果判定。

接入临时后端的 iOS 模拟器关闭 Bugly 卡顿监控，由宿主机采集线程堆栈，保留崩溃和 Kotlin 异常上报。每段停顿只采一次，测试通过时只保留恢复前的采样。日志停顿也可能由模拟器负载引起，不能单凭采样判断应用死锁。应用进程尚未启动或已经退出时无法采样。

### 构建缓存

日常和发版 PR 复用 `develop` 的只读 Gradle 依赖。新增依赖保存在当前 PR 的可写目录，没有共享缓存时 PR 可独立构建。PR 合入或关闭后只清理该 PR 的缓存，保留构建附件。

缓存范围、预热流程和手动刷新见 [CI 缓存复用设计](CI_CACHE.md)。

### 发版候选包检查

发版 PR 只构建一次 `pro`。模拟器、内部群测试和合入后发布共用同一份 ARM64 正式包。独立的 UI 测试 APK 只负责运行用例，与正式包使用同一签名。[校验脚本](scripts/android/verify_test_apks.py) 会先核对版本、来源提交、文案和两个 APK 的 SHA256。若双包临时附件已过期，请从 `Android / Compile Candidate` 重新运行。

| 工作流 | 测试任务 | 发版 PR 对应的检查 |
| --- | --- | --- |
| [android-test.yml](workflows/android-test.yml) | `android_test` | `Android / Check Test Results`，汇总更新、课表和日程三组结果 |
| [ios-test.yml](workflows/ios-test.yml) | `ios_test` | `iOS / Check Test Results`，汇总课表和日程两组结果 |

<details>
<summary>Android 线上更新检查与本地复现</summary>

三组共用一个测试 APK。[更新用例](mock-test/android/src/main/kotlin/com/cyxbs/ci/mock/UpdateFlow.kt) 无需登录或启动临时后端。正式包自行选择线上更新源，测试检查弹窗里的版本名、更新文案和固定提示。点击“立即更新”后，测试监听这次跳转的 `ACTION_VIEW`，确认默认浏览器进入前台，再用实际链接优先通过 IPv4 读取前 4 个字节，检查 ZIP 文件头，不安装旧版。

CI 在最新稳定 Android 主版本中，选择同时提供 SDK 和 `google_apis_ps16k` x86_64 镜像的最高小版本，并在 Actions 摘要中显示所选 API。若该主版本没有对应镜像，检查会失败。

模拟器通过转译运行 ARM64 应用。CI 在安装前核对页大小为 16384 字节，系统支持 `arm64-v8a`，安装后再核对应用实际选用的 ABI。转译测试不能覆盖 ARM64 真机的全部行为。

如果 Android 启动应用时提示 16 KB 不兼容，更新检查会在 GitHub Actions 中发出警告，记录系统列出的库，点击“不再提示”后继续测试。课表和日程组也会独立处理同一个提示。在兼容模式下通过功能测试，不能证明 APK 已适配 16 KB。

在仓库根目录运行以下命令。`ANDROID_SERIAL` 是目标模拟器编号的环境变量。使用同一次发版 CI 的正式 APK 和解压后的 UI 测试 APK。脚本会清空应用数据，请使用独立测试模拟器。

```sh
ANDROID_SERIAL=emulator-5556 python3 .github/mock-test/run.py android --suite update \
  --app-apk /path/to/CyxbsMobile-v7.0.1-95-20261219-1550.Apk --test-apk /path/to/android-ui-test.apk
```

将 `update` 换成 `courses` 或 `schedules` 可分别复现登录和课表、事务和清单。日程组会临时切换模拟器飞行模式。省略 `--suite` 时只运行 Mock 场景。已有本地签名配置时可省略两个 APK 路径，由脚本构建并安装。

</details>

<details>
<summary>iOS 模拟器测试的本地复现</summary>

在仓库根目录安装模拟器依赖，再用 `xcrun simctl list devices available` 查找全新的 iPhone 测试模拟器 UUID。CI 使用 iPhone 17。复跑前请在测试模拟器卸载掌上重邮，确保再次从首次登录开始。

```sh
IS_SIMULATOR=1 sh cyxbs-applications/pro/iosApp/ci_scripts/install_pods.sh
python3 .github/mock-test/run.py ios --destination "id=<iPhone 模拟器 UUID>"
```

分步运行时，测试只需要构建目录中的 `Build/Products`。双端都可用 `--suite courses` 或 `--suite schedules` 选择分组，省略时在同一台模拟器依次跑完。

```sh
destination="id=<iPhone 模拟器 UUID>"
derived_data=$(mktemp -d)
python3 .github/mock-test/run.py ios --action build-for-testing \
  --destination "generic/platform=iOS Simulator" --derived-data "$derived_data" &&
python3 .github/mock-test/run.py ios --action test-without-building --suite courses \
  --destination "$destination" --derived-data "$derived_data"
```

</details>

## 发布配置

| 配置位置 | 内容 |
| --- | --- |
| `release` 分支规则 | 要求来源分支跟上最新 `release`，至少 1 人审批，仅允许 **Create a merge commit** |
| 新工作流的必需检查 | `Check Merge Eligibility`、`Check Release Title`、`Check Release Notes`、`Android / Check Release Version`、`Android / Build Release APK`、`Android / Check Release Artifacts`、`Android / Check Test Results`。iOS 检查汇总到 `Check Merge Eligibility` |
| GitHub App | 用于 Android 发布、版本回写和 iOS 单端回写。发布入口按机器人账号 ID 过滤版本回写提交，App 改名无需修改该判断 |
| 发布 App 凭据 | 仓库变量 `RELEASE_APP_CLIENT_ID` 和 [github-release-app 环境](https://github.com/RedrockMobile/CyxbsMobile/settings/environments)的 Secret `RELEASE_APP_ENV_PRIVATE_KEY` 用于签发短期令牌。环境只放行 `release` 分支，用于核验签名请求、发布和同步。请勿将同名私钥存到仓库级 Secrets |
| 仓库 Secrets | 发版编译只注入客户端使用的 `BUGLY_APP_ID`、`UM_APP_KEY`、`UM_PUSH_SECRET`、`AMAP_APIKEY`。日常编译留空。保留的 Sophix、友盟分享配置暂不注入 |
| `github-android-signing` 环境 | 只放行 `release` 分支。Secrets 为签名文件的单行 Base64 `ANDROID_KEYSTORE_BASE64`、`ANDROID_RELEASE_KEY_ALIAS`、`ANDROID_RELEASE_KEY_PASSWORD`、`ANDROID_RELEASE_STORE_PASSWORD` |
| `github-release-app` 环境 | 官网写入使用 `ANDROID_RELEASE_TOKEN`，可选的 Bugly mapping 上传使用 `ANDROID_BUGLY_APP_KEY` 和仓库的 `BUGLY_APP_ID` |

**切换发布 App 私钥时**，先把新工作流合入 `develop`，再用 `sync-release` 部署并确认自动回写成功。随后在[组织的 Registered GitHub Apps](https://github.com/organizations/RedrockMobile/settings/apps)选择发布 App，在 **Credentials → Key pairs** 撤销旧私钥，再删除仓库 Secret `RELEASE_APP_PRIVATE_KEY`。最后开启 App 的组织成员 **Members / Read-only** 权限，请组织管理员批准安装权限变更。

`develop` 的[必需状态检查规则](https://github.com/RedrockMobile/CyxbsMobile/settings/rules/30027933)保留 GitHub Actions 的 **Check PR Results**，仓库管理员和发布 App 可绕过。原有 PR 审批数量保持不变。

**首次启用 CI 安全审批**时，先合入 `develop`，再用 `sync-release` 同步到 `release`。确认两个分支的 PR 能收到实际提交状态后，分别在原规则中追加 GitHub Actions 的 `CI Security Approval (develop)` 和 `CI Security Approval (release)`。配置必需检查后，等待团队审批才会阻止正常合入。不要把只负责更新标签的任务设为必需检查。

等新工作流合入 `develop` 后，再到 [release 规则集](https://github.com/RedrockMobile/CyxbsMobile/settings/rules/23976526) 替换以下必需检查，来源均选 GitHub Actions。提前切换会让旧工作流一直等待新检查。

| 原检查名 | 新检查名 |
| --- | --- |
| `check_source` | `Check Merge Eligibility` |
| `check_title` | `Check Release Title` |
| `check_notes` | `Check Release Notes` |
| `check_version` | `Android / Check Release Version` |
| `build_release` | `Android / Build Release APK` |
| `check_artifact` | `Android / Check Release Artifacts` |
| `check_update_dialog` | `Android / Check Test Results` |

### Android 签名接入

1. 按上面的私钥切换顺序完成回写验证和成员权限配置。
2. 用含 Android 的 `release-test` PR 验证团队核验、正式签名和模拟器测试。签名工作流会核对 PR 作者、首次触发人和重跑人是否都是 `multiplatform` 的有效成员。
3. 签名验证通过后，删除仓库旧签名配置 `KEY_CYXBS_URL`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`、`RELEASE_STORE_PASSWORD`。官网发布和 Bugly 补传分别验证通过后，删除仓库旧配置 `RELEASE_TOKEN` 和 `BUGLY_APP_KEY`。确认旧任务已退役后，可删除未引用的 `RELEASE_BASE_URL`。

签名机只运行 [release 上的签名代码](workflows/android-sign.yml)，不执行 PR 的 Gradle 脚本。更换工具时，保留线上证书、`official` 渠道和 `pro-release.apk`、`android-ui-test.apk` 两个文件名，再用 `sync-release` 部署。

### iOS 发布配置

| 位置 | 操作 |
| --- | --- |
| [Xcode Cloud](../cyxbs-applications/pro/iosApp/XCODE_CLOUD.md) | 使用手动工作流 `GitHub Actions - iOS Distribution`，分发准备选 App Store Connect，关闭重复触发和自动分发 |
| 手动验证打包 | 在 Xcode Cloud 的 `Manual - iOS Build Check` 中选择任意仓库分支，手动启动 iOS 归档。分发准备选「无」，不发外测、不提审。验证构建也会占用一个 Cloud 构建号 |
| Cloud 工作流环境变量（可选） | 两条工作流可分别在 Environment 设置 `IOS_CLOUD_MAVEN_DOWNLOAD_CONCURRENCY`。包含下载代理的提交默认逐个下载 Maven 依赖，不限制 Gradle 编译并发 |
| [TestFlight](https://developer.apple.com/help/app-store-connect/test-a-beta-version/invite-external-testers/) | 先建内部组，再建外部组，补齐测试资料、审核联系方式和出口合规信息。关闭内外测组自动接收全部构建，按勾选范围添加构建 |
| PR 公开邀请链接 | 日常 PR 的外测评论会展示完整邀请地址。同一外测组可以复用链接。更换链接时，更新[评论模板](scripts/ios/testflight_request.cjs)中的 `publicLink` |
| [个人 API 密钥](https://developer.apple.com/help/app-store-connect/get-started/app-store-connect-api/) | 在「用户和访问」进入有权启动 Cloud、管理内外测和提审的账号，生成个人密钥，妥善保存只能下载一次的 `.p8` |
| 审核等待环境 | **Settings → Environments → github-ios-review-delay** 只允许 `develop`，Wait timer 设为 60 分钟，留空密钥。等待不足 60 分钟时任务会报错，避免连续触发 |
| GitHub 发布环境 | 在 **Settings → Environments → github-ios-distribution** 配置下表。只允许受保护的 `develop` 和 `release` 使用，禁止放行 PR 引用 |

| 类型 | 名称 | 内容 |
| --- | --- | --- |
| Secret | `ASC_KEY_ID` | 个人 API 密钥的 Key ID |
| Secret | `ASC_PRIVATE_KEY` | 含首尾行的完整 `.p8` 内容，禁止提交或缓存 |
| Secret | `BUGLY_IOS_APP_KEY` | Bugly 的 iOS 产品 App Key，仅上传 dSYM 时使用。轮换时更新此 Secret，无需重新打包 |
| Variable | `BUGLY_IOS_APP_ID` | Bugly 的 iOS 产品 App ID，须与正式应用初始化时使用的 ID 一致 |
| Variable | `CYXBS_XCODE_CLOUD_WORKFLOW_ID` | 手动归档工作流 ID |
| Variable | `CYXBS_TESTFLIGHT_INTERNAL_GROUP_ID` | TestFlight 内部测试组 ID，仅勾选内测时使用 |
| Variable | `CYXBS_TESTFLIGHT_BETA_GROUP_ID` | TestFlight 外部测试组 ID |

## 目录结构

```text
.github/
├── workflows/                   # 上表中的工作流
├── actions/                     # 双端构建、缓存复用与发布操作
├── scripts/
│   ├── android/                 # 签名、构建、模拟器环境检查和失败诊断
│   │   └── publish/             # 官网发布、Bugly 上传
│   ├── cache/                   # 缓存输入摘要、预热检查与快照清理
│   ├── ios/                     # 编译统计、触发和核对 Xcode Cloud 归档、TestFlight、App Store 提审
│   ├── release/                 # 标题、文案、版本及产物校验
│   ├── runner/                  # 托管机器分配失败后的重跑
│   └── notifications/           # 飞书通知和 PR 评论
├── mock-test/
│   ├── run.py                   # 临时后端和双端测试入口
│   ├── scenarios.py             # 场景分组、随机选区和逐周预期
│   ├── schedules.py             # 日程写入、服务恢复和远端修改
│   ├── fixtures/course.json     # 学号和模拟接口响应
│   └── android/                 # 独立的 UI Automator 工程，包含线上更新和 Mock 测试
├── PULL_REQUEST_TEMPLATE/
│   └── release.md               # 发版 PR 模板
├── CI.md                        # CI 总览
├── RELEASE.md                   # 移动端发版指南
└── RELEASE_TROUBLESHOOTING.md   # 拒审、同步冲突和其他发布异常
```

在仓库根目录单独运行跨目录导入的 Python 脚本时，先设置环境变量 `PYTHONPATH=.github/scripts`。iOS 模拟器和真机共用 [依赖安装脚本](../cyxbs-applications/pro/iosApp/ci_scripts/install_pods.sh)。
