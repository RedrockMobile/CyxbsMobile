const { pendingReviews, notifyReview, maxChecks } = require('./review.cjs');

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

/** 只由提审登记任务启动一次跟踪。后续轮次通过工作流输出串联，不再触发新运行。 */
async function scheduleReview(client, key) {
  const [review] = await pendingReviews(client, key);
  if (!review || review.outcome !== 'pending' || review.checks >= maxChecks) return;
  await client.github.rest.actions.createWorkflowDispatch({
    ...client.context.repo, workflow_id: 'ios-review.yml', ref: 'develop',
    inputs: { target: `${key}/${review.checks}` },
  });
}

/** 轮次之间只传构建标识、已查次数和本轮起点。手动补查仅在第一轮传 0 跳过等待。 */
function reviewStep({ number, versionId, buildId, checks }, waitFrom = Date.now()) {
  return { number, versionId, buildId, checks, waitFrom };
}

/** 从上一轮查询完成时开始核对等待时间，避免等待环境被误删后在同一次运行内快速耗尽次数。 */
function verifyReviewDelay(waitFrom, now = Date.now()) {
  if (!(waitFrom > 0 && now - waitFrom >= 60 * 60_000)) {
    throw new Error('等待未满 60 分钟，请核对 github-ios-review-delay 的 Wait timer。');
  }
}

/** 只给仍在审核的构建返回下一轮输入。短时重试用尽时，已记次的查询发出补查提醒并保留下一轮。 */
async function runReviewRound(client, target, check = notifyReview) {
  try {
    const pending = await check(client, target);
    if (pending) return reviewStep(pending);
  } catch (error) {
    const key = `${target.number}/${target.buildId}`;
    const [saved] = await pendingReviews(client, `${key}/${target.checks + 1}`);
    // 登记失败、已写入最终结论或由别的补查记次时，不得用本轮覆盖最新进度。
    if (!saved || saved.checkedBy !== client.context.runId || saved.outcome !== 'pending'
        || saved.checks >= maxChecks) throw error;
    await reportReviewFailure(client, key);
    client.core.warning(`本轮审核查询失败，一小时后继续查询。${error.message}`);
    return reviewStep(saved);
  }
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

module.exports = { retryTarget, scheduleReview, reviewStep, verifyReviewDelay, runReviewRound, reportReviewFailure };
