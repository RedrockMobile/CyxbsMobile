## Android

<!-- 发布 Android 时保留上方标题，在这里填写 30～4000 个字符的更新说明。仅发 iOS 时可删除本段。 -->

## iOS

<!-- 发布 iOS 时保留上方标题，在这里填写 30～4000 个字符的更新说明。仅发 Android 时可删除本段。 -->

<!-- release-title-guide -->
---
> PR 标题使用「版本号-构建号」，末尾可加平台后缀。
> - `v7.0.0-94` 发 Android 和 iOS
> - `v7.0.0-94-android` 只发 Android
> - `v7.0.0-94-ios` 只发 iOS
> - `sync-release` 仅同步 develop 到 release，不填发版文案，不打包、不发布、不预增版本
>
> 发 Android 时，标题中的构建号须等于官网当前 `versionCode` 加 1。iOS 构建号由 Xcode Cloud 分配。确认评论会说明复用哪个构建，或是否需要合入后重新归档。
