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
    CONFIRM --> MERGE["至少 1 人审批后合入 release"]
    MERGE -->|含 Android| APK["发布到官网和 GitHub Release"]
    APK -->|成功| GROUP["将正式 APK 发到交流群"]
    MERGE -->|含 iOS| MATCH{"同一提交和版本有可复用包？"}
    MATCH -->|是| STORE["提交 App Store 审核"]
    MATCH -->|否| NEW["Cloud 按 PR 标题归档，不发外测"] --> STORE
    STORE -->|通过| LIVE["自动上架"]
    STORE -->|被拒| REJECT["请查看《发版排障》<br/>iOS 拒审后补发"]
    APK -->|发布失败| FAIL["请查看《发版排障》<br/>发布任务失败"]
    STORE -->|提审失败| FAIL
    MERGE -->|仅 iOS| SYNC["CI 自动同步到 develop"]
    APK -->|发布成功后| SYNC
    SYNC -->|同步失败| HELP["请查看《发版排障》<br/>同步到 develop 失败"]
```

**按图中提示跳转**　[PR 检查失败](RELEASE_TROUBLESHOOTING.md#pr-检查失败) · [发布任务失败](RELEASE_TROUBLESHOOTING.md#发布任务失败) · [iOS 拒审后补发](RELEASE_TROUBLESHOOTING.md#ios-拒审后补发) · [同步到 develop 失败](RELEASE_TROUBLESHOOTING.md#同步到-develop-失败)

## 填写发版 PR

| 发布范围 | 标题示例 | [PR 模板](PULL_REQUEST_TEMPLATE/release.md)怎么填 |
| --- | --- | --- |
| 双端 | `v7.0.0-94` | 填「通用发版文案」即可。通用文案留空时，必须分别填写两端的文案 |
| 仅 Android | `v7.0.0-94-android` | 填「通用发版文案」或「Android 单独发版文案」，忽略 iOS 文案 |
| 仅 iOS | `v7.0.0-94-ios` | 填「通用发版文案」或「iOS 单独发版文案」，忽略 Android 文案 |

**单独发版文案只覆盖对应平台的通用文案。** 例如双端发版时，如果填写了通用文案和 iOS 单独发版文案，Android 就使用通用文案，iOS 只使用自己的文案。每端最终使用的文案须为 **30～4000 个字符**。

| 核对项 | 填写规则 |
| --- | --- |
| 版本号 `X.Y.Z` | 大版本升 X，常规功能升 Y，修复或小改动升 Z |
| Android | 版本号高于线上版本。标题中的构建号等于[线上 version_code](https://app.redrock.team/cyxbsAppUpdate.json) 加 1 |
| iOS | 以标题中的 `X.Y.Z` 发版。日常包去掉开发后缀后版本相同且提交匹配，才可复用。否则合入后重打，Apple 构建号由 Cloud 分配 |

## 核对、合入和发布

| 阶段 | 发版人要做什么 |
| --- | --- |
| 检查完成 | 查看 PR 的 **发版候选确认** 评论，核对标题、各端实际文案和检查结果。**构建产物** 表按所选平台列出大小和下载地址，iOS 模拟器应用只展示大小 |
| Android 测试 | 从 PR 评论直接下载 ARM64 正式 `.Apk`、mapping 或路由表。三个文件名共用打包完成时的北京时间，发布时沿用。只有 UI 测试附件需要解压 |
| iOS 测试 | 日常外测需在合入 `develop` 前勾选。临近发版时，请等 `release` PR 成功提审后再勾选，避免外测影响正式送审。正式发版无需提前外测 |
| 合入 | 确认来源分支已跟上最新 `release`，审批通过后选择 **Create a merge commit** |
| Android 发布后 | 从 GitHub Release 下载正式 `.Apk` 发到掌上重邮交流群，删除旧版群文件。CI 会同步下一版版本号 |
| iOS 提审后 | 每小时查询审核状态，结果在原 PR @ 作者和合并人。审核通过后自动发布 |

Android 发版后，GitHub Release 提供以下附件。

| 文件名示例 | 用途 |
| --- | --- |
| `CyxbsMobile-v7.0.1-95-20261219-1550.Apk` | ARM64 正式安装包 |
| `proguardMapping-v7.0.1-95-20261219-1550.txt` | 还原混淆堆栈 |
| `AppNav-v7.0.1-95-20261219-1550.md` | 查看该版本的路由 |
| `release-metadata.zip` | 核对版本、文案、来源提交、线上版本快照和文件哈希 |
| `cyxbsAppUpdate.json` | 客户端查询更新 |

`cyxbsAppUpdate.json` 中的 `apk_url` 指向该版本标签下的 APK。官网查询失败时，客户端依次通过各代理读取 `releases/latest/download/cyxbsAppUpdate.json`，全部失败后再通过各代理查询 Release API，最后直连 GitHub。以 `https://github.com/` 开头的链接沿用查询成功的代理下载，其他下载地址原样保留。

只想联调时，用 `release-test → release` 发起 PR。联调禁止合入，iOS 只跑模拟器测试，完成后关闭 PR。
