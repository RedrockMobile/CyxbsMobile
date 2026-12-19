# 移动端发版

[创建发版 PR](https://github.com/RedrockMobile/CyxbsMobile/compare/release...develop?quick_pull=1&template=release.md&title=vX.Y.Z-N) · [发版排障](RELEASE_TROUBLESHOOTING.md) · [CI 总览](CI.md) · [发布配置](CI.md#发布配置)

## 发版 PR 流程

从 `develop` 向 `release` 发起非草稿 PR。双端发版时，两端并行检查，合入后并行发布。

```mermaid
flowchart TD
    PR["填写标题和发版文案"] --> SCOPE{"本次发哪些端？"}
    SCOPE -->|含 Android| A["构建正式 APK 并运行模拟器测试"]
    SCOPE -->|含 iOS| I["运行模拟器测试并核对同一提交的 TestFlight 包"]
    A --> PASS{"所选平台的检查都通过？"}
    I --> PASS
    PASS -->|否| CHECKS["请查看《发版排障》<br/>PR 检查失败"]
    PASS -->|是| CONFIRM["核对 PR 评论里的版本、文案和测试包"]
    CONFIRM --> MERGE["至少 1 人审批后合入 release"]
    MERGE -->|含 Android| APK["发布到官网和 GitHub Release"]
    APK -->|成功| GROUP["将正式 APK 发到交流群"]
    MERGE -->|含 iOS| STORE["复用已核对的构建提交 Apple 审核"]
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

| 发布范围 | 标题示例 | [模板](PULL_REQUEST_TEMPLATE/release.md)中需要的文案 |
| --- | --- | --- |
| 双端 | `v7.0.0-94` | 填全端文案，或分别填 Android 和 iOS 文案 |
| 仅 Android | `v7.0.0-94-android` | Android 或全端文案 |
| 仅 iOS | `v7.0.0-94-ios` | iOS 或全端文案 |

每端优先使用自己的文案，留空时使用全端文案。每份实际发布的文案须为 **30～4000 个字符**。未选中的平台会被忽略。

| 核对项 | 填写规则 |
| --- | --- |
| 版本号 `X.Y.Z` | 大版本升 X，常规功能升 Y，修复或小改动升 Z |
| Android | 版本号高于线上版本。标题中的构建号等于[线上 version_code](https://app.redrock.team/cyxbsAppUpdate.json) 加 1 |
| iOS | App 和 Widget 从 [gradle.properties](../gradle.properties) 的 `cyxbs.versionName` 取版本号。例如 `7.0.1-alpha` 对应 `v7.0.1-95`。合入 `develop` 前确认版本号与计划一致，TestFlight 构建号由 Cloud 单独生成 |

## 核对、合入和发布

| 阶段 | 发版人要做什么 |
| --- | --- |
| 检查完成 | 查看 PR 的 **发版候选确认** 评论，核对标题、各端实际文案和检查结果。**构建产物** 表按所选平台列出大小和下载地址，iOS 模拟器应用只展示大小 |
| Android 测试 | 从评论第一项直接下载 ARM64 正式 `.Apk` 安装包。APK 和 mapping 文件名末尾共用打包完成时的北京时间，例如 `CyxbsMobile-v7.0.1-95-20261219-1550.Apk` 和 `proguardMapping-v7.0.1-95-20261219-1550.txt`。发布时沿用这个时间。仅 UI 测试附件和 mapping 需要解压。表中列出原文件大小 |
| iOS 测试 | 外测开放后，在 TestFlight 按评论中的构建号安装。需要时查看「之前的构建版本」。正式提审无需等待外测审核通过 |
| 合入 | 确认来源分支已跟上最新 `release`，审批通过后选择 **Create a merge commit** |
| Android 发布后 | 从 GitHub Release 下载正式 `.Apk` 发到掌上重邮交流群，删除旧版群文件。CI 会同步下一版版本号 |
| iOS 提审后 | 每小时查询审核状态，结果在原 PR @ 作者和合并人。审核通过后自动发布 |

Android 发版时，CI 会把 `cyxbsAppUpdate.json` 和 APK 一起上传到 GitHub Release，`apk_url` 指向该版本标签下的 APK。官网查询失败时，客户端依次通过各代理读取 `releases/latest/download/cyxbsAppUpdate.json`，全部失败后再通过各代理查询 Release API，最后直连 GitHub。以 `https://github.com/` 开头的链接沿用查询成功的代理下载，其他下载地址原样保留。

只想联调时，用 `release-test → release` 发起 PR。联调禁止合入，iOS 只跑模拟器测试，完成后关闭 PR。
