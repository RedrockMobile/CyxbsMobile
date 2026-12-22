# 移动端发版

[创建发版 PR](https://github.com/RedrockMobile/CyxbsMobile/compare/release...develop?quick_pull=1&template=release.md&title=vX.Y.Z-N) · [发版排障](RELEASE_TROUBLESHOOTING.md) · [CI 总览](CI.md) · [发布配置](CI.md#发布配置)

## 发版 PR 流程

从 `develop` 向 `release` 发起非草稿 PR。双端发版时，两端并行检查，合入后并行发布。

```mermaid
flowchart TD
    PR["填写标题和发版文案"] --> SCOPE{"本次发哪些端？"}
    SCOPE -->|含 Android| A["构建正式 APK 并运行模拟器测试"]
    SCOPE -->|含 iOS| I["并行测试模拟器包、检查能否复用 TestFlight 包"]
    A --> PASS{"所选平台的检查都通过？"}
    I --> PASS
    PASS -->|否| CHECKS["请查看《发版排障》<br/>PR 检查失败"]
    PASS -->|是| CONFIRM["核对 PR 评论里的版本、文案和测试包"]
    CONFIRM -.->|可选，勾选 iOS 发版内测| INTERNAL["复用日常包或提前归档<br/>仅加入内部测试组"]
    INTERNAL -->|提交或版本变化，重新勾选| PR
    INTERNAL -->|确认发版| MERGE
    CONFIRM --> MERGE["至少 1 人审批后合入 release"]
    MERGE -->|含 Android| SITE["更新官网"]
    SITE -->|成功或失败| APK["发布 GitHub Release"]
    SITE -.->|失败| WARN["在 PR 提醒作者和合并人"]
    APK -->|成功| GROUP["将正式 APK 发到交流群"]
    MERGE -->|含 iOS| MATCH{"同一提交和版本有可复用包？"}
    MATCH -->|是| STORE["提交 App Store 审核"]
    MATCH -->|否| NEW["Cloud 按 PR 标题归档，不发外测"] --> STORE
    NEW -->|归档失败| FIX["请查看《发版排障》<br/>iOS 归档失败"]
    STORE -->|通过| LIVE["自动上架"]
    STORE -->|通过| DSYM["补传 dSYM 到 GitHub Release"]
    DSYM -->|上传失败| FAIL["请查看《发版排障》<br/>发布任务失败"]
    STORE -->|被拒| REJECT["请查看《发版排障》<br/>iOS 拒审后补发"]
    WARN --> FAIL
    APK -->|发布失败| FAIL
    STORE -->|提审失败| FAIL
    MERGE -->|仅 iOS| SYNC["CI 自动同步到 develop"]
    APK -->|发布成功后| SYNC
    SYNC -->|同步失败| HELP["请查看《发版排障》<br/>同步到 develop 失败"]
```

**按图中提示跳转**　[PR 检查失败](RELEASE_TROUBLESHOOTING.md#pr-检查失败) · [发布任务失败](RELEASE_TROUBLESHOOTING.md#发布任务失败) · [iOS 归档失败](RELEASE_TROUBLESHOOTING.md#ios-归档失败) · [iOS 拒审后补发](RELEASE_TROUBLESHOOTING.md#ios-拒审后补发) · [同步到 develop 失败](RELEASE_TROUBLESHOOTING.md#同步到-develop-失败)

## 只同步代码，不发版

[创建同步 PR](https://github.com/RedrockMobile/CyxbsMobile/compare/release...develop?quick_pull=1&title=sync-release) 时标题固定为 `sync-release`，正文不用填发版文案。适用于首次部署或更新签名工作流。

```mermaid
flowchart LR
    PR["develop → release<br/>sync-release"] --> CHECK["检查来源和审批"]
    CHECK --> MERGE["Create a merge commit"]
    MERGE --> SYNC["将合并记录同步回 develop"]
    SYNC --> NEXT["等下一次正常开发提交后<br/>再开版本号 PR"]
```

本次跳过双端打包和测试，不签名、不提审、不创建 GitHub Release，也不预增版本。同步失败请看[同步到 develop 失败](RELEASE_TROUBLESHOOTING.md#同步到-develop-失败)。

## 填写发版 PR

| 发布范围 | 标题示例 | [PR 模板](PULL_REQUEST_TEMPLATE/release.md)怎么填 |
| --- | --- | --- |
| 双端 | `v7.0.0-94` | 分别在 `## Android` 和 `## iOS` 下填写文案 |
| 仅 Android | `v7.0.0-94-android` | 填 `## Android`，忽略 iOS 段 |
| 仅 iOS | `v7.0.0-94-ios` | 填 `## iOS`，忽略 Android 段 |

保留所发平台的二级标题，每段正文写 **30～4000 个字符**。GitHub Release 只展示本次发布的平台，单端也保留标题。Android 更新弹窗和 App Store 只展示各自的正文。

| 核对项 | 填写规则 |
| --- | --- |
| 版本号 `X.Y.Z` | 大版本升 X，常规功能升 Y，修复或小改动升 Z |
| Android | 版本号高于线上版本。先核对官网与 GitHub Release 的 Android 构建号一致，再按[官网 version_code](https://app.redrock.team/cyxbsAppUpdate.json) 加 1 填写标题 |
| iOS | 以标题中的 `X.Y.Z` 发版。日常包去掉开发后缀后版本相同且提交匹配，才可复用。否则合入后重打，Apple 构建号由 Cloud 分配 |

## 核对、合入和发布

| 阶段 | 发版人要做什么 |
| --- | --- |
| 检查完成 | 查看 PR 的 **发版候选确认** 评论，核对标题、各端实际文案和检查结果。**构建产物** 表按所选平台列出大小和下载地址，iOS 模拟器应用只展示大小 |
| Android 测试 | 从 PR 评论直接下载 ARM64 正式 `.Apk`、mapping 或路由表。三个文件名共用打包完成时的北京时间，发布时沿用。只有 UI 测试附件需要解压 |
| iOS 测试 | 日常内测和外测可在合入 `develop` 前分别勾选。临近发版时，请等 `release` PR 成功提审后再勾选外测，避免外测影响正式送审。正式发版无需提前外测 |
| iOS 发版内测 | 本仓库 `develop → release` 的 iOS 发版检查通过后，可在机器人评论勾选 **发起本次发版的 TestFlight 内测**。勾选后立即处理，合入才提审。提交或版本变化后需重新勾选。[查看分发与复用规则](CI.md#发版内测) |
| 合入 | 确认来源分支已跟上最新 `release`，审批通过后选择 **Create a merge commit** |
| Android 发布后 | 从 GitHub Release 下载正式 `.Apk` 发到掌上重邮交流群，删除旧版群文件。CI 会同步下一版版本号 |
| iOS 提审后 | 每隔 60 分钟查询，最多 168 次。审核通过后自动发布。CI 在原 PR @ 作者和合并人。查询中断时可[手动补查](RELEASE_TROUBLESHOOTING.md#手动补查-ios-审核结果) |

GitHub Release 的标题和标签与发版 PR 标题一致。Android 客户端会跳过仅含 iOS 的 Release。

| 发布范围 | Release 标签示例 | 更新 `latest` | GitHub Release 正文和附件 |
| --- | --- | --- | --- |
| 双端 | `v7.0.1-95` | 是 | 先发布 Android 段和 APK。Apple 审核通过后，向同一条 Release 追加 iOS 段和 dSYM |
| 仅 Android | `v7.0.1-95-android` | 是 | 只发布 Android 段和 Android 附件 |
| 仅 iOS | `v7.0.1-95-ios` | GitHub 默认规则 | 审核通过后创建独立 Release，发布 iOS 段和 dSYM |

归档失败或拒审后的补发沿用原发版的标签。补发通过后，CI 采用补发 PR 提审时的 iOS 文案，保留原 Android 文案和附件。Android 的 APK、mapping 和路由表文件名保留完整标签，应用内版本号不含平台后缀。下表以双端发版为例。

| 文件名示例 | 用途 |
| --- | --- |
| `CyxbsMobile-v7.0.1-95-20261219-1550.Apk` | ARM64 正式安装包 |
| `proguardMapping-v7.0.1-95-20261219-1550.txt` | 还原混淆堆栈 |
| `AppNav-v7.0.1-95-20261219-1550.md` | 查看该版本的路由 |
| `release-metadata.zip` | 核对版本、文案、来源提交、线上版本快照和文件哈希 |
| `cyxbsAppUpdate.json` | 客户端查询更新 |
| `iOS-dSYM-v7.0.1-95-Build77-20261219-1550.zip` | 还原 iOS 主应用堆栈，文件名含 Apple 构建号和符号暂存时的北京时间 |

`cyxbsAppUpdate.json` 中的 `apk_url` 指向该版本标签下的 APK。官网查询失败时，客户端依次通过各代理读取 `releases/latest/download/cyxbsAppUpdate.json`，全部失败后再通过各代理查询 Release API，最后直连 GitHub。若 Latest 没有匹配的 Android 正式包，客户端会在同一线路翻页查找，跳过 iOS、草稿、预发布和没有 APK 的版本。

只想联调时，用 `release-test → release` 发起 PR。联调禁止合入，iOS 只跑模拟器测试，完成后关闭 PR。
