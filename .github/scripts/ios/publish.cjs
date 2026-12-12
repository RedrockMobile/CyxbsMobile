const { execFileSync } = require('node:child_process');
const { createHash } = require('node:crypto');
const { appendFileSync, mkdtempSync, readFileSync, rmSync } = require('node:fs');
const { join } = require('node:path');
const { bundleId, request, required } = require('./app_store_connect.cjs');

const automaticRelease = 'AFTER_APPROVAL';
const candidateWorkflow = '.github/workflows/release-candidate.yml';
const candidateArtifact = 'ios-release-candidate';

/** 读取合入 PR 的发版范围；选中 iOS 时核对源码树与 Cloud 归档提交一致。 */
function readMergedRelease() {
  const event = JSON.parse(readFileSync(required('GITHUB_EVENT_PATH'), 'utf8'));
  const pr = event.pull_request;
  const source = pr?.head?.sha;
  const merge = pr?.merge_commit_sha;
  if (!pr?.merged || pr.base.ref !== 'release' || pr.head.ref !== 'develop'
      || pr.head.repo?.full_name !== required('GITHUB_REPOSITORY')
      || !/^[0-9a-f]{40}$/.test(source) || !/^[0-9a-f]{40}$/.test(merge)) {
    throw new Error('iOS 正式提审要求本仓库 develop 到 release 的发版 PR 已合入。');
  }
  // 在脚本根目录加载双端共用的 PR 解析器，主进程仍在仓库根目录核对提交。
  const plan = JSON.parse(execFileSync('python3', ['-m', 'release.pr'], {
    cwd: join(__dirname, '..'),
    input: JSON.stringify(pr),
    encoding: 'utf8',
  }));
  if (plan.ios === null) return { pr, plan };
  const git = (...args) => execFileSync('git', args, { encoding: 'utf8' }).trim();
  const parents = git('rev-list', '--parents', '-n', '1', merge).split(' ');
  if (git('rev-parse', 'HEAD') !== merge || parents.length !== 3 || parents[2] !== source
      || git('rev-parse', `${merge}^{tree}`) !== git('rev-parse', `${source}^{tree}`)) {
    throw new Error('合入内容与已测试的 PR 提交不一致，请为合入内容重新生成候选包。');
  }
  return { pr, plan };
}

/** 从同一提交的最新候选 CI 下载提审清单，要求所选平台的检查均已通过。 */
function readCandidate(pr, plan) {
  const repo = required('GITHUB_REPOSITORY');
  const source = pr.head.sha;
  const api = path => JSON.parse(execFileSync('gh', ['api', `repos/${repo}/${path}`], {
    encoding: 'utf8',
  }));
  const { workflow_runs: runs } = api(`actions/runs?head_sha=${source}&event=pull_request&per_page=100`);
  const latest = runs
    .filter(run => run.head_sha === source && run.event === 'pull_request'
      && run.path.split('@', 1)[0] === candidateWorkflow)
    .sort((a, b) => b.created_at.localeCompare(a.created_at) || b.id - a.id)[0];
  if (latest?.status !== 'completed' || latest.conclusion !== 'success') {
    throw new Error('找不到已全部通过的最新发版候选 CI。');
  }
  const { jobs } = api(`actions/runs/${latest.id}/jobs?per_page=100`);
  const successes = new Set(jobs.filter(job => job.conclusion === 'success').map(job => job.name));
  const checks = ['check_notes', 'check_ios_test', 'archive_ios', 'distribute_ios_testflight'];
  if (plan.android !== null) checks.push('check_artifact', 'check_update_dialog');
  if (!checks.every(job => successes.has(job))) {
    throw new Error('候选 CI 必须通过文案、所选平台和 TestFlight 分发检查。');
  }
  const directory = mkdtempSync(join(required('RUNNER_TEMP'), 'ios-release-'));
  try {
    execFileSync('gh', ['run', 'download', String(latest.id), '--repo', repo,
      '--name', candidateArtifact, '--dir', directory]);
    const candidate = JSON.parse(readFileSync(join(directory, 'testflight-build.json'), 'utf8'));
    const notesHash = createHash('sha256').update(plan.ios).digest('hex');
    if (candidate.pullRequestNumber !== pr.number || candidate.sourceSha !== source
        || candidate.version !== plan.version || candidate.releaseTag !== plan.tag
        || candidate.releaseNotesSha256 !== notesHash
        || !candidate.buildId || !candidate.cloudRunId || !candidate.buildNumber) {
      throw new Error('TestFlight 候选包与合并 PR 的编号、提交、版本或文案不一致。');
    }
    return candidate;
  } finally {
    rmSync(directory, { recursive: true, force: true });
  }
}

/** 用 Apple API 核对同一 Cloud 运行的 Build、正式 App 和版本，避免提审其他构建。 */
async function readVerifiedApp(candidate) {
  const path = `/v1/ciBuildRuns/${encodeURIComponent(candidate.cloudRunId)}`;
  const { data: run } = await request(path);
  if (run.attributes.sourceCommit?.commitSha !== candidate.sourceSha
      || run.attributes.executionProgress !== 'COMPLETE' || run.attributes.completionStatus !== 'SUCCEEDED') {
    throw new Error('Xcode Cloud 运行与候选提交不一致或未成功。');
  }
  const query = new URLSearchParams({
    'filter[preReleaseVersion.platform]': 'IOS',
    'filter[id]': candidate.buildId,
    include: 'app,preReleaseVersion',
  });
  const { data: [build], included } = await request(`${path}/builds?${query}`);
  if (build?.id !== candidate.buildId || build.attributes.version !== candidate.buildNumber
      || build.attributes.buildAudienceType !== 'APP_STORE_ELIGIBLE' || build.attributes.processingState !== 'VALID') {
    throw new Error('Apple 返回的 Build 与经过 TestFlight 分发的正式候选不一致。');
  }
  const app = included?.find(item =>
    item.type === 'apps' && item.id === build.relationships.app.data.id);
  const version = included?.find(item =>
    item.type === 'preReleaseVersions' && item.id === build.relationships.preReleaseVersion.data.id);
  if (app?.attributes.bundleId !== bundleId || version?.attributes.version !== candidate.version
      || !app.attributes.primaryLocale) {
    throw new Error('候选包的 Bundle ID 或 iOS 版本不匹配，或 App Store 未配置主语言。');
  }
  return app;
}

/** 复用目标版本的编辑记录；首次提审依靠 Apple 从上版继承的商店资料。 */
async function getAppStoreVersion(app, version) {
  const query = new URLSearchParams({
    'filter[platform]': 'IOS',
    'filter[versionString]': version,
    include: 'build',
  });
  const { data: [existing] } = await request(`/v1/apps/${encodeURIComponent(app.id)}/appStoreVersions?${query}`);
  if (existing) return existing;
  const { data: created } = await request('/v1/appStoreVersions', {
    data: {
      type: 'appStoreVersions',
      attributes: { platform: 'IOS', versionString: version, releaseType: automaticRelease },
      relationships: { app: { data: { type: 'apps', id: app.id } } },
    },
  });
  return created;
}

/** 只绑定通过 PR 检查的 Build，并用发版文案更新商店主语言。 */
async function prepareVersion(version, app, notes, candidate) {
  const path = `/v1/appStoreVersions/${encodeURIComponent(version.id)}`;
  const { data: localizations } = await request(`${path}/appStoreVersionLocalizations?limit=50`);
  const locale = localizations.find(item => item.attributes.locale === app.attributes.primaryLocale);
  if (!locale) {
    throw new Error(`App Store ${candidate.version} 缺少主语言 ${app.attributes.primaryLocale} 的版本资料。`);
  }
  if (!version.relationships?.build?.data) {
    await request(`${path}/relationships/build`, { data: { type: 'builds', id: candidate.buildId } }, 'PATCH');
  }
  if (locale.attributes.whatsNew !== notes) {
    await request(`/v1/appStoreVersionLocalizations/${encodeURIComponent(locale.id)}`, {
      data: { type: 'appStoreVersionLocalizations', id: locale.id, attributes: { whatsNew: notes } },
    }, 'PATCH');
  }
  if (version.attributes.releaseType !== automaticRelease) {
    await request(path, {
      data: { type: 'appStoreVersions', id: version.id, attributes: { releaseType: automaticRelease } },
    }, 'PATCH');
  }
}

/** 获取只含本版本的审核草稿；重跑可复用空草稿，保留其他人的审核条目。 */
async function submitVersion(appId, versionId) {
  const query = new URLSearchParams({
    'filter[platform]': 'IOS',
    'filter[state]': 'READY_FOR_REVIEW',
    limit: '200',
  });
  const { data: drafts, links } = await request(`/v1/apps/${encodeURIComponent(appId)}/reviewSubmissions?${query}`);
  if (links?.next) throw new Error('审核草稿过多，无法安全确定本版本的提审草稿。');
  const readItems = async id => {
    const { data, links } = await request(`/v1/reviewSubmissions/${encodeURIComponent(id)}/items?include=appStoreVersion&limit=200`);
    if (links?.next) throw new Error('审核草稿条目过多，无法安全提交。');
    return data;
  };
  const isThisVersion = item => item.relationships.appStoreVersion?.data?.id === versionId;
  const matches = [];
  const empty = [];
  // 通过明细确认草稿归属，空草稿也可用于恢复上次创建后中断的提审。
  for (const draft of drafts) {
    const items = await readItems(draft.id);
    if (items.some(isThisVersion)) matches.push(draft);
    if (!items.length) empty.push(draft);
  }
  if (matches.length > 1 || (!matches.length && empty.length > 1)) {
    throw new Error('App Store Connect 有多个可能匹配的审核草稿，请先核对。');
  }
  let draft = matches[0] || empty[0];
  if (!draft) {
    ({ data: draft } = await request('/v1/reviewSubmissions', {
      data: {
        type: 'reviewSubmissions',
        attributes: { platform: 'IOS' },
        relationships: { app: { data: { type: 'apps', id: appId } } },
      },
    }));
  }
  const path = `/v1/reviewSubmissions/${encodeURIComponent(draft.id)}`;
  const items = await readItems(draft.id);
  if (!items.length) {
    await request('/v1/reviewSubmissionItems', {
      data: {
        type: 'reviewSubmissionItems',
        relationships: {
          reviewSubmission: { data: { type: 'reviewSubmissions', id: draft.id } },
          appStoreVersion: { data: { type: 'appStoreVersions', id: versionId } },
        },
      },
    });
  }
  // 只提交本版本，保留同一草稿内其他人的活动、内购或版本。
  const submissionItems = items.length ? items : await readItems(draft.id);
  if (submissionItems.length !== 1 || !isThisVersion(submissionItems[0])) {
    throw new Error('审核草稿包含其他待审内容，请处理后重跑。');
  }
  await request(path, {
    data: { type: 'reviewSubmissions', id: draft.id, attributes: { submitted: true } },
  }, 'PATCH');
}

/** 核对来源后自动提审。Apple 已在审核或已发布的同一 Build 可安全重跑。 */
async function main() {
  const { pr, plan } = readMergedRelease();
  if (plan.ios === null) {
    console.log('本次 PR 只发 Android，跳过 App Store 提审。');
    return;
  }
  const candidate = readCandidate(pr, plan);
  const app = await readVerifiedApp(candidate);
  const version = await getAppStoreVersion(app, candidate.version);
  const buildId = version.relationships?.build?.data?.id;
  const state = version.attributes.appVersionState || version.attributes.appStoreState;
  const editable = ['PREPARE_FOR_SUBMISSION', 'READY_FOR_REVIEW'].includes(state);
  const submitted = [
    'WAITING_FOR_REVIEW', 'IN_REVIEW', 'ACCEPTED', 'PENDING_APPLE_RELEASE',
    'PROCESSING_FOR_DISTRIBUTION', 'PROCESSING_FOR_APP_STORE', 'READY_FOR_DISTRIBUTION',
    'READY_FOR_SALE', 'REPLACED_WITH_NEW_VERSION',
  ].includes(state);
  if (buildId && buildId !== candidate.buildId) {
    throw new Error(`App Store ${candidate.version} 已选用了其他 Build，请核对版本。`);
  }
  if (editable) {
    await prepareVersion(version, app, plan.ios, candidate);
    await submitVersion(app.id, version.id);
  } else if (!submitted || buildId !== candidate.buildId || version.attributes.releaseType !== automaticRelease) {
    throw new Error(`App Store ${candidate.version} 的当前状态 ${state} 需要处理后再提审。`);
  }
  const message = `iOS ${candidate.version} (${candidate.buildNumber}) 已提交 App Review，审核通过后自动发布。`;
  console.log(message);
  appendFileSync(required('GITHUB_STEP_SUMMARY'),
    `## App Store 提审\n\n${message}\n\nBuild ID \`${candidate.buildId}\` · [App Store Connect](https://appstoreconnect.apple.com/apps/${app.id})\n`);
}

main().catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});
