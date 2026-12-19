package com.cyxbs.functions.update.service.source

/** 通过 GH-Proxy 查询 Release 静态更新附件，复用直连节点的解析和校验规则。 */
internal class GhProxyReleaseJsonSource : UpdateSource by GithubReleaseJsonSource().viaGhProxy()
