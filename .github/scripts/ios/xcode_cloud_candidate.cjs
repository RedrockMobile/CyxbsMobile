const { createHash } = require('node:crypto');
const { appendFileSync, readFileSync, writeFileSync } = require('node:fs');
const { join } = require('node:path');
const { setTimeout: sleep } = require('node:timers/promises');
const { bundleId, request, required } = require('./app_store_connect.cjs');

const archiveScheme = 'CyxbsMobile2019_iOS';

/** Cloud 按分支创建构建，必须用 Apple 返回的提交号证明构建属于本次 PR。 */
function verifyCommit(attributes, expectedSha, requiredOnCompletion = false) {
  const sha = attributes.sourceCommit?.commitSha;
  if ((sha || requiredOnCompletion) && sha !== expectedSha) {
    throw new Error(`Cloud 构建提交 ${sha || '未返回'} 与 PR 提交 ${expectedSha} 不一致。`);
  }
}

/** 找到 Cloud 仓库中未删除的 PR 来源分支，分支数多时沿 Apple 分页查找。 */
async function findBranch(repositoryId, branch) {
  let page = `/v1/scmRepositories/${encodeURIComponent(repositoryId)}/gitReferences?limit=200`;
  while (page) {
    const result = await request(page);
    const match = result.data.find(({ attributes }) =>
      !attributes.isDeleted && attributes.canonicalName === `refs/heads/${branch}`);
    if (match) return match;
    page = result.links?.next;
  }
  throw new Error(`Xcode Cloud 连接的仓库找不到分支 ${branch}。`);
}

/** 归档沿用工程中的 App 和 Widget 版本，在消耗 Cloud 构建额度前核对 PR 标题。 */
function verifyArchiveVersion() {
  const version = required('RELEASE_VERSION');
  const project = readFileSync(
    'cyxbs-applications/pro/iosApp/CyxbsMobile2019_iOS.xcodeproj/project.pbxproj', 'utf8',
  );
  const versions = [...project.matchAll(/^\s*MARKETING_VERSION\s*=\s*([^;\s]+);/gm)]
    .map(([, value]) => value);
  if (!versions.length || !versions.every(value => value === version)) {
    throw new Error(`PR 版本为 ${version}，请将 iOS App 和 Widget 的 MARKETING_VERSION 都设为该版本。`);
  }
}

/** 在创建构建前拒绝错误的 Scheme、测试动作或仅供内部测试的归档。 */
function verifyArchiveWorkflow(attributes) {
  const { actions, isEnabled } = attributes;
  // UI 已由 GitHub 运行，Cloud 只允许一次可用于正式提审的归档。
  const archive = actions?.[0];
  if (!isEnabled || actions?.length !== 1 || archive.actionType !== 'ARCHIVE'
      || archive.scheme !== archiveScheme || archive.platform !== 'IOS'
      || archive.buildDistributionAudience !== 'APP_STORE_ELIGIBLE') {
    throw new Error(`请启用 Xcode Cloud workflow，仅保留 ${archiveScheme} 的 iOS 归档并选择 TestFlight and App Store。`);
  }
}

/** 核对 App、仓库和归档方式后启动一次 Cloud 真机归档，返回运行 ID。 */
async function startBuild(expectedSha) {
  verifyArchiveVersion();
  const workflowId = required('XCODE_CLOUD_WORKFLOW_ID');
  const { data: workflow, included } = await request(
    `/v1/ciWorkflows/${encodeURIComponent(workflowId)}?include=repository,product`,
  );
  verifyArchiveWorkflow(workflow.attributes);
  const repository = included?.find(item =>
    item.type === 'scmRepositories' && item.id === workflow.relationships.repository.data.id);
  const repoName = repository && `${repository.attributes.ownerName}/${repository.attributes.repositoryName}`;
  if (repoName?.toLowerCase() !== required('GITHUB_REPOSITORY').toLowerCase()) {
    throw new Error('Xcode Cloud workflow 连接的仓库与发版 PR 不一致。');
  }
  const product = included.find(item =>
    item.type === 'ciProducts' && item.id === workflow.relationships.product.data.id);
  if (product?.attributes.bundleId !== bundleId) {
    throw new Error(`Xcode Cloud workflow 必须使用正式 iOS 应用 ${bundleId}。`);
  }
  const branch = await findBranch(repository.id, required('PR_HEAD_REF'));
  // 创建请求只发一次。超时后由 GitHub Actions 显示失败，避免自动重试创建重复构建。
  const { data: run } = await request('/v1/ciBuildRuns', {
    data: {
      type: 'ciBuildRuns',
      relationships: {
        workflow: { data: { type: 'ciWorkflows', id: workflowId } },
        sourceBranchOrTag: { data: { type: 'scmGitReferences', id: branch.id } },
      },
    },
  });
  verifyCommit(run.attributes, expectedSha);
  console.log(`Xcode Cloud 已接受构建 #${run.attributes.number}（${run.id}）。`);
  return run.id;
}

/** 等待指定 Cloud 运行，只有当前提交归档成功才能向后续任务传递运行 ID。 */
async function waitForBuild(runId, expectedSha) {
  const path = `/v1/ciBuildRuns/${encodeURIComponent(runId)}`;
  const deadline = Date.now() + 90 * 60_000;
  let previousProgress;
  while (Date.now() < deadline) {
    const { data: run } = await request(path);
    const { attributes } = run;
    const label = `Xcode Cloud #${attributes.number}（${runId}）`;
    verifyCommit(attributes, expectedSha, attributes.executionProgress === 'COMPLETE');
    if (attributes.executionProgress === 'COMPLETE') {
      if (attributes.completionStatus !== 'SUCCEEDED') {
        throw new Error(`${label} 未成功，状态为 ${attributes.completionStatus}。`);
      }
      const { data: actions } = await request(`${path}/actions?limit=200`);
      if (actions.length !== 1 || actions[0].attributes.actionType !== 'ARCHIVE'
          || actions[0].attributes.completionStatus !== 'SUCCEEDED') {
        throw new Error(`${label} 未完成预期的正式归档。`);
      }
      const message = `${label} 的 iOS 正式归档已通过。`;
      console.log(message);
      appendFileSync(required('GITHUB_STEP_SUMMARY'),
        `## iOS 正式归档通过\n\n${message}\n\n提交 \`${expectedSha}\` · [App Store Connect](https://appstoreconnect.apple.com/apps)\n`);
      return;
    }
    // 保持原轮询频率，仅在状态变化时记录，避免长时间归档刷屏。
    if (attributes.executionProgress !== previousProgress) {
      previousProgress = attributes.executionProgress;
      console.log(`${label} 当前状态为 ${previousProgress}，每 30 秒复查一次。`);
    }
    await sleep(30_000);
  }
  throw new Error(`等待 Xcode Cloud 构建 ${runId} 超过 90 分钟。`);
}

/** Cloud 归档完成后按运行 ID 查询上传结果，等 Apple 处理完再返回唯一的 iOS Build。 */
async function waitForUploadedBuild(runId, version) {
  const query = new URLSearchParams({
    'filter[preReleaseVersion.platform]': 'IOS',
    include: 'preReleaseVersion',
  });
  const path = `/v1/ciBuildRuns/${encodeURIComponent(runId)}/builds?${query}`;
  const deadline = Date.now() + 30 * 60_000;
  let previousState;
  while (Date.now() < deadline) {
    const { data: builds, included } = await request(path);
    if (builds.length > 1) throw new Error('本次 Cloud 运行关联了多个 iOS Build，无法唯一确定候选包。');
    const build = builds[0];
    if (build && build.attributes.processingState !== 'PROCESSING') {
      const { processingState, buildAudienceType, expired } = build.attributes;
      if (processingState !== 'VALID' || buildAudienceType !== 'APP_STORE_ELIGIBLE' || expired) {
        throw new Error(`候选 Build ${build.id} 无法分发，处理状态 ${processingState}，发布类型 ${buildAudienceType}，过期 ${expired}。`);
      }
      const release = included?.find(item =>
        item.type === 'preReleaseVersions' && item.id === build.relationships.preReleaseVersion.data.id);
      if (release?.attributes.version !== version) {
        throw new Error(`候选 Build 的 iOS 版本 ${release?.attributes.version || '未返回'} 与 PR 版本 ${version} 不一致。`);
      }
      return build;
    }
    // Apple 创建 Build 记录和完成处理是两个阶段，分别提示一次。
    const state = build ? 'Apple 正在处理归档' : '等待 Apple 创建 Build';
    if (state !== previousState) {
      previousState = state;
      console.log(`Xcode Cloud ${runId}：${state}，每 30 秒复查一次。`);
    }
    await sleep(30_000);
  }
  throw new Error(`Apple 未在 30 分钟内处理好 Cloud 运行 ${runId} 的 iOS Build。`);
}

/** 等待处理期间 PR 可能更新，向测试组分发前重新核对原始标题和正文。 */
async function verifyCurrentPullRequest(expectedSha) {
  const repo = required('GITHUB_REPOSITORY');
  const number = encodeURIComponent(required('PR_NUMBER'));
  const response = await fetch(`${required('GITHUB_API_URL')}/repos/${repo}/pulls/${number}`, {
    headers: { Authorization: `Bearer ${required('GH_TOKEN')}` },
    redirect: 'error',
    signal: AbortSignal.timeout(30_000),
  });
  if (!response.ok) throw new Error(`读取发版 PR #${number} 失败，HTTP ${response.status}。`);
  const pr = await response.json();
  if (pr.state !== 'open' || pr.draft || pr.head.sha !== expectedSha || pr.title !== required('PR_TITLE')
      || (pr.body || '') !== required('PR_BODY')) {
    throw new Error(`发版 PR #${number} 已更新或关闭，请使用当前 PR 的检查结果。`);
  }
  return pr.number;
}

/** 将通过所选平台检查的同一 Build 分发到指定内部组，并记录上线时需要的 Build ID。 */
async function distributeToTestFlight(expectedSha) {
  const runId = required('XCODE_CLOUD_RUN_ID');
  const version = required('RELEASE_VERSION');
  const notes = required('RELEASE_NOTES');
  const groupId = required('TESTFLIGHT_BETA_GROUP_ID');
  const path = `/v1/betaGroups/${encodeURIComponent(groupId)}`;
  const { data: group, included } = await request(`${path}?include=app`);
  const app = included?.find(item => item.type === 'apps' && item.id === group.relationships.app.data.id);
  if (app?.attributes.bundleId !== bundleId
      || !group.attributes.isInternalGroup || group.attributes.hasAccessToAllBuilds) {
    throw new Error(`请选择 ${bundleId} 的指定构建内部测试组，并关闭该组自动接收全部构建。`);
  }
  const build = await waitForUploadedBuild(runId, version);
  // 重跑时已分发过的 Build 直接复用，避免重复提交关系。
  const link = `${path}/relationships/builds`;
  let page = `${link}?limit=200`;
  let assigned = false;
  while (page && !assigned) {
    const result = await request(page);
    assigned = result.data.some(item => item.id === build.id);
    page = result.links?.next;
  }
  const number = await verifyCurrentPullRequest(expectedSha);
  if (!assigned) {
    await request(link, { data: [{ type: 'builds', id: build.id }] });
  }
  const candidate = {
    pullRequestNumber: number,
    sourceSha: expectedSha,
    releaseNotesSha256: createHash('sha256').update(notes).digest('hex'),
    version,
    // PR 发版编号用于绑定候选，Apple 分配的实际构建号单独记录。
    releaseTag: required('RELEASE_TAG'),
    buildNumber: build.attributes.version,
    buildId: build.id,
    cloudRunId: runId,
  };
  writeFileSync(join(required('RUNNER_TEMP'), 'testflight-build.json'),
    JSON.stringify(candidate, null, 2) + '\n');
  const message = `iOS ${version} (${candidate.buildNumber}) 已加入 TestFlight 内部组「${group.attributes.name}」。`;
  console.log(message);
  appendFileSync(required('GITHUB_STEP_SUMMARY'),
    `## TestFlight 内部测试\n\n${message}\n\nBuild ID \`${build.id}\` · [App Store Connect](https://appstoreconnect.apple.com/apps)\n`);
}

/** 先归档并核对结果，后续分发任务只使用已确认的运行 ID。 */
async function main() {
  const sha = required('PR_HEAD_SHA');
  if (!/^[0-9a-f]{40}$/.test(sha)) throw new Error('PR 来源提交 SHA 无效。');
  const command = process.argv[2];
  if (command === 'archive') {
    const runId = await startBuild(sha);
    await waitForBuild(runId, sha);
    appendFileSync(required('GITHUB_OUTPUT'), `run_id=${runId}\n`);
  } else if (command === 'distribute') {
    await distributeToTestFlight(sha);
  } else {
    throw new Error('请指定 archive 或 distribute。');
  }
}

main().catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});
