package com.cyxbs.functions.update.service.source

/** 依次通过各代理读取 Release 静态更新附件，复用直连节点的清单解析。 */
internal class GhProxyReleaseJsonSource : UpdateSource by GithubReleaseJsonSource().viaGhProxies()
