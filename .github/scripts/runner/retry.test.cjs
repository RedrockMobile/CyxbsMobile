const assert = require('node:assert/strict');
const { test } = require('node:test');
const { planRetry, retryUnassigned } = require('./retry.cjs');

// #759 的 API 把未分配机器的测试记为 cancelled，只有检查注释说明具体原因。
const pending = { id: 11, name: 'iOS / Test · 事务和清单', conclusion: 'cancelled',
  runner_id: 0, steps: [], check_run_url: 'https://api.github.com/repos/team/app/check-runs/21' };
const summary = { id: 12, name: 'Check PR Results', runner_id: 5, conclusion: 'failure' };
const unavailable = 'The job was not acquired by Runner of type hosted even after multiple attempts';

/** 模拟只读检查和重跑任务间的 JSON 传递，记录实际发出的重跑请求。 */
async function requests(jobs, {
  latest = {}, message = unavailable, attempt = 1, file = 'main', event = 'pull_request',
  branch = 'develop', state = 'open', sha = 'commit', conclusion = 'failure',
} = {}) {
  const calls = [];
  const run = { id: 7, workflow_id: 8, head_branch: branch, status: 'completed', run_attempt: attempt,
    path: `.github/workflows/${file}.yml`, event, conclusion, head_sha: 'commit', display_title: 'develop #42 · 测试' };
  const context = { repo: { owner: 'team', repo: 'app' }, payload: { workflow_run: run } };
  const github = {
    paginate: async (method, args) => {
      assert.equal(method, github.rest.actions.listJobsForWorkflowRunAttempt);
      assert.equal(args.attempt_number, attempt);
      return jobs;
    },
    rest: {
      actions: {
        listJobsForWorkflowRunAttempt() {},
        getWorkflowRun: async () => {
          return { data: { ...run, ...latest, id: run.id } };
        },
        listWorkflowRuns: async () => ({ data: { workflow_runs: [{ ...run, ...latest }] } }),
      },
      pulls: { get: async ({ pull_number }) => {
        assert.equal(pull_number, 42);
        return { data: { state, head: { sha } } };
      } },
      repos: { getBranch: async () => ({ data: { commit: { sha } } }) },
      checks: { listAnnotations: async () => ({ data: [{ annotation_level: 'failure', message }] }) },
    },
    request: async (route, params) => calls.push([route, params.job_id ?? params.run_id]),
  };
  const client = { github, context, core: { info() {}, warning() {} } };
  const plan = await planRetry(client);
  assert.deepEqual(calls, []);
  if (plan) {
    assert.deepEqual(Object.keys(plan), ['jobIds']);
    await retryUnassigned(client, JSON.parse(JSON.stringify(plan)));
  }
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
  assert.deepEqual(await requests([pending], { state: 'closed' }), []);
  assert.deepEqual(await requests([pending], { sha: 'newer' }), []);
  assert.deepEqual(await requests([pending], { conclusion: 'cancelled' }), []);
});

test('连续五次直接申请机器，第六次执行失败后停止', async () => {
  for (let attempt = 1; attempt <= 6; attempt++) {
    const result = await requests([pending], { file: 'release-candidate', attempt });
    assert.equal(result.length, attempt <= 5 ? 1 : 0);
  }
});

test('第五次重试也核对最新提交，人工重跑过则跳过', async () => {
  assert.deepEqual(await requests([pending], { attempt: 5, sha: 'newer' }), []);
  assert.deepEqual(await requests([pending], { attempt: 5, latest: { run_attempt: 6 } }), []);
});

test('业务失败和主动取消都不请求重跑', async () => {
  assert.deepEqual(await requests([summary]), []);
  assert.deepEqual(await requests([pending], { message: 'The operation was canceled.' }), []);
});

test('缓存预热和 Web 只重跑 develop 最新提交的最新运行', async () => {
  for (const file of ['shared-cache', 'deploy-compose-wasm']) {
    const options = { file, event: 'push' };
    assert.equal((await requests([pending], options)).length, 1);
    assert.equal((await requests([pending], { ...options, event: 'workflow_dispatch' })).length, 1);
    assert.deepEqual(await requests([pending], { ...options, sha: 'newer' }), []);
    assert.deepEqual(await requests([pending], { ...options, latest: { id: 8 } }), []);
    assert.deepEqual(await requests([pending], { ...options, branch: 'release' }), []);
  }
});

test('其他 PR 关闭或其他 Build 开始跟踪，不覆盖当前清理或审核查询', async () => {
  for (const [file, event] of [['pr-cache-cleanup', 'pull_request_target'],
    ['ios-review', 'workflow_dispatch'], ['ios-review', 'issue_comment']]) {
    const jobs = [...Array(110).fill({ conclusion: 'success' }), pending];
    assert.equal((await requests(jobs, { file, event, latest: { id: 8 } })).length, 1);
    assert.deepEqual(await requests(jobs, { file, event, latest: { run_attempt: 2 } }), []);
  }
});

test('手动 PR 构建、签名、TestFlight 上传和正式发布不加入重试', async () => {
  for (const [file, event] of [['main', 'workflow_dispatch'], ['android-sign', 'workflow_dispatch'],
    ['ios-daily', 'push'], ['release-publish', 'push']]) {
    assert.deepEqual(await requests([pending], { file, event }), []);
  }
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
