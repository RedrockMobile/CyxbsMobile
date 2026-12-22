const { test } = require('node:test');
const assert = require('node:assert/strict');
const { execFileSync } = require('node:child_process');
const { mkdtempSync, rmSync, writeFileSync } = require('node:fs');
const { tmpdir } = require('node:os');
const { join } = require('node:path');
const { verifyHistory, verifyFix, pinFix, syncRelease, notifySyncConflict, onArchiveFailure, recoverArchive } = require('./fix.cjs');

test('归档失败从固定 SHA 建分支，重跑保留修复提交，遇到错误基点只更新原通知', async () => {
  const sha = 'a'.repeat(40);
  const pr = { number: 42, title: 'v7.0.0-94', user: { login: 'author' }, merged_by: { login: 'merger' } };
  const context = { payload: { pull_request: pr }, repo: { owner: 'owner', repo: 'project' }, runId: 5 };
  const comments = [];
  const refs = [];
  let ancestor = sha;
  const github = {
    paginate: async () => comments,
    rest: {
      git: {
        listMatchingRefs: async () => ({ data: refs }),
        createRef: async ({ ref, sha }) => refs.push({ ref, object: { sha } }),
      },
      repos: { compareCommitsWithBasehead: async () => ({ data: { merge_base_commit: { sha: ancestor } } }) },
      issues: {
        listComments() {},
        createComment: async ({ body }) => comments.push({ user: { login: 'github-actions[bot]' }, body }),
        updateComment: async ({ body }) => { comments[0].body = body; },
      },
    },
  };
  const retry = () => onArchiveFailure({ github, context }, { sha });
  await retry();
  assert.deepEqual(refs, [{ ref: 'refs/heads/ios-fix/pr42_7.0.0_94', object: { sha } }]);
  assert.match(comments[0].body, /@author @merger.*归档失败.*v7\.0\.0-94-ios/s);
  refs[0].object.sha = 'b'.repeat(40);
  await retry();
  assert.match(comments[0].body, /保留现有/);
  ancestor = 'c'.repeat(40);
  await retry();
  assert.match(comments[0].body, /人工核对/);
  assert.equal(comments.length, 1);
  assert.equal(refs.length, 1);
  assert.equal(refs[0].object.sha, 'b'.repeat(40));
});

test('修复只接受原提交上的独立变更，禁止夹带 develop 新代码和版本预增', async t => {
  const cwd = mkdtempSync(join(tmpdir(), 'ios-fix-'));
  t.after(() => rmSync(cwd, { recursive: true, force: true }));
  const git = (...args) => execFileSync('git', ['-c', 'user.name=ci', '-c', 'user.email=ci@example.com',
    '-c', 'commit.gpgsign=false', ...args], { cwd, encoding: 'utf8' }).trim();
  const commit = (file, value) => {
    writeFileSync(join(cwd, file), value);
    git('add', file);
    git('commit', '-qm', value);
    return git('rev-parse', 'HEAD');
  };
  git('init', '-q', '-b', 'develop');
  const originalVersion = 'cyxbs.versionCode=94\ncyxbs.versionName=7.0.0-alpha';
  const nextVersion = 'cyxbs.versionCode=95\ncyxbs.versionName=7.0.1-alpha';
  const base = commit('gradle.properties', originalVersion);
  const previous = commit('gradle.properties', nextVersion);
  git('branch', 'release', previous);
  const develop = commit('feature', '下一版新功能');
  git('update-ref', 'refs/remotes/origin/develop', develop);
  git('switch', '-q', '-c', 'wrong-base');
  assert.throws(() => verifyHistory(base, commit('fix', '错误的分支基点'), cwd), /develop/);
  git('switch', '-q', '-c', 'ios-fix/pr42_7.0.0_94', base);
  const fixed = commit('fix', '修复登录问题');
  verifyHistory(base, fixed, cwd);
  // 补发合入时，release 已经包含下一版本的配置。归档标签只指向通过测试的原修复提交。
  git('merge', '-q', '--no-ff', '--no-edit', 'release');
  const updated = git('rev-parse', 'HEAD');
  git('switch', '-q', 'release');
  git('merge', '-q', '--no-ff', '--no-edit', updated);
  const repo = { full_name: 'owner/project' };
  const original = { number: 42, merged: true, head: { repo, ref: 'develop', sha: base }, base: { ref: 'release' } };
  const pr = { ...original, number: 43, title: 'v7.0.0-94-ios', head: { repo, sha: updated, ref: 'ios-fix/pr42_7.0.0_94' },
    merge_commit_sha: git('rev-parse', 'HEAD') };
  const context = { repo: { owner: 'owner', repo: 'project' }, payload: { pull_request: pr } };
  const refs = [];
  const github = {
    rest: {
      pulls: { get: async () => ({ data: original }) }, issues: { listComments() {} },
      git: {
        listMatchingRefs: async () => ({ data: refs }),
        createRef: async ({ ref, sha }) => {
          git('update-ref', ref, sha);
          refs.push({ ref, object: { sha } });
        },
      },
    },
    paginate: async () => [
      `<!-- cyxbs-ios-review store old 123 v7.0.0-94 ${base} -->`,
      '<!-- cyxbs-ios-review-result store old -->\n<!-- cyxbs-ios-rejected -->',
    ].map(body => ({ body, user: { login: 'github-actions[bot]' } })),
  };
  // 分支和标题即使彼此一致，也不能擅自改用新版构建号。
  pr.head.ref = 'ios-fix/pr42_7.0.0_95';
  await assert.rejects(verifyFix({ github, context }, cwd), /补发标题/);
  pr.title = 'v7.0.0-95-ios';
  await assert.rejects(verifyFix({ github, context }, cwd), /v7\.0\.0-94-ios/);
  pr.head.ref = 'ios-fix/pr42_7.0.0_94';
  pr.title = 'v7.0.0-94-ios';
  pr.merged = false;
  pr.base = { ref: 'release', sha: previous };
  pr.head.sha = fixed;
  await assert.rejects(verifyFix({ github, context }, cwd), /Update branch/);
  pr.head.sha = updated;
  const rejected = await verifyFix({ github, context }, cwd);
  assert.equal(rejected.sha, fixed);
  assert.equal(rejected.rejected.buildId, 'old');
  // 同一段 Git 历史模拟归档中断，未送审时没有被拒的旧 Build 可以替换。
  const client = { github, context };
  const review = github.paginate;
  github.paginate = async () => [];
  original.title = 'v7.0.0-94';
  original.merge_commit_sha = previous;
  const run = { id: 7, head_sha: previous, status: 'completed', conclusion: 'failure' };
  const jobs = [
    { name: 'iOS / Pin Release Source', conclusion: 'success' },
    { id: 123, name: 'iOS / Archive for App Store', conclusion: 'failure' },
    { name: 'iOS / Submit for App Review', conclusion: 'skipped' },
    { name: 'Android / Publish Release', conclusion: 'success' },
  ];
  github.rest.actions = {
    listWorkflowRuns: async ({ head_sha }) => {
      assert.equal(head_sha, previous);
      return { data: { workflow_runs: [run] } };
    },
    listJobsForWorkflowRun: async ({ filter }) => {
      assert.equal(filter, 'latest');
      return { data: { jobs } };
    },
  };
  await assert.rejects(verifyFix(client, cwd), /标签/);
  refs.push({ ref: 'refs/tags/ios-release-pr-42-7.0.0-94', object: { sha: base } });
  await t.test('恢复时按失败任务 ID 读取含终端控制符的日志，仍拒绝其他构建号', async () => {
    const runId = '01234567-89ab-cdef-0123-456789abcdef';
    const log = `\x1b[32mcheckout\x1b[0m\n2026-12-21T16:41:57.8938662Z Xcode Cloud 已接受构建 #18（${runId}）。\r\n`;
    const request = async (route, params) => {
      assert.equal(route, 'GET /repos/{owner}/{repo}/actions/jobs/{job_id}/logs');
      assert.deepEqual(params, { ...context.repo, job_id: 123 });
      return { data: new TextEncoder().encode(log).buffer };
    };
    const recover = cloud_build => recoverArchive({
      github: { ...github, request },
      context: { ...context, payload: { pull_request: original, inputs: { cloud_build } } },
    });
    const { archive } = await recover('18');
    assert.equal(archive.cloudRunId, runId);
    assert.equal(archive.sha, base);
    await assert.rejects(recover('19'), /核对/);
  });
  const archive = await verifyFix(client, cwd);
  assert.equal(archive.rejected, undefined);
  assert.equal(archive.releaseTag, 'v7.0.0-94');
  assert.equal(archive.sha, fixed);
  await t.test('补发本身归档失败，再次修复沿用双端 Release 和上次修复提交', async () => {
    // #44 从 #43 合并 release 前的修复提交切出，避免带入开发版版本号。
    const first = { ...pr, merged: true };
    git('switch', '-q', '-c', 'second-fix', fixed);
    const next = commit('fix', '再次修复归档');
    git('merge', '-q', '--no-ff', '--no-edit', 'release');
    const second = { ...pr, number: 44, base: { ref: 'release', sha: first.merge_commit_sha },
      head: { repo, ref: 'ios-fix/pr43_7.0.0_94', sha: git('rev-parse', 'HEAD') } };
    const rest = {
      ...github.rest,
      pulls: { get: async ({ pull_number }) => ({ data: pull_number === 43 ? first : original }) },
      repos: { getCommit: async () => ({ data: { parents: [{ sha: fixed }, { sha: previous }] } }) },
      git: { listMatchingRefs: async () => ({ data: [...refs, { ref: 'refs/tags/ios-fix-pr-43-7.0.0-94', object: { sha: fixed } }] }) },
      actions: {
        listWorkflowRuns: async ({ head_sha }) => ({ data: { workflow_runs: [
          head_sha === previous ? run : { ...run, head_sha, id: 8 },
        ] } }),
        listJobsForWorkflowRun: async ({ run_id }) => ({ data: { jobs: run_id === 7 ? jobs : jobs.slice(0, 3) } }),
      },
    };
    const retry = await verifyFix({ github: { ...github, rest }, context: { ...context, payload: { pull_request: second } } }, cwd);
    assert.equal(retry.sha, next);
    assert.equal(retry.releaseTag, 'v7.0.0-94');
    assert.equal(retry.tag, 'ios-fix-pr-44-7.0.0-94');
    git('switch', '-q', 'release');
  });
  original.title += '-ios';
  await assert.rejects(verifyFix(client, cwd), /范围/);
  jobs.pop();
  assert.equal((await verifyFix(client, cwd)).releaseTag, 'v7.0.0-94-ios');
  jobs[2].conclusion = 'failure';
  await assert.rejects(verifyFix(client, cwd), /未提审/);
  run.conclusion = 'success';
  pr.merged = true;
  await assert.rejects(pinFix(client, cwd), /失败的发布运行/);
  github.paginate = async () => (await review()).slice(0, 1);
  await assert.rejects(verifyFix(client, cwd), /拒审记录/);
  github.paginate = review;
  refs.pop();
  const fix = await pinFix({ github, context }, cwd);
  assert.equal(fix.releaseTag, 'v7.0.0-94');
  assert.equal(fix.tag, 'ios-fix-pr-43-7.0.0-94');
  assert.equal(refs[0].ref, 'refs/tags/ios-fix-pr-43-7.0.0-94');
  assert.equal(git('show', `${fix.tag}:gradle.properties`), originalVersion);
  assert.equal(git('show', 'release:gradle.properties'), nextVersion);
  assert.equal(fix.sha, fixed);
  assert.equal(fix.version, '7.0.0');
  // 同步完整合并记录后，下一次发版的 develop 必须包含 release 最新提交。
  github.rest.repos = { merge: async ({ base, head, commit_message }) => {
    assert.equal(base, 'develop');
    assert.equal(head, pr.merge_commit_sha);
    git('switch', '-q', base);
    git('merge', '-q', '-m', commit_message, head);
    git('update-ref', 'refs/remotes/origin/develop', 'HEAD');
  } };
  assert.equal(await syncRelease({ github, context }), true);
  const synced = git('rev-parse', 'HEAD');
  assert.equal(git('show', 'develop:gradle.properties'), nextVersion);
  assert.equal(git('show', 'develop:feature'), '下一版新功能');
  assert.equal(git('show', 'develop:fix'), '修复登录问题');
  assert.equal(git('merge-base', 'develop', 'release'), pr.merge_commit_sha);
  assert.equal(git('merge-tree', '--write-tree', 'release', 'develop'), git('rev-parse', 'develop^{tree}'));
  await t.test('仅手动恢复允许 release 已前进，仍要求原合并记录和固定修复提交一致', () => {
    // 以已含修复的下一次提交模拟 sync-release 之后的检出，不执行提审入口。
    const check = (event, sha = fixed) => execFileSync(process.execPath, [
      '-e', 'require(process.argv[1]).readMergedRelease()', require.resolve('./publish.cjs'),
    ], {
      cwd, stdio: 'pipe', env: {
        ...process.env, GITHUB_EVENT_NAME: event, GITHUB_REF: 'refs/heads/release',
        GITHUB_SHA: synced, GITHUB_REPOSITORY: repo.full_name, IOS_FIX: JSON.stringify({ ...fix, sha }),
        MERGED_PR: JSON.stringify({ ...pr, body: '## iOS\n' + '修复登录问题'.repeat(6) }),
      },
    });
    check('workflow_dispatch');
    assert.throws(() => check('push'), /已合入 release/);
    assert.throws(() => check('workflow_dispatch', develop), /合入内容/);
  });
  await pinFix({ github, context }, cwd);
  assert.equal(await syncRelease({ github, context }), true);
  assert.equal(git('rev-parse', 'HEAD'), synced);
  assert.equal(refs.length, 1);
  refs[0].object.sha = develop;
  await assert.rejects(pinFix({ github, context }, cwd), /其他提交/);
  refs[0].object.sha = fixed;
  pr.title = 'v7.0.0-95-ios';
  await assert.rejects(pinFix({ github, context }, cwd), /补发标题/);
  git('switch', '-q', '-c', 'ios-fix/pr43_7.0.0_94', fixed);
  // 再次拒审时基点已变为第一次补发的提交。
  assert.throws(() => verifyHistory(fixed, commit('gradle.properties', nextVersion), cwd), /Gradle/);
  git('merge', '-q', '--no-edit', develop);
  assert.throws(() => verifyHistory(base, 'HEAD', cwd), /只追加/);
});

test('同步冲突从 release 合并提交单独建分支，只提醒两人一次，重跑保留已有进度', async () => {
  const comments = [];
  const refs = [];
  const context = { serverUrl: 'https://github.com', repo: { owner: 'owner', repo: 'project' }, payload: { pull_request: {
    number: 43, title: 'v7.0.0-94-ios', merge_commit_sha: 'b'.repeat(40), head: { ref: 'ios-fix/pr42_7.0.0_94', sha: 'a'.repeat(40) },
    user: { login: 'author' }, merged_by: { login: 'merger' },
  } } };
  const github = {
    paginate: async () => comments,
    rest: {
      git: {
        listMatchingRefs: async () => ({ data: refs }),
        createRef: async ({ ref, sha }) => refs.push({ ref, sha }),
      },
      repos: { merge: async () => { throw Object.assign(new Error('冲突'), { status: 409 }); } },
      issues: { listComments() {}, createComment: async ({ issue_number, body }) => {
        assert.equal(issue_number, 43);
        comments.push({ user: { login: 'github-actions[bot]' }, body });
      } },
    },
  };
  const client = { github, context };
  assert.equal(await syncRelease(client), false);
  assert.deepEqual(refs, [{ ref: 'refs/heads/sync/ios-fix/pr42_7.0.0_94', sha: 'b'.repeat(40) }]);
  refs[0].sha = 'c'.repeat(40);
  await notifySyncConflict(client);
  assert.equal(await syncRelease(client), false);
  assert.equal(refs.length, 1);
  assert.equal(refs[0].sha, 'c'.repeat(40));
  await notifySyncConflict(client);
  assert.equal(comments.length, 1);
  assert.match(comments[0].body, /@author @merger/);
  assert.ok(comments[0].body.includes('https://github.com/owner/project/blob/develop/.github/RELEASE_TROUBLESHOOTING.md#ios-修复同步冲突'));
  assert.ok(comments[0].body.includes('`ios-fix-pr-43-7.0.0-94`'));
  assert.match(comments[0].body, /git fetch origin &&/);
  assert.ok(comments[0].body.includes('git switch sync/ios-fix/pr42_7.0.0_94'));
  assert.ok(comments[0].body.includes('compare/develop...sync/ios-fix/pr42_7.0.0_94?quick_pull=1'));
  assert.doesNotMatch(comments[0].body, /git switch ios-fix|git reset|--ff-only/);
  assert.match(comments[0].body, /git merge-base --is-ancestor b{40} HEAD/);
  github.rest.repos.merge = async () => { throw Object.assign(new Error('无权限'), { status: 403 }); };
  await assert.rejects(syncRelease(client), /无权限/);
});

test('只同步和 iOS 单端发版均只回写内容相同的合并提交', async () => {
  const context = { repo: { owner: 'owner', repo: 'project' }, payload: { pull_request: {
    number: 42, title: 'sync-release', head: { ref: 'develop', sha: 'daily' }, merge_commit_sha: 'release-merge',
  } } };
  const targets = [];
  let tree = 'tested';
  const github = { rest: { repos: {
    getCommit: async ({ ref }) => ({ data: {
      parents: [{ sha: 'previous' }, { sha: 'daily' }],
      commit: { tree: { sha: ref === 'daily' ? 'tested' : tree } },
    } }),
    merge: async ({ head, base, commit_message }) => targets.push({ head, base, commit_message }),
  } } };
  for (const title of ['sync-release', 'v7.0.0-94-ios']) {
    context.payload.pull_request.title = title;
    tree = 'tested';
    assert.equal(await syncRelease({ github, context }), true);
    const target = targets.pop();
    assert.equal(target.head, 'release-merge');
    assert.equal(target.base, 'develop');
    assert.match(target.commit_message, title === 'sync-release' ? /只同步代码/ : /iOS 发版/);
    tree = 'different';
    await assert.rejects(syncRelease({ github, context }), /不一致/);
    assert.equal(targets.length, 0);
  }
});
