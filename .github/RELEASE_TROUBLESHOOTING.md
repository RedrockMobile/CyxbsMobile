# 发版排障

[返回正常发版流程](RELEASE.md) · [PR 检查失败](#pr-检查失败) · [发布任务失败](#发布任务失败) · [iOS 归档失败](#ios-归档失败) · [手动补查审核](#手动补查-ios-审核结果) · [iOS 拒审后补发](#ios-拒审后补发) · [同步到 develop 失败](#同步到-develop-失败)

## iOS 归档失败

```mermaid
flowchart TD
    FAIL["正式归档失败，尚未送审"] --> WHY{"Cloud 明确返回构建失败？"}
    WHY -->|否| WAIT{"检查 Cloud 中的原构建"}
    WAIT -->|还在构建| CHECK["等待完成，再核对状态"]
    WAIT -->|归档成功| RESUME["按下方步骤恢复已有的 iOS 归档"]
    WAIT -->|确认从未启动或已取消| RETRY
    WHY -->|是| BRANCH["CI 从归档提交创建 ios-fix 分支<br/>同名分支保留原样，在原 PR 查看通知"]
    BRANCH --> CHANGE{"需要改代码？"}
    CHANGE -->|否| RETRY["只重跑原归档失败任务"]
    CHANGE -->|是| FIX["在修复分支提交改动<br/>最后合并最新 release"]
    FIX --> PR["向 release 发起仅 iOS 的补发 PR"]
    PR --> TEST["模拟器通过并审批合入"]
    TEST --> CLOUD["Cloud 归档修复提交并直接送审"]
    CLOUD -->|通过| GH["补齐原版本的 iOS 文案和 dSYM"]
    CLOUD -->|被拒| HELP["查看下方拒审流程"]
```

**GitHub 等待超时**时，先按日志中的 Cloud 构建编号和提交 SHA 核对归档结果。日常和正式归档每 2 分钟检查一次，最多等待 4 小时。归档成功后，每 30 秒检查一次 Apple 的 Build 处理状态，最多再等 30 分钟。

例如原 PR #42 发布 `v7.0.0-94`，在 `ios-fix/pr42_7.0.0_94` 修复后，补发标题写 `v7.0.0-94-ios`，正文填写 `## iOS`。保留原版本号，不要合入新版 `develop`。旧流程没建分支时，从标签 `ios-release-pr-42-7.0.0-94` 手动创建。

只选重跑或补发其中一种。若补发 PR 本身归档失败，按该 PR 号和本次修复提交创建新分支。若需要改 GitHub 发布脚本，先走 [sync-release](RELEASE.md#只同步代码不发版) 同步规则，再走补发。

### 恢复已有的 iOS 归档

GitHub 超时后，Cloud 可能仍在构建。**直接重跑原归档会重新打包。** 请先确认 Cloud 归档成功、App Store Connect 已处理好 Build，且原任务跳过了提审。

1. 从原 PR 评论或 `iOS / Archive for App Store` 日志找到「Xcode Cloud 已接受构建」后的编号。
2. 打开 [Actions → Release Publish](https://github.com/RedrockMobile/CyxbsMobile/actions/workflows/release-publish.yml)，点击 **Run workflow**，选择 `release` 分支。
3. 填写下表两项并运行。**核验通过后直接提交 App Store 审核**，同时暂存 dSYM 并上传到 Bugly。

| 参数 | #671 补发示例 | 取值 |
| --- | --- | --- |
| `pr_number` | `671` | 这次等待失败的 PR 编号，补发时填补发 PR |
| `cloud_build` | `18` | 原 Cloud 构建号，勿填 Gradle 构建号或 GitHub 运行号 |

恢复只接受原 PR 最近一次归档失败的记录。日志缺失、标签或提交不符时会停止，请人工核对。恢复不会重新打包、发布 Android 或回写分支。审核通过后，CI 将 iOS 文案和 dSYM 补到原 Release。

如果提审失败，按[发布任务失败](#发布任务失败)重跑对应任务。已提审但跟踪中断时，按下方指引补查。

## 手动补查 iOS 审核结果

如果原 PR 已有「已提交 App Store 审核」评论，有仓库写权限的成员可以直接勾选失败评论中的 **立即补查 iOS 审核并恢复跟踪**。只补查评论对应的 Build。

如果等待被取消、没有收到失败评论或无法勾选，可以从 Actions 恢复。

1. 打开 [Actions → iOS App Store Review](https://github.com/RedrockMobile/CyxbsMobile/actions/workflows/ios-review.yml)。如果旧工作流已停用，先点 **Enable workflow**。
2. 点 **Run workflow**，选 `develop`。填写提审 PR 编号（如 `671`），留空会补查全部待审构建。
3. 打开补查新建的运行记录。第一轮会跳过 **iOS / Wait 60 min**，直接执行 **iOS / Check Review**。仍在审核时，后续查询会在这条记录内继续，从补查结束后重新等 60 分钟，替换该构建的旧倒计时。
4. 审核结束后，剩余轮次显示为跳过。审核通过后自动补齐 GitHub Release 文案和 dSYM。

补查不重新打包或提审，与自动查询共用 168 次上限。若原 PR 没有提审记录，先在原发布任务中只重跑 **Track App Store Review**。若提示等待不足 60 分钟，请先恢复 `github-ios-review-delay` 环境的 Wait timer。

## iOS 拒审后补发

打开拒审评论中的 **App Store Connect → App 审核**，先看[审核员留言](https://developer.apple.com/cn/help/app-store-connect/manage-submissions-to-app-review/reply-to-app-review-messages)。普通拒审 `REJECTED` 仅凭状态无法判断原因。

```mermaid
flowchart TD
    START["查看审核员留言"] --> NEED{"需要换包吗？"}
    NEED -->|仅补材料| INFO["修改资料或回复审核员"]
    INFO --> SAME["在 Apple 后台用原构建重新提交并跟进"]
    NEED -->|改代码或构建无效| BRANCH["在拒审评论勾选创建 iOS 修复分支"]
    BRANCH --> FIX["在原版本上修复并推送"]
    FIX --> PR["点击评论中的链接，向 release 发起 iOS 补发 PR"]
    PR --> UPDATE["完成修复后用 Update branch 合入最新 release"]
    UPDATE --> PASS{"模拟器测试和审批都通过？"}
    PASS -->|否| CHECK["请查看本页「PR 检查失败」"]
    PASS -->|是| MERGE["用 Create a merge commit 合入 release"]
    MERGE --> CLOUD["Cloud 按修复标签归档并重新送审"]
    MERGE --> SYNC["CI 同时将合并提交同步到 develop"]
    SYNC -->|冲突| HELP["请查看下节「iOS 修复同步冲突」"]
```

| Apple 状态 | 下一步 |
| --- | --- |
| `METADATA_REJECTED` | 检查截图、描述和审核资料。仅需补材料时按 [Apple 的重新提交步骤](https://developer.apple.com/cn/help/app-store-connect/manage-submissions-to-app-review/manage-a-submission-with-unresolved-issues)处理，无需新建 PR |
| `INVALID_BINARY` | 查看构建处理消息，修复后重新打包 |
| `REJECTED` | 按留言选择上图路径。有疑问时先回复审核员确认 |

双端发布遇到拒审时，原 GitHub Release 保留 Android 文案和附件。代码修复版通过审核后，CI 会补上修复版的 iOS 文案和 dSYM。如果仅补材料并在 Apple 后台重新提审，原自动跟踪已结束，通过后请手动补齐 iOS 文案和 dSYM。

**需要换包时**，实际分支、提交和标题以机器人评论为准。以下以原发版 PR #42、补发 PR #43 为例。

| 步骤 | 操作或预期结果 |
| --- | --- |
| 1. 建分支 | 有写权限的成员勾选「创建 iOS 修复分支」。无法勾选时，按评论中的原包提交 SHA 手动创建 `ios-fix/pr42_7.0.0_94` |
| 2. 改代码 | 只修复拒审问题，保留构建号 `94`。不要合入新版 `develop` 或修改 `gradle.properties`、CI 发布脚本 |
| 3. 提补发 PR | `ios-fix/pr42_7.0.0_94 → release`，标题 `v7.0.0-94-ios`，在 `## iOS` 下填写文案。已发布的 Android 不重复发布 |
| 4. 更新并合入 | 最后选择 **Update branch → Update with merge commit**。CI 测试更新前的修复提交，检查和审批通过后合入 |
| 5. 看结果 | 标签 `ios-fix-pr-43-7.0.0-94` 固定了测过的修复提交。Cloud 跳过外测，直接补发。重新提审后在 #43 跟踪审核结果 |

拒审期间，`develop` 暂停 iOS 新归档、内外测分发和正式提审。模拟器测试及 Android 单端发布照常运行。若补发时同步失败，转到[同步冲突流程](#ios-修复同步冲突)。

## iOS 修复同步冲突

**补发继续，已送审的包不变。** 在机器人指定的独立同步分支解决冲突，保留本地修复分支和未推送的提交。

```mermaid
flowchart TD
    NOTICE["补发 PR 收到同步冲突提醒"] --> READY{"远端已有同步分支？"}
    READY -->|有| SWITCH["拉取并切换到同步分支"]
    READY -->|没有| CREATE["按评论中的 release 合并 SHA 创建同步分支"]
    SWITCH --> MERGE["在同步分支合入 origin/develop"]
    CREATE --> MERGE
    MERGE --> RESOLVE["逐个解决冲突，验证修复和新版功能"]
    RESOLVE --> PUSH["提交并推送同步分支"]
    PUSH --> PR["点击评论链接，向 develop 发起同步 PR"]
    PR --> JOIN["检查和审批通过后用 Create a merge commit 合入"]
    JOIN --> RETRY["回到补发 PR，只重跑 iOS / Release History / Sync to Develop"]
    RETRY --> DONE(["任务通过，完成同步"])
```

| 步骤 | 操作或预期结果 |
| --- | --- |
| 1. 切换分支 | 保存本地改动，复制补发 PR 评论里的命令。示例同步分支为 `sync/ios-fix/pr42_7.0.0_94`。远端创建失败时用评论里的备用命令 |
| 2. 处理冲突 | 命令执行到 `git merge origin/develop` 后，用 `git status` 找出冲突文件。在 IDE 逐个解决，保留新版功能和构建号（例如 `95`），验证本次修复仍然生效 |
| 3. 提交并推送 | 将已解决的文件加入暂存区，执行 `git merge --continue`，再用评论中的命令推送 |
| 4. 合入同步 PR | 确认方向为 `sync/ios-fix/pr42_7.0.0_94 → develop`。选择 **Create a merge commit**，保留 `release` 合并历史，避免下次发版被严格检查拦截 |
| 5. 确认完成 | 回到补发 PR #43 的 [Release Publish](workflows/release-publish.yml)，单独重跑 `iOS / Release History / Sync to Develop`。任务通过即可，无需重新归档或提审 |

## PR 检查失败

| 失败位置 | 如何处理 |
| --- | --- |
| 来源、标题或文案 | 按[发版 PR 规则](RELEASE.md#填写发版-pr)核对来源和标题。若缺少文案，请在对应的 `## Android` 或 `## iOS` 下补齐正文。`release-test` 只允许联调 |
| 补发 PR 未跟上 `release` | 完成修复后再执行 **Update branch**。最后一次提交只能合并最新 `release`，不能夹带修改 |
| Android 签名 | 打开 `Android / Request Signature` 日志里的签名运行。确认 `release` 已有 [android-sign.yml](workflows/android-sign.yml)，核对 [App 权限、团队成员和签名配置](CI.md#android-签名接入)。修复后从原 PR 重跑请求，不要手动发起独立签名。临时附件过期时从编译开始重跑 |
| Android 版本检查 | PR 汇总会显示官网与 GitHub Release 的构建号差异。先按评论恢复落后的一边，再重跑本 PR 的 **Android / Check Release Version** |
| 模拟器测试 | 查看失败步骤和测试附件，按 [CI 测试说明](CI.md#双端自动化测试)复现 |
| iOS 构建包复用（`iOS / Check Release Build Reuse`） | 日常包不可用时，可以提前勾选[发版内测](CI.md#发版内测)。合入时没有可复用的包才重新归档。若候选记录与提交不符，请检查 [日常归档](workflows/ios-daily.yml) 和发版 PR。正式归档失败见[归档排障](#ios-归档失败)，提审失败只重跑 `iOS / Submit for App Review` |

## 发布任务失败

| 失败位置 | 如何处理 |
| --- | --- |
| TestFlight 分发失败 | 在 [iOS 发布配置](CI.md#ios-发布配置) 核对测试组 ID、组类型和自动分发设置。外测另查测试资料、合规信息和上一包审核状态。只重跑 `iOS / Distribute via TestFlight` 对应的 `internal` 或 `external` 任务，已有更新提交时跳过旧包 |
| Apple 未接受提审 | 按日志补齐资料、协议或[密钥配置](CI.md#ios-发布配置)，重跑失败任务。若 Apple 已完成审核并拒绝，按[拒审流程](#ios-拒审后补发)处理 |
| 审核通知 | 按[手动补查](#手动补查-ios-审核结果)恢复。若触发失败，核对默认分支和 `actions: write` 权限。超限后在 App Store Connect 跟进，Apple 的审核继续进行 |
| Android 候选产物缺失或不匹配 | 比对原 PR、合并提交、候选工作流与附件保留状态。禁止换用其他 APK |
| Android 官网更新失败 | GitHub Release 会继续发布，CI 最后标记失败并在原 PR 提醒作者和合并人。修复后在原工作流选择 **Re-run failed jobs**，原评论会更新为「官网更新已恢复」。原任务无法继续时，按[手动补传流程](#android-官网手动补传)处理，再跑下一版的版本检查 |
| GitHub Release 发布失败 | 按 [GitHub Release 发布中断](#github-release-发布中断)恢复原版本 |
| Bugly mapping 补传失败 | 已发布的版本不受影响。核对密钥和日志，必要时从 GitHub Release 下载对应 mapping 手动补传 |
| iOS 文案或 dSYM 补传失败 | 双端若缺少目标 Release，先恢复 Android 发布任务。CI 每隔 10 秒重试，最多重试 3 次。仍失败时，在目标 Release 核对并补齐提审评论中的 `## iOS` 段和 dSYM。缺少附件时，从原归档任务下载 `ios-dsym-构建ID-版本-Apple构建号`，按[附件示例](RELEASE.md#核对合入和发布)命名并上传。仅 iOS 若需手动建 Release，请使用原 `-ios` 标题和归档提交 |
| iOS Bugly 符号上传失败 | 内外测和提审不受影响。核对 [GitHub 环境配置](CI.md#ios-发布配置)，单独重跑日常归档的 `iOS / Save dSYM and Upload to Bugly` 或正式发布的 `iOS / Symbols / Save dSYM and Upload to Bugly`。补传时取同一次 Xcode Cloud 归档的 `dSYMs/*.app.dSYM` |

### GitHub Release 发布中断

在对应版本的发版 PR 打开原 **Release Publish** 运行，重跑 **Android / Publish Release**。任务会核对草稿的标签、目标提交、文案和已有附件的摘要，只补传缺失文件。五份文件齐全后，草稿才会公开。

如果日志提示已有文件或标签与候选不符，先核对草稿和原 CI 产物。原任务仍无法恢复时，用原候选 APK、mapping、AppNav、发版元数据和 GitHub 更新清单补齐同一草稿，核对后再公开。官网和 GitHub 的构建号一致后，重跑下一版 PR 的版本检查。

### Android 官网手动补传

如果原 CI 无法重跑或候选附件已过期，由持有官网发布 Token 的 Android 负责人复用 GitHub Release 上的正式签名 APK。

1. 在临时检出切到原 GitHub Release 标签，确认 `gradle.properties` 和 `build-logic/release-notes.txt` 与该版一致。
2. 下载该版的 APK、mapping 和 `release-metadata.zip`。按其中的 `SHA256SUMS` 核对下载的 APK 和 mapping。把 APK 放到 `cyxbs-applications/pro/build/channel/`，命名为 `掌上重邮-X.Y.Z-official-release-YYYYMMDD-HHmm.apk`，仅保留一个匹配该版本的包。把 mapping 放到 `build-logic/manager/proguardMapping.txt`。
3. 用本地的 `build-logic/secret/secret.gradle` 启用 pro 的发版任务，把运维提供的官网发布 Token 放到本地 `build-logic/secret/release-token.txt`。
4. 连接 Android 真机，执行 `./gradlew :cyxbs-applications:pro:cyxbsReleaseExistApk --no-configuration-cache`，按提示装机检查并上传。该任务直接使用已签名的 APK，所需的发布凭据是官网发布 Token。
5. 核对[官网更新清单](https://app.redrock.team/cyxbsAppUpdate.json)中的版本、构建号和下载链接，再重跑新 PR 的版本检查。

## 同步到 develop 失败

| 情况 | 如何处理 |
| --- | --- |
| 补发 PR 收到冲突提醒 | 按 [iOS 修复同步冲突](#ios-修复同步冲突)操作 |
| 部署被 `refs/pull/…/merge` 拦截 | 不要放宽环境限制。旧 PR 任务重跑不会改变事件来源。从 `release` 的合并提交切出修复分支，用 **Create a merge commit** 合入 `develop`，再发起一次 `sync-release` 验证回写 |
| `sync-release` 合入后同步失败 | 检查合并提交与 PR 源提交的内容是否相同，以及发布 App 对 `develop` 的写权限。修复后重跑 [Release Publish](workflows/release-publish.yml) 中的 `Release History / Sync to Develop`，无需发版 |
| iOS 同步权限或网络错误 | 检查[发布 App 配置](CI.md#发布配置)，修复后只重跑 `iOS / Release History / Sync to Develop` |
| Android 版本回写或同步失败 | 已成功的发布结果保留。先检查两个分支的版本、提交和冲突，处理后重跑原合并提交的 Android 发布任务 |
