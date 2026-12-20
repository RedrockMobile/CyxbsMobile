const { appendFileSync, writeFileSync } = require('node:fs');
const { join } = require('node:path');
const { bundleId, request, required } = require('./app_store_connect.cjs');
const { startExternalTesting } = require('./external_testing.cjs');
const { checkDistribution } = require('./rejection.cjs');
const { archiveVersion, startBuild, waitForBuild, waitForUploadedBuild } = require('./xcode_cloud_candidate.cjs');

/** 工作流确认外测勾选后，再核对同仓库 PR 的实际合入提交，供归档和外测共用。 */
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

/** 仅在外测任务中核对测试组、所属 App 和测试说明使用的语言。 */
async function testGroup() {
  const path = `/v1/betaGroups/${encodeURIComponent(required('TESTFLIGHT_BETA_GROUP_ID'))}`;
  const { data: group, included } = await request(`${path}?include=app`);
  const app = included?.find(item => item.type === 'apps' && item.id === group.relationships.app.data.id);
  if (app?.attributes.bundleId !== bundleId || !app.attributes.primaryLocale
      || group.attributes.isInternalGroup !== false || group.attributes.hasAccessToAllBuilds) {
    throw new Error(`请选择 ${bundleId} 的指定构建外部测试组，并关闭该组自动接收全部构建。`);
  }
  return { path, appId: app.id, name: group.attributes.name, locale: app.attributes.primaryLocale };
}

/** 上传核验成功就保存 Build，发版 PR 无需 Apple 密钥，也无需等待外测任务。 */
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
  appendFileSync(required('GITHUB_OUTPUT'), `build_id=${build.id}\n`);
  appendFileSync(required('GITHUB_STEP_SUMMARY'),
    `\n已上传 iOS ${version} (${record.buildNumber})，Build ID \`${build.id}\`。\n`);
}

/** 两个任务各自检查合入提交。外测重跑只使用归档任务传来的 Build，不再触发 Cloud。 */
async function main(command) {
  const pr = JSON.parse(required('MERGED_PR'));
  if (pr.merge_commit_sha !== required('GITHUB_SHA')) throw new Error('TestFlight 提交与本次 develop 推送不符。');
  const plan = uploadPlan(pr, required('GITHUB_REPOSITORY'));
  const isCurrent = () => isCurrentDevelop(plan.sha);
  if (!await isCurrent()) {
    const message = `develop 已更新，跳过旧提交 ${plan.sha} 的${command === 'archive' ? '归档' : '外测'}。`;
    console.log(message);
    appendFileSync(required('GITHUB_STEP_SUMMARY'), message + '\n');
    return;
  }
  if (command === 'archive') return archive(plan);
  if (command !== 'distribute') throw new Error('请选择 archive 或 distribute。');
  const buildId = required('TESTFLIGHT_BUILD_ID');
  const group = await testGroup();
  await checkDistribution(group.appId);
  const status = await startExternalTesting(group, buildId, async () => {
    await checkDistribution(group.appId);
    return isCurrent();
  });
  const message = `TestFlight 外部组「${group.name}」，${status}。`;
  console.log(message);
  appendFileSync(required('GITHUB_STEP_SUMMARY'), `## TestFlight 外部测试\n\n${message}\n\nBuild ID \`${buildId}\`\n`);
}

if (require.main === module) main(process.argv[2]).catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});

module.exports = { uploadPlan, main };
