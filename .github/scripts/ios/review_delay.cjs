const { pendingReviews, maxChecks } = require('./review.cjs');

const retryBox = '- [ ] 立即补查 iOS 审核并恢复跟踪';
const marker = '<!-- cyxbs-ios-review-retry ';

/** 只接受对机器人失败评论的单次勾选。PR 编号来自 GitHub，构建仍须匹配该 PR 的待审记录。 */
async function retryTarget({ github, context }) {
  const { issue, comment, changes, sender } = context.payload;
  const before = changes?.body?.from;
  if (!issue.pull_request || comment.user.login !== 'github-actions[bot]' || !before?.startsWith(marker)
      || !before.includes(retryBox) || before.replace(retryBox, retryBox.replace('[ ]', '[x]')) !== comment.body) {
    return;
  }
  const { data } = await github.rest.repos.getCollaboratorPermissionLevel({ ...context.repo, username: sender.login });
  if (!['admin', 'maintain', 'write'].includes(data.permission)) throw new Error('补查审核需要仓库写权限。');
  const buildId = before.slice(marker.length).match(/^([\w-]+) -->/)?.[1];
  if (buildId) return `${issue.number}/${buildId}`;
}

/** 按 PR 和 Build 建立独立计时器。相同构建重新计时会替换旧等待，已结束的构建不续约。 */
async function scheduleReview(client, key, expectedChecks) {
  const [review] = await pendingReviews(client, key);
  if (!review || review.outcome !== 'pending' || review.checks >= maxChecks) return;
  // 重跑旧任务不应覆盖新倒计时，也不能在查询未记次时无上限地触发自己。
  if (expectedChecks !== undefined && review.checks !== expectedChecks) return;
  await client.github.rest.actions.createWorkflowDispatch({
    ...client.context.repo, workflow_id: 'ios-review-delay.yml', ref: 'develop',
    inputs: { target: key, checks: String(review.checks) },
  });
}

/** 等待环境被误删时 GitHub 会自动创建无规则的环境，必须拦截这种立即返回的循环。 */
async function wakeReview({ github, context }, target, checks, now = Date.now()) {
  const { data: run } = await github.rest.actions.getWorkflowRun({ ...context.repo, run_id: context.runId });
  if (!(now - Date.parse(run.created_at) >= 60 * 60_000)) {
    throw new Error('等待未满 60 分钟，请核对 github-ios-review-delay 的 Wait timer。');
  }
  await github.rest.actions.createWorkflowDispatch({
    ...context.repo, workflow_id: 'ios-review.yml', ref: 'develop',
    inputs: { target: `${target}/${checks}` },
  });
}

/** 同一构建只维护一条失败评论。返回已提醒的构建数，尚未登记时由发布任务提示重跑登记步骤。 */
async function reportReviewFailure(client, target) {
  const { github, context } = client;
  const root = `${context.serverUrl}/${context.repo.owner}/${context.repo.repo}`;
  const guide = `[打开审核查询](${root}/actions/workflows/ios-review.yml) → Run workflow → 选择 develop`;
  console.error(guide);
  const reviews = await pendingReviews(client, target);
  for (const review of reviews) {
    const { number, buildId, buildNumber } = review;
    const { data: pr } = await github.rest.pulls.get({ ...context.repo, pull_number: number });
    const people = [...new Set([pr.user.login, pr.merged_by.login])].map(login => '@' + login).join(' ');
    const id = `${marker}${buildId} -->`;
    const body = [
      id, `${people} iOS Build ${buildNumber} [审核跟踪异常](${root}/actions/runs/${context.runId})。`,
      '这不代表 Apple 拒审。补查不会重新打包或提审。', '',
      retryBox, '', '有写权限的成员可以勾选。若仍在审核，将从本次查询结束后重新等待 60 分钟。',
      '', `也可${guide} → 填写 \`${number}\`。`,
    ].join('\n');
    const params = { ...context.repo, issue_number: number, per_page: 100 };
    const comments = await github.paginate(github.rest.issues.listComments, params);
    const old = comments.find(c => c.user.login === 'github-actions[bot]' && c.body.startsWith(id));
    if (old) await github.rest.issues.updateComment({ ...context.repo, comment_id: old.id, body });
    else await github.rest.issues.createComment({ ...context.repo, issue_number: number, body });
  }
  return reviews.length;
}

module.exports = { retryTarget, scheduleReview, wakeReview, reportReviewFailure };
