const team = 'multiplatform';
const requiredApprovals = 2;
const ciPath = /^(?:\.github\/(?:workflows|actions|scripts|mock-test)\/|cyxbs-applications\/pro\/iosApp\/ci_scripts\/)/;

/** 文件移出 CI 目录也要复核。GitHub 最多返回 3000 个文件，未取全时按需要审查处理。 */
function ciChanges(files, pr) {
  const changes = files.filter(f => ciPath.test(f.filename) || ciPath.test(f.previous_filename));
  return { changes, required: changes.length > 0 || files.length < pr.changed_files };
}

/** 必需检查按目标分支分开，避免同一提交在其他分支上的结果代替本次检查。 */
function protectedTarget(pr) {
  return ['develop', 'release'].includes(pr.base.ref);
}

/** 将状态绑定到 PR 的源提交。pull_request_target 自身的任务状态属于受信分支，不能代替这一项。 */
async function reportStatus({ github, context }, pr, state, description) {
  await github.rest.repos.createCommitStatus({
    ...context.repo, sha: pr.head.sha, context: `CI Security Approval (${pr.base.ref})`,
    state, description, target_url: `${pr.html_url}/files`,
  });
}

/** 只向 GitHub 查询当前用户的团队关系。接口异常时停止核验，不记录用户名或团队名单。 */
async function activeMember(owner, login) {
  const response = await fetch(`https://api.github.com/orgs/${owner}/teams/${team}/memberships/${encodeURIComponent(login)}`, {
    headers: { Authorization: `Bearer ${process.env.TEAM_TOKEN}` },
    redirect: 'error', signal: AbortSignal.timeout(15_000),
  });
  if (response.status === 404) return false;
  if (!response.ok) throw new Error(`无法核实团队成员，请检查发布 App 的 Members 只读权限（HTTP ${response.status}）。`);
  return (await response.json()).state === 'active';
}

/** 按用户 ID 保留最后一次有效评审。重复批准只算一人，普通评论不撤销批准。 */
async function approved(pr, reviews, member) {
  const latest = new Map();
  for (const review of reviews) {
    if (!review.user || review.user.id === pr.user.id || !['APPROVED', 'CHANGES_REQUESTED', 'DISMISSED'].includes(review.state)) continue;
    latest.set(review.user.id, review);
  }
  let count = 0;
  for (const review of latest.values()) {
    if (review.state !== 'APPROVED' || review.commit_id !== pr.head.sha) continue;
    if (await member(review.user.login)) count++;
    if (count === requiredApprovals) return true;
  }
  return false;
}

/** 仅由 release 复核。传入编号不能决定分支、作者、文件范围、评审人或结果。 */
async function verifyApproval(client, number, member = login => activeMember(client.context.repo.owner, login)) {
  if (!/^[1-9]\d*$/.test(number)) throw new Error('PR 编号无效。');
  const { github, context } = client;
  const pulls = github.rest.pulls;
  const params = { ...context.repo, pull_number: Number(number) };
  const { data: pr } = await pulls.get(params);
  if (pr.state !== 'open' || !protectedTarget(pr)) return;
  const files = await github.paginate(pulls.listFiles, { ...params, per_page: 100 });
  if (!ciChanges(files, pr).required) return;
  const allowed = await member(pr.user.login) ||
    await approved(pr, await github.paginate(pulls.listReviews, { ...params, per_page: 100 }), member);
  const { data: current } = await pulls.get(params);
  if (current.state !== 'open' || current.head.sha !== pr.head.sha || current.base.ref !== pr.base.ref) return;
  await reportStatus(client, pr, allowed ? 'success' : 'pending',
    allowed ? '已满足 CI 改动的团队审批要求' : `等待至少 ${requiredApprovals} 名不同的 ${team} 团队成员批准当前提交`);
}

module.exports = { ciChanges, protectedTarget, reportStatus, verifyApproval, requiredApprovals };
