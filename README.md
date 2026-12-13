# CyxbsMobile

掌上重邮——重庆邮电大学首款整合校园与生活的App

本项目正迁移至 Compose Multiplatform 框架，目前支持如下:

| 平台      | 功能   | 状态                                                            |
|---------|------|---------------------------------------------------------------|
| Android | 功能完善 | 部分页面使用 Compose                                                |
| iOS     | 功能完善 | 主页及课表等核心页面已完成 Compose 迁移                                      |
| 桌面版     | 仅课表  | 暂无发版计划                                                        |
| 网页版     | 仅课表  | 暂无发版计划 [🔗体验链接](https://redrockmobile.github.io/CyxbsMobile/) |

## 如何编译

若需编译多平台请先安装 Kotlin Multiplatform 插件

| 平台      |                                                                 |
|---------|-----------------------------------------------------------------|
| Android | Android Studio 运行 `cyxbs-applications:test` 模块                  |
| iOS     | 安装 Kotlin Multiplatform 插件后运行 `CyxbsMobile2019_iOS` 配置          |
| 桌面版     | 安装 Kotlin Multiplatform 插件后运行 `cyxbs-applications [desktop]` 配置 |
| 网页版     | 安装 Kotlin Multiplatform 插件后运行 `cyxbs-applications [wasmJs]` 配置  |

⚠️注:

- Android 以 `cyxbs-applications:test` 模块作为日常开发打包模块
  - [PR 自动化测试](.github/README.md#日常-pr)使用 `pro` Release 模拟器包。正式发版时使用由每届副站或部长保管的签名文件。
- iOS 正式项目在 [cyxbs-applications/pro/iosApp](cyxbs-applications/pro/iosApp)，`:cyxbs-applications:multiplatform` 下 `iosApp` 仅临时测试使用。

### Android 命令行构建

如果不打算使用 AndroidStudio 的直接打包运行按钮，则可使用如下 Gradle 任务：

```bash
# 只打包
./gradlew :cyxbs-applications:test:assembleDebug --no-configuration-cache

# 打包、覆盖安装并启动
./gradlew :cyxbs-applications:test:buildDebugAndInstall --no-configuration-cache
```

Windows PowerShell 将 `./gradlew` 换成 `.\gradlew.bat`。`ANDROID_SERIAL` 是 adb 用来选择设备的环境变量。连接多台设备时，将它设为目标设备编号，编号可用 `adb devices` 查看。

Debug 包由 Gradle 直接生成，路径为 `cyxbs-applications/test/build/outputs/apk/debug/test-debug.Apk`。


## 必看文档

- [多模块教程](https://github.com/VegetableChicken-Group/WanAndroid_Multi/blob/framework/doce/%E5%A4%9A%E6%A8%A1%E5%9D%97%E6%8C%87%E5%8D%97.md):
  包含 api、lib、module 模块相关问题，还有多模块使用规范、多模块通信、单模块调试等教程
- [Android 开发中的易错点收集(内部文档)](https://redrock.feishu.cn/wiki/wikcnSDEtcCJzyWXSsfQGqWxqGe):
  包含 Fragment、ViewModel、协程相关易错点收集
- [入手掌邮(内部文档)](https://redrock.feishu.cn/wiki/wikcnHCgHJSFgn5ccJ8BqjMGFef): 掌邮内部一些开发工具
- [掌邮 Android 新人接锅指南(内部文档)](https://redrock.feishu.cn/wiki/wikcn90MLIPKsG006YTLzg60fvb)

## CI 与发版

- [CI 总览](.github/README.md) · 触发条件、双端测试、下载包和 Web 部署
- [移动端发版指南](.github/RELEASE.md) · 平台选择、发版文案、TestFlight 和正式发布
- [创建发版 PR](https://github.com/RedrockMobile/CyxbsMobile/compare/release...develop?quick_pull=1&template=release.md&title=vX.Y.Z-N)

## 群聊

欢迎各位 Android 爱好者加群

<img src="doce/assets/img_qq_group.jpg" width="240" />

## 许可证与贡献

- 本项目有权授权的代码采用 [PolyForm Noncommercial License 1.0.0](LICENSE)，具体许可范围以原文为准。欢迎为非商用学习、研究或实验阅读、修改和编译源码。第三方代码和素材适用各自的许可。
- 欢迎通过 Issue 反馈问题，或通过 Pull Request 提交改动。提交前，请确认你有权按本仓库的许可证授权这份贡献。
- 所有平台都可以改名发布非商用修改版或移植版。请使用自己的名称、图标和发布者身份。未经授权，不得冒用掌上重邮官方名义。建议在发布页说明版本由你独立维护。详情见[品牌使用规则](BRAND_POLICY.md)。
- 分发代码或安装包时，请向接收者提供许可证全文或其官方链接，以及 [NOTICE](NOTICE) 中的上游声明。两者可以放在应用内的许可信息页。
