const assert = require('node:assert/strict');
const { test } = require('node:test');
const { reviewBody, reviewCI } = require('./ci_security.cjs');
const { verifyApproval } = require('./ci_approval.cjs');

const pr = {
  number: 42, state: 'open', head: { sha: 'a'.repeat(40) }, base: { ref: 'develop' },
  html_url: 'https://github.com/team/app/pull/42', labels: [],
};
const workflow = '.github/workflows/main.yml';

test('只展示增删行中的密钥名称和映射，不回显补丁、文件名或值', () => {
  const patch = [
    '  unchanged: ${{ secrets.UNCHANGED }}',
    '+  private-key: ${{ secrets.ASC_PRIVATE_KEY }}',
    '-  old: ${{ secrets[\'ASC_KEY_ID\'] }}',
    '+  token: ${{ github.token }}',
    '+  RELEASE_TOKEN=never-publish-this-value',
    '+  run: echo "untrusted @someone"',
  ].join('\n');
  const body = reviewBody([{ filename: '.github/workflows/@someone.yml', patch }], pr);
  for (const name of ['ASC_PRIVATE_KEY', 'ASC_KEY_ID', 'ANDROID_RELEASE_TOKEN', 'GITHUB_TOKEN']) {
    assert.ok(body.includes('`' + name + '`'));
  }
  assert.doesNotMatch(body, /never-publish|@someone|UNCHANGED|echo|private-key/);
});

test('动态或整组引用、缺少补丁及超出文件上限时提示人工核对', () => {
  for (const patch of ['+ env: ${{ secrets[matrix.name] }}', '+ env: ${{ toJSON(secrets) }}',
    '+ secrets: inherit', undefined]) {
    assert.match(reviewBody([{ filename: workflow, patch }], pr), /人工核对/);
  }
  assert.match(reviewBody([], { ...pr, changed_files: 3001 }), /人工核对/);
  assert.match(reviewBody([{ filename: workflow, changes: 3, patch: '+ run: true' }], pr), /人工核对/);
});

test('只改并发配置也能看到原工作流使用的凭据，改动行出现过的名称不重复展示', () => {
  const filename = '.github/workflows/ios-review-round.yml';
  const body = reviewBody([{ filename, patch: '+ cancel-in-progress: true' }], pr);
  assert.match(body, /原有的其他凭据引用[\s\S]*`ASC_PRIVATE_KEY`/);
  const changed = reviewBody([{ filename, patch: '- key: ${{ secrets.ASC_PRIVATE_KEY }}' }], pr);
  assert.equal(changed.split('`ASC_PRIVATE_KEY`').length, 2);
  assert.match(changed, /原有的其他凭据引用[\s\S]*`ASC_KEY_ID`/);
});

test('脚本没有直接引用也提示，覆盖 CI 文件移出目录和重命名', () => {
  for (const filename of ['.github/actions/test/action.yml', '.github/scripts/ios/testflight.cjs',
    '.github/mock-test/run.py', 'cyxbs-applications/pro/iosApp/ci_scripts/ci_post_clone.sh']) {
    assert.match(reviewBody([{ filename, patch: '+run()' }], pr), /未识别出明确/);
    assert.match(reviewBody([{ previous_filename: filename, filename: 'other', changes: 0 }], pr), /安全审查/);
  }
  assert.equal(reviewBody([{ filename: '.github/CI.md' }, { filename: 'src/main.kt' }], pr), undefined);
});

test('重复推送更新同一条评论，忽略旧提交，撤回 CI 改动后只移除专用标签', async () => {
  const files = [{ filename: workflow, patch: '+ run: true' }];
  const comments = [];
  const labels = [{ name: 'bug' }];
  let current = { ...pr, labels };
  const pulls = { listFiles() {}, get: async () => ({ data: current }) };
  const issues = {
    listComments() {},
    getLabel: async () => { throw Object.assign(new Error(), { status: 404 }); },
    createLabel: async options => assert.equal(options.name, 'CI 安全审查'),
    addLabels: async options => labels.push(...options.labels.map(name => ({ name }))),
    removeLabel: async ({ name }) => labels.splice(labels.findIndex(item => item.name === name), 1),
    createComment: async ({ body }) => comments.push({ user: { login: 'github-actions[bot]' }, id: 12, body }),
    updateComment: async ({ comment_id, body }) => {
      assert.equal(comment_id, 12);
      comments[0].body = body;
    },
  };
  const states = [];
  const dispatches = [];
  const github = {
    rest: { pulls, issues, repos: { createCommitStatus: async data => states.push(data.state) },
      actions: { createWorkflowDispatch: async data => dispatches.push(data) } },
    paginate: async method => method === pulls.listFiles ? files : comments,
  };
  const client = { github, context: { repo: {}, payload: { pull_request: pr } } };
  await reviewCI(client);
  assert.deepEqual(labels.map(item => item.name), ['bug', 'CI 安全审查']);
  assert.deepEqual(dispatches, [{ workflow_id: 'ci-team-approval.yml', ref: 'release', inputs: { pr_number: '42' } }]);
  assert.match(comments[0].body, /multiplatform.*至少 2 名不同的团队成员/);
  files[0].patch = '+ key: ${{ secrets.ASC_KEY_ID }}';
  await reviewCI(client);
  assert.equal(comments.length, 1);
  assert.match(comments[0].body, /ASC_KEY_ID/);
  files.length = 0;
  current = { ...pr, labels, head: { sha: 'new' } };
  await reviewCI(client);
  assert.equal(labels.length, 2);
  current = { ...pr, labels };
  await reviewCI(client);
  assert.deepEqual(labels, [{ name: 'bug' }]);
  assert.equal(comments.length, 1);
  assert.match(comments[0].body, /撤回/);
  assert.deepEqual(states, ['pending', 'pending', 'success']);
});

/** 模拟目标分支重新读取的 PR 和评审记录，测试不读取真实组织成员或凭据。 */
function approvalClient(reviews = [], base = 'develop') {
  const current = { ...pr, base: { ref: base }, user: { id: 1, login: 'author' } };
  const statuses = [];
  const files = [{ filename: workflow, patch: '+ run: true' }];
  const pulls = { listFiles() {}, listReviews() {}, get: async () => ({ data: current }) };
  const github = {
    rest: { pulls, repos: { createCommitStatus: async status => statuses.push(status) } },
    paginate: async method => method === pulls.listFiles ? files : reviews,
  };
  return { github, context: { repo: {} }, current, statuses };
}

test('成员提交直接满足额外检查，非成员需要两名不同的团队成员批准当前提交', async () => {
  const approved = { user: { id: 2, login: 'member' }, state: 'APPROVED', commit_id: pr.head.sha };
  const second = { ...approved, user: { id: 4, login: 'second' } };
  for (const [reviews, expected] of [
    [[], 'pending'],
    [[approved], 'pending'],
    [[approved, approved], 'pending'],
    [[approved, { ...second, user: { id: 3, login: 'visitor' } }], 'pending'],
    [[approved, { ...second, user: { id: 1, login: 'second' } }], 'pending'],
    [[approved, { ...second, commit_id: 'old' }], 'pending'],
    [[approved, second, { ...approved, state: 'DISMISSED' }], 'pending'],
    [[approved, second, { ...approved, state: 'CHANGES_REQUESTED' }], 'pending'],
    [[approved, second, { ...approved, state: 'COMMENTED' }], 'success'],
    [[approved, second], 'success'],
  ]) {
    const client = approvalClient(reviews);
    await verifyApproval(client, '42', async login => ['member', 'second'].includes(login));
    assert.equal(client.statuses[0].state, expected);
    assert.equal(client.statuses[0].sha, pr.head.sha);
    assert.equal(client.statuses[0].context, 'CI Security Approval (develop)');
  }
  const client = approvalClient([], 'release');
  await verifyApproval(client, '42', async login => login === 'author');
  assert.equal(client.statuses[0].state, 'success');
  assert.equal(client.statuses[0].context, 'CI Security Approval (release)');
});

test('成员查询失败、提交变化或伪造事件均不能放行', async () => {
  const client = approvalClient();
  await assert.rejects(verifyApproval(client, '42', async () => { throw new Error('查询失败'); }), /查询失败/);
  await verifyApproval(client, '42', async () => {
    client.github.rest.pulls.get = async () => ({ data: { ...client.current, head: { sha: 'new' } } });
    return true;
  });
  assert.deepEqual(client.statuses, []);
  client.context.payload = { workflow_run: { display_title: '42; other' } };
  await reviewCI(client);
  assert.deepEqual(client.statuses, []);
});

test('评审信号只触发重新核对，不采纳信号中的审批人或结果', async () => {
  const client = approvalClient();
  client.context.payload = { workflow_run: { display_title: '42', conclusion: 'success' } };
  const calls = [];
  client.github.rest.actions = { createWorkflowDispatch: async data => calls.push(data) };
  await reviewCI(client);
  assert.equal(client.statuses[0].state, 'pending');
  assert.deepEqual(calls, [{ ref: 'release', workflow_id: 'ci-team-approval.yml', inputs: { pr_number: '42' } }]);
});

test('release 尚未同步核验工作流时保留安全提醒和等待状态', async () => {
  const client = approvalClient();
  client.context.payload = { pull_request: pr };
  let comment;
  client.github.rest.issues = {
    getLabel: async () => ({}), addLabels: async () => ({}), listComments() {},
    createComment: async ({ body }) => { comment = body; },
  };
  client.github.rest.actions = {
    createWorkflowDispatch: async () => { throw new Error('尚未同步'); },
  };
  await assert.rejects(reviewCI(client), /尚未同步/);
  assert.match(comment, /CI 安全审查/);
  assert.deepEqual(client.statuses.map(item => item.state), ['pending']);
});
