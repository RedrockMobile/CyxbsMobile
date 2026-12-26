const { request } = require('./app_store_connect.cjs');

// 版本接口只给出状态。普通拒审无法判断是代码问题还是材料问题。
const rejectionReasons = new Map([
  ['METADATA_REJECTED', 'App 元数据被拒，请先检查审核员指出的商店资料。'],
  ['INVALID_BINARY', '构建无效，请检查 Apple 的构建处理消息并重新上传有效的包。'],
  ['REJECTED', 'Apple 已拒绝此版本，接口未说明具体原因。'],
]);

/** 每次发包前直接核对 Apple，避免小时轮询延迟放行 develop。修复包只允许替换对应的被拒构建。 */
async function checkDistribution(appId, fix, read = request) {
  const query = new URLSearchParams({
    'filter[platform]': 'IOS',
    'filter[appVersionState]': [...rejectionReasons.keys()].join(','),
    include: 'build',
  });
  const { data, links } = await read(`/v1/apps/${encodeURIComponent(appId)}/appStoreVersions?${query}`);
  if (data.length > 1 || links?.next) throw new Error('存在多个被拒的 iOS 版本，请核对 App Store Connect。');
  const [version] = data;
  if (!fix) {
    if (version) throw new Error(`iOS ${version.attributes.versionString} 被拒，暂停 develop 归档、内外测分发和正式提审。请处理原发版 PR 的拒审通知。`);
    return;
  }
  if (appId !== fix.appId || !version || version.id !== fix.versionId || version.attributes.versionString !== fix.version
      || version.relationships?.build?.data?.id !== fix.buildId) {
    throw new Error('当前被拒版本或构建与原 PR 不符，停止补发。');
  }
}

module.exports = { rejectionReasons, checkDistribution };
