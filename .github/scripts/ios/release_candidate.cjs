const { execFileSync } = require('node:child_process');
const { createHash } = require('node:crypto');
const { appendFileSync, readFileSync, writeFileSync } = require('node:fs');
const { join } = require('node:path');
const timers = require('node:timers/promises');
const { required } = require('./app_store_connect.cjs');

/** 仅从日常工作流查找本仓库合入 develop 的完整提交，不能退回到其他提交的成功包。 */
function findDailyRun(repo, sha) {
  const path = `repos/${repo}/actions/workflows/ios-daily.yml/runs?event=pull_request&per_page=100`;
  // 运行列表包含大量仓库数据，先在 gh 内只保留身份和状态，避免超出子进程输出上限。
  const fields = '[.workflow_runs[] | {id, display_title, status, html_url, repo: .head_repository.full_name}]';
  const runs = JSON.parse(execFileSync('gh', ['api', path, '--jq', fields], { encoding: 'utf8' }));
  return runs.find(run => run.repo === repo && run.display_title === `develop ${sha}`);
}

/** 单独重跑外测时沿用前一次成功归档；若重跑归档本身，则只看最新一次归档结果。 */
function readArchiveJob(id) {
  const path = `repos/${required('GITHUB_REPOSITORY')}/actions/runs/${id}/jobs?filter=all&per_page=100`;
  const query = '[.jobs[] | select(.name == "archive")] | max_by(.id) | {status, conclusion}';
  return JSON.parse(execFileSync('gh', ['api', path, '--jq', query], { encoding: 'utf8' }));
}

/** 只等待归档及记录上传。外测可能仍在运行或已经失败，不能依赖整个工作流的结论。 */
async function waitForDailyRun(run, readJob = readArchiveJob) {
  if (!run) throw new Error('找不到当前提交的 iOS Daily TestFlight，请确认 develop 合入后触发了日常归档。');
  console.log(`核对日常归档 ${run.html_url}`);
  const deadline = Date.now() + 130 * 60_000;
  while (Date.now() < deadline) {
    const job = readJob(run.id);
    if (job.status === 'completed') {
      if (job.conclusion !== 'success') {
        throw new Error(`日常归档结果为 ${job.conclusion}，请修复日常归档后重跑本检查。`);
      }
      return String(run.id);
    }
    if (!job.status && run.status === 'completed') throw new Error('日常任务缺少 archive 归档记录。');
    await timers.setTimeout(60_000);
  }
  throw new Error('等待日常归档超时，请在上传成功后重跑本检查。');
}

/** 把同一提交的日常包和本次发版文案绑定。合入后只允许提审这份清单里的 Build。 */
function releaseCandidate(daily, dailyRunId, pr, plan, workflowRunId) {
  if (daily.dailyRunId !== dailyRunId || daily.sourceSha !== pr.head.sha || daily.version !== plan.version
      || !daily.cloudRunId || !daily.buildId || !/^\d+(\.\d+){0,2}$/.test(daily.buildNumber)) {
    throw new Error('develop 的 TestFlight 记录与日常任务、发版提交或版本不符，请核对工程版本和 PR 标题。');
  }
  return {
    ...daily, workflowRunId, pullRequestNumber: pr.number, releaseTag: plan.tag,
    releaseNotesSha256: createHash('sha256').update(plan.ios).digest('hex'),
  };
}

/** 仅使用 GitHub 只读令牌下载日常构建信息，输出供提审和 PR 评论使用的记录。 */
async function main() {
  const { pull_request: pr } = JSON.parse(readFileSync(required('GITHUB_EVENT_PATH'), 'utf8'));
  const repo = required('GITHUB_REPOSITORY');
  const plan = JSON.parse(required('RELEASE_PLAN'));
  if (pr.head.repo.full_name !== repo || pr.head.ref !== 'develop' || pr.base.ref !== 'release' || !plan.ios) {
    throw new Error('只有本仓库 develop 到 release 的 iOS 发版 PR 能生成提审清单。');
  }
  const dailyRunId = await waitForDailyRun(findDailyRun(repo, pr.head.sha));
  const temp = required('RUNNER_TEMP');
  execFileSync('gh', ['run', 'download', dailyRunId, '--repo', repo,
    '--name', 'ios-daily-build', '--dir', join(temp, 'daily')], { stdio: 'inherit' });
  const daily = JSON.parse(readFileSync(join(temp, 'daily', 'daily-build.json'), 'utf8'));
  const candidate = releaseCandidate(daily, dailyRunId, pr, plan, required('GITHUB_RUN_ID'));
  writeFileSync(join(temp, 'testflight-build.json'), JSON.stringify(candidate, null, 2) + '\n');
  appendFileSync(required('GITHUB_OUTPUT'), `build_number=${candidate.buildNumber}\ndaily_run_id=${dailyRunId}\n`);
}

if (require.main === module) main().catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});

module.exports = { releaseCandidate, waitForDailyRun };
