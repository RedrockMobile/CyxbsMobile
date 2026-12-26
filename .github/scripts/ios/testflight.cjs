const { appendFileSync, writeFileSync } = require('node:fs');
const { join } = require('node:path');
const { bundleId, request, required } = require('./app_store_connect.cjs');
const { startInternalTesting, startExternalTesting } = require('./testflight_groups.cjs');
const { checkDistribution } = require('./rejection.cjs');
const { archiveVersion, startBuild, waitForBuild, waitForUploadedBuild } = require('./xcode_cloud_candidate.cjs');

/** 工作流确认勾选后，再核对同仓库 PR 的实际合入提交，供归档和分发共用。 */
function uploadPlan(pr, repo) {
  if (pr.head.repo.full_name !== repo || pr.base.ref !== 'develop' || !pr.merged || pr.state !== 'closed'
      || !/^[0-9a-f]{40}$/.test(pr.merge_commit_sha)) {
    throw new Error('当前 PR 不满足 TestFlight 上传条件。');
  }
  return { branch: 'develop', sha: pr.merge_commit_sha };
}

/** 旧提交正常跳过；只有无法确认 develop 状态时才报错，避免误发旧包。 */
async function isCurrentDevelop(sha) {
  const path = 'branches/develop';
  const url = `${required('GITHUB_API_URL')}/repos/${required('GITHUB_REPOSITORY')}/${path}`;
  const response = await fetch(url, {
    headers: { Authorization: `Bearer ${required('GH_TOKEN')}` },
    redirect: 'error', signal: AbortSignal.timeout(30_000),
  });
  if (!response.ok) throw new Error(`读取 GitHub ${path} 失败，HTTP ${response.status}。`);
  const current = await response.json();
  if (!current.commit?.sha) throw new Error('无法读取 develop 最新提交。');
  return current.commit.sha === sha;
}

/** 按勾选范围读取对应组，校验所属 App 和组类型，防止内测包误加外测组。 */
async function testGroup(internal) {
  const groupId = required(internal ? 'TESTFLIGHT_INTERNAL_GROUP_ID' : 'TESTFLIGHT_BETA_GROUP_ID');
  const path = `/v1/betaGroups/${encodeURIComponent(groupId)}`;
  const { data: group, included } = await request(`${path}?include=app`);
  const app = included?.find(item => item.type === 'apps' && item.id === group.relationships.app.data.id);
  if (app?.attributes.bundleId !== bundleId || !app.attributes.primaryLocale
      || group.attributes.isInternalGroup !== internal || group.attributes.hasAccessToAllBuilds) {
    throw new Error(`请选择 ${bundleId} 的${internal ? '内部' : '外部'}测试组，并关闭该组自动接收全部构建。`);
  }
  return { path, appId: app.id, name: group.attributes.name, locale: app.attributes.primaryLocale };
}

/** 上传核验成功就保存 Build，发版 PR 无需 Apple 密钥，也无需等待分发任务。 */
async function archive(plan) {
  const version = archiveVersion();
  const { cloudRunId, appId } = await startBuild(plan);
  await waitForBuild(cloudRunId, plan.sha);
  const build = await waitForUploadedBuild(cloudRunId, version, appId);
  // 已经启动的 Cloud 归档可能与拒审交错，不再将这种构建登记为可发版的日常包。
  await checkDistribution(appId);

  // 日常包只记录构建身份。正式发版的标题、文案和 PR 编号要等发版时才能确定。
  const record = {
    dailyRunId: required('GITHUB_RUN_ID'), sourceSha: plan.sha, cloudRunId,
    // GitHub 附件和 Apple 构建的有效期各自独立，发版 PR 无需密钥即可排除已过期的包。
    version, buildNumber: build.attributes.version, buildId: build.id, expirationDate: build.attributes.expirationDate,
  };
  writeFileSync(join(required('RUNNER_TEMP'), 'daily-build.json'), JSON.stringify(record, null, 2) + '\n');
  // 符号附件和后续正式提审共用 Apple 返回的构建身份。
  appendFileSync(required('GITHUB_OUTPUT'), `build_id=${record.buildId}\nbuild_number=${record.buildNumber}\n`);
  appendFileSync(required('GITHUB_STEP_SUMMARY'),
    `\n已上传 iOS ${version} (${record.buildNumber})，Build ID \`${build.id}\`。\n`);
}

/** 归档和分发各自检查合入提交。重跑任一分发任务都复用原 Build。 */
async function main(command) {
  const pr = JSON.parse(required('MERGED_PR'));
  if (pr.merge_commit_sha !== required('GITHUB_SHA')) throw new Error('TestFlight 提交与本次 develop 推送不符。');
  const plan = uploadPlan(pr, required('GITHUB_REPOSITORY'));
  const isCurrent = () => isCurrentDevelop(plan.sha);
  if (!await isCurrent()) {
    const message = `develop 已更新，跳过旧提交 ${plan.sha} 的${command === 'archive' ? '归档' : '分发'}。`;
    console.log(message);
    appendFileSync(required('GITHUB_STEP_SUMMARY'), message + '\n');
    return;
  }
  if (command === 'archive') return archive(plan);
  if (command !== 'distribute') throw new Error('请选择 archive 或 distribute。');
  const buildId = required('TESTFLIGHT_BUILD_ID');
  const target = required('TESTFLIGHT_TARGET');
  if (!['internal', 'external'].includes(target)) throw new Error('未知的 TestFlight 分发范围。');
  const internal = target === 'internal';
  const group = await testGroup(internal);
  await checkDistribution(group.appId);
  const distribute = internal ? startInternalTesting : startExternalTesting;
  const status = await distribute(group, buildId, async () => {
    await checkDistribution(group.appId);
    return isCurrent();
  });
  const label = internal ? '内部' : '外部';
  const message = `TestFlight ${label}组「${group.name}」，${status}。`;
  console.log(message);
  appendFileSync(required('GITHUB_STEP_SUMMARY'), `## TestFlight ${label}测试\n\n${message}\n\nBuild ID \`${buildId}\`\n`);
}

if (require.main === module) main(process.argv[2]).catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});

module.exports = { uploadPlan, main, testGroup };
