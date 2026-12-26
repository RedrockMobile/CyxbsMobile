const { execFileSync } = require('node:child_process');
const { appendFileSync } = require('node:fs');
const { join } = require('node:path');
const timers = require('node:timers/promises');
const { bundleId, request, required } = require('./app_store_connect.cjs');
const { checkDistribution } = require('./rejection.cjs');

const archiveScheme = 'CyxbsMobile2019_iOS';
// 日常和正式归档共用等待策略。Apple 处理已上传 Build 的时间另算。
const cloudTimeoutHours = 4;
const cloudPollMinutes = 2;

/** Cloud 按分支创建构建，必须用 Apple 返回的提交号证明构建属于本次 PR。 */
function verifyCommit(attributes, expectedSha, requiredOnCompletion = false) {
  const sha = attributes.sourceCommit?.commitSha;
  if ((sha || requiredOnCompletion) && sha !== expectedSha) {
    throw new Error(`Cloud 构建提交 ${sha || '未返回'} 与目标提交 ${expectedSha} 不一致。`);
  }
}

/** 日常归档用分支，正式重打与补发用固定标签。新标签可能稍后才同步到 Cloud。 */
async function findRef(repositoryId, ref) {
  let page = `/v1/scmRepositories/${encodeURIComponent(repositoryId)}/gitReferences?limit=200`;
  while (page) {
    const result = await request(page);
    const match = result.data.find(({ attributes }) =>
      !attributes.isDeleted && attributes.canonicalName === ref);
    if (match) return match;
    page = result.links?.next;
  }
}

/** 与 Xcode 共用当前检出的 Gradle 版本解析，忽略开发版本后缀。 */
function archiveVersion(cwd = process.cwd()) {
  const args = [join(__dirname, '../release/version.py'), 'ios'];
  return execFileSync('python3', args, { cwd, encoding: 'utf8' }).trim();
}

/** develop 只归档一次，日常外测包必须同时具备正式提审资格。 */
function verifyArchiveWorkflow(attributes) {
  const { actions, isEnabled } = attributes;
  // UI 已由 GitHub 运行，Cloud 只运行一次真机归档。
  const archive = actions?.[0];
  if (!isEnabled || actions?.length !== 1 || archive.actionType !== 'ARCHIVE'
      || archive.scheme !== archiveScheme || archive.platform !== 'IOS'
      || archive.buildDistributionAudience !== 'APP_STORE_ELIGIBLE') {
    throw new Error(`请启用 Xcode Cloud 工作流，仅保留 ${archiveScheme} 的 iOS 归档，并将「分发准备」设为 App Store Connect。`);
  }
}

/** 新建和恢复共用产品、仓库和正式 App 校验，恢复时无需启动新构建。 */
async function archiveWorkflow() {
  const workflowId = required('XCODE_CLOUD_WORKFLOW_ID');
  const { data: workflow, included } = await request(
    `/v1/ciWorkflows/${encodeURIComponent(workflowId)}?include=repository,product`,
  );
  verifyArchiveWorkflow(workflow.attributes);
  const repository = included?.find(item =>
    item.type === 'scmRepositories' && item.id === workflow.relationships.repository.data.id);
  const repoName = repository && `${repository.attributes.ownerName}/${repository.attributes.repositoryName}`;
  if (repoName?.toLowerCase() !== required('GITHUB_REPOSITORY').toLowerCase()) {
    throw new Error('Xcode Cloud workflow 连接的仓库与 GitHub 仓库不一致。');
  }
  // 直接核对 Cloud 产品对应的应用，外测组尚未配置也能归档并保留正式候选。
  const productId = workflow.relationships.product.data.id;
  const { data: link } = await request(`/v1/ciProducts/${encodeURIComponent(productId)}/relationships/app`);
  const { data: app } = await request(`/v1/apps/${encodeURIComponent(link.id)}`);
  if (app.attributes.bundleId !== bundleId) {
    throw new Error(`Xcode Cloud workflow 必须使用正式 iOS 应用 ${bundleId}。`);
  }
  return { workflowId, repository, app };
}

/** 核对归档标签或分支后启动一次真机归档，保留 Apple 分配的构建编号。 */
async function startBuild({ branch, sha: expectedSha, tag, fix }) {
  const { workflowId, repository, app } = await archiveWorkflow();
  const ref = tag ? `refs/tags/${tag}` : `refs/heads/${branch}`;
  let source = await findRef(repository.id, ref);
  for (let attempt = 0; tag && !source && attempt < 6; attempt++) {
    await timers.setTimeout(10_000);
    source = await findRef(repository.id, ref);
  }
  if (!source) throw new Error(`Xcode Cloud 连接的仓库找不到 ${ref}。`);
  await checkDistribution(app.id, fix);
  // 创建请求只发一次。超时后由 GitHub Actions 显示失败，避免自动重试创建重复构建。
  const { data: run } = await request('/v1/ciBuildRuns', {
    data: {
      type: 'ciBuildRuns',
      relationships: {
        workflow: { data: { type: 'ciWorkflows', id: workflowId } },
        sourceBranchOrTag: { data: { type: 'scmGitReferences', id: source.id } },
      },
    },
  });
  verifyCommit(run.attributes, expectedSha);
  // 手动恢复会从原任务日志取回这行中的运行 ID，保留现有格式以兼容历史归档。
  console.log(`Xcode Cloud 已接受构建 #${run.attributes.number}（${run.id}）。`);
  return { cloudRunId: run.id, cloudBuild: run.attributes.number, appId: app.id };
}

/** 只读取原任务启动的 Cloud 运行。手动参数不匹配或构建仍在执行时停止，不回退到新建归档。 */
async function resumeBuild({ sha, tag, fix, cloudRunId, cloudBuild }) {
  if (!cloudRunId || !cloudBuild || process.env.GITHUB_REF !== 'refs/heads/release') {
    throw new Error('恢复必须在 release 分支使用原归档任务的构建记录。');
  }
  const { workflowId, app } = await archiveWorkflow();
  const { data: run, included } = await request(
    `/v1/ciBuildRuns/${encodeURIComponent(cloudRunId)}?include=workflow,sourceBranchOrTag`,
  );
  const source = included?.find(item => item.type === 'scmGitReferences'
    && item.id === run.relationships.sourceBranchOrTag.data?.id);
  if (run.relationships.workflow.data.id.toLowerCase() !== workflowId.toLowerCase()
      || String(run.attributes.number) !== cloudBuild || source?.attributes.canonicalName !== `refs/tags/${tag}`) {
    throw new Error('Cloud 工作流、构建号或归档标签与原发版不一致。');
  }
  if (run.attributes.executionProgress !== 'COMPLETE') throw new Error('请等原 Cloud 构建成功后再恢复。');
  verifyCommit(run.attributes, sha, true);
  await checkDistribution(app.id, fix);
  console.log(`复用 Xcode Cloud #${cloudBuild}（${cloudRunId}），未启动新构建。`);
  return { cloudRunId, cloudBuild, appId: app.id };
}

/** 内测传入当前 PR 校验函数。过期时停止 GitHub 轮询并返回 false，不影响 Cloud 上的其他构建。 */
async function waitForBuild(runId, expectedSha, isCurrent) {
  const path = `/v1/ciBuildRuns/${encodeURIComponent(runId)}`;
  const deadline = Date.now() + cloudTimeoutHours * 60 * 60_000;
  let previousProgress;
  while (true) {
    if (isCurrent && !await isCurrent()) return false;
    const { data: run } = await request(path);
    const { attributes } = run;
    const label = `Xcode Cloud #${attributes.number}（${runId}）`;
    verifyCommit(attributes, expectedSha, attributes.executionProgress === 'COMPLETE');
    if (attributes.executionProgress === 'COMPLETE') {
      if (attributes.completionStatus !== 'SUCCEEDED') {
        // 只在 Cloud 明确报告构建失败时建修复分支。查询超时、取消、签名配置预检失败不触发。
        if (['FAILED', 'ERRORED'].includes(attributes.completionStatus)) {
          appendFileSync(required('GITHUB_OUTPUT'), 'cloud_failed=true\n');
        }
        throw new Error(`${label} 未成功，状态为 ${attributes.completionStatus}。`);
      }
      const { data: actions } = await request(`${path}/actions?limit=200`);
      if (actions.length !== 1 || actions[0].attributes.actionType !== 'ARCHIVE'
          || actions[0].attributes.completionStatus !== 'SUCCEEDED') {
        throw new Error(`${label} 未完成预期的真机归档。`);
      }
      const message = `${label} 的 iOS 真机归档已通过。`;
      console.log(message);
      // 日常外测和拒审补发都用这个动作的归档取符号，避免相同版本的其他构建混入。
      appendFileSync(required('GITHUB_OUTPUT'), `archive_action_id=${actions[0].id}\n`);
      appendFileSync(required('GITHUB_STEP_SUMMARY'),
        `## iOS 真机归档通过\n\n${message}\n\n提交 \`${expectedSha}\` · [App Store Connect](https://appstoreconnect.apple.com/apps)\n`);
      return true;
    }
    // 只在状态变化时记录，避免长时间归档刷屏。
    if (attributes.executionProgress !== previousProgress) {
      previousProgress = attributes.executionProgress;
      console.log(`${label} 当前状态为 ${previousProgress}，每 ${cloudPollMinutes} 分钟复查一次。`);
    }
    // 截止时再核对一次，避免漏掉最后一个轮询间隔内完成的归档。等待超时不代表 Cloud 失败。
    const remaining = deadline - Date.now();
    if (remaining <= 0) {
      throw new Error(`等待 ${label} 已达 ${cloudTimeoutHours} 小时。请先核对 Cloud 状态，重跑归档会新建构建。`);
    }
    await timers.setTimeout(Math.min(cloudPollMinutes * 60_000, remaining));
  }
}

/** 从 Cloud 运行的关联关系中读取唯一 Build ID，尚未生成时返回空。 */
async function cloudBuildId(runId) {
  // Cloud #18 的 /builds 加 include=preReleaseVersion 后各状态均为 null，改从 Build 详情核对版本和资格。
  const { data, links } = await request(`/v1/ciBuildRuns/${encodeURIComponent(runId)}/relationships/builds?limit=2`);
  if (data.length > 1 || links?.next) throw new Error('本次 Cloud 运行关联了多个 Build，无法唯一确定候选包。');
  return data[0]?.id;
}

/** 按已确认的 ID 查 Apple 详情。信息尚未就绪时返回空，明确失效或归属不符时立即停止。 */
async function readBuildDetails(buildId, version) {
  const query = new URLSearchParams({
    include: 'app,preReleaseVersion',
    'fields[builds]': 'version,processingState,buildAudienceType,expired,expirationDate,app,preReleaseVersion',
    'fields[apps]': 'bundleId,primaryLocale',
    'fields[preReleaseVersions]': 'platform,version',
  });
  const { data: build, included } = await request(`/v1/builds/${encodeURIComponent(buildId)}?${query}`);
  if (build.id !== buildId) throw new Error('Apple 返回的 Build ID 与 Cloud 归档不符。');
  const { processingState, buildAudienceType, expired } = build.attributes;
  if (expired === true || (processingState && !['PROCESSING', 'VALID'].includes(processingState))
      || (buildAudienceType && buildAudienceType !== 'APP_STORE_ELIGIBLE')) {
    throw new Error(`候选 Build ${buildId} 无法分发，处理状态 ${processingState}，发布类型 ${buildAudienceType}，过期 ${expired}。`);
  }
  // 详情同步期间可能缺少字段。只有明确通过三项检查的构建才能用于外测或提审。
  if (processingState !== 'VALID' || buildAudienceType !== 'APP_STORE_ELIGIBLE'
      || expired !== false || !build.attributes.version) return;
  const app = included?.find(item => item.type === 'apps' && item.id === build.relationships.app.data.id);
  const release = included?.find(item => item.type === 'preReleaseVersions'
    && item.id === build.relationships.preReleaseVersion.data.id);
  if (app?.attributes.bundleId !== bundleId || release?.attributes.platform !== 'IOS'
      || release.attributes.version !== version) {
    throw new Error(`Build ${buildId} 与正式 iOS 应用或目标版本 ${version} 不符。`);
  }
  return { build, app };
}

/** 锁定 Cloud 返回的唯一 Build。若内测请求在 Apple 处理期间失效，停止等待并返回空。 */
async function waitForUploadedBuild(runId, version, appId, isCurrent) {
  const deadline = Date.now() + 30 * 60_000;
  let buildId;
  let previousState;
  while (Date.now() < deadline) {
    if (isCurrent && !await isCurrent()) return;
    buildId ??= await cloudBuildId(runId);
    const details = buildId && await readBuildDetails(buildId, version);
    if (details) {
      if (details.app.id !== appId) throw new Error('候选 Build 与 Cloud 归档的应用不符。');
      return details.build;
    }
    const state = buildId ? `等待 Apple 返回 Build ${buildId} 的完整分发状态` : '等待 Apple 创建 Build';
    if (state !== previousState) {
      previousState = state;
      console.log(`Xcode Cloud ${runId}：${state}，每 30 秒复查一次。`);
    }
    await timers.setTimeout(30_000);
  }
  throw new Error(`Cloud ${runId} 的 Build ${buildId || '尚未生成'} 在 30 分钟内未就绪，请在 App Store Connect 核对处理状态。`);
}

/** 从已固定的源码归档，上传后核对真实版本。正式包不主动加入外部测试组。 */
async function archiveRelease(target) {
  const { sha, version } = target;
  // 正式发布仍从 Apple 读取归档动作和 Build 详情，让符号任务与全新归档使用同一条路径。
  if (target.internalBuild) {
    const record = target.internalBuild;
    await waitForBuild(record.cloudRunId, sha);
    if (await cloudBuildId(record.cloudRunId) !== record.buildId) throw new Error('内测 Build 与 Cloud 归档不符。');
    const details = await readBuildDetails(record.buildId, version);
    if (!details || details.build.attributes.version !== record.buildNumber) throw new Error('内测 Build 未就绪或构建号不符。');
    await checkDistribution(details.app.id);
    console.log(`复用内测 Build ${record.buildNumber}，跳过 Cloud 归档。`);
    appendFileSync(required('GITHUB_OUTPUT'), `candidate=${JSON.stringify(record)}\n`);
    return;
  }
  const { cloudRunId, cloudBuild, appId } = process.env.GITHUB_EVENT_NAME === 'workflow_dispatch'
    ? await resumeBuild(target) : await startBuild(target);
  // 即使等待超时，独立的失败通知任务也能给出正确的恢复参数。
  appendFileSync(required('GITHUB_OUTPUT'), `cloud_build=${cloudBuild}\n`);
  await waitForBuild(cloudRunId, sha);
  const build = await waitForUploadedBuild(cloudRunId, version, appId);
  const candidate = { sourceSha: sha, version, cloudRunId, buildId: build.id, buildNumber: build.attributes.version };
  appendFileSync(required('GITHUB_OUTPUT'), `candidate=${JSON.stringify(candidate)}\n`);
}

if (require.main === module) archiveRelease(JSON.parse(required('IOS_ARCHIVE'))).catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});

module.exports = { archiveVersion, startBuild, waitForBuild, cloudBuildId, readBuildDetails, waitForUploadedBuild, archiveRelease };
