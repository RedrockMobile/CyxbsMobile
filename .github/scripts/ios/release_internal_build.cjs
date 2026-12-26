const { execFileSync } = require('node:child_process');
const { mkdtempSync, readFileSync, rmSync } = require('node:fs');
const { join } = require('node:path');
const { required } = require('./app_store_connect.cjs');
const { isDailyBuildExpired } = require('./release_candidate.cjs');

/** 标签和附件共用同一标识。PR、提交、版本或 Gradle 构建号变化后都不能取到上一包。 */
function internalTag(pr) {
  return `ios-release-pr-${pr.number}-internal-${pr.head.sha}-${pr.title.slice(1).replace(/-ios$/, '')}`;
}

/** 按运行编号下载受保护工作流的构建记录，不从 PR 评论或候选工作流接收 Apple Build ID。 */
function downloadRecord(repo, runId, name) {
  const dir = mkdtempSync(join(required('RUNNER_TEMP'), 'ios-internal-'));
  try {
    execFileSync('gh', ['run', 'download', String(runId), '--repo', repo, '--name', name, '--dir', dir]);
    return JSON.parse(readFileSync(join(dir, 'internal-build.json'), 'utf8'));
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

/** 内测分发失败也可复用成功的归档。只接受默认分支上由勾选事件生成、且尚未过期的记录。 */
async function readInternalBuild({ github, context }, pr, version, download = downloadRecord) {
  const name = internalTag(pr);
  const repo = context.repo;
  const fullName = `${repo.owner}/${repo.repo}`;
  const { data } = await github.rest.actions.listArtifactsForRepo({ ...repo, name, per_page: 100 });
  for (const artifact of data.artifacts) {
    if (artifact.name !== name || artifact.expired || artifact.workflow_run?.head_sha !== pr.head.sha) continue;
    const { data: run } = await github.rest.actions.getWorkflowRun({ ...repo, run_id: artifact.workflow_run.id });
    if (run.path !== '.github/workflows/ios-release-internal.yml' || run.event !== 'issue_comment'
        || run.head_repository?.full_name !== fullName || run.head_branch !== 'develop' || run.head_sha !== pr.head.sha) continue;
    const build = download(fullName, run.id, name);
    if (build.tag !== name || build.sourceSha !== pr.head.sha || build.version !== version
        || !build.cloudRunId || !build.buildId || !build.buildNumber || !build.expirationDate) {
      throw new Error('内测归档与当前 PR 提交或版本不符。');
    }
    if (!isDailyBuildExpired(build)) return build;
  }
}

module.exports = { internalTag, readInternalBuild };
