package com.cyxbs.functions.update.service.source

/** 依次通过各代理查询 Release API，复用直连节点的版本解析和 APK 选择逻辑。 */
internal class GhProxyReleaseApiSource : UpdateSource by GithubReleaseApiSource().viaGhProxies()
