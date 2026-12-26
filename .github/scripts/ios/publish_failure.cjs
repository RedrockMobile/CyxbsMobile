/** 按失败阶段给出最小恢复步骤。日志和评论共用同一份指引，避免误重跑已完成的归档。 */
function failureGuide(number, { stage, cloudBuild, cloudFailed, recovery }) {
  if (stage === 'track') {
    return 'Apple 已接受提审。若原 PR 已有提审记录，可立即补查并恢复跟踪。若没有记录，请只重跑 Track App Store Review，勿再次提审。';
  }
  if (stage === 'publish') {
    return '请在 App Store Connect 核对版本和已选 Build。按失败日志处理后，只重跑 Submit for App Review，无需重新归档。';
  }
  if (stage === 'pin') {
    return recovery
      ? '请核对原 PR、归档标签和最新失败任务的 Cloud 编号。已提审请查看原 PR 的审核进度。无法验证原构建时请人工核对，勿重复发包。'
      : '请核对候选检查、归档标签和原提交。修复后重跑 Pin Release Source。';
  }
  if (cloudFailed) {
    return 'Cloud 已明确报告构建失败。请查看 Cloud 日志，按归档失败流程核对修复分支，不能复用失败的构建。';
  }
  if (recovery) {
    return `请核对 Cloud #${cloudBuild} 的归档标签、提交和 Apple Build 处理状态。若仍在处理，等处理完成后只重跑本次恢复任务。信息不一致时请停止并人工核对。`;
  }
  if (!cloudBuild) {
    return '请先在 Xcode Cloud 确认是否已启动构建。确认未启动后再重跑 Archive for App Store，已有构建请先核对原任务日志。';
  }
  return [
    `请先核对 Xcode Cloud #${cloudBuild} 的状态。构建中请等待，构建失败请按归档失败流程处理。`,
    '若归档成功且 Apple 已处理好 Build，打开 Actions → Release Publish → Run workflow。',
    `选择 release 分支，填写 pr_number = ${number}、cloud_build = ${cloudBuild}。核验通过后会直接提审。`,
    '不要重跑原归档任务，否则会新建构建。',
  ].join('\n');
}

/** 仅在核验过的合入 PR 更新机器人通知，失败日志只提供链接，避免将环境信息复制到公开评论。 */
async function notifyFailure({ github, context, core }, pr, failure) {
  const root = `${context.serverUrl}/${context.repo.owner}/${context.repo.repo}`;
  const marker = '<!-- cyxbs-ios-publish-failure -->';
  const mentions = [...new Set([pr.user.login, pr.merged_by.login])].map(login => `@${login}`).join(' ');
  const guide = failureGuide(pr.number, failure);
  core.error(guide);
  // 登记成功但首次倒计时启动失败时，使用和后续查询相同的勾选恢复入口。
  if (failure.stage === 'track' && failure.buildId) {
    const { reportReviewFailure } = require('./review_delay.cjs');
    try {
      if (await reportReviewFailure({ github, context }, `${pr.number}/${failure.buildId}`)) return;
    } catch {
      core.warning('无法读取审核记录，将在原 PR 提供登记任务和手动补查链接。');
    }
  }
  const body = [
    marker, `${mentions} [iOS 发布流程中断](${root}/actions/runs/${context.runId})`, '',
    guide, '',
    failure.stage === 'track'
      ? `[打开审核查询](${root}/actions/workflows/ios-review.yml) → Run workflow → develop → 填写 \`${pr.number}\`。无提审记录时[打开原运行](${root}/actions/runs/${context.runId}) 重跑登记任务。`
      : `[打开 Release Publish](${root}/actions/workflows/release-publish.yml) · [发版排障](${root}/blob/develop/.github/RELEASE_TROUBLESHOOTING.md#ios-归档失败)`,
  ].join('\n');
  const params = { ...context.repo, issue_number: pr.number };
  const comments = await github.paginate(github.rest.issues.listComments, params);
  const existing = comments.find(c => c.user.login === 'github-actions[bot]' && c.body.startsWith(marker));
  if (!existing) await github.rest.issues.createComment({ ...params, body });
  else if (existing.body !== body) {
    await github.rest.issues.updateComment({ ...context.repo, comment_id: existing.id, body });
  }
}

module.exports = { failureGuide, notifyFailure };
