const { execFileSync } = require('node:child_process');
const { createHash } = require('node:crypto');
const { appendFileSync, readFileSync, writeFileSync } = require('node:fs');
const { join } = require('node:path');
const timers = require('node:timers/promises');
const { required } = require('./app_store_connect.cjs');
const { archiveVersion } = require('./xcode_cloud_candidate.cjs');

/** 仅从日常工作流查找本仓库合入 develop 的完整提交，不能退回到其他提交的成功包。 */
function findDailyRun(repo, sha) {
  const path = `repos/${repo}/actions/workflows/ios-daily.yml/runs?event=push&branch=develop&head_sha=${sha}&per_page=100`;
  // 运行列表包含大量仓库数据，先在 gh 内只保留身份和状态，避免超出子进程输出上限。
  const fields = '[.workflow_runs[] | {id, display_title, status, html_url, repo: .head_repository.full_name}]';
  const runs = JSON.parse(execFileSync('gh', ['api', path, '--jq', fields], { encoding: 'utf8' }));
  return runs.find(run => run.repo === repo && run.display_title === `develop ${sha}`);
}

/** 单独重跑外测时沿用前一次成功归档；若重跑归档本身，则只看最新一次归档结果。 */
function readArchiveJob(id) {
  const path = `repos/${required('GITHUB_REPOSITORY')}/actions/runs/${id}/jobs?filter=all&per_page=100`;
  // Jobs API 返回 ios-daily.yml 中的显示名，只等归档完成，不等外测。
  const query = '[.jobs[] | select(.name == "iOS / Archive for TestFlight")] | max_by(.id) | {status, conclusion}';
  const job = JSON.parse(execFileSync('gh', ['api', path, '--jq', query], { encoding: 'utf8' }));
  if (job.status) return job;
  // confirm 尚未完成时，GitHub 可能还没有创建 archive。只在这个窗口查运行状态，
  // 运行已结束仍无归档时直接重打，不用等到轮询超时。
  const run = `repos/${required('GITHUB_REPOSITORY')}/actions/runs/${id}`;
  return JSON.parse(execFileSync('gh', ['api', run, '--jq', '{status}'], { encoding: 'utf8' }));
}

/** 只等已触发的同版本归档，不等外测。没有可用包时由合入后的 release 重新归档。 */
async function waitForDailyRun(run, readJob = readArchiveJob) {
  if (!run) return;
  console.log(`核对日常归档 ${run.html_url}`);
  // 跟随 ios-daily.yml 的归档任务上限，避免日常包仍在构建时就安排二次归档。
  const deadline = Date.now() + 300 * 60_000;
  while (Date.now() < deadline) {
    const job = readJob(run.id);
    if (job.status === 'completed') {
      return job.conclusion === 'success' ? String(run.id) : undefined;
    }
    if (!job.status && run.status === 'completed') return;
    await timers.setTimeout(60_000);
  }
  console.log('等待日常归档超时，合入后由 release 归档。');
}

/** 无论复用还是重新归档，都将版本、文案和通过测试的源码绑定到本次 PR。 */
function releasePlan(pr, plan, workflowRunId) {
  return {
    sourceSha: pr.head.sha, version: plan.version, workflowRunId,
    pullRequestNumber: pr.number, releaseTag: plan.tag,
    releaseNotesSha256: createHash('sha256').update(plan.ios).digest('hex'),
  };
}

/** 已有归档记录必须严格匹配，不能将来源异常当作没有包。 */
function releaseCandidate(daily, dailyRunId, pr, plan, workflowRunId) {
  if (daily.dailyRunId !== dailyRunId || daily.sourceSha !== pr.head.sha || daily.version !== plan.version
      || !daily.cloudRunId || !daily.buildId || !/^\d+(\.\d+){0,2}$/.test(daily.buildNumber)) {
    throw new Error('develop 的 TestFlight 记录与日常任务、发版提交或版本不符，请核对工程版本和 PR 标题。');
  }
  return { ...daily, ...releasePlan(pr, plan, workflowRunId) };
}

/** 旧记录没有到期时间时由 Apple 复核。已知过期或到期时间无效时不再复用。 */
function isDailyBuildExpired(candidate) {
  return Boolean(candidate.expirationDate && !(Date.parse(candidate.expirationDate) > Date.now()));
}

/** 只从对应日常运行下载未过期的记录，GitHub 查询异常仍需报错。 */
async function readDaily(sha) {
  const repo = required('GITHUB_REPOSITORY');
  const dailyRunId = await waitForDailyRun(findDailyRun(repo, sha));
  if (!dailyRunId) return;
  const artifacts = JSON.parse(execFileSync('gh', ['api',
    `repos/${repo}/actions/runs/${dailyRunId}/artifacts?name=ios-daily-build`], { encoding: 'utf8' }));
  if (!artifacts.artifacts.some(item => item.name === 'ios-daily-build' && !item.expired)) return;
  const temp = required('RUNNER_TEMP');
  execFileSync('gh', ['run', 'download', dailyRunId, '--repo', repo,
    '--name', 'ios-daily-build', '--dir', join(temp, 'daily')], { stdio: 'inherit' });
  const daily = JSON.parse(readFileSync(join(temp, 'daily', 'daily-build.json'), 'utf8'));
  return { daily, dailyRunId };
}

/** 不同版本不用等日常归档。内外测均未勾选或没有可复用记录时，只登记合入后重打的计划。 */
async function selectCandidate(pr, plan, sourceVersion, workflowRunId, load = readDaily) {
  const match = sourceVersion === plan.version && await load(pr.head.sha);
  if (match) {
    // 先验证提交和版本，不能因为记录过期就忽略来源错误。旧记录没有到期时间，提审前仍由 Apple 复核。
    const candidate = releaseCandidate(match.daily, match.dailyRunId, pr, plan, workflowRunId);
    if (!isDailyBuildExpired(candidate)) return candidate;
    console.log('日常 Build 已过期，合入后由 release 重新归档。');
  }
  return { ...releasePlan(pr, plan, workflowRunId), rebuild: true, sourceVersion };
}

/** 从检出的 PR 原始提交读取版本，只向 GitHub 写入候选清单，不访问 Apple。 */
async function main() {
  const { pull_request: pr } = JSON.parse(readFileSync(required('GITHUB_EVENT_PATH'), 'utf8'));
  const plan = JSON.parse(required('RELEASE_PLAN'));
  if (pr.head.repo.full_name !== required('GITHUB_REPOSITORY') || pr.head.ref !== 'develop'
      || pr.base.ref !== 'release' || !plan.ios) {
    throw new Error('只有本仓库 develop 到 release 的 iOS 发版 PR 能生成提审清单。');
  }
  const candidate = await selectCandidate(pr, plan, archiveVersion(), required('GITHUB_RUN_ID'));
  writeFileSync(join(required('RUNNER_TEMP'), 'testflight-build.json'), JSON.stringify(candidate, null, 2) + '\n');
  if (candidate.rebuild) {
    console.log(`develop 为 ${candidate.sourceVersion}，合入 release 后重新归档 iOS ${candidate.version}。`);
    appendFileSync(required('GITHUB_OUTPUT'), `rebuild_from=${candidate.sourceVersion}\n`);
  } else {
    appendFileSync(required('GITHUB_OUTPUT'), `build_number=${candidate.buildNumber}\ndaily_run_id=${candidate.dailyRunId}\n`);
  }
}

if (require.main === module) main().catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});

module.exports = { isDailyBuildExpired, releaseCandidate, selectCandidate, waitForDailyRun };
