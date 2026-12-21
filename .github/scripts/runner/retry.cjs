// 汇总任务会因上游未运行而失败。只有这些检查可以和多项未获分配的任务一起重跑。
const summaries = new Set([
  'Check PR Results', 'Check Merge Eligibility', 'Android / Check Test Results', 'iOS / Check Test Results',
]);

/** 仅接受 GitHub 明确标注的托管机器分配失败，排除正常取消或已经执行过步骤的任务。 */
async function unassigned(github, repo, job) {
  if (job.runner_id || job.steps?.length) return false;
  const { data } = await github.rest.checks.listAnnotations({
    ...repo, check_run_id: Number(job.check_run_url.split('/').pop()),
  });
  return data.some(item => item.annotation_level === 'failure'
    && item.message.startsWith('The job was not acquired by Runner of type hosted'));
}

/** 原 PR 首次检查失败后请求一次重跑。单项只重跑该任务及其下游，其他测试结果保持不变。 */
async function retryUnassigned({ github, context, core }) {
  const run = context.payload.workflow_run;
  const repo = context.repo;
  const actions = github.rest.actions;
  const { data: { jobs } } = await actions.listJobsForWorkflowRunAttempt({
    ...repo, run_id: run.id, attempt_number: 1, per_page: 100,
  });
  const failed = jobs.filter(job => !['success', 'skipped'].includes(job.conclusion));
  const missing = [];
  for (const job of failed) {
    if (await unassigned(github, repo, job)) missing.push(job);
  }
  if (!missing.length) return core.info('没有因托管机器分配失败而未执行的任务。');

  // PR 已更新或有人已手动重跑时，不再启动旧任务，避免挤掉新一轮检查。
  const { data: { workflow_runs: [latest] } } = await actions.listWorkflowRuns({
    ...repo, workflow_id: run.workflow_id, branch: run.head_branch, event: 'pull_request', per_page: 1,
  });
  if (latest?.id !== run.id || latest.run_attempt !== 1 || latest.status !== 'completed') {
    return core.info('当前分支已有更新的运行或重跑。');
  }
  if (missing.length === 1) {
    await github.request('POST /repos/{owner}/{repo}/actions/jobs/{job_id}/rerun', {
      ...repo, job_id: missing[0].id,
    });
  } else {
    // 同一轮不能并发请求多个重跑。混有业务失败时禁止批量重试。
    if (failed.some(job => !missing.includes(job)
        && !(job.conclusion === 'failure' && summaries.has(job.name)))) {
      return core.warning('多个任务未分配机器且另有失败或取消，请人工核对。');
    }
    await github.request('POST /repos/{owner}/{repo}/actions/runs/{run_id}/rerun-failed-jobs', {
      ...repo, run_id: run.id,
    });
  }
  core.info(`已请求重跑 #${run.run_number} 未分配机器的任务：${missing.map(job => job.name).join('、')}`);
}

module.exports = { retryUnassigned };
