const { writeFileSync } = require('node:fs');
const { join } = require('node:path');
const { required } = require('./app_store_connect.cjs');
const { checkDistribution } = require('./rejection.cjs');
const { releasePlan, readCandidate, pinRelease, readVerifiedApp } = require('./publish.cjs');
const { internalTag, readInternalBuild } = require('./release_internal_build.cjs');
const { isDailyBuildExpired } = require('./release_candidate.cjs');
const { startBuild, waitForBuild, waitForUploadedBuild } = require('./xcode_cloud_candidate.cjs');
const { testGroup } = require('./testflight.cjs');
const { startInternalTesting } = require('./testflight_groups.cjs');

const marker = '<!-- cyxbs-release-internal ';
const box = '- [ ] 发起本次发版的 TestFlight 内测';

/** 授权绑定完整提交与发版标题。只改文案时保留原有勾选。 */
function requestBody(pr) {
  return [`${marker}${pr.number} ${pr.head.sha} ${pr.title} -->`, '### iOS 发版内测', '',
    `版本 \`${pr.title}\` · 提交 \`${pr.head.sha.slice(0, 12)}\``, '', box, '',
    '有写权限的成员可在合入前勾选，**勾选后立即触发内测，无需等待合入。**',
    '优先复用已有包，没有可用包时自动构建。仅分发给内部测试组，不提交审核。', '',
    '代码或版本更新后，请等新一轮检查通过再重新勾选。'].join('\n');
}

/** 限制为本仓库 develop → release 的正式 iOS 发版，不允许联调、同步和补发分支触发。 */
function eligible(pr, repo) {
  return pr.state === 'open' && !pr.draft && pr.base.ref === 'release' && pr.head.ref === 'develop'
    && pr.head.repo?.full_name === repo && /^v\d+\.\d+\.\d+-[1-9]\d*(?:-ios)?$/.test(pr.title);
}

/** 只有最新提交的发版检查成功才提供按钮。旧运行或普通重跑不能覆盖新授权。 */
async function postRequest({ github, context }) {
  const run = context.payload.workflow_run;
  const number = run.display_title.match(/^release #(\d+) · /)?.[1];
  if (!number || run.path.split('@', 1)[0] !== '.github/workflows/release-candidate.yml') return;
  const { data: pr } = await github.rest.pulls.get({ ...context.repo, pull_number: Number(number) });
  if (!eligible(pr, context.payload.repository.full_name) || run.head_sha !== pr.head.sha
      || run.display_title !== `release #${pr.number} · ${pr.title}`) return;
  const params = { ...context.repo, issue_number: pr.number };
  const comments = await github.paginate(github.rest.issues.listComments, { ...params, per_page: 100 });
  const previous = comments.find(c => c.user.login === 'github-actions[bot]' && c.body.startsWith(marker));
  const body = requestBody(pr);
  if (!previous) return github.rest.issues.createComment({ ...params, body });
  if (previous.body.replaceAll('\r\n', '\n').split('\n')[0] !== body.split('\n')[0]) {
    await github.rest.issues.updateComment({ ...context.repo, comment_id: previous.id, body });
  }
}

/** 每次核对最新 PR 和机器人评论。合入中的同一份归档可以留给正式发布，但不再加组。 */
async function currentRequest({ github, context }, allowMerged = false) {
  const { issue, comment, repository } = context.payload;
  const { data: pr } = await github.rest.pulls.get({ ...context.repo, pull_number: issue.number });
  if (pr.head.sha !== context.sha || comment.body.replaceAll('\r\n', '\n') !== requestBody(pr).replace('[ ]', '[x]')) return;
  if (allowMerged && pr.merged) return pr;
  if (!eligible(pr, repository.full_name)) return;
  const { data: latest } = await github.rest.issues.getComment({ ...context.repo, comment_id: comment.id });
  if (latest.body === comment.body && latest.updated_at === comment.updated_at) return pr;
}

/** 只接受机器人原评论的一次勾选。校验操作人和已通过的候选 CI 后才允许创建标签。 */
async function prepareInternal(client, load = readCandidate) {
  const { github, context } = client;
  const { issue, comment, changes, sender } = context.payload;
  if (!issue.pull_request || comment.user.login !== 'github-actions[bot]' ||
      changes?.body?.from?.replaceAll('\r\n', '\n') !== comment.body.replaceAll('\r\n', '\n').replace('[x]', '[ ]')) return;
  const pr = await currentRequest(client);
  if (!pr) return;
  const { data } = await github.rest.repos.getCollaboratorPermissionLevel({ ...context.repo, username: sender.login });
  if (!['admin', 'maintain', 'write'].includes(data.permission)) throw new Error('发起内测需要仓库写权限。');
  const plan = releasePlan(pr);
  const candidate = load(pr, plan);
  if (!candidate.rebuild && !isDailyBuildExpired(candidate)) {
    // 只传已核验的必要字段，不允许候选附件指定标签、分发范围或测试组。
    const { sourceSha, version, cloudRunId, buildId, buildNumber } = candidate;
    return { daily: { sourceSha, version, cloudRunId, buildId, buildNumber } };
  }
  return pinRelease(client, pr, plan, internalTag(pr));
}

/** 在不注入 Apple 密钥的步骤里查找归档记录，下载工具只接触只读的 GitHub 令牌。 */
async function selectInternalBuild(client, target) {
  const pr = await currentRequest(client);
  if (!pr) return;
  const existing = target.daily || await readInternalBuild(client, pr, target.version);
  return existing ? { existing } : { archive: target };
}

/** 复核已有 Build 或按固定标签归档。记录先于分发保存，加组失败时可单独重试。 */
async function buildInternal(client, { existing, archive }) {
  if (!await currentRequest(client)) return;
  await testGroup(true);
  if (existing) {
    const app = await readVerifiedApp(existing);
    await checkDistribution(app.id);
    return existing;
  }
  const current = () => currentRequest(client, true);
  const { cloudRunId, appId } = await startBuild(archive);
  if (!await waitForBuild(cloudRunId, archive.sha, current)) return;
  const build = await waitForUploadedBuild(cloudRunId, archive.version, appId, current);
  if (!build) return;
  const record = { tag: archive.tag, sourceSha: archive.sha, version: archive.version, cloudRunId,
    buildId: build.id, buildNumber: build.attributes.version, expirationDate: build.attributes.expirationDate };
  writeFileSync(join(required('RUNNER_TEMP'), 'internal-build.json'), JSON.stringify(record));
  client.core.setOutput('artifact', archive.tag);
  return record;
}

/** 即使在 Cloud 归档或 Apple 处理期间 PR 发生变化，也不会继续将旧包加入内测组。 */
async function distributeInternal(client, build) {
  if (!await currentRequest(client)) return;
  const group = await testGroup(true);
  await checkDistribution(group.appId);
  const result = await startInternalTesting(group, build.buildId, () => currentRequest(client));
  client.core.info(`TestFlight ${build.version} (${build.buildNumber})，${result}。`);
}

module.exports = { requestBody, postRequest, prepareInternal, selectInternalBuild, buildInternal, distributeInternal };
