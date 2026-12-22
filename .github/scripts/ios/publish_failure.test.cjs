const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readCloudRun } = require('./fix.cjs');
const { failureGuide, notifyFailure } = require('./publish_failure.cjs');

test('只认原任务唯一的 Cloud 接受记录，拒绝同版本其他构建、过期或歧义日志', () => {
  const id = '01234567-89ab-cdef-0123-456789abcdef';
  const log = `2026-12-21T16:41:57.8938662Z Xcode Cloud 已接受构建 #18（${id}）。\r\n`;
  assert.equal(readCloudRun(log, '18'), id);
  assert.throws(() => readCloudRun(log, '19'), /核对/);
  assert.throws(() => readCloudRun(log + log, '18'), /核对/);
  assert.throws(() => readCloudRun('', '18'), /核对/);
});

test('通知原发版 PR 作者和合并人，同一失败重复执行只更新原评论，日志也给出恢复参数', async () => {
  const comments = [];
  const errors = [];
  const github = {
    paginate: async () => comments,
    rest: { issues: {
      listComments() {},
      createComment({ issue_number, body }) {
        assert.equal(issue_number, 671);
        comments.push({ user: { login: 'github-actions[bot]' }, id: 1, body });
      },
      updateComment({ comment_id, body }) {
        assert.equal(comment_id, 1);
        comments[0].body = body;
      },
    } },
  };
  const context = { serverUrl: 'https://github.com', repo: { owner: 'owner', repo: 'app' }, runId: 100 };
  const pr = { number: 671, user: { login: 'author' }, merged_by: { login: 'merger' } };
  const client = { github, context, core: { error: guide => errors.push(guide) } };
  await notifyFailure(client, pr, { stage: 'archive', cloudBuild: '18' });
  assert.match(comments[0].body, /@author @merger.*actions\/runs\/100/s);
  assert.match(errors[0], /选择 release.*pr_number = 671.*cloud_build = 18/);
  assert.ok(comments[0].body.includes(errors[0]));
  await notifyFailure(client, pr, { stage: 'publish' });
  assert.equal(comments.length, 1);
  assert.match(comments[0].body, /只重跑 Submit for App Review/);
  assert.doesNotMatch(comments[0].body, /Run workflow/);
  await notifyFailure(client, pr, { stage: 'track' });
  assert.match(comments[0].body, /只重跑 Track App Store Review.*ios-review.yml.*develop.*671/s);
});

test('未拿到编号、明确失败、审核跟踪失败都不提示重复归档或恢复提审', () => {
  assert.match(failureGuide(42, { stage: 'archive' }), /确认未启动/);
  assert.match(failureGuide(42, { stage: 'archive', cloudBuild: '18', cloudFailed: true }), /不能复用/);
  assert.match(failureGuide(42, { stage: 'archive', cloudBuild: '18', recovery: true }), /只重跑本次恢复任务/);
  assert.match(failureGuide(42, { stage: 'track' }), /只重跑 Track App Store Review/);
});
