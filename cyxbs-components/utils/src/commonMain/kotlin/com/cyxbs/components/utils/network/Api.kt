package com.cyxbs.components.utils.network

import com.cyxbs.components.config.isDebug
import com.cyxbs.components.config.service.implOrNull

/**
 * ...
 * @author 985892345 (Guo Xiangrui)
 * @email 2767465918@qq.com
 * @date 2022/5/29 22:33
 */

//6.1.0版本之后后端环境更新，baseUrl分为测试环境和线上环境
/*
* 这个 dev 不建议修改，因为后端他们是先推到 dev，再推到 prod，即使修改大部分情况下也是如此，
* 所以 dev 与 prod 在数据结构上会基本保持一致
* */
const val END_POINT_REDROCK_DEV = "https://be-dev.redrock.team"//测试环境url
const val END_POINT_REDROCK_PROD = "https://be-prod.redrock.team"//线上环境url
const val BASE_NORMAL_IMG_URL = "$END_POINT_REDROCK_PROD/app/Public/photo/"

const val BASE_THUMBNAIL_IMG_URL = BASE_NORMAL_IMG_URL + "thumbnail/"

// 26-12-19，信息化办下线了 redrock.cqupt.edu.cn 域名，后续都迁移到 redrock.team 了，跟兜底域名一致
// 先暂留原配置入口，待后续有独立域名后再修改。与正式服同域时，主站 DNS 故障也会导致配置无法获取。
const val BASE_NORMAL_BACKUP_GET = "https://be-prod.redrock.team/cloud-manager/check"

/** 返回 Ktor 和 Retrofit 共用的接口地址，测试进程可切换到本机临时后端。 */
fun getBaseUrl() = MockTestEndpoint::class.implOrNull()?.baseUrl
  ?: if (isDebug()) END_POINT_REDROCK_DEV else END_POINT_REDROCK_PROD

/** 平台测试进程通过此服务将外部传入的接口地址交给网络层。 */
internal interface MockTestEndpoint {
  val baseUrl: String?
}
