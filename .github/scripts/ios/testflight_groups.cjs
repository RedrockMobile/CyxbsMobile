const { request } = require('./app_store_connect.cjs');

/** 填写 TestFlight 的“测试内容”。保留已有说明，日常包不把可能含内部信息的 PR 正文发给外部用户。 */
async function prepareTestNotes(buildId, locale) {
  const { data } = await request(`/v1/builds/${encodeURIComponent(buildId)}/betaBuildLocalizations?limit=200`);
  const existing = data.find(item => item.attributes.locale === locale);
  if (existing?.attributes.whatsNew?.trim()) return;
  const type = 'betaBuildLocalizations';
  const whatsNew = '请重点体验登录与课表功能，检查整学期和各周课程，遇到问题请通过 TestFlight 反馈。';
  if (existing) {
    await request(`/v1/betaBuildLocalizations/${encodeURIComponent(existing.id)}`, {
      data: { type, id: existing.id, attributes: { whatsNew } },
    }, 'PATCH');
  } else {
    await request('/v1/betaBuildLocalizations', {
      data: { type, attributes: { locale, whatsNew }, relationships: { build: { data: { type: 'builds', id: buildId } } } },
    });
  }
}

/** 查找测试组已有的 Build，重跑时避免重复关联。 */
async function hasBuild(group, build) {
  const link = `${group.path}/relationships/builds`;
  let page = `${link}?limit=200`;
  while (page) {
    const result = await request(page);
    if (result.data.some(item => item.id === build.id)) return true;
    page = result.links?.next;
  }
  return false;
}

/** 内测只填写测试说明并关联内部组，不修改外测通知或提交 Beta 审核。 */
async function startInternalTesting(group, buildId, isCurrent) {
  const build = { type: 'builds', id: buildId };
  if (await hasBuild(group, build)) return '已在内部测试组中';
  await prepareTestNotes(buildId, group.locale);
  if (!await isCurrent()) return 'develop 已更新，跳过旧包内测';
  await request(`${group.path}/relationships/builds`, { data: [build] });
  return '已加入内部测试组';
}

/** 加组和显式送审都可能启动审核，每次操作前通过 isCurrent 检查 develop 是否仍指向该 Build。 */
async function startExternalTesting(group, buildId, isCurrent) {
  const skipped = 'develop 已更新，跳过旧包外测';
  const detailPath = `/v1/builds/${encodeURIComponent(buildId)}/buildBetaDetail`;
  const { data: detail } = await request(detailPath);
  const build = { type: 'builds', id: buildId };
  // 先设置通知和测试说明，再加入外部组。Apple 可能在关联时直接开始审核或开放测试。
  if (detail.attributes.externalBuildState === 'READY_FOR_BETA_SUBMISSION') {
    await prepareTestNotes(buildId, group.locale);
  }
  if (!detail.attributes.autoNotifyEnabled && detail.attributes.externalBuildState !== 'IN_BETA_TESTING') {
    await request(`/v1/buildBetaDetails/${encodeURIComponent(detail.id)}`, {
      data: { type: 'buildBetaDetails', id: detail.id, attributes: { autoNotifyEnabled: true } },
    }, 'PATCH');
  }
  if (!await hasBuild(group, build)) {
    if (!await isCurrent()) return skipped;
    await request(`${group.path}/relationships/builds`, { data: [build] });
  }

  // 以关联后的 Apple 状态为准，避免重跑或自动送审时重复提交。
  const { data: current } = await request(detailPath);
  const state = current.attributes.externalBuildState;
  switch (state) {
    case 'READY_FOR_BETA_SUBMISSION':
      if (!await isCurrent()) return skipped;
      await request('/v1/betaAppReviewSubmissions', {
        data: { type: 'betaAppReviewSubmissions', relationships: { build: { data: build } } },
      });
      return '已提交外测审核';
    case 'WAITING_FOR_BETA_REVIEW':
    case 'IN_BETA_REVIEW':
      return '等待 Apple 完成外测审核';
    case 'BETA_APPROVED':
    case 'READY_FOR_BETA_TESTING':
      return '已获准外测，等待 TestFlight 分发';
    case 'IN_BETA_TESTING':
      return '已开放外部测试';
    default:
      throw new Error(`Build ${buildId} 的外测状态为 ${state}，请在 App Store Connect 检查。`);
  }
}

module.exports = { startInternalTesting, startExternalTesting };
