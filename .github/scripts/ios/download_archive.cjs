const { createWriteStream } = require('node:fs');
const { join } = require('node:path');
const { pipeline } = require('node:stream/promises');
const { request, required } = require('./app_store_connect.cjs');

/** 按已验证的归档动作下载唯一的原始 xcarchive，排除没有 dSYM 的导出安装包和日志。 */
async function downloadArchive(actionId, output) {
  const { data } = await request(`/v1/ciBuildActions/${encodeURIComponent(actionId)}/artifacts?limit=200`);
  const archives = data.filter(item => item.attributes.fileType === 'ARCHIVE');
  if (archives.length !== 1) throw new Error('未找到唯一的 Xcode Cloud 原始归档。');
  const { downloadUrl } = archives[0].attributes;
  if (!downloadUrl?.startsWith('https://')) throw new Error('Apple 未返回有效的归档下载地址。');

  // 临时下载地址自带签名，不记录地址，也不向文件服务器转发 Apple API 令牌。
  const response = await fetch(downloadUrl, { signal: AbortSignal.timeout(600_000) });
  if (!response.ok) throw new Error(`下载 Xcode Cloud 归档失败，HTTP ${response.status}。`);
  await pipeline(response.body, createWriteStream(output));
}

if (require.main === module) {
  downloadArchive(required('ARCHIVE_ACTION_ID'), join(required('RUNNER_TEMP'), 'ios.archive')).catch(error => {
    console.error(error.message);
    process.exitCode = 1;
  });
}

module.exports = { downloadArchive };
