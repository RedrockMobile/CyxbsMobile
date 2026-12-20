package com.cyxbs.functions.update.bean

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** GitHub 的单条 Release 和分页列表共用这些字段。历史版本可能没有发布文案。 */
@Serializable
data class GithubUpdateInfo(
    @SerialName("assets")
    val assets: List<Asset> = emptyList(),
    @SerialName("body")
    val body: String? = null,
    @SerialName("tag_name")
    val tag: String,
    @SerialName("draft")
    val draft: Boolean = false,
    @SerialName("prerelease")
    val prerelease: Boolean = false,
) {
    /** 保留原始下载地址，代理前缀交给当前更新线路处理。 */
    @Serializable
    data class Asset(
        @SerialName("browser_download_url")
        val downloadUrl: String,
    )
}
