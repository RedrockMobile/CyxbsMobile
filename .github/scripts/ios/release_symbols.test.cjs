const { test } = require('node:test');
const assert = require('node:assert/strict');
const { createHash } = require('node:crypto');
const { publishSymbols } = require('./release_symbols.cjs');

/** 用本地 ZIP 字节模拟归档和 GitHub API。记录写请求，确认补传不会覆盖已发布附件。 */
function fixture(iosOnly = false) {
  const repo = { owner: 'owner', repo: 'app' };
  const review = {
    symbolsRunId: '123', sourceSha: 'a'.repeat(40), mergeSha: 'b'.repeat(40),
    title: 'v7.0.1-95-ios', releaseTag: iosOnly ? 'v7.0.1-95-ios' : 'v7.0.1-95',
    githubNotes: '## iOS\n\n本次 iOS 更新',
    number: 42, buildId: 'apple-1', buildNumber: '76',
  };
  const run = {
    path: '.github/workflows/release-publish.yml', event: 'push', head_branch: 'release',
    head_repository: { full_name: 'owner/app' }, head_sha: review.mergeSha,
  };
  const data = Buffer.from('symbols');
  const artifact = {
    id: 100, name: 'ios-dsym-apple-1-7.0.1-76', created_at: '2026-12-18T17:02:00Z',
    digest: 'sha256:' + createHash('sha256').update(data).digest('hex'),
  };
  const actions = {
    async getWorkflowRun({ run_id }) {
      assert.equal(run_id, 123);
      return { data: run };
    },
    async listWorkflowRunArtifacts({ name }) {
      assert.equal(name, artifact.name);
      return { data: { artifacts: [artifact] } };
    },
    async downloadArtifact({ artifact_id }) {
      assert.equal(artifact_id, artifact.id);
      return { data };
    },
  };
  const releases = new Map();
  const repos = {
    async getReleaseByTag({ tag }) {
      if (!releases.has(tag)) throw Object.assign(new Error('不存在'), { status: 404 });
      return { data: releases.get(tag) };
    },
    async createRelease(params) {
      assert.equal(iosOnly, true);
      assert.equal(params.target_commitish, review.sourceSha);
      assert.equal(params.make_latest, undefined);
      const item = { ...params, id: 10, assets: [] };
      releases.set(params.tag_name, item);
      return { data: item };
    },
    async updateRelease({ release_id, body }) {
      const item = releases.get(review.releaseTag);
      assert.equal(release_id, item.id);
      item.body = body;
      return { data: item };
    },
    async uploadReleaseAsset({ release_id, name, data: bytes }) {
      const item = releases.get(review.releaseTag);
      assert.equal(release_id, item.id);
      assert.deepEqual(bytes, data);
      const asset = { name, digest: artifact.digest, state: 'uploaded', browser_download_url: 'https://github.com/dsym' };
      item.assets.push(asset);
      return { data: asset };
    },
  };
  const refs = [];
  const git = { listMatchingRefs: async () => ({ data: refs }) };
  const client = { context: { repo }, github: { rest: { actions, repos, git } } };
  return { client, review, run, releases, artifact, refs };
}

test('双端拒审修复沿用原 Release，等待 Android 创建，再次执行不重复追加', async () => {
  const { client, review, releases } = fixture();
  await assert.rejects(publishSymbols(client, review), /不存在/);
  assert.equal(releases.size, 0);
  const tag = review.releaseTag;
  const assets = [{ name: 'cyxbsAppUpdate.json', state: 'uploaded' }];
  releases.set(tag, { id: 1, tag_name: tag, name: tag, assets, body: '## Android\n\n安卓更新' });
  await publishSymbols(client, review);
  assert.equal(await publishSymbols(client, review), 'https://github.com/dsym');
  assert.equal(assets.length, 2);
  assert.equal(releases.get(tag).body, '## Android\n\n安卓更新\n\n## iOS\n\n本次 iOS 更新');
  assert.equal(assets[1].name, 'iOS-dSYM-v7.0.1-95-Build76-20261219-0102.zip');
  assets[1].digest = 'other';
  await assert.rejects(publishSymbols(client, review), /结果不匹配/);
});

test('双端附件成功后写文案中断，重试只补正文，不覆盖已有的不同文案', async () => {
  const { client, review, releases } = fixture();
  const tag = review.releaseTag;
  const item = { id: 1, tag_name: tag, name: tag, body: '## Android\n\n安卓更新',
    assets: [{ name: 'cyxbsAppUpdate.json', state: 'uploaded' }] };
  releases.set(tag, item);
  const repos = client.github.rest.repos;
  const update = repos.updateRelease;
  repos.updateRelease = async () => { throw new Error('超时'); };
  await assert.rejects(publishSymbols(client, review), /超时/);
  assert.equal(item.assets.length, 2);
  assert.equal(item.body, '## Android\n\n安卓更新');
  repos.updateRelease = update;
  await publishSymbols(client, review);
  assert.equal(item.assets.length, 2);
  assert.equal(item.body, '## Android\n\n安卓更新\n\n## iOS\n\n本次 iOS 更新');
  item.body += '人工修改';
  await assert.rejects(publishSymbols(client, review), /提审记录不一致/);
  assert.ok(item.body.endsWith('人工修改'));
});

test('仅 iOS 复用当次 develop 构建并独立发版，不限制 Latest', async () => {
  const { client, review, run, releases } = fixture(true);
  run.path = '.github/workflows/ios-daily.yml';
  run.head_branch = 'develop';
  run.head_sha = review.sourceSha;
  await publishSymbols(client, review);
  assert.equal(releases.get('v7.0.1-95-ios').assets.length, 1);
  assert.equal(releases.get('v7.0.1-95-ios').body, '## iOS\n\n本次 iOS 更新');
});

test('仅 iOS 发版时已有同名标签必须指向送审源码', async () => {
  const { client, review, refs, releases } = fixture(true);
  refs.push({ ref: 'refs/tags/' + review.releaseTag, object: { sha: 'd'.repeat(40) } });
  await assert.rejects(publishSymbols(client, review), /其他提交/);
  assert.equal(releases.size, 0);
  refs[0].object.sha = review.sourceSha;
  await publishSymbols(client, review);
  assert.equal(releases.size, 1);
});

test('手动恢复的符号只接受已登记的 release 工作流提交', async () => {
  const { client, review, run, releases } = fixture(true);
  run.event = 'workflow_dispatch';
  await assert.rejects(publishSymbols(client, review), /来源/);
  review.recoverySha = 'c'.repeat(40);
  await assert.rejects(publishSymbols(client, review), /来源/);
  run.head_sha = review.recoverySha;
  await publishSymbols(client, review);
  assert.equal(releases.get(review.releaseTag).assets.length, 1);
});

test('拒绝来源错误、已过期或下载摘要不符的符号', async () => {
  const { client, review, run, releases, artifact } = fixture(true);
  run.event = 'pull_request';
  await assert.rejects(publishSymbols(client, review), /来源/);
  run.event = 'push';
  run.head_branch = 'develop';
  await assert.rejects(publishSymbols(client, review), /来源/);
  run.head_branch = 'release';
  run.head_sha = 'wrong';
  await assert.rejects(publishSymbols(client, review), /来源/);
  run.head_sha = review.mergeSha;
  artifact.expired = true;
  await assert.rejects(publishSymbols(client, review), /唯一/);
  assert.equal(releases.size, 0);
  artifact.expired = false;
  artifact.digest = 'mismatch';
  await assert.rejects(publishSymbols(client, review), /摘要/);
  assert.equal(releases.size, 0);
});
