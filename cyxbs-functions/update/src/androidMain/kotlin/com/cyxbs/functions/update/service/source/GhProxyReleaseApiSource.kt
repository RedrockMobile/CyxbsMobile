package com.cyxbs.functions.update.service.source

/** 通过 GH-Proxy 查询 Release API，复用直连节点的解析和校验规则。 */
internal class GhProxyReleaseApiSource : UpdateSource by GithubReleaseApiSource().viaGhProxy()
