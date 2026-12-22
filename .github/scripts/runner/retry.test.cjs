const assert = require('node:assert/strict');
const { test } = require('node:test');
const { retryUnassigned } = require('./retry.cjs');

// #759 的 API 把未分配机器的测试记为 cancelled，只有检查注释说明具体原因。
const pending = { id: 11, name: 'iOS / Test · 事务和清单', conclusion: 'cancelled',
  runner_id: 0, steps: [], check_run_url: 'https://api.github.com/repos/team/app/check-runs/21' };
const summary = { id: 12, name: 'Check PR Results', runner_id: 5, conclusion: 'failure' };
const unavailable = 'The job was not acquired by Runner of type hosted even after multiple attempts';

/** 模拟 GitHub 的首次运行和当前最新运行，只记录重跑请求，不访问网络。 */
async function requests(jobs, { latest = {}, message = unavailable } = {}) {
  const calls = [];
  const run = { id: 7, workflow_id: 8, head_branch: 'feature', status: 'completed', run_attempt: 1 };
  const context = { repo: { owner: 'team', repo: 'app' }, payload: { workflow_run: run } };
  const github = {
    rest: {
      actions: {
        listJobsForWorkflowRunAttempt: async () => ({ data: { jobs } }),
        listWorkflowRuns: async () => ({ data: { workflow_runs: [{ ...run, ...latest }] } }),
      },
      checks: { listAnnotations: async () => ({ data: [{ annotation_level: 'failure', message }] }) },
    },
    request: async (route, params) => calls.push([route, params.job_id ?? params.run_id]),
  };
  await retryUnassigned({ github, context, core: { info() {}, warning() {} } });
  return calls;
}

test('仅重跑未分配机器的任务，保留其他任务的结果', async () => {
  assert.deepEqual(await requests([pending, summary]), [
    ['POST /repos/{owner}/{repo}/actions/jobs/{job_id}/rerun', pending.id],
  ]);
});

test('已执行、手动取消、已重跑或有更新提交时不自动重跑', async () => {
  assert.deepEqual(await requests([{ ...pending, steps: [{ name: 'Set up job' }] }]), []);
  assert.deepEqual(await requests([pending], { message: 'The operation was canceled.' }), []);
  assert.deepEqual(await requests([pending], { latest: { run_attempt: 2 } }), []);
  assert.deepEqual(await requests([pending], { latest: { id: 9 } }), []);
});

test('多台机器均未分配时只请求一次，另有业务失败或超时则禁止批量重跑', async () => {
  const jobs = [pending, { ...pending, id: 13, name: 'iOS / Test · 登录和课表' }, summary];
  assert.deepEqual(await requests(jobs), [
    ['POST /repos/{owner}/{repo}/actions/runs/{run_id}/rerun-failed-jobs', 7],
  ]);
  for (const conclusion of ['failure', 'timed_out']) {
    assert.deepEqual(await requests([...jobs, { name: 'Android / Test · 登录和课表', runner_id: 4, conclusion }]), []);
  }
});
