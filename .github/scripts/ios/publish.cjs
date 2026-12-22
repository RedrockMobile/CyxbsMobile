const { execFileSync } = require('node:child_process');
const { createHash } = require('node:crypto');
const { appendFileSync, mkdtempSync, readFileSync, rmSync, writeFileSync } = require('node:fs');
const { join } = require('node:path');
const { bundleId, request, required } = require('./app_store_connect.cjs');
const { checkDistribution, rejectionReasons } = require('./rejection.cjs');
const { fixSourceNumber } = require('./review.cjs');
const { isDailyBuildExpired } = require('./release_candidate.cjs');
const { archiveVersion } = require('./xcode_cloud_candidate.cjs');

const automaticRelease = 'AFTER_APPROVAL';
const candidateWorkflow = '.github/workflows/release-candidate.yml';
const candidateArtifact = 'ios-release-candidate';

/** 恢复入口允许 release 已前进，检查过程中仍只执行本次受保护分支上的脚本。 */
function recovering() {
  return process.env.GITHUB_EVENT_NAME === 'workflow_dispatch' && process.env.GITHUB_REF === 'refs/heads/release';
}

/** 读取合入 PR 的发版范围；选中 iOS 时核对源码树与 Cloud 归档提交一致。 */
function readMergedRelease() {
  // 发布入口已按原合入提交核对 PR。只有手动恢复时，运行提交才允许晚于原合入提交。
  const pr = JSON.parse(required('MERGED_PR'));
  const source = pr?.head?.sha;
  const merge = pr?.merge_commit_sha;
  const fix = process.env.IOS_FIX ? JSON.parse(process.env.IOS_FIX) : null;
  if (!pr?.merged || (!recovering() && merge !== required('GITHUB_SHA')) || pr.base.ref !== 'release'
      || (fix ? !fixSourceNumber(pr) : pr.head.ref !== 'develop')
      || pr.head.repo?.full_name !== required('GITHUB_REPOSITORY')
      || !/^[0-9a-f]{40}$/.test(source) || !/^[0-9a-f]{40}$/.test(merge)) {
    throw new Error('iOS 提审要求本仓库正式发版或补发 PR 已合入 release。');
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
  // 最终合入内容必须与 PR 一致。补发包使用 PR 更新 release 前的第一父提交。
  if (git('rev-parse', 'HEAD') !== required('GITHUB_SHA') || git('merge-base', merge, 'HEAD') !== merge
      || parents.length !== 3 || parents[2] !== source
      || git('rev-parse', `${merge}^{tree}`) !== git('rev-parse', `${source}^{tree}`)
      || (fix && fix.sha !== git('rev-parse', `${source}^1`))) {
    throw new Error('合入内容与已测试的 PR 提交不一致，请为合入内容重新生成候选包。');
  }
  return { pr, plan, fix };
}

/** 从同一提交的最新候选 CI 下载提审清单，要求所选平台的检查均已通过。 */
function readCandidate(pr, plan, fix) {
  const repo = required('GITHUB_REPOSITORY');
  const source = pr.head.sha;
  const api = path => JSON.parse(execFileSync('gh', ['api', `repos/${repo}/${path}`], {
    encoding: 'utf8',
  }));
  const { workflow_runs: runs } = api(`actions/runs?head_sha=${source}&event=pull_request&per_page=100`);
  const latest = runs
    .filter(run => run.head_sha === source && run.event === 'pull_request'
      && run.head_repository?.full_name === repo && run.display_title.startsWith(`release #${pr.number} · `)
      && run.path.split('@', 1)[0] === candidateWorkflow)
    .sort((a, b) => b.created_at.localeCompare(a.created_at) || b.id - a.id)[0];
  if (latest?.status !== 'completed' || latest.conclusion !== 'success') {
    throw new Error('找不到已全部通过的最新发版候选 CI。');
  }
  const { jobs } = api(`actions/runs/${latest.id}/jobs?per_page=100`);
  const successes = new Set(jobs.filter(job => job.conclusion === 'success').map(job => job.name));
  // Jobs API 返回流程图上的显示名称，需与 release-candidate.yml 中的 name 一致。
  const checks = ['Check Merge Eligibility', 'Check Release Notes', 'iOS / Check Test Results'];
  if (!fix) checks.push('iOS / Check Release Build Reuse');
  if (plan.android !== null) checks.push('Android / Check Release Artifacts', 'Android / Check Test Results');
  if (!checks.every(job => successes.has(job))) {
    throw new Error('候选 CI 必须通过文案和所选平台的检查。常规 iOS 发版还需通过构建包复用检查（iOS / Check Release Build Reuse）。');
  }
  if (fix) {
    const candidate = JSON.parse(required('IOS_ARCHIVE_CANDIDATE'));
    if (plan.android !== null || candidate.sourceSha !== fix.sha
        || candidate.version !== plan.version || fix.version !== plan.version
        || !candidate.buildId || candidate.buildId === fix.rejected?.buildId) {
      throw new Error('补发必须使用当前提交为原 iOS 版本重新归档的新构建。');
    }
    return candidate;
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
        || candidate.workflowRunId !== String(latest.id)) {
      throw new Error('iOS 归档计划与合并 PR 的编号、提交、版本或文案不一致。');
    }
    if (candidate.rebuild === true) {
      // 恢复时 Android 可能已经预增版本，只读取原提交的版本文件，不检出旧发布脚本。
      if (recovering()) {
        writeFileSync(join(directory, 'gradle.properties'), execFileSync('git', ['show', `${source}:gradle.properties`]));
      }
      if (candidate.sourceVersion !== archiveVersion(recovering() ? directory : process.cwd())) {
        throw new Error('合入后的源码版本与重打计划不符。');
      }
    } else if (!candidate.dailyRunId || !candidate.cloudRunId || !candidate.buildId || !candidate.buildNumber) {
      throw new Error('缺少已核验的日常构建记录。');
    }
    return candidate;
  } finally {
    rmSync(directory, { recursive: true, force: true });
  }
}

/** 用轻量标签固定 PR 已测源码，避免 Android 同步下一版本或 develop 新合入改变 Cloud 构建内容。 */
async function pinRelease({ github, context }, pr, plan) {
  const tag = `ios-release-pr-${pr.number}-${plan.tag.slice(1).replace(/-ios$/, '')}`;
  const ref = `tags/${tag}`;
  const sha = pr.head.sha;
  const { data } = await github.rest.git.listMatchingRefs({ ...context.repo, ref });
  const existing = data.find(item => item.ref === `refs/${ref}`);
  if (existing && existing.object.sha !== sha) throw new Error('正式归档标签已指向其他提交。');
  if (!existing) await github.rest.git.createRef({ ...context.repo, ref: `refs/${ref}`, sha });
  return { tag, sha, version: plan.version };
}

/** 审批期间原 Build 可能过期。正式归档始终固定通过候选检查的提交和目标版本。 */
async function planReleaseArchive(client, pr, plan, candidate) {
  if (candidate.rebuild) return pinRelease(client, pr, plan);
  if (isDailyBuildExpired(candidate)) {
    console.log(`日常 Build ${candidate.buildId} 在候选检查后过期，按已测试提交重新归档。`);
    return pinRelease(client, pr, plan);
  }
}

/** 合入后先核对 PR 与候选清单，再决定是否提交独立归档。 */
async function prepareRelease(client) {
  const { pr, plan } = readMergedRelease();
  return planReleaseArchive(client, pr, plan, readCandidate(pr, plan));
}

/** 重打时只允许使用本次独立归档的同提交、同版本 Build，重跑提审不再触发 Cloud。 */
function resolveBuild(candidate) {
  // PR 计划可能标记为复用，仍以合入后独立归档输出的 Build 为准。
  if (!candidate.rebuild && !process.env.IOS_ARCHIVE_CANDIDATE) return candidate;
  const build = JSON.parse(required('IOS_ARCHIVE_CANDIDATE'));
  if (build.sourceSha !== candidate.sourceSha || build.version !== candidate.version
      || !build.cloudRunId || !build.buildId || !build.buildNumber) {
    throw new Error('新归档与已核对的提交或发版版本不符。');
  }
  return build;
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
      || build.attributes.expired || build.attributes.processingState !== 'VALID'
      || build.attributes.buildAudienceType !== 'APP_STORE_ELIGIBLE') {
    throw new Error('Apple 返回的 Build 与已通过检查的正式候选不一致。');
  }
  const app = included?.find(item =>
    item.type === 'apps' && item.id === build.relationships.app.data.id);
  const version = included?.find(item =>
    item.type === 'preReleaseVersions' && item.id === build.relationships.preReleaseVersion.data.id);
  if (app?.attributes.bundleId !== bundleId || version?.attributes.platform !== 'IOS'
      || version.attributes.version !== candidate.version
      || !app.attributes.primaryLocale) {
    throw new Error('候选包的 Bundle ID 或 iOS 版本不匹配，或 App Store 未配置主语言。');
  }
  return app;
}

/** 复用目标版本的编辑记录；首次提审依靠 Apple 从上版继承的商店资料。 */
async function getAppStoreVersion(app, version, fix) {
  const query = new URLSearchParams({
    'filter[platform]': 'IOS',
    'filter[versionString]': version,
    include: 'build',
  });
  const { data: [existing] } = await request(`/v1/apps/${encodeURIComponent(app.id)}/appStoreVersions?${query}`);
  if (existing) return existing;
  if (fix) throw new Error('原被拒版本已不存在，停止补发。');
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
  if (version.relationships?.build?.data?.id !== candidate.buildId) {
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

/** 只替换原 PR 对应的被拒构建。重跑可继续处理已绑定新包的条目，不能代为处理其他审核项目。 */
async function resubmitFix(version, app, notes, candidate, fix) {
  const state = version.attributes.appVersionState || version.attributes.appStoreState;
  const bound = version.relationships?.build?.data?.id;
  const replacing = bound === fix.buildId && rejectionReasons.has(state);
  const continuing = bound === candidate.buildId && state === 'READY_FOR_REVIEW';
  if (!replacing && !continuing) throw new Error('被拒构建已变化，请核对 Apple 审核记录。');
  const query = new URLSearchParams({
    'filter[platform]': 'IOS', 'filter[state]': 'UNRESOLVED_ISSUES,READY_FOR_REVIEW',
    include: 'appStoreVersionForReview', limit: '200',
  });
  const { data: submissions, links } = await request(`/v1/apps/${app.id}/reviewSubmissions?${query}`);
  const matches = submissions.filter(s => s.relationships.appStoreVersionForReview?.data?.id === version.id);
  if (links?.next || matches.length !== 1) throw new Error('未找到唯一的原审核提交，请在 App Store Connect 检查。');
  const submission = matches[0];
  const path = `/v1/reviewSubmissions/${encodeURIComponent(submission.id)}`;
  const items = await request(`${path}/items?include=appStoreVersion&limit=200`);
  const [item] = items.data;
  if (items.links?.next || items.data.length !== 1 || item.relationships.appStoreVersion?.data?.id !== version.id
      || (item.attributes.state !== 'REJECTED' && !(continuing && item.attributes.state === 'READY_FOR_REVIEW'))) {
    throw new Error('原审核提交含其他项目或状态已改变，请在 App Store Connect 处理。');
  }
  await prepareVersion(version, app, notes, candidate);
  // Apple 要求先解决被拒的条目，再重新提交原来的审核记录。
  if (item.attributes.state === 'REJECTED') {
    await request(`/v1/reviewSubmissionItems/${encodeURIComponent(item.id)}`, {
      data: { type: 'reviewSubmissionItems', id: item.id, attributes: { resolved: true } },
    }, 'PATCH');
  }
  await request(path, {
    data: { type: 'reviewSubmissions', id: submission.id, attributes: { submitted: true } },
  }, 'PATCH');
}

/** 核对来源后自动提审。Apple 已在审核或已发布的同一 Build 可安全重跑。 */
async function main() {
  const { pr, plan, fix } = readMergedRelease();
  if (plan.ios === null) {
    console.log('本次 PR 只发 Android，跳过 App Store 提审。');
    return;
  }
  const candidate = resolveBuild(readCandidate(pr, plan, fix));
  const app = await readVerifiedApp(candidate);
  // 仅 Apple 拒审允许替换已绑定的 Build。归档失败后的补发属于首次送审。
  const rejected = fix?.rejected;
  if (!rejected) await checkDistribution(app.id);
  const version = await getAppStoreVersion(app, candidate.version, rejected);
  const buildId = version.relationships?.build?.data?.id;
  const state = version.attributes.appVersionState || version.attributes.appStoreState;
  const editable = ['PREPARE_FOR_SUBMISSION', 'READY_FOR_REVIEW'].includes(state);
  const submitted = [
    'WAITING_FOR_REVIEW', 'IN_REVIEW', 'ACCEPTED', 'PENDING_APPLE_RELEASE',
    'PROCESSING_FOR_DISTRIBUTION', 'PROCESSING_FOR_APP_STORE', 'READY_FOR_DISTRIBUTION',
    'READY_FOR_SALE', 'REPLACED_WITH_NEW_VERSION',
  ].includes(state);
  if (rejected && (version.id !== rejected.versionId || app.id !== rejected.appId)) {
    throw new Error('修复包对应的 Apple 应用或版本已变化，停止提审。');
  }
  if (rejected && !submitted) {
    await resubmitFix(version, app, plan.ios, candidate, rejected);
  } else if (buildId && buildId !== candidate.buildId) {
    throw new Error(`App Store ${candidate.version} 已选用了其他 Build，请核对版本。`);
  } else if (editable) {
    await prepareVersion(version, app, plan.ios, candidate);
    await submitVersion(app.id, version.id);
  } else if (!submitted || buildId !== candidate.buildId || version.attributes.releaseType !== automaticRelease) {
    throw new Error(`App Store ${candidate.version} 的当前状态 ${state} 需要处理后再提审。`);
  }
  const message = `iOS ${candidate.version} (${candidate.buildNumber}) 已提交 App Review，审核通过后自动发布。`;
  console.log(message);
  appendFileSync(required('GITHUB_STEP_SUMMARY'),
    `## App Store 提审\n\n${message}\n\nBuild ID \`${candidate.buildId}\` · [App Store Connect](https://appstoreconnect.apple.com/apps/${app.id})\n`);
  // 只有 Apple 已接受提审或确认同一构建已提审，才让后续步骤登记审核通知。
  const review = {
    versionId: version.id, buildId: candidate.buildId, appId: app.id,
    version: candidate.version, buildNumber: candidate.buildNumber, sourceSha: candidate.sourceSha,
    // 复用外测包时符号保存在原日常运行中。补发沿用首次发版的 Release，不能另发一份。
    symbolsRunId: candidate.dailyRunId || required('GITHUB_RUN_ID'),
    // 只有恢复运行的工作流提交可能晚于原合并，轮询补传符号时仍要核对该提交。
    recoverySha: recovering() ? required('GITHUB_SHA') : undefined,
    releaseTag: fix?.releaseTag || pr.title,
    // 固定本次送审的文案，审核期间即使有人编辑 PR 也不会改变 GitHub 发布内容。
    githubNotes: `## iOS\n\n${plan.ios.replaceAll('\r\n', '\n')}`,
  };
  appendFileSync(required('GITHUB_OUTPUT'), `review=${JSON.stringify(review)}\n`);
}

if (require.main === module) main().catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});

module.exports = { resubmitFix, prepareRelease, pinRelease, planReleaseArchive, resolveBuild, readMergedRelease };
