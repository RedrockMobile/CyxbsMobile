// 第一次执行后最多再申请五次。每次都等原运行结束，避免同时请求多台机器重跑同一任务。
const maxRetries = 5;

// 汇总任务会因上游未运行而失败。只有这些检查可以和多项未获分配的任务一起重跑。
const summaries = new Set([
  'Check PR Results', 'Check Merge Eligibility', 'Android / Check Test Results', 'iOS / Check Test Results',
]);

/** 仅接受 GitHub 明确标注的托管机器分配失败，排除正常取消或已经执行过步骤的任务。 */
async function unassigned(github, repo, job) {
  if (job.runner_id || job.steps?.length || !job.check_run_url) return false;
  const { data } = await github.rest.checks.listAnnotations({
    ...repo, check_run_id: Number(job.check_run_url.split('/').pop()),
  });
  return data.some(item => item.annotation_level === 'failure'
    && item.message.startsWith('The job was not acquired by Runner of type hosted'));
}

/** 工作流名称用于订阅事件，实际路径和触发方式限定可重跑的范围，不自动重放签名、归档或发布。 */
function eligible(run) {
  switch (run.path) {
    case '.github/workflows/main.yml':
    case '.github/workflows/release-candidate.yml':
      return run.event === 'pull_request';
    case '.github/workflows/shared-cache.yml':
    case '.github/workflows/deploy-compose-wasm.yml':
      return run.head_branch === 'develop' && ['push', 'workflow_dispatch'].includes(run.event);
    case '.github/workflows/pr-cache-cleanup.yml':
      return run.event === 'pull_request_target';
    case '.github/workflows/ios-review.yml':
      return run.head_branch === 'develop' && ['workflow_dispatch', 'issue_comment'].includes(run.event);
    default:
      return false;
  }
}

/** 重跑前复核当前尝试。不同 PR 的清理和不同 Build 的审核彼此独立，不能按分支互相取代。 */
async function stillCurrent({ github, context }, run) {
  const repo = context.repo;
  const { actions, pulls, repos } = github.rest;
  const { data: current } = await actions.getWorkflowRun({ ...repo, run_id: run.id });
  if (current.run_attempt !== run.run_attempt || current.status !== 'completed' || current.conclusion !== 'failure') {
    return false;
  }
  if (run.event === 'pull_request_target' || run.path === '.github/workflows/ios-review.yml') return true;

  const pr = run.event === 'pull_request';
  if (pr) {
    // 合入后 GitHub 可能清空 pull_requests，两个 PR 工作流的运行标题均以目标分支和编号开头。
    const number = run.pull_requests?.[0]?.number ?? run.display_title?.match(/^\S+ #(\d+) · /)?.[1];
    if (!number) return false;
    const { data } = await pulls.get({ ...repo, pull_number: Number(number) });
    if (data.state !== 'open' || data.head.sha !== run.head_sha) return false;
  } else {
    // 旧版 Web 不能覆盖新部署，旧预热也不能清理新提交的缓存。
    const { data } = await repos.getBranch({ ...repo, branch: run.head_branch });
    if (data.commit.sha !== run.head_sha) return false;
  }
  const { data: { workflow_runs: [latest] } } = await actions.listWorkflowRuns({
    ...repo, workflow_id: run.workflow_id, branch: run.head_branch, event: pr ? run.event : undefined, per_page: 1,
  });
  return latest?.id === run.id;
}

/** 只读检查本次失败。只有明确未分配到机器时才返回任务编号。 */
async function planRetry({ github, context, core }) {
  const run = context.payload.workflow_run;
  if (!(run.run_attempt >= 1 && run.run_attempt <= maxRetries) || run.conclusion !== 'failure' || !eligible(run)) return;
  const repo = context.repo;
  const actions = github.rest.actions;
  // iOS 最多跟踪 168 轮，未分配机器的任务可能出现在第二页之后。
  const jobs = await github.paginate(actions.listJobsForWorkflowRunAttempt, {
    ...repo, run_id: run.id, attempt_number: run.run_attempt, per_page: 100,
  });
  const failed = jobs.filter(job => !['success', 'skipped'].includes(job.conclusion));
  const missing = [];
  for (const job of failed) {
    if (await unassigned(github, repo, job)) missing.push(job);
  }
  if (!missing.length) return core.info('没有因托管机器分配失败而未执行的任务。');

  // 同一轮不能并发请求多个重跑。混有业务失败时禁止批量重试。
  if (missing.length > 1 && failed.some(job => !missing.includes(job)
      && !(job.conclusion === 'failure' && summaries.has(job.name)))) {
    return core.warning('多个任务未分配机器且另有失败或取消，请人工核对。');
  }
  core.info(`#${run.run_number} 第 ${run.run_attempt}/${maxRetries} 次重试，立即重新申请机器。`);
  return { jobIds: missing.map(job => job.id) };
}

/** 只读检查期间也可能出现新提交或手动重跑，写入前再核对原运行。 */
async function retryUnassigned({ github, context, core }, { jobIds }) {
  const run = context.payload.workflow_run;
  const repo = context.repo;
  if (!await stillCurrent({ github, context }, run)) return core.info('原运行已失效或已重跑，跳过。');

  if (jobIds.length === 1) {
    await github.request('POST /repos/{owner}/{repo}/actions/jobs/{job_id}/rerun', {
      ...repo, job_id: jobIds[0],
    });
  } else {
    await github.request('POST /repos/{owner}/{repo}/actions/runs/{run_id}/rerun-failed-jobs', {
      ...repo, run_id: run.id,
    });
  }
  core.info(`已请求重跑 #${run.run_number} 未分配机器的任务：${jobIds.join('、')}`);
}

module.exports = { planRetry, retryUnassigned };
