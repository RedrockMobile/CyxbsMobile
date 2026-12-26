const { setTimeout: sleep } = require('node:timers/promises');
const { request } = require('./app_store_connect.cjs');
const { rejectionReasons } = require('./rejection.cjs');
const { publishSymbols } = require('./release_symbols.cjs');

// 按 Build 单独计数，手动和自动查询共用上限，接口异常也消耗一次预算。
const maxChecks = 168;
const symbolRetries = 3;
const iosTitle = /^v(\d+\.\d+\.\d+)-([1-9]\d*)(?:-ios)?$/;
const submitted = /^<!-- cyxbs-ios-review ([\w-]+) ([\w-]+) (\d+) (\S+) ([a-f0-9]{40}) -->/;
const createFixLabel = '创建 iOS 修复分支';

/** 分支沿用原发版 PR 的版本和 Gradle 构建号。Cloud 每次重新归档都会分配另一个构建号。 */
function fixBranchName(number, title) {
  const match = iosTitle.exec(title);
  if (!match) throw new Error('原发版标题缺少有效的 iOS 版本或构建号。');
  return `ios-fix/pr${number}_${match[1]}_${match[2]}`;
}

/** 仅接受分支名与补发标题一致的 iOS PR，返回用于核对发版记录的原 PR 号。 */
function fixSourceNumber(pr) {
  const match = /^ios-fix\/pr([1-9]\d*)_/.exec(pr.head.ref);
  if (match && iosTitle.test(pr.title) && pr.title.endsWith('-ios')
      && pr.head.ref === fixBranchName(match[1], pr.title)) return Number(match[1]);
}

/** 补发 PR 最后一次合并仅用于跟上 release。它的第一父提交才是模拟器和 Cloud 共用的源码。 */
async function reviewSource({ github, context }, pr) {
  if (pr.head.ref === 'develop') return pr.head.sha;
  const { data } = await github.rest.repos.getCommit({ ...context.repo, ref: pr.head.sha });
  if (data.parents.length !== 2) throw new Error('未找到补发 PR 更新 release 前的修复提交。');
  return data.parents[0].sha;
}

/** 只认 Actions 自己发出的标记。保留评论 ID，计数直接更新原提审评论，不每小时刷一条通知。 */
async function botComments({ github, context }, number) {
  const comments = await github.paginate(github.rest.issues.listComments, {
    ...context.repo, issue_number: number, per_page: 100,
  });
  return comments.filter(c => c.user?.login === 'github-actions[bot]');
}

/** 版本和 Build 一起标识一次审核。同一版本拒审重打后不能复用原结果。 */
function resultMarker({ versionId, buildId }) {
  return `<!-- cyxbs-ios-review-result ${versionId} ${buildId} -->`;
}

/** 保留原有拒审标记。最终通知失败时，从提审评论恢复已确认的审核结果和符号发布进度。 */
function submissionBody(review) {
  const { versionId, buildId, appId, title, sourceSha, buildNumber, releaseTag, symbolsRunId, checks, outcome } = review;
  const status = outcome === 'pending' ? '已提交 App Store 审核。审核通过后自动发布。'
    : outcome === 'uploaded' || outcome === 'manual' ? '已通过审核。' : reviewResult(outcome);
  return [
    `<!-- cyxbs-ios-review ${versionId} ${buildId} ${appId} ${title} ${sourceSha} -->`,
    `<!-- cyxbs-ios-progress ${buildNumber} ${releaseTag} ${symbolsRunId} ${checks} ${outcome}${review.recoverySha ? ' ' + review.recoverySha : ''} -->`,
    // 独立一行记录本轮运行，保留现有提审评论的版本、归档来源和计数格式。
    ...(review.checkedBy ? [`<!-- cyxbs-ios-checked-by ${review.checkedBy} -->`] : []),
    `**iOS ${title.slice(1).split('-')[0]} (${buildNumber})** ${status}`,
    // 将文案与具体的 Apple Build 一起保存，每轮更新审核状态时原样带回。
    ...(review.githubNotes ? ['', review.githubNotes] : []),
  ].join('\n');
}

/** 审核记录和结果按构建配对。旧格式的拒审评论仍可用于创建修复分支。 */
async function reviewRecords(client, pr) {
  const comments = await botComments(client, pr.number);
  const records = [];
  for (const comment of comments) {
    const marker = comment.body.match(submitted);
    if (!marker) continue;
    const [, versionId, buildId, appId, title, sourceSha] = marker;
    if (!iosTitle.test(title)) continue;
    const review = { number: pr.number, versionId, buildId, appId, title, sourceSha };
    const lines = comment.body.split(/\r?\n/, 3);
    const progress = lines[1]?.match(
      /^<!-- cyxbs-ios-progress (\d+(?:\.\d+){0,2}) (\S+) (\d+) (\d+) (pending|uploaded|manual|replaced|DEVELOPER_REJECTED|METADATA_REJECTED|INVALID_BINARY|REJECTED)(?: ([a-f0-9]{40}))? -->$/,
    );
    if (progress) {
      const [, buildNumber, releaseTag, symbolsRunId, checks, outcome, recoverySha] = progress;
      if (recoverySha) review.recoverySha = recoverySha;
      if (releaseTag !== title && releaseTag !== title.replace(/-ios$/, '')) continue;
      Object.assign(review, { buildNumber, releaseTag, symbolsRunId, checks: Number(checks), outcome });
      const checkedBy = lines[2]?.match(/^<!-- cyxbs-ios-checked-by (\d+) -->$/);
      if (checkedBy) review.checkedBy = Number(checkedBy[1]);
      review.githubNotes = comment.body.replaceAll('\r\n', '\n').match(/^## iOS\n[\s\S]+/m)?.[0].trim();
    }
    const result = comments.find(c => c.body.startsWith(resultMarker(review)))?.body;
    records.push({ review, result, commentId: comment.id, createdAt: comment.created_at });
  }
  return records;
}

/** 修复入口只处理原 PR 最后一次提审，防止使用旧拒审记录创建分支。 */
async function readReview(client, pr) {
  return (await reviewRecords(client, pr)).at(-1);
}

/** Apple 接受提审后才登记。重跑不重置次数，也不受其他 PR 创建或关闭影响。 */
async function recordReview(client, review) {
  const { github, context } = client;
  const pr = context.payload.pull_request;
  if (review.sourceSha !== await reviewSource(client, pr)) throw new Error('归档提交与发版 PR 不符。');
  const existing = (await reviewRecords(client, pr)).find(record =>
    record.review.versionId === review.versionId && record.review.buildId === review.buildId);
  if (existing) return !existing.result;
  await github.rest.issues.createComment({
    ...context.repo, issue_number: pr.number,
    body: submissionBody({ ...review, title: pr.title, releaseTag: review.releaseTag || pr.title, checks: 0, outcome: 'pending' }),
  });
  return true;
}

/** 只读取已合入的本仓库发版 PR。定向补查与全量补查共用相同的来源和有效期限制。 */
async function pendingForPr(client, pr) {
  const { owner, repo } = client.context.repo;
  if (!pr.merged_at || pr.base.ref !== 'release' || pr.head.repo?.full_name !== `${owner}/${repo}`
      || !(pr.head.ref === 'develop' || pr.head.ref.startsWith('ios-fix/'))) return [];
  const since = Date.now() - 30 * 86400_000;
  return (await reviewRecords(client, pr))
    .filter(({ result, createdAt }) => !result && !(Date.parse(createdAt) < since))
    .map(({ review }) => review);
}

/** 留空时扫描最近 30 天。自动查询带上启动时的次数，手动补查后到期的旧任务自动失效。 */
async function pendingReviews(client, target = '') {
  const { github, context } = client;
  if (target) {
    const match = /^#?([1-9]\d*)(?:\/([\w-]+)(?:\/(\d+))?)?$/.exec(target);
    if (!match) throw new Error('请填写发版 PR 编号，或留空补查全部待审构建。');
    const [, number, buildId, checks] = match;
    const { data: pr } = await github.rest.pulls.get({ ...context.repo, pull_number: Number(number) });
    return (await pendingForPr(client, pr)).filter(review =>
      (!buildId || review.buildId === buildId) && (checks === undefined || review.checks === Number(checks)));
  }
  const pages = github.paginate.iterator(github.rest.pulls.list, {
    ...context.repo, base: 'release', state: 'closed', sort: 'updated', direction: 'desc', per_page: 100,
  });
  const pending = [];
  const since = Date.now() - 30 * 86400_000;
  for await (const { data } of pages) {
    for (const pr of data) {
      if (Date.parse(pr.updated_at) < since) return pending;
      pending.push(...await pendingForPr(client, pr));
    }
  }
  return pending;
}

/** 等待中的状态不发评论。审核通过和实际可下载分开表述。 */
function reviewResult(state) {
  if (rejectionReasons.has(state)) return '❌ App Store 审核未通过';
  switch (state) {
    case 'WAITING_FOR_REVIEW':
    case 'IN_REVIEW':
    case 'WAITING_FOR_EXPORT_COMPLIANCE':
      return;
    case 'ACCEPTED':
    case 'PENDING_APPLE_RELEASE':
    case 'PENDING_DEVELOPER_RELEASE':
    case 'PROCESSING_FOR_DISTRIBUTION':
    case 'PROCESSING_FOR_APP_STORE':
    case 'READY_FOR_DISTRIBUTION':
    case 'READY_FOR_SALE':
    case 'REPLACED_WITH_NEW_VERSION':
      return '✅ App Store 审核已通过';
    case 'DEVELOPER_REJECTED':
      return '已撤回 App Store 提审';
    case 'replaced':
      return '原 Build 已被替换，已停止跟踪。';
    default:
      throw new Error(`未识别的 App Store 审核状态 ${state}，请核对 Apple 后台。`);
  }
}

/** 生成拒审后的操作指引。只预填补发 PR，不主动创建，避免双端发版重复发布 Android。 */
function rejectionGuide({ repo, serverUrl }, { number, title, sourceSha }, state, subject) {
  const reason = rejectionReasons.get(state);
  if (!reason) return [];
  const retryTitle = title.endsWith('-ios') ? title : `${title}-ios`;
  const query = new URLSearchParams({ quick_pull: '1', template: 'release.md', title: retryTitle });
  const branch = fixBranchName(number, title);
  const root = `${serverUrl}/${repo.owner}/${repo.repo}`;
  const url = `${root}/compare/release...${branch}?${query}`;
  const lines = [
    '', `**Apple 状态** \`${state}\` · ${reason}`,
    `[查看拒审处理流程图](${root}/blob/develop/.github/RELEASE_TROUBLESHOOTING.md#ios-拒审后补发) · 先在 App Store Connect 的「App 审核」查看审核员留言。`,
  ];
  // 无效构建必须替换，不能引导发版人拿原包再次提审。
  if (state !== 'INVALID_BINARY') {
    lines.push(
      '', '**只需补材料**',
      '按留言补齐资料，可沿用原构建重新提交。请在 Apple 后台跟进结果，通过后手动补齐 GitHub Release 的 iOS 文案和 dSYM。',
    );
  }
  return [
    '<!-- cyxbs-ios-rejected -->',
    ...lines,
    '',
    '**需要改代码或重新打包**',
    `- [ ] ${createFixLabel} \`${branch}\`（有写权限的成员勾选后由 Actions 创建）`,
    '',
    `原包提交 [\`${sourceSha}\`](${root}/commit/${sourceSha}) · \`${subject}\``,
    `如无法勾选，可手动执行 \`git switch -c ${branch} ${sourceSha}\`。`,
    '',
    '只修复本次拒审问题，保留原版本和构建号。推送后按流程图更新分支并合入。',
    `[创建 iOS 补发 PR](${url}) · \`${branch} → release\` · \`${retryTitle}\``,
  ];
}

/** 只查询当前版本绑定的构建。换包结束旧跟踪，缺失的关系或未返回的详情留给下一轮。 */
async function checkBuild(review, readApple) {
  const { versionId, buildId } = review;
  const { data, included } = await readApple(`/v1/appStoreVersions/${versionId}?include=build`);
  if (data.id !== versionId) throw new Error('Apple 返回的版本不符。');
  const state = data.attributes.appVersionState || data.attributes.appStoreState;
  const current = data.relationships?.build?.data?.id;
  if (current && current !== buildId) return { state: 'replaced', message: reviewResult('replaced') };
  if (state === 'DEVELOPER_REJECTED') return { state, message: reviewResult(state) };
  const build = included?.find(item => item.type === 'builds' && item.id === buildId);
  if (!current || !build || data.attributes.versionString !== review.title.slice(1).split('-')[0]
      || (review.buildNumber && build.attributes.version !== review.buildNumber)) {
    throw new Error('Apple 未返回匹配的版本和构建。');
  }
  console.log(`PR #${review.number} App Store 审核状态 ${state}`);
  const message = reviewResult(state);
  if (!message || rejectionReasons.has(state)) return { state, message };
  return { approved: true, message };
}

/** 在原 PR 通知一次，保留拒审操作入口。跟踪超时仅表示自动查询停止，不推断 Apple 的结论。 */
async function finishReview({ github, context }, pr, review, message, state) {
  const people = new Set([pr.user?.login, pr.merged_by?.login].filter(Boolean));
  const mentions = [...people].map(login => `@${login}`).join(' ');
  let subject;
  if (rejectionReasons.has(state)) {
    const { data: commit } = await github.rest.repos.getCommit({ ...context.repo, ref: review.sourceSha });
    subject = commit.commit.message.split(/\r?\n/, 1)[0].replaceAll('`', 'ˋ');
  }
  const version = review.title.slice(1).split('-')[0];
  await github.rest.issues.createComment({
    ...context.repo, issue_number: review.number,
    body: [
      resultMarker(review), `**iOS ${version} (${review.buildNumber || review.buildId})** ${message}`,
      '', `${mentions} · [App Store Connect](https://appstoreconnect.apple.com/apps/${review.appId})`,
      ...rejectionGuide(context, review, state, subject),
    ].join('\n'),
  });
}

/** 只对查询 Apple 的只读请求做短暂重试，三次尝试合计消耗一轮，避免重放发布操作。 */
async function readReviewStatus(path, read = request, wait = sleep) {
  for (let attempt = 1; ; attempt++) {
    try {
      return await read(path);
    } catch (error) {
      if (attempt === 3) throw error;
      await wait(10_000);
    }
  }
}

/** 每轮重读计数。只在仍需跟踪时返回已记次的审核记录，过期、重复或已结束时不再续查。 */
async function notifyReview(client, target, readApple = readReviewStatus, upload = publishSymbols, wait = sleep) {
  const { github, context } = client;
  const { data: pr } = await github.rest.pulls.get({ ...context.repo, pull_number: target.number });
  const record = (await reviewRecords(client, pr)).find(({ review }) =>
    review.versionId === target.versionId && review.buildId === target.buildId);
  if (!record || record.result || Date.parse(record.createdAt) < Date.now() - 30 * 86400_000) return;
  const { review, commentId } = record;
  // 手动补查会更新次数，之前等待的任务即使同时到期，也不能重复查询或补传。
  if (review.checks !== target.checks) return;
  const finish = (message, state) => finishReview(client, pr, review, message, state);
  const save = () => github.rest.issues.updateComment({
    ...context.repo, comment_id: commentId, body: submissionBody(review),
  });
  const root = `${context.serverUrl}/${context.repo.owner}/${context.repo.repo}`;
  const symbols = `[归档任务](${root}/actions/runs/${review.symbolsRunId})`;
  const expired = () => finish(`已达到 ${maxChecks} 次审核查询上限，未撤回提审。请在 App Store Connect 跟进，通过后补齐 GitHub Release 的 iOS 文案，并从${symbols}手动补传 dSYM。`);
  const manual = () => finish(`✅ App Store 审核已通过。GitHub Release 更新失败，请核对 \`${review.releaseTag}\` 的 iOS 文案和 dSYM，按需从${symbols}补传附件，并按提审评论补齐 iOS 段。`);
  if (!review.symbolsRunId) return finish('缺少原归档记录，已停止自动跟踪，请手动核对审核结果和符号。');
  // 只有最终通知写入失败时才会再次读到已处理的状态，此时只补发通知。
  if (review.outcome === 'manual') return manual();
  if (review.outcome === 'uploaded') {
    return finish(`✅ App Store 审核已通过。[查看 dSYM](${root}/releases/tag/${review.releaseTag})`);
  }
  if (review.outcome !== 'pending') return finish(reviewResult(review.outcome), review.outcome);
  if (review.checks >= maxChecks) return expired();
  review.checks++;
  review.checkedBy = context.runId;
  await save();
  let result;
  try {
    result = await checkBuild(review, readApple);
  } catch (error) {
    if (review.checks < maxChecks) throw error;
    console.warn(error.message);
    return expired();
  }
  if (!result.message) return review.checks >= maxChecks ? expired() : review;
  if (!result.approved) {
    // 先保存拒审等最终结论，避免最后一次查询后评论失败，重跑时误报超时。
    review.outcome = result.state;
    await save();
    return finish(result.message, result.state);
  }

  // 审核通过后在本次任务内完成上传。短暂网络故障可重试，不为附件单独保留小时轮询。
  let url;
  if (pr.merged && pr.base.ref === 'release' && pr.head.repo?.full_name === `${context.repo.owner}/${context.repo.repo}`
      && review.sourceSha === await reviewSource(client, pr)) {
    for (let attempt = 0; attempt <= symbolRetries; attempt++) {
      if (attempt) await wait(10_000);
      try {
        url = await upload(client, { ...review, mergeSha: pr.merge_commit_sha });
        break;
      } catch (error) {
        console.warn(`iOS 文案和 dSYM 第 ${attempt + 1} 次发布失败，${error.message}`);
      }
    }
  } else {
    console.warn('提审来源与已合入的 PR 不符，跳过自动上传。');
  }
  review.outcome = url ? 'uploaded' : 'manual';
  await save();
  return url ? finish(`✅ App Store 审核已通过。[下载 dSYM](${url})`) : manual();
}

module.exports = { recordReview, pendingReviews, notifyReview, readReviewStatus, readReview, reviewSource, createFixLabel, fixBranchName, fixSourceNumber, maxChecks };
