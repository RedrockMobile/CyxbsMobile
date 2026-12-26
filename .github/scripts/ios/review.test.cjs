const { test } = require('node:test');
const assert = require('node:assert/strict');
const { recordReview, pendingReviews, notifyReview, readReviewStatus } = require('./review.cjs');
const { scheduleReview, reviewStep, verifyReviewDelay, runReviewRound, reportReviewFailure, retryTarget } = require('./review_delay.cjs');
const { createFixBranch } = require('./fix.cjs');
const { notifyFailure } = require('./publish_failure.cjs');

const release = {
  number: 42, title: 'v7.0.0-94', merged: true, merged_at: '2026-01-01', base: { ref: 'release' },
  head: { ref: 'develop', sha: 'a'.repeat(40), repo: { full_name: 'RedrockMobile/CyxbsMobile' } },
  user: { login: 'author' }, merged_by: { login: 'merger' },
};
const review = { symbolsRunId: '123', versionId: 'version-id', buildId: 'build-id', appId: '974026615', version: '7.0.0', buildNumber: '77', sourceSha: release.head.sha };

/** 在内存里模拟分页 PR、机器人评论和同一版本的 Apple 构建，不读真实凭据或发送消息。 */
async function fixture(title = release.title, githubNotes, recoverySha) {
  const original = structuredClone({ ...release, title });
  const pages = [[structuredClone(original)]];
  const comments = [];
  const dispatches = [];
  const context = {
    runId: 100,
    serverUrl: 'https://github.com', repo: { owner: 'RedrockMobile', repo: 'CyxbsMobile' },
    payload: { pull_request: original },
  };
  const github = {
    rest: {
      repos: { getCommit: async ({ ref }) => {
        assert.equal(ref, release.head.sha);
        return { data: { commit: { message: '合入已测试的课表修复\n\n内部说明' } } };
      } },
      actions: { createWorkflowDispatch: async params => dispatches.push(params) },
      pulls: { list() {}, get: async ({ pull_number }) => ({ data: pages.flat().find(pr => pr.number === pull_number) }) },
      issues: {
        listComments() {},
        async createComment({ issue_number, body }) {
          assert.ok(pages.flat().some(pr => pr.number === issue_number));
          comments.push({ user: { login: 'github-actions[bot]' }, body, issue_number, id: comments.length + 1 });
        },
        async updateComment({ comment_id, body }) {
          comments.find(comment => comment.id === comment_id).body = body;
        },
      },
    },
    paginate: async (_, { issue_number }) => comments.filter(c => c.issue_number === issue_number),
  };
  github.paginate.iterator = async function* (_, options) {
    assert.equal(options.state, 'closed');
    assert.equal(options.head, undefined);
    assert.equal(options.base, 'release');
    assert.equal(options.sort, 'updated');
    assert.equal(options.direction, 'desc');
    for (const data of pages) yield { data };
  };
  const client = { github, context };
  assert.equal(await recordReview(client, { ...review, releaseTag: title, githubNotes, recoverySha }), true);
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
  return { client, comments, pages, apple, dispatches };
}

// 单条用例取第一个 Build，多条并行用例直接断言整个列表。
async function pendingReview(client) {
  return (await pendingReviews(client))[0];
}

const upload = async () => 'https://github.com/symbols.zip';

test('恢复送审后多轮审核查询保留手动运行的符号来源', async () => {
  const sha = 'b'.repeat(40);
  const { client, apple } = await fixture(release.title, '## iOS\n\n更新', sha);
  await notifyReview(client, await pendingReview(client), apple('IN_REVIEW'));
  const pending = await pendingReview(client);
  assert.equal(pending.recoverySha, sha);
  assert.equal(pending.sourceSha, release.head.sha);
});

test('审核过程中保留提审时的分段文案，后续 PR 编辑不会改变 Release', async () => {
  const notes = '## iOS\n\n1. 课表\n2. 清单';
  const { client, apple, pages } = await fixture('v7.0.0-94-ios', notes);
  pages[0][0].body = '合入后编辑过的文案';
  await notifyReview(client, await pendingReview(client), apple('IN_REVIEW'));
  assert.equal((await pendingReview(client)).githubNotes, notes);
});

test('双端被拒后，补发通过只向原标签发布补发时的 iOS 文案', async () => {
  const { client, pages, apple } = await fixture(release.title, '## iOS\n\n原文案');
  await notifyReview(client, await pendingReview(client), apple('REJECTED'), () => assert.fail('拒审不能发布'));
  const fix = { ...release, number: 43, title: release.title + '-ios',
    head: { ...release.head, ref: 'ios-fix/pr42_7.0.0_94', sha: 'c'.repeat(40) } };
  pages[0].push(fix);
  client.context.payload.pull_request = fix;
  const sourceSha = 'b'.repeat(40);
  client.github.rest.repos.getCommit = async () => ({ data: { parents: [{ sha: sourceSha }, { sha: 'd'.repeat(40) }] } });
  const githubNotes = '## iOS\n\n补发文案';
  await recordReview(client, { ...review, sourceSha, releaseTag: release.title, buildId: 'fixed', githubNotes });
  fix.body = '送审后修改';
  const sent = [];
  await notifyReview(client, await pendingReview(client), apple('ACCEPTED', 'fixed'), async (_, approved) => {
    sent.push([approved.releaseTag, approved.githubNotes]);
    return upload();
  }, async () => {});
  assert.deepEqual(sent, [[release.title, githubNotes]]);
});

test('跨页跳过仅 Android 发版、联调、外仓和无效标题，继续跟踪原 iOS 审核', async () => {
  const { client, pages } = await fixture();
  pages.unshift([
    { ...release, number: 46, title: 'v7.0.1-95-android' },
    { ...release, number: 45, head: { ...release.head, ref: 'release-test' } },
    { ...release, number: 44, head: { ref: 'develop', repo: { full_name: 'fork/CyxbsMobile' } } },
    { ...release, number: 43, title: '临时测试' },
  ]);
  assert.equal((await pendingReview(client)).number, 42);
  assert.equal((await pendingReviews(client)).length, 1);
});

test('新发版创建或关闭不取消已提审的 Build，两个已提审构建各自结束', async () => {
  const { client, pages, comments, apple } = await fixture();
  const next = { ...release, number: 43, title: 'v7.0.0-94-ios', merged_at: null, state: 'open' };
  pages.unshift([next]);
  const pending = await pendingReview(client);
  assert.equal(pending.number, 42);
  next.state = 'closed';
  assert.equal((await pendingReview(client)).number, 42);
  next.merged_at = '2026-02-01';
  client.context.payload.pull_request = next;
  await recordReview(client, { ...review, buildId: 'new-build', releaseTag: next.title });
  assert.deepEqual((await pendingReviews(client)).map(item => item.number), [43, 42]);
  await notifyReview(client, pending, apple('ACCEPTED'), upload);
  assert.equal(comments.at(-1).issue_number, 42);
  assert.deepEqual((await pendingReviews(client)).map(item => item.number), [43]);
  await notifyReview(client, await pendingReview(client), apple('DEVELOPER_REJECTED', 'new-build'));
  assert.equal((await pendingReviews(client)).length, 0);
});

test('同一版本换包后停止旧构建，不发布旧符号', async () => {
  const { client, comments, apple } = await fixture();
  await notifyReview(client, await pendingReview(client), apple('READY_FOR_DISTRIBUTION', 'other'));
  assert.match(comments.at(-1).body, /已被替换/);
  assert.equal(await pendingReview(client), undefined);
});

test('提审重跑、等待和审核中不重复评论，拒审只通知一次且忽略伪造的结果', async () => {
  const { client, comments, apple } = await fixture();
  assert.equal(await recordReview(client, review), true);
  comments.push({ issue_number: 42, user: { login: 'author' }, body: '<!-- cyxbs-ios-review-result version-id build-id -->' });
  const pending = await pendingReview(client);
  for (const state of ['WAITING_FOR_REVIEW', 'IN_REVIEW']) {
    await notifyReview(client, await pendingReview(client), apple(state));
  }
  assert.equal(comments.length, 2);
  await notifyReview(client, await pendingReview(client), apple('METADATA_REJECTED'));
  assert.match(comments.at(-1).body, /7\.0\.0 \(77\).*未通过.*@author @merger/s);
  assert.match(comments.at(-1).body, /METADATA_REJECTED.*元数据被拒.*沿用原构建重新提交/s);
  assert.match(comments.at(-1).body, /v7\.0\.0-94-ios/);
  assert.equal(await pendingReview(client), undefined);
  assert.equal(await recordReview(client, review), false);
  assert.equal((await pendingReviews(client)).length, 0);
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
    await notifyReview(client, await pendingReview(client), apple(state), upload);
    const { body } = comments.at(-1);
    assert.doesNotMatch(body, /沿用原构建/);
    if (state === 'INVALID_BINARY') assert.match(body, /INVALID_BINARY.*构建无效.*需要改代码/s);
    else assert.doesNotMatch(body, /补发 PR|需要改代码|只需补材料/);
  }
});

test('评论发送失败保留待查记录，补查只重发通知', async () => {
  const { client, apple } = await fixture();
  const pending = await pendingReview(client);
  const issues = client.github.rest.issues;
  const send = issues.createComment;
  issues.createComment = async () => { throw new Error('HTTP 503'); };
  await assert.rejects(notifyReview(client, pending, apple('ACCEPTED'), upload), /503/);
  assert.equal((await pendingReviews(client)).length, 1);
  issues.createComment = send;
  const unexpected = () => assert.fail('通知重试时不应再次查 Apple 或上传符号');
  await notifyReview(client, await pendingReview(client), unexpected, unexpected);
  assert.equal((await pendingReviews(client)).length, 0);
});

test('请求失败时保留待查记录，通过时作者与合并人相同只提醒一次', async () => {
  const { client, comments, pages, apple } = await fixture();
  pages[0][0].merged_by.login = 'author';
  const pending = await pendingReview(client);
  await assert.rejects(notifyReview(client, pending, async () => { throw new Error('HTTP 503'); }), /503/);
  assert.deepEqual(await pendingReview(client), { ...pending, checks: 1, checkedBy: client.context.runId });
  await notifyReview(client, await pendingReview(client), apple('READY_FOR_DISTRIBUTION'), upload);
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
  await recordReview(client, { ...review, releaseTag: release.title, sourceSha });
  await notifyReview(client, await pendingReview(client), apple('REJECTED'));
  assert.ok(comments.at(-1).body.includes('git switch -c ios-fix/pr43_7.0.0_94 ' + sourceSha));
});

test('第 168 次等待或查询出错后停止，已排队的重跑不再请求 Apple', async () => {
  for (const failed of [false, true]) {
    const { client, comments, apple } = await fixture();
    const target = await pendingReview(client);
    for (let i = 0; i < 167; i++) await notifyReview(client, await pendingReview(client), apple('IN_REVIEW'));
    assert.equal((await pendingReview(client)).checks, 167);
    assert.equal(comments.length, 1);
    await notifyReview(client, await pendingReview(client), failed ? async () => { throw new Error('Apple HTTP 503'); } : apple('IN_REVIEW'));
    assert.match(comments.at(-1).body, /168.*未撤回提审.*@author @merger/s);
    await notifyReview(client, target, () => assert.fail('已达到上限'));
    assert.equal(comments.length, 2);
    assert.equal((await pendingReviews(client)).length, 0);
  }
});

test('最后一次查询被拒后通知失败，重跑保留修复指引，不再查询或误报超时', async () => {
  const { client, comments, apple } = await fixture();
  comments[0].body = comments[0].body.replace('123 0 pending -->', '123 167 pending -->');
  const issues = client.github.rest.issues;
  const send = issues.createComment;
  issues.createComment = async () => { throw new Error('HTTP 503'); };
  await assert.rejects(notifyReview(client, await pendingReview(client), apple('REJECTED')), /503/);
  assert.equal((await pendingReview(client)).checks, 168);
  issues.createComment = send;
  await notifyReview(client, await pendingReview(client), () => assert.fail('已查到拒审结果'));
  assert.match(comments.at(-1).body, /审核未通过.*REJECTED.*ios-fix\/pr42_7.0.0_94/s);
  assert.equal(await pendingReview(client), undefined);
});

test('最后一次查询通过也立即上传，同一任务间隔 10 秒重试 3 次，失败后通知人工补传', async () => {
  const { client, comments, apple } = await fixture();
  comments[0].body = comments[0].body.replace('123 0 pending -->', '123 167 pending -->');
  const target = await pendingReview(client);
  let uploads = 0;
  const waits = [];
  const fail = async () => { uploads++; throw new Error('尚无 Android Release'); };
  await notifyReview(client, target, apple('ACCEPTED'), fail, ms => waits.push(ms));
  assert.equal(uploads, 4);
  assert.deepEqual(waits, [10000, 10000, 10000]);
  assert.equal(await pendingReview(client), undefined);
  assert.match(comments.at(-1).body, /审核已通过.*更新失败.*iOS 文案和 dSYM.*actions\/runs\/123.*@author @merger/s);
  await notifyReview(client, target, () => assert.fail('停止查 Apple'), fail);
  assert.equal(uploads, 4);
});

test('审核通过后上传首次失败，重试成功即结束', async () => {
  const { client, comments, apple } = await fixture();
  let uploads = 0;
  const retry = async () => {
    if (++uploads === 1) throw new Error('网络超时');
    return upload();
  };
  await notifyReview(client, await pendingReview(client), apple('ACCEPTED'), retry, () => {});
  assert.equal(uploads, 2);
  assert.match(comments.at(-1).body, /下载 dSYM/);
  assert.equal(await pendingReview(client), undefined);
});

test('同一 PR 多个 Build 分开计数，拒审、撤回或过期均不发布符号', async () => {
  const { client, comments, apple } = await fixture();
  await recordReview(client, { ...review, buildId: 'second', buildNumber: '78' });
  const [first, second] = await pendingReviews(client);
  await notifyReview(client, first, apple('REJECTED'), () => assert.fail('已拒审'));
  assert.deepEqual(await pendingReviews(client), [second]);
  comments[1].created_at = '2000-01-01T00:00:00Z';
  assert.deepEqual(await pendingReviews(client), []);
});

test('手动补查后只替换当前构建的倒计时，旧计时器和重跑的矩阵任务均不能重复查 Apple', async () => {
  const { client, dispatches, apple } = await fixture();
  await recordReview(client, { ...review, buildId: 'other', buildNumber: '78' });
  const key = '42/build-id';
  await scheduleReview(client, key);
  assert.deepEqual(dispatches[0], { ...client.context.repo, workflow_id: 'ios-review.yml',
    ref: 'develop', inputs: { target: key + '/0' } });
  // 手动补查先完成，已等待的自动任务到期后不会重复访问 Apple。
  const delayed = { ...client, context: { ...client.context, runId: 99 } };
  const original = reviewStep(await pendingReview(client), 0);
  assert.equal(original.waitFrom, 0);
  const current = await runReviewRound(client, original,
    (c, target) => notifyReview(c, target, apple('IN_REVIEW')));
  assert.equal(current.checks, 1);
  assert.ok(current.waitFrom > 0);
  assert.deepEqual(await pendingReviews(client, key + '/0'), []);
  assert.equal((await pendingReviews(client, '42/other/0')).length, 1);
  assert.equal(await runReviewRound(delayed, original,
    (c, target) => notifyReview(c, target, () => assert.fail('旧任务不能查 Apple'))), undefined);
  assert.equal(await runReviewRound(client, current,
    (c, target) => notifyReview(c, target, apple('ACCEPTED'), upload)), undefined);
  assert.equal(dispatches.length, 1);
});

test('一次运行最多连续查询 168 轮，每轮独立核对等待时间，达到上限不再调度', async () => {
  const { client, dispatches, apple } = await fixture();
  await scheduleReview(client, '42/build-id');
  let current = reviewStep(await pendingReview(client));
  for (let i = 0; i < 168; i++) {
    assert.equal(current.checks, i);
    assert.throws(() => verifyReviewDelay(current.waitFrom, current.waitFrom + 3599999), /等待未满/);
    verifyReviewDelay(current.waitFrom, current.waitFrom + 3600000);
    current = await runReviewRound(client, current,
      (c, target) => notifyReview(c, target, apple('WAITING_FOR_REVIEW')));
  }
  assert.equal(current, undefined);
  assert.equal(dispatches.length, 1);
  assert.deepEqual(await pendingReviews(client, '42'), []);
});

test('查询请求失败已记次时通知补查并继续，未记次的异常不能继续等待', async () => {
  const { client, comments, apple } = await fixture();
  const warnings = [];
  client.core = { warning: message => warnings.push(message) };
  const target = reviewStep(await pendingReview(client));
  const next = await runReviewRound(client, target,
    (c, t) => notifyReview(c, t, async () => { throw new Error('HTTP 503'); }));
  assert.equal(next.checks, 1);
  assert.match(warnings[0], /503/);
  assert.match(comments[1].body, /立即补查/);
  await assert.rejects(runReviewRound(client, next, async () => { throw new Error('读取 PR 失败'); }), /读取 PR 失败/);
  assert.equal(await runReviewRound(client, next, (c, t) => notifyReview(c, t, apple('REJECTED'))), undefined);
});

test('等待期间跨过 30 天有效期，直接停止当前构建', async () => {
  const { client, comments } = await fixture();
  const target = reviewStep(await pendingReview(client));
  comments[0].created_at = '2000-01-01T00:00:00Z';
  assert.equal(await runReviewRound(client, target,
    (c, t) => notifyReview(c, t, () => assert.fail('过期不能再查 Apple'))), undefined);
});

test('同一 Build 的失败更新同一评论，只有写权限成员单独勾选原选项才会补查', async () => {
  const { client, comments } = await fixture();
  await notifyFailure({ ...client, core: { error() {} } }, release, { stage: 'track', buildId: 'build-id' });
  assert.match(comments[1].body, /立即补查/);
  await reportReviewFailure(client, '42/build-id');
  assert.equal(comments.length, 2);
  const before = comments[1].body;
  assert.match(before, /@author @merger.*立即补查.*ios-review.yml.*Run workflow.*develop/s);
  const comment = { ...comments[1], body: before.replace('[ ]', '[x]') };
  client.context.payload = { comment, issue: { number: 42, pull_request: {} },
    changes: { body: { from: before } }, sender: { login: 'person' } };
  client.github.rest.repos.getCollaboratorPermissionLevel = async () => ({ data: { permission: 'read' } });
  await assert.rejects(retryTarget(client), /写权限/);
  client.github.rest.repos.getCollaboratorPermissionLevel = async () => ({ data: { permission: 'write' } });
  assert.equal(await retryTarget(client), '42/build-id');
  comment.body += 'x';
  assert.equal(await retryTarget(client), undefined);
  comment.body = before.replace('[ ]', '[x]');
  comment.user = { login: 'person' };
  assert.equal(await retryTarget(client), undefined);
});

test('读取 Apple 最多尝试三次，失败后保留原始错误', async () => {
  const waits = [];
  let attempts = 0;
  const read = async () => { attempts++; throw new Error('HTTP 503'); };
  await assert.rejects(readReviewStatus('/versions', read, ms => waits.push(ms)), /503/);
  assert.equal(attempts, 3);
  assert.deepEqual(waits, [10000, 10000]);
});
