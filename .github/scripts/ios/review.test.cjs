const { test } = require('node:test');
const assert = require('node:assert/strict');
const { recordReview, pendingReview, notifyReview, stopIfIdle } = require('./review.cjs');
const { createFixBranch } = require('./fix.cjs');

const release = {
  number: 42, title: 'v7.0.0-94', merged: true, merged_at: '2026-01-01', base: { ref: 'release' },
  head: { ref: 'develop', sha: 'a'.repeat(40), repo: { full_name: 'RedrockMobile/CyxbsMobile' } },
  user: { login: 'author' }, merged_by: { login: 'merger' },
};
const review = { versionId: 'version-id', buildId: 'build-id', appId: '974026615', version: '7.0.0', buildNumber: '77', sourceSha: release.head.sha };

/** 在内存里模拟分页 PR、机器人评论和同一版本的 Apple 构建，不读真实凭据或发送消息。 */
async function fixture(title = release.title) {
  const original = { ...release, title };
  const pages = [[structuredClone(original)]];
  const comments = [];
  const stopped = [];
  const context = {
    serverUrl: 'https://github.com', repo: { owner: 'RedrockMobile', repo: 'CyxbsMobile' },
    payload: { pull_request: original },
  };
  const github = {
    rest: {
      repos: { getCommit: async ({ ref }) => {
        assert.equal(ref, release.head.sha);
        return { data: { commit: { message: '合入已测试的课表修复\n\n内部说明' } } };
      } },
      actions: { disableWorkflow: async params => stopped.push(params) },
      pulls: { list() {}, get: async () => ({ data: pages.at(-1)[0] }) },
      issues: {
        listComments() {},
        async createComment({ issue_number, body }) {
          assert.equal(issue_number, context.payload.pull_request.number);
          comments.push({ user: { login: 'github-actions[bot]' }, body });
        },
      },
    },
    paginate: async () => comments,
  };
  github.paginate.iterator = async function* (_, options) {
    assert.equal(options.state, 'all');
    assert.equal(options.head, undefined);
    assert.equal(options.base, 'release');
    assert.equal(options.sort, 'created');
    assert.equal(options.direction, 'desc');
    for (const data of pages) yield { data };
  };
  const client = { github, context };
  assert.equal(await recordReview(client, review), true);
  const apple = (state, buildId = review.buildId) => async path => {
    assert.equal(path, '/v1/appStoreVersions/version-id?include=build');
    return {
      data: {
        id: review.versionId, attributes: { appVersionState: state, versionString: review.version },
        relationships: { build: { data: { id: buildId } } },
      },
      included: [{ type: 'builds', id: buildId, attributes: { version: review.buildNumber } }],
    };
  };
  return { client, comments, pages, apple, stopped };
}

test('首次部署无待查记录时自动停用，旧任务重跑不能停掉新一轮审核', async () => {
  const { client, comments, stopped, pages } = await fixture();
  comments.length = 0;
  await stopIfIdle(client);
  assert.deepEqual(stopped, [{ ...client.context.repo, workflow_id: 'ios-review.yml' }]);
  const next = { ...release, number: 43, title: 'v7.0.0-94-ios' };
  pages.unshift([next]);
  client.context.payload.pull_request = next;
  assert.equal(await recordReview(client, { ...review, buildId: 'new-build', buildNumber: '78' }), true);
  await stopIfIdle(client);
  assert.equal(stopped.length, 1);
});

test('跨页跳过仅 Android 发版、联调、外仓和无效标题，继续跟踪原 iOS 审核', async () => {
  const { client, pages, stopped } = await fixture();
  pages.unshift([
    { ...release, number: 46, title: 'v7.0.1-95-android' },
    { ...release, number: 45, head: { ...release.head, ref: 'release-test' } },
    { ...release, number: 44, head: { ref: 'develop', repo: { full_name: 'fork/CyxbsMobile' } } },
    { ...release, number: 43, title: '临时测试' },
  ]);
  assert.equal((await pendingReview(client)).number, 42);
  await stopIfIdle(client);
  assert.equal(stopped.length, 0);
});

test('双端或 iOS PR 一创建就停止旧版查询，关闭未合入也不恢复，排队中的通知作废', async () => {
  for (const title of ['v7.0.1-95-ios', 'v7.0.1-95']) {
    const { client, pages, comments, stopped } = await fixture();
    const pending = await pendingReview(client);
    const next = { ...release, number: 43, title, merged_at: null, state: 'open' };
    pages.unshift([next]);
    assert.equal(await pendingReview(client), undefined);
    next.state = 'closed';
    assert.equal(await pendingReview(client), undefined);
    assert.equal(await notifyReview(client, pending, () => assert.fail('新发版创建后不得查询旧 Build')), true);
    assert.equal(await recordReview(client, review), false);
    await stopIfIdle(client);
    assert.equal(stopped.length, 1);
    assert.equal(comments.length, 1);
  }
});

test('补发分支须带原 PR 号，版本和构建号与 iOS 标题一致才会接替旧审核', async () => {
  const { client, pages } = await fixture();
  const next = { ...release, number: 43, title: 'v7.0.0-94-ios', merged_at: null, head: { ...release.head } };
  pages.unshift([next]);
  for (const ref of ['ios-fix/42', 'pr42_7.0.0_94', 'ios-fix/pr42_7.0.1_94', 'ios-fix/pr42_7.0.0_77']) {
    next.head.ref = ref;
    assert.equal((await pendingReview(client)).number, 42);
  }
  next.head.ref = 'ios-fix/pr42_7.0.0_94';
  assert.equal(await pendingReview(client), undefined);
});

test('新 PR 在 Apple 请求期间创建时，不再给旧 PR 发通知', async () => {
  const { client, pages, comments, apple } = await fixture();
  const pending = await pendingReview(client);
  await notifyReview(client, pending, path => {
    pages.unshift([{ ...release, number: 43, title: 'v7.0.1-95-ios', merged_at: null }]);
    return apple('REJECTED')(path);
  });
  assert.equal(comments.length, 1);
});

test('提审重跑、等待和审核中不重复评论，拒审只通知一次且忽略伪造的结果', async () => {
  const { client, comments, apple, stopped } = await fixture();
  assert.equal(await recordReview(client, review), true);
  comments.push({ user: { login: 'author' }, body: '<!-- cyxbs-ios-review-result version-id build-id -->' });
  const pending = await pendingReview(client);
  for (const state of ['WAITING_FOR_REVIEW', 'IN_REVIEW']) {
    assert.equal(await notifyReview(client, pending, apple(state)), false);
  }
  assert.equal(comments.length, 2);
  assert.equal(await notifyReview(client, pending, apple('METADATA_REJECTED')), true);
  assert.match(comments.at(-1).body, /7\.0\.0 \(77\).*未通过.*@author @merger/s);
  assert.match(comments.at(-1).body, /METADATA_REJECTED.*元数据被拒.*沿用原构建重新提交/s);
  assert.match(comments.at(-1).body, /v7\.0\.0-94-ios/);
  assert.equal(await pendingReview(client), undefined);
  assert.equal(await recordReview(client, review), false);
  await stopIfIdle(client);
  assert.equal(stopped.length, 1);
  await notifyReview(client, pending, apple('REJECTED'));
  assert.equal(comments.length, 3);
});

test('普通拒审不推断原因，补发沿用提审时的标题，忽略事后修改和 Cloud 构建号', async () => {
  const { client, comments, apple, pages } = await fixture('v7.0.0-94-ios');
  pages[0][0].title = 'v7.0.1-95-ios';
  await notifyReview(client, await pendingReview(client), apple('REJECTED'));
  const { body } = comments.at(-1);
  assert.match(body, /REJECTED.*未说明具体原因/);
  assert.match(body, /appstoreconnect\.apple\.com\/apps\/974026615/);
  assert.ok(body.includes('https://github.com/RedrockMobile/CyxbsMobile/blob/develop/.github/RELEASE_TROUBLESHOOTING.md#ios-拒审后补发'));
  assert.match(body, /只需补材料.*需要改代码/s);
  assert.match(body, /`v7\.0\.0-94-ios`/);
  assert.match(body, /compare\/release\.\.\.ios-fix\/pr42_7\.0\.0_94\?.*title=v7\.0\.0-94-ios/);
  assert.match(body, /a{40}.*合入已测试的课表修复/);
  assert.doesNotMatch(body, /内部说明/);
  assert.doesNotMatch(body, /-ios-ios|v7\.0\.0-77|v7\.0\.1-95/);
});

test('勾选拒审评论只允许写入者从归档提交建分支，重复点击不覆盖已有提交', async () => {
  const { client, comments, apple } = await fixture();
  await notifyReview(client, await pendingReview(client), apple('REJECTED'));
  const comment = comments.at(-1);
  const before = comment.body;
  comment.body = before.replace('- [ ]', '- [x]');
  client.context.payload = {
    comment, issue: { number: 42, pull_request: {} }, changes: { body: { from: before } },
    sender: { login: 'developer' },
  };
  const refs = [];
  client.github.rest.git = {
    listMatchingRefs: async () => ({ data: refs }),
    createRef: async ({ ref, sha }) => refs.push({ ref, sha }),
  };
  let permission = 'read';
  client.github.rest.repos.getCollaboratorPermissionLevel = async () => ({ data: { permission } });
  await assert.rejects(createFixBranch(client), /写权限/);
  permission = 'write';
  comment.body += ' edited';
  await createFixBranch(client);
  assert.equal(refs.length, 0);
  comment.body = before.replace('- [ ]', '- [x]');
  await createFixBranch(client);
  assert.deepEqual(refs, [{ ref: 'refs/heads/ios-fix/pr42_7.0.0_94', sha: release.head.sha }]);
  refs[0].sha = 'b'.repeat(40);
  await createFixBranch(client);
  assert.equal(refs.length, 1);
  assert.equal(refs[0].sha, 'b'.repeat(40));
});

test('构建无效时不建议沿用原包，审核通过或撤回时不附补发步骤', async () => {
  for (const state of ['INVALID_BINARY', 'ACCEPTED', 'DEVELOPER_REJECTED']) {
    const { client, comments, apple } = await fixture();
    await notifyReview(client, await pendingReview(client), apple(state));
    const { body } = comments.at(-1);
    assert.doesNotMatch(body, /沿用原构建/);
    if (state === 'INVALID_BINARY') assert.match(body, /INVALID_BINARY.*构建无效.*需要改代码/s);
    else assert.doesNotMatch(body, /补发 PR|需要改代码|只需补材料/);
  }
});

test('评论发送失败保留待查记录，重试通知成功后再停用', async () => {
  const { client, apple, stopped } = await fixture();
  const pending = await pendingReview(client);
  const issues = client.github.rest.issues;
  const send = issues.createComment;
  issues.createComment = async () => { throw new Error('HTTP 503'); };
  await assert.rejects(notifyReview(client, pending, apple('ACCEPTED')), /503/);
  await stopIfIdle(client);
  assert.equal(stopped.length, 0);
  issues.createComment = send;
  assert.equal(await notifyReview(client, pending, apple('ACCEPTED')), true);
  await stopIfIdle(client);
  assert.equal(stopped.length, 1);
});

test('构建变化或请求失败时保留待查记录，通过时作者与合并人相同只提醒一次', async () => {
  const { client, comments, pages, apple } = await fixture();
  pages[0][0].merged_by.login = 'author';
  const pending = await pendingReview(client);
  await assert.rejects(notifyReview(client, pending, apple('READY_FOR_DISTRIBUTION', 'other')), /构建已变化/);
  await assert.rejects(notifyReview(client, pending, async () => { throw new Error('HTTP 503'); }), /503/);
  assert.deepEqual(await pendingReview(client), pending);
  await notifyReview(client, pending, apple('READY_FOR_DISTRIBUTION'));
  assert.match(comments.at(-1).body, /审核已通过/);
  assert.deepEqual(comments.at(-1).body.match(/@author/g), ['@author']);
  assert.equal(await pendingReview(client), undefined);
});

test('补发再次被拒时从真正归档的修复提交创建分支，排除更新 release 时的版本回写', async () => {
  const { client, pages, comments, apple } = await fixture();
  comments.length = 0;
  const retry = { ...release, number: 43, title: 'v7.0.0-94-ios',
    head: { ...release.head, ref: 'ios-fix/pr42_7.0.0_94', sha: 'c'.repeat(40) } };
  pages[0] = [retry];
  client.context.payload.pull_request = retry;
  const sourceSha = 'b'.repeat(40);
  client.github.rest.repos.getCommit = async ({ ref }) => {
    if (ref === retry.head.sha) return { data: { parents: [{ sha: sourceSha }, { sha: 'd'.repeat(40) }] } };
    assert.equal(ref, sourceSha);
    return { data: { commit: { message: '上次补发的修复' } } };
  };
  await assert.rejects(recordReview(client, { ...review, sourceSha: retry.head.sha }), /归档提交/);
  await recordReview(client, { ...review, sourceSha });
  await notifyReview(client, await pendingReview(client), apple('REJECTED'));
  assert.ok(comments.at(-1).body.includes('git switch -c ios-fix/pr43_7.0.0_94 ' + sourceSha));
});
