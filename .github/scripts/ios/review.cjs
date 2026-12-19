const { request } = require('./app_store_connect.cjs');
const { rejectionReasons } = require('./rejection.cjs');

// 与 release/pr.py 的正式标题对应。纯 Android 发版不会取代正在审核的 iOS 版本。
const iosTitle = /^v(\d+\.\d+\.\d+)-([1-9]\d*)(?:-ios)?$/;
const submitted = /^<!-- cyxbs-ios-review ([\w-]+) ([\w-]+) (\d+) (\S+) ([a-f0-9]{40}) -->/;
const createFixLabel = '创建 iOS 修复分支';

/** 分支沿用被拒 PR 的版本和 Gradle 构建号。Cloud 每次重新归档都会分配另一个构建号。 */
function fixBranchName(number, title) {
  const match = iosTitle.exec(title);
  if (!match) throw new Error('原发版标题缺少有效的 iOS 版本或构建号。');
  return `ios-fix/pr${number}_${match[1]}_${match[2]}`;
}

/** 仅接受分支名与补发标题一致的 iOS PR，返回用于查询拒审记录的原 PR 号。 */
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

/** 只看本仓库最新创建的含 iOS 发版 PR。即使新 PR 未合入或已关闭，也不能退回旧版。 */
async function latestRelease({ github, context }) {
  const { owner, repo } = context.repo;
  const pages = github.paginate.iterator(github.rest.pulls.list, {
    owner, repo, base: 'release',
    state: 'all', sort: 'created', direction: 'desc', per_page: 100,
  });
  for await (const { data } of pages) {
    const pr = data.find(item => item.head.repo?.full_name === `${owner}/${repo}`
      && (item.head.ref === 'develop' ? iosTitle.test(item.title) : fixSourceNumber(item)));
    if (pr) return pr;
  }
}

/** 只认 Actions 自己发出的标记，避免普通评论或引用触发查询、冒充审核结果。 */
async function botComments({ github, context }, number) {
  const comments = await github.paginate(github.rest.issues.listComments, {
    ...context.repo, issue_number: number, per_page: 100,
  });
  return comments.filter(c => c.user?.login === 'github-actions[bot]').map(c => c.body);
}

/** 登记 Apple 版本与 Build。仅当前 PR 仍需跟踪时返回 true，重跑只补做未完成的启用操作。 */
async function recordReview(client, { versionId, buildId, appId, version, buildNumber, sourceSha }) {
  const { github, context } = client;
  const { number, title } = context.payload.pull_request;
  const latest = await latestRelease(client);
  if (!latest || latest.number < number) throw new Error(`未查到已提审的 PR #${number}，请重跑 iOS / Track App Store Review。`);
  if (latest.number !== number) return false;
  // 合入后仍能编辑 PR 标题。保留提审时的版本号和工程构建号，供拒审后补发。
  if (sourceSha !== await reviewSource(client, context.payload.pull_request)) throw new Error('归档提交与发版 PR 不符。');
  const marker = `<!-- cyxbs-ios-review ${versionId} ${buildId} ${appId} ${title} ${sourceSha} -->`;
  const comments = await botComments(client, number);
  if (comments.some(body => body.startsWith(resultMarker({ versionId, buildId })))) return false;
  if (comments.some(body => body.startsWith(marker))) return true;
  await github.rest.issues.createComment({
    ...context.repo, issue_number: number,
    body: `${marker}\n**iOS ${version} (${buildNumber})** 已提交 App Store 审核。审核通过后自动发布。`,
  });
  return true;
}

/** 结果评论同时记录通知已送达 GitHub，后续定时任务在读取 Apple 密钥前就能结束。 */
function resultMarker({ versionId, buildId }) {
  return `<!-- cyxbs-ios-review-result ${versionId} ${buildId} -->`;
}

/** 提审和拒审记录必须对应同一个 Build，修复分支沿用实际归档的源码提交。 */
async function readReview(client, pr) {
  const comments = await botComments(client, pr.number);
  const record = comments.findLast(body => submitted.test(body));
  if (!record) return;
  const [, versionId, buildId, appId, title, sourceSha] = record.match(submitted);
  const review = { number: pr.number, versionId, buildId, appId, title, sourceSha };
  const result = comments.find(body => body.startsWith(resultMarker(review)));
  return { review, result };
}

/** 从最新 PR 的提审评论恢复待查记录。没有记录时跳过本轮，不启动发布环境。 */
async function pendingReview(client) {
  const pr = await latestRelease(client);
  if (!pr?.merged_at) return;
  const record = await readReview(client, pr);
  if (!record?.result) return record?.review;
}

/** 手动重跑旧的停用任务时须重新查 PR，避免误关下一版的定时查询。 */
async function stopIfIdle(client) {
  if (await pendingReview(client)) return;
  await client.github.rest.actions.disableWorkflow({
    ...client.context.repo, workflow_id: 'ios-review.yml',
  });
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
      '按留言补齐资料，可沿用原构建重新提交。请在 Apple 后台跟进结果。',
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

/** 在原 PR 提醒作者与合并人。已通知或被新发版取代时返回 true，异常留给下一轮重试。 */
async function notifyReview(client, review, readApple = request) {
  const { github, context } = client;
  const { number, versionId, buildId, appId } = review;
  // 发布环境可能需要排队。新发版已创建时，不再向 Apple 请求旧版状态。
  if ((await latestRelease(client))?.number !== number) return true;
  const { data, included } = await readApple(`/v1/appStoreVersions/${versionId}?include=build`);
  const build = included?.find(item => item.type === 'builds' && item.id === buildId);
  if (data.id !== versionId || data.relationships?.build?.data?.id !== buildId || !build) {
    throw new Error(`PR #${number} 对应的 App Store 构建已变化，请核对提审记录。`);
  }
  const state = data.attributes.appVersionState || data.attributes.appStoreState;
  console.log(`PR #${number} App Store 审核状态 ${state}`);
  const result = reviewResult(state);
  if (!result) return false;

  // 发送前再次核对，防止请求期间出现新发版或重跑时重复通知。
  const pending = await pendingReview(client);
  if (pending?.number !== number || pending.versionId !== versionId || pending.buildId !== buildId) return true;
  const { data: pr } = await github.rest.pulls.get({ ...context.repo, pull_number: number });
  const people = new Set([pr.user?.login, pr.merged_by?.login].filter(Boolean));
  const mentions = [...people].map(login => `@${login}`).join(' ');
  // 提交标题可能含 Markdown 或 @ 提醒，仅以行内代码展示第一行。
  let subject;
  if (rejectionReasons.has(state)) {
    const { data: commit } = await github.rest.repos.getCommit({ ...context.repo, ref: review.sourceSha });
    subject = commit.commit.message.split(/\r?\n/, 1)[0].replaceAll('`', 'ˋ');
  }
  await github.rest.issues.createComment({
    ...context.repo, issue_number: number,
    body: [
      resultMarker(review), `**iOS ${data.attributes.versionString} (${build.attributes.version})** ${result}。`,
      '', `${mentions} · [App Store Connect](https://appstoreconnect.apple.com/apps/${appId})`,
      ...rejectionGuide(context, review, state, subject),
    ].join('\n'),
  });
  return true;
}

module.exports = { recordReview, pendingReview, notifyReview, stopIfIdle, readReview, reviewSource, createFixLabel, fixBranchName, fixSourceNumber };
