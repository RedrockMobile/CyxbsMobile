# CI 缓存复用设计

[CI 总览](CI.md) · [共享缓存工作流](workflows/shared-cache.yml) · [查看仓库缓存](https://github.com/RedrockMobile/CyxbsMobile/actions/caches)

`develop` 提供共享缓存。PR 使用共享缓存，也能保存自己的改动。其他 PR 读不到这份改动。PR 合入或关闭后，CI 清理它的缓存，保留 APK、构建日志等附件。

## 一次 PR 会读写哪些缓存

```mermaid
flowchart TD
    PR["创建、更新或重跑 PR"] --> A["Android 构建机"]
    PR --> I["iOS 模拟器构建机"]
    A --> D{"本平台有兼容的 develop 依赖吗？"}
    I --> D
    D -->|有| R["恢复到只读目录"]
    D -->|没有| W["恢复本 PR 的可写目录"]
    R --> W
    W --> G["Gradle 按需下载缺少的依赖并编译"]
    G -->|成功| S["保存 PR 缓存，供下次构建复用"]
    G -->|失败| F["保留上次成功的快照"]
    S --> C{"PR 合入或关闭？"}
    C -->|否| PR
    C -->|是| X["等待本轮 CI 结束，清理该 PR 的缓存"]
```

日常 PR、联调 PR 和正式发版 PR 都使用上述流程。Android 发版候选只复用 Gradle 发行包和下载依赖，关闭 Gradle 构建结果的跨任务缓存。正式签名、Xcode Cloud 真机归档、Web 部署和本地开发不接入这套缓存。

## 各平台启用哪些目标

预热和 PR 构建使用相同的平台开关，避免为用不到的目标解析依赖、生成资源和编译元数据。

| 构建入口 | `cyxbs.multiplatform.ios` | `cyxbs.multiplatform.web` | `cyxbs.multiplatform.desktop` |
| --- | --- | --- | --- |
| [Android 构建和预热](actions/setup-android/action.yml) | 关 | 关 | 关 |
| [iOS 模拟器构建和预热](mock-test/run.py) | 开 | 关 | 关 |
| [Xcode Cloud 归档](../cyxbs-applications/pro/iosApp/ci_scripts/xcode_cloud_environment.sh) | 开 | 关 | 关 |
| [GitHub Pages](workflows/deploy-compose-wasm.yml) | 关 | 开 | 关 |
| 本地默认 | 仅 macOS 开启 | 开 | 开 |

Android 的 `pro`、`test` 和共享库独立于这三个开关。全部关闭时，Gradle 跳过没有可构建目标的 `:cyxbs-applications:multiplatform`，保留 `lib_common`。本地可在 `local.properties` 中独立覆盖这三个开关，优先级高于命令行和 `gradle.properties`。

仅构建 Android 时，使用 Ktorfit 的模块将产物写到 `build/android-only/`，避免切换目标时重复编译多平台生成的同名文件。APK 输出路径不变。

## Gradle 如何只保存新增依赖

[Gradle 的只读依赖缓存](https://docs.gradle.org/current/userguide/dependency_caching.html#sub:shared-readonly-cache)允许构建同时使用两个目录。CI 把环境变量 `GRADLE_RO_DEP_CACHE` 设为 `$RUNNER_TEMP/gradle-shared`，Gradle 在里面查找 `modules-2`。该功能在 Gradle 文档中标记为孵化阶段。

| 目录 | 来源 | PR 构建时的用途 |
| --- | --- | --- |
| `$RUNNER_TEMP/gradle-shared/modules-2` | 本平台的 `develop` 快照 | Gradle 只读，PR 不回传这份目录 |
| `~/.gradle/caches/modules-2` | 当前 PR、构建任务和共享快照对应的缓存 | 读写缺少的依赖及元数据，成功后供下一轮复用 |

假设共享快照包含 800 MB 依赖，忽略压缩、元数据和传递依赖。

| 场景 | 从 Maven 下载 | 首轮 PR 新增依赖文件 |
| --- | ---: | ---: |
| 仅改课表 Kotlin 代码，所需依赖都已命中 | 0 MB | 0 MB |
| 在共享快照上增加一个 5 MB 依赖 | 5 MB | 5 MB |
| 再跑同一个 PR，两个目录都命中 | 0 MB | 0 MB |
| 无共享缓存，PR 首次构建需要全部依赖 | 805 MB | 805 MB |

**增量以共享快照为基准。** 同一个 PR 先增加 5 MB 再增加 3 MB，第二次保存的可写目录可能有 8 MB。即使没有下载新的 JAR，Gradle 也可能生成少量索引文件。

- Android 的 `test` 和 `pro` 并行构建，读取同一份 Linux 共享依赖，分别保存可写目录。
- Linux 和 macOS 各有一份共享依赖。两端的公用库会占两份空间，各自独有的 AAR、平台工具和 Kotlin/Native 库只需在对应平台下载。
- 依赖声明变化时，优先使用同一平台、架构和 Gradle Wrapper 下的兼容快照。共享快照换代后，PR 按新快照重新计算增量。缺少共享快照时保存的完整目录不会叠加到新的共享快照上。

## 密钥和签名文件

**禁止把密钥、签名文件和含凭据的配置写入缓存。** [双端 Gradle 配置](actions/setup-gradle/action.yml)只从 `modules-2` 里选取 `files-2.1` 和 `metadata-*`。Gradle 发行包单独保存。工作区、`build-logic/secret/`、用户的 `gradle.properties` 和临时签名目录都在这些路径之外。

| 任务 | 隔离方式 |
| --- | --- |
| 日常 PR 和预热 | 不注入正式密钥。Gradle 构建缓存排除 Groovy 脚本、`secret.gradle`、`secret.json`、`key-cyxbs` 和密钥文件 |
| Android 发版候选 | 注入客户端 SDK 参数前跳过 Gradle 构建缓存插件，只复用依赖和发行包 |
| Android 正式签名、Apple 发布 | 使用独立任务，不恢复或保存上述构建缓存 |

## 哪些改动会影响复用

| 缓存 | 另存快照或重新计算的主要条件 | 只改 Kotlin 业务代码 |
| --- | --- | --- |
| Gradle 发行包 | Wrapper 配置变化 | 通常复用 |
| Gradle 下载依赖 | Wrapper、版本表、Gradle 构建脚本、构建插件源码变化 | 通常复用 |
| Kotlin DSL、插件及依赖转换结果 | 构建脚本、插件版本或依赖转换输入变化 | 通常复用 |
| Gradle 任务输出 | 模块源码、资源、依赖或编译参数变化 | 受影响的任务重新计算 |
| Kotlin/Native 的 LLVM、libffi | 架构或 Kotlin 版本变化 | 通常复用 |
| Kotlin/Native Release 第三方依赖 | 架构、Xcode、Kotlin 或常用跨平台库版本变化 | 通常复用 |
| CocoaPods 下载 | `Podfile.lock` 变化，仍按锁文件安装 | 通常复用 |
| Swift、Clang 编译结果 | Xcode、原生源码、工程配置或 Pods 输入变化 | 通常复用 |

[缓存键脚本](scripts/cache/keys.py)决定哪些快照值得更新。编译器和 Gradle 最终决定哪些结果有效。例如改动课表模型时，Gradle 按编译任务判断哪些模块需要重编。`setup-gradle` 会将多个任务的结果分组保存。Swift、Clang 等目录也按整组保存，只有 Gradle 下载依赖使用上面的只读目录。

## develop 什么时候需要构建

```mermaid
flowchart TD
    P["推送到 develop 或手动运行"] --> Q["Linux 读取 develop 的缓存清单"]
    Q --> A{"Android 缺失、输入变化或强制刷新？"}
    Q --> I{"iOS 缺失、输入变化或强制刷新？"}
    A -->|是| AB["测试签名构建 test、pro 和 UI 测试 APK"]
    I -->|是| IB["构建 Release 模拟器应用和测试程序"]
    A -->|否| SK["跳过对应平台"]
    I -->|否| SK
    AB --> V{"平台构建成功且查到本轮新快照？"}
    IB --> V
    V -->|是| DEL["按 ID 清理本平台同类旧快照"]
    V -->|否| KEEP["保留旧快照"]
```

两端按需并行，预热不启动模拟器、不执行 UI 用例、不分发安装包、不使用正式签名。只改业务代码且缓存齐全时，只执行清单检查。预检能看到快照和 Gradle 缓存索引，不能逐一确认索引引用的所有文件。缺失项由实际构建按需补齐。

### 手动刷新

进入 **Actions → Shared Build Cache → Run workflow**，选择 `develop`。工作流只在这个分支运行。

| 参数 | 选择 |
| --- | --- |
| `platform` | `all`、`android` 或 `ios` |
| `force` | 默认关闭，只补缺失或输入已变化的快照。勾选后复用兼容内容重新构建，另存本项目管理的快照。 |

Linux 预检无法直接获知 macOS 镜像当前的 Xcode 版本。若镜像升级后多个 PR 都未命中原生编译缓存，选择 `ios` 并勾选 `force`。

### 清理边界

| 事件 | 处理方式 |
| --- | --- |
| PR 追加提交 | 保留本 PR 可用的缓存 |
| PR 合入或关闭 | [清理工作流](workflows/pr-cache-cleanup.yml)确认 PR 仍为关闭状态后，只删除 `refs/pull/<编号>/merge` 下的条目，不检出 PR 代码 |
| develop 刷新成功 | [清理脚本](scripts/cache/shared.py)按各平台实际预热成功的运行编号和尝试次数查找新快照。即使只重跑清理，也只删除已有替代快照的同类、同平台旧条目 |
| 单端失败、上传失败或没有新快照 | 不主动删除对应的旧快照 |
| Gradle 自管的关联缓存 | 保留关联条目，由 GitHub 按使用时间及仓库容量淘汰 |

[GitHub 缓存](https://docs.github.com/en/actions/reference/workflows-and-actions/dependency-caching)不能原地覆盖。先保存再清理会短暂占用两份空间。仓库容量不足时，GitHub 仍可能提前淘汰旧条目。
