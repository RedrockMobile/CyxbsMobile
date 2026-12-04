package com.cyxbs.components.utils.utils.get

import CyxbsMobile.cyxbs_components.utils.BuildConfig

/**
 * @Desc : App信息
 * @Author : zzx
 * @Date : 2025/10/29 15:24
 */

/**
 * 返回工程统一的 VERSION_CODE。iOS 的 CFBundleVersion 由 Xcode 独立维护，
 * 使用工程值后，同一个工程版本在各平台的崩溃报告里都有相同的构建号。
 */
fun getAppVersionCode(): Long {
  return BuildConfig.VERSION_CODE
}

expect fun getAppVersionName(): String

fun getAppUpdateContent(): String {
  return BuildConfig.VERSION_UPDATE_CONTENT
}
