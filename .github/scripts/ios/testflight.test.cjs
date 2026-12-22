const { test } = require('node:test');
const timers = require('node:timers/promises');
const assert = require('node:assert/strict');
const { execFileSync } = require('node:child_process');
const { generateKeyPairSync, verify } = require('node:crypto');
const { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } = require('node:fs');
const { tmpdir } = require('node:os');
const { join } = require('node:path');
const { main, uploadPlan } = require('./testflight.cjs');
const { releaseCandidate, selectCandidate, waitForDailyRun } = require('./release_candidate.cjs');
const { archiveRelease, archiveVersion, waitForBuild, waitForUploadedBuild } = require('./xcode_cloud_candidate.cjs');
const { downloadArchive } = require('./download_archive.cjs');
const { postRequest, approvedTargets } = require('./testflight_request.cjs');
const internal = require('./release_internal.cjs');
const { internalTag, readInternalBuild } = require('./release_internal_build.cjs');
const { resubmitFix, pinRelease, planReleaseArchive, resolveBuild, readVerifiedApp } = require('./publish.cjs');

const repo = 'RedrockMobile/CyxbsMobile';
const version = archiveVersion();
const { privateKey, publicKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' });

test('仅修改 Gradle 版本后，归档校验和 App、Widget 的版本同步变化，保留构建号', t => {
  const cwd = mkdtempSync(join(tmpdir(), 'ios-version-'));
  t.after(() => rmSync(cwd, { recursive: true, force: true }));
  const script = join(__dirname, '../release/version.py');
  const ios = join(__dirname, '../../../cyxbs-applications/pro/iosApp');
  // 复用同一输出目录，模拟拉取新版本后不清理缓存直接构建。
  for (const [name, expected] of [['7.0.1-alpha', '7.0.1'], ['7.1.0', '7.1.0']]) {
    writeFileSync(join(cwd, 'gradle.properties'), `cyxbs.versionName=${name}\ncyxbs.versionCode=95\n`);
    assert.equal(archiveVersion(cwd), expected);
    for (const target of ['CyxbsMobile2019_iOS', 'CyxbsWidget']) {
      const output = join(cwd, target + '.plist');
      execFileSync('python3', [script, 'ios', '--plist', join(ios, target, 'Info.plist'), output], { cwd });
      const plist = readFileSync(output, 'utf8');
      assert.equal(plist.match(/<key>CFBundleShortVersionString<\/key>\s*<string>([^<]+)/)?.[1], expected);
      assert.ok(plist.includes('$(CURRENT_PROJECT_VERSION)'));
    }
  }
});

/** 将合入提交与 PR 源提交分开，防止日常构建误用合入前的源码。 */
function pr(head, base, merged = false) {
  return {
    number: 42, head: { ref: head, repo: { full_name: repo }, sha: 'a'.repeat(40) },
    base: { ref: base }, merged, state: merged ? 'closed' : 'open', merge_commit_sha: 'b'.repeat(40),
    title: `v${version}-94`, body: '测试文案',
  };
}

test('拒绝未合入的日常 PR、外仓、草稿和非指定分支', () => {
  const daily = pr('feature', 'develop');
  assert.throws(() => uploadPlan(daily, repo));
  assert.throws(() => uploadPlan({ ...daily, state: 'closed' }, repo));
  assert.throws(() => uploadPlan(pr('feature', 'develop', true), 'fork'));
  assert.throws(() => uploadPlan(pr('feature', 'alpha/demo', true), repo));
  assert.throws(() => uploadPlan(pr('feature', 'release'), repo));
  assert.throws(() => uploadPlan({ ...pr('develop', 'release'), draft: true }, repo));
  assert.throws(() => uploadPlan(pr('develop', 'release', true), repo));
});

test('外测归档和分发只接受当前 develop 推送对应的合入提交', async t => {
  const state = fixture(t, pr('feature', 'develop', true));
  process.env.GITHUB_SHA = 'c'.repeat(40);
  await assert.rejects(main('archive'), /推送不符/);
  await assert.rejects(main('distribute'), /推送不符/);
  assert.deepEqual(state.writes, []);
});

/** 用临时公钥验证实际发出的 JWT，避免误把团队密钥的 iss 传给个人密钥接口。 */
function checkToken(authorization) {
  const [header, claims, signature] = authorization.slice('Bearer '.length).split('.');
  const payload = JSON.parse(Buffer.from(claims, 'base64url'));
  assert.equal(payload.sub, 'user');
  assert.equal(payload.iss, undefined);
  assert.equal(payload.aud, 'appstoreconnect-v1');
  assert.ok(verify('sha256', Buffer.from(`${header}.${claims}`),
    { key: publicKey, dsaEncoding: 'ieee-p1363' }, Buffer.from(signature, 'base64url')));
}

/** 模拟 GitHub 和 Apple，所有请求均在进程内处理。记录实际发生的构建和分发操作。 */
function fixture(t, pull, audience = 'APP_STORE_ELIGIBLE') {
  const dir = mkdtempSync(join(tmpdir(), 'testflight-'));
  const env = process.env;
  t.after(() => {
    process.env = env;
    rmSync(dir, { recursive: true, force: true });
  });
  process.env = {
    MERGED_PR: JSON.stringify(pull), GITHUB_SHA: pull.merge_commit_sha, GITHUB_REPOSITORY: repo, GITHUB_API_URL: 'https://api.github.com',
    GITHUB_STEP_SUMMARY: join(dir, 'summary'), GITHUB_OUTPUT: join(dir, 'output'), RUNNER_TEMP: dir,
    GH_TOKEN: 'test', GITHUB_RUN_ID: '123', TESTFLIGHT_BETA_GROUP_ID: 'group', ASC_KEY_ID: 'key',
    TESTFLIGHT_TARGET: 'external', TESTFLIGHT_INTERNAL_GROUP_ID: 'internal',
    ASC_PRIVATE_KEY: privateKey.export({ type: 'pkcs8', format: 'pem' }),
    XCODE_CLOUD_WORKFLOW_ID: 'workflow',
  };
  const state = {
    branch: pull.merged ? 'develop' : pull.head.ref, sha: pull.merged ? pull.merge_commit_sha : pull.head.sha,
    appId: 'app', develop: pull.merge_commit_sha, audience, assigned: false, writes: [], daily: join(dir, 'daily-build.json'),
    internal: false, autoNotify: false, betaState: 'READY_FOR_BETA_SUBMISSION',
  };
  t.mock.method(global, 'fetch', async (url, options) => {
    const { pathname, searchParams, origin } = new URL(url);
    if (origin === 'https://api.github.com') {
      assert.equal(pathname, `/repos/${repo}/branches/develop`);
      return Response.json({ commit: { sha: state.develop } });
    }
    assert.equal(origin, 'https://api.appstoreconnect.apple.com');
    checkToken(options.headers.Authorization);
    const body = options.body && JSON.parse(options.body);
    if (body) state.writes.push(pathname);
    switch (pathname) {
      case '/v1/apps/app/reviewSubmissions':
        return Response.json({ data: [{ id: 'submission', relationships: { appStoreVersionForReview: { data: { id: 'store' } } } }] });
      case '/v1/reviewSubmissions/submission/items': {
        const item = { id: 'item', attributes: { state: 'REJECTED' }, relationships: { appStoreVersion: { data: { id: 'store' } } } };
        return Response.json({ data: state.extraItem ? [item, {}] : [item] });
      }
      case '/v1/appStoreVersions/store/appStoreVersionLocalizations':
        return Response.json({ data: [{ attributes: { locale: 'zh-Hans', whatsNew: '文案' } }] });
      case '/v1/appStoreVersions/store/relationships/build':
        assert.equal(body.data.id, 'build');
        return new Response(null, { status: 204 });
      case '/v1/reviewSubmissionItems/item':
        assert.equal(body.data.attributes.resolved, true);
        return Response.json({ data: body.data });
      case '/v1/reviewSubmissions/submission':
        assert.equal(body.data.attributes.submitted, true);
        return Response.json({ data: body.data });
      case '/v1/betaGroups/internal':
      case '/v1/betaGroups/group':
        return Response.json({
          data: { attributes: { name: '测试组', isInternalGroup: pathname.endsWith('/internal') || state.internal,
            hasAccessToAllBuilds: false }, relationships: { app: { data: { id: 'app' } } } },
          included: [{ type: 'apps', id: 'app', attributes: { bundleId: 'com.mredrock.cyxbs', primaryLocale: 'zh-Hans' } }],
        });
      case '/v1/apps/app':
        return Response.json({ data: { id: 'app', attributes: { bundleId: 'com.mredrock.cyxbs' } } });
      case '/v1/apps/app/appStoreVersions':
        assert.equal(searchParams.get('filter[platform]'), 'IOS');
        assert.ok(searchParams.get('filter[appVersionState]').includes('METADATA_REJECTED'));
        return Response.json({ data: state.rejected ? [state.rejected] : [] });
      case '/v1/apps/another-app':
        return Response.json({ data: { id: 'another-app', attributes: { bundleId: 'other' } } });
      case '/v1/ciWorkflows/workflow':
        return Response.json({
          data: {
            attributes: { isEnabled: true, actions: [{
              scheme: 'CyxbsMobile2019_iOS', actionType: 'ARCHIVE', platform: 'IOS', buildDistributionAudience: audience,
            }] },
            relationships: { product: { data: { id: 'product' } }, repository: { data: { id: 'repo' } } },
          },
          included: [{ type: 'scmRepositories', id: 'repo', attributes: { ownerName: 'RedrockMobile', repositoryName: 'CyxbsMobile' } }],
        });
      case '/v1/ciProducts/product/relationships/app':
        return Response.json({ data: { id: state.appId } });
      case '/v1/scmRepositories/repo/gitReferences':
        return Response.json({ data: [{ id: 'ref', attributes: { canonicalName: state.tag || `refs/heads/${state.branch}` } }] });
      case '/v1/ciBuildRuns':
        assert.equal(body.data.relationships.sourceBranchOrTag.data.id, 'ref');
        return Response.json({ data: { id: 'cloud', attributes: { number: 77 } } });
      case '/v1/ciBuildRuns/cloud':
        return Response.json({ data: { relationships: {
          workflow: { data: { id: 'workflow' } }, sourceBranchOrTag: { data: { id: 'ref' } },
        }, attributes: {
          number: 77, sourceCommit: { commitSha: state.sha }, executionProgress: state.progress || 'COMPLETE', completionStatus: state.completion || 'SUCCEEDED',
        } }, included: [{ id: 'ref', type: 'scmGitReferences', attributes: { canonicalName: state.tag } }] });
      case '/v1/ciBuildRuns/cloud/actions':
        return Response.json({ data: [{ id: 'archive-action', attributes: { actionType: 'ARCHIVE', completionStatus: 'SUCCEEDED' } }] });
      case '/v1/ciBuildRuns/cloud/relationships/builds':
        state.linkReads = (state.linkReads || 0) + 1;
        return Response.json({ data: state.buildLinks ?? [{ type: 'builds', id: 'build' }] });
      case '/v1/builds/build':
        assert.equal(searchParams.get('include'), 'app,preReleaseVersion');
        assert.ok(searchParams.get('fields[builds]').includes('processingState'));
        return Response.json({
          data: { id: 'build', attributes: { version: '77', buildAudienceType: state.audience, processingState: 'VALID',
            expirationDate: '2099-01-01T00:00:00Z', expired: false, ...state.buildAttributes },
            relationships: { app: { data: { id: 'app' } }, preReleaseVersion: { data: { id: 'version' } } } },
          included: [
            { type: 'preReleaseVersions', id: 'version', attributes: { platform: 'IOS', version } },
            { type: 'apps', id: 'app', attributes: { bundleId: 'com.mredrock.cyxbs', primaryLocale: 'zh-Hans' } },
          ],
        });
      case '/v1/builds/build/buildBetaDetail':
        return Response.json({ data: { id: 'detail', attributes: {
          autoNotifyEnabled: state.autoNotify, externalBuildState: state.betaState,
        } } });
      case '/v1/buildBetaDetails/detail':
        assert.equal(options.method, 'PATCH');
        assert.equal(body.data.attributes.autoNotifyEnabled, true);
        state.autoNotify = true;
        return Response.json({ data: body.data });
      case '/v1/builds/build/betaBuildLocalizations':
        return Response.json({ data: state.notes ? [{ id: 'text', attributes: { locale: 'zh-Hans', whatsNew: state.notes } }] : [] });
      case '/v1/betaBuildLocalizations':
        assert.equal(body.data.relationships.build.data.id, 'build');
        assert.equal(body.data.attributes.locale, 'zh-Hans');
        state.notes = body.data.attributes.whatsNew;
        return Response.json({ data: body.data });
      case '/v1/betaAppReviewSubmissions':
        assert.equal(body.data.relationships.build.data.id, 'build');
        assert.ok(state.assigned && state.autoNotify);
        if (state.limitReached) return Response.json({ errors: [{ detail: '外测额度已用完' }] }, { status: 409 });
        state.betaState = 'WAITING_FOR_BETA_REVIEW';
        return Response.json({ data: { type: 'betaAppReviewSubmissions', id: 'review' } });
      case '/v1/betaGroups/internal/relationships/builds':
        if (!body) {
          if (state.advanceBeforeGroup) state.develop = 'c'.repeat(40);
          return Response.json({ data: state.internalAssigned ? [{ id: 'build' }] : [] });
        }
        assert.deepEqual(body.data, [{ type: 'builds', id: 'build' }]);
        state.internalAssigned = true;
        return new Response(null, { status: 204 });
      case '/v1/betaGroups/group/relationships/builds':
        if (!body) {
          if (state.advanceBeforeGroup) state.develop = 'c'.repeat(40);
          return Response.json({ data: state.assigned ? [{ id: 'build' }] : [] });
        }
        assert.deepEqual(body.data, [{ type: 'builds', id: 'build' }]);
        state.assigned = true;
        if (state.advanceBeforeReview) state.develop = 'c'.repeat(40);
        if (state.automaticReview) state.betaState = 'IN_BETA_REVIEW';
        return new Response(null, { status: 204 });
      default: assert.fail(pathname);
    }
  });
  return state;
}

test('只下载本次归档动作的原始归档，下载时不向存储服务转发 Apple 凭据', async t => {
  fixture(t, pr('feature', 'develop', true));
  const output = join(process.env.RUNNER_TEMP, 'ios.archive');
  const archive = { attributes: { fileType: 'ARCHIVE', downloadUrl: 'https://storage.example/archive' } };
  const data = [{ attributes: { fileType: 'ARCHIVE_EXPORT' } }];
  // 用同一个动作模拟只有导出包、正常和结果不唯一三种情况。
  t.mock.method(global, 'fetch', async (url, options) => {
    if (String(url) === archive.attributes.downloadUrl) {
      assert.equal(options.headers, undefined);
      return new Response('xcarchive');
    }
    checkToken(options.headers.Authorization);
    assert.equal(url.pathname, '/v1/ciBuildActions/archive-action/artifacts');
    return Response.json({ data });
  });
  await assert.rejects(downloadArchive('archive-action', output), /唯一/);
  data.push(archive);
  await downloadArchive('archive-action', output);
  assert.equal(readFileSync(output, 'utf8'), 'xcarchive');
  data.push(archive);
  await assert.rejects(downloadArchive('archive-action', output), /唯一/);
});

// 内外测共用 Build ID，符号上传同时接收同一次归档动作和 Apple 构建号。
async function archiveForTesting() {
  await main('archive');
  const output = readFileSync(process.env.GITHUB_OUTPUT, 'utf8').trim();
  assert.equal(output, 'archive_action_id=archive-action\nbuild_id=build\nbuild_number=77');
  process.env.TESTFLIGHT_BUILD_ID = output.match(/^build_id=(.+)$/m)[1];
}

// 只发起外测，不发送商店审核请求，也不创建新的邀请链接。
const externalWrites = [
  '/v1/ciBuildRuns', '/v1/betaBuildLocalizations', '/v1/buildBetaDetails/detail',
  '/v1/betaGroups/group/relationships/builds', '/v1/betaAppReviewSubmissions',
];

test('合入 develop 后外测使用合入提交，不公开日常 PR 正文，保存 Build 供提审复用', async t => {
  const state = fixture(t, pr('feature', 'develop', true));
  await archiveForTesting();
  assert.deepEqual(state.writes, ['/v1/ciBuildRuns']);
  assert.ok(existsSync(state.daily));
  await main('distribute');
  assert.notEqual(state.notes, '测试文案');
  assert.deepEqual(state.writes, externalWrites);
  const daily = JSON.parse(readFileSync(state.daily, 'utf8'));
  assert.equal(daily.expirationDate, '2099-01-01T00:00:00Z');
  const release = pr('develop', 'release');
  release.head.sha = daily.sourceSha;
  assert.equal(daily.sourceSha, 'b'.repeat(40));
  const plan = { version, tag: release.title, ios: '正式更新文案' };
  const candidate = releaseCandidate(daily, '123', release, plan, '456');
  assert.deepEqual([candidate.dailyRunId, candidate.workflowRunId, candidate.cloudRunId,
    candidate.buildId, candidate.buildNumber], ['123', '456', 'cloud', 'build', '77']);
  assert.equal(candidate.releaseTag, release.title);
  assert.notEqual(releaseCandidate(daily, '123', release, { ...plan, ios: '改后' }, '456').releaseNotesSha256,
    candidate.releaseNotesSha256);
  for (const change of [{ dailyRunId: '124' }, { sourceSha: 'a'.repeat(40) }, { version: '0.0.0' }, { buildId: '' }]) {
    assert.throws(() => releaseCandidate({ ...daily, ...change }, '123', release, plan, '456'), /不符/);
  }
});

for (const head of ['develop', 'release-test']) {
  test(`${head} → release 不允许触发 Cloud 或发起外测`, async t => {
    const state = fixture(t, pr(head, 'release'));
    await assert.rejects(main('archive'), /不满足/);
    await assert.rejects(main('distribute'), /不满足/);
    assert.deepEqual(state.writes, []);
    assert.ok(!existsSync(state.daily));
  });
}

test('日常运行尚未完成时等待同一运行，成功后可继续', async t => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const run = { id: 123, status: 'in_progress' };
  let reads = 0;
  const result = waitForDailyRun(run, id => {
    if (++reads === 1) return run;
    assert.equal(id, run.id);
    return { id, status: 'completed', conclusion: 'success' };
  });
  t.mock.timers.tick(60_000);
  assert.equal(await result, '123');
});

test('确认外测时还没有归档任务，等任务创建后复用，不重复打包', async t => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const jobs = [{ status: null }, { status: 'completed', conclusion: 'success' }];
  const pending = waitForDailyRun({ id: 123, status: 'in_progress' }, () => jobs.shift());
  t.mock.timers.tick(60_000);
  assert.equal(await pending, '123');
  assert.equal(await waitForDailyRun({ id: 124, status: 'completed' }, () => ({ status: null })), undefined);
});

test('日常归档超过等待上限时改为合入后重打', async t => {
  t.mock.timers.enable({ apis: ['setTimeout', 'Date'] });
  const run = { id: 123, status: 'queued' };
  const pending = waitForDailyRun(run, () => run);
  t.mock.timers.tick(300 * 60_000);
  assert.equal(await pending, undefined);
});

test('没有日常包或归档失败、取消、跳过时不阻塞正式发版', async () => {
  assert.equal(await waitForDailyRun(undefined), undefined);
  for (const conclusion of ['failure', 'cancelled', 'skipped']) {
    assert.equal(await waitForDailyRun({ id: 123 }, () => ({ status: 'completed', conclusion })), undefined);
  }
});

test('误用只支持内部测试的工作流时不启动构建', async t => {
  const state = fixture(t, pr('feature', 'develop', true), 'INTERNAL_ONLY');
  await assert.rejects(main('archive'), /分发准备」设为 App Store Connect/);
  assert.deepEqual(state.writes, []);
});

test('同仓库选错 Apple 产品时不启动构建', async t => {
  const state = fixture(t, pr('feature', 'develop', true));
  state.appId = 'another-app';
  await assert.rejects(main('archive'), /正式 iOS 应用/);
  assert.deepEqual(state.writes, []);
});

test('Cloud 拉到其他提交时不分发', async t => {
  const state = fixture(t, pr('feature', 'develop', true));
  state.sha = 'c'.repeat(40);
  await assert.rejects(main('archive'), /目标提交/);
  assert.deepEqual(state.writes, ['/v1/ciBuildRuns']);
});

test('归档先等关联 ID，状态为空和处理中时只复查同一 Build 详情', async t => {
  const state = fixture(t, pr('develop', 'release', true));
  state.buildLinks = [];
  state.buildAttributes = { processingState: null, buildAudienceType: null, expired: null };
  let waits = 0;
  t.mock.method(timers, 'setTimeout', async delay => {
    assert.equal(delay, 30_000);
    if (++waits === 1) delete state.buildLinks;
    else if (waits === 2) state.buildAttributes = { processingState: 'PROCESSING' };
    else if (waits === 3) delete state.buildAttributes;
    else assert.fail('有效 Build 不应继续等待');
  });
  const build = await waitForUploadedBuild('cloud', version, 'app');
  assert.equal(build.id, 'build');
  assert.equal(waits, 3);
  assert.equal(state.linkReads, 2);
  assert.deepEqual(state.writes, []);
});

test('Build 详情持续为空，等待 30 分钟后停止，不提审也不启动新归档', async t => {
  const state = fixture(t, pr('develop', 'release', true));
  state.buildAttributes = { processingState: null, buildAudienceType: null, expired: null };
  t.mock.timers.enable({ apis: ['Date'] });
  let polls = 0;
  t.mock.method(timers, 'setTimeout', async delay => {
    assert.equal(delay, 30_000);
    polls++;
    t.mock.timers.tick(delay);
  });
  await assert.rejects(waitForUploadedBuild('cloud', version, 'app'), /30 分钟内未就绪/);
  assert.equal(polls, 60);
  assert.equal(state.linkReads, 1);
  assert.deepEqual(state.writes, []);
});

test('提审重新核对 Cloud 归属和分发资格，状态缺失、过期和换包均停止', async t => {
  const state = fixture(t, pr('develop', 'release', true));
  const candidate = { cloudRunId: 'cloud', sourceSha: state.sha, buildId: 'build', buildNumber: '77', version };
  assert.equal((await readVerifiedApp(candidate)).id, 'app');
  await assert.rejects(readVerifiedApp({ ...candidate, version: '0.0.0' }), /目标版本/);
  await assert.rejects(readVerifiedApp({ ...candidate, buildNumber: '78' }), /构建号/);
  await assert.rejects(waitForUploadedBuild('cloud', version, 'another-app'), /应用不符/);
  for (const field of ['expired', 'processingState', 'buildAudienceType']) {
    state.buildAttributes = { [field]: null };
    await assert.rejects(readVerifiedApp(candidate), /完整的分发状态/);
  }
  for (const attributes of [{ expired: true }, { processingState: 'INVALID' }, { buildAudienceType: 'INTERNAL_ONLY' }]) {
    state.buildAttributes = attributes;
    await assert.rejects(readVerifiedApp(candidate), /无法分发/);
  }
  state.buildLinks = [{ id: 'other' }];
  await assert.rejects(readVerifiedApp(candidate), /Build ID/);
  state.buildLinks.push({ id: 'build' });
  await assert.rejects(readVerifiedApp(candidate), /多个 Build/);
  assert.deepEqual(state.writes, []);
});

test('只支持内部测试的包不能作为正式候选', async t => {
  const state = fixture(t, pr('feature', 'develop', true));
  state.audience = 'INTERNAL_ONLY';
  await assert.rejects(main('archive'), /无法分发/);
  assert.deepEqual(state.writes, ['/v1/ciBuildRuns']);
  assert.ok(!existsSync(state.daily));
});

test('内测重跑只加组一次，不触发外测审核。双选复用同一个 Build 和测试说明', async t => {
  const state = fixture(t, pr('feature', 'develop', true));
  await archiveForTesting();
  process.env.TESTFLIGHT_TARGET = 'internal';
  await main('distribute');
  await main('distribute');
  const internalWrites = ['/v1/ciBuildRuns', '/v1/betaBuildLocalizations', '/v1/betaGroups/internal/relationships/builds'];
  assert.deepEqual(state.writes, internalWrites);
  process.env.TESTFLIGHT_TARGET = 'external';
  await main('distribute');
  assert.deepEqual(state.writes, [...internalWrites, ...externalWrites.slice(2)]);
});

test('内测组未配置、错配为外部组或分发范围未知时不分发', async t => {
  const state = fixture(t, pr('feature', 'develop', true));
  await archiveForTesting();
  process.env.TESTFLIGHT_TARGET = 'internal';
  delete process.env.TESTFLIGHT_INTERNAL_GROUP_ID;
  await assert.rejects(main('distribute'), /TESTFLIGHT_INTERNAL_GROUP_ID/);
  process.env.TESTFLIGHT_INTERNAL_GROUP_ID = 'group';
  await assert.rejects(main('distribute'), /内部测试组/);
  process.env.TESTFLIGHT_TARGET = 'other';
  await assert.rejects(main('distribute'), /未知的 TestFlight/);
  assert.deepEqual(state.writes, ['/v1/ciBuildRuns']);
});

test('内测加组前 develop 已更新，跳过旧包', async t => {
  const state = fixture(t, pr('feature', 'develop', true));
  await archiveForTesting();
  process.env.TESTFLIGHT_TARGET = 'internal';
  state.advanceBeforeGroup = true;
  await main('distribute');
  assert.ok(!state.internalAssigned);
  assert.match(readFileSync(process.env.GITHUB_STEP_SUMMARY, 'utf8'), /跳过旧包内测/);
});

test('外测组选错不影响归档和构建记录', async t => {
  const state = fixture(t, pr('feature', 'develop', true));
  state.internal = true;
  await archiveForTesting();
  await assert.rejects(main('distribute'), /外部测试组/);
  assert.deepEqual(state.writes, ['/v1/ciBuildRuns']);
  assert.ok(existsSync(state.daily));
});

test('Apple 加组时已开始外测审核，不重复送审，不覆盖已有测试说明', async t => {
  const state = fixture(t, pr('feature', 'develop', true));
  state.notes = '原有说明';
  state.automaticReview = true;
  await archiveForTesting();
  await main('distribute');
  assert.deepEqual(state.writes, ['/v1/ciBuildRuns', '/v1/buildBetaDetails/detail', '/v1/betaGroups/group/relationships/builds']);
  assert.match(readFileSync(process.env.GITHUB_STEP_SUMMARY, 'utf8'), /等待 Apple 完成外测审核/);
});

test('外测申请失败保留记录，单独重跑只补交外测申请', async t => {
  const state = fixture(t, pr('feature', 'develop', true));
  await archiveForTesting();
  const daily = readFileSync(state.daily, 'utf8');
  state.limitReached = true;
  await assert.rejects(main('distribute'), /外测额度/);
  assert.equal(readFileSync(state.daily, 'utf8'), daily);
  assert.deepEqual(state.writes, externalWrites);
  state.limitReached = false;
  await main('distribute');
  assert.deepEqual(state.writes, [...externalWrites, '/v1/betaAppReviewSubmissions']);
});

test('外测仍在运行或已失败时，发版只依赖成功的归档', async () => {
  for (const run of [{ status: 'in_progress' }, { status: 'completed', conclusion: 'failure' }]) {
    const id = await waitForDailyRun({ ...run, id: 123 }, () => ({ status: 'completed', conclusion: 'success' }));
    assert.equal(id, '123');
  }
});

test('归档前 develop 已更新时直接跳过，不启动 Cloud', async t => {
  const state = fixture(t, pr('feature', 'develop', true));
  state.develop = 'c'.repeat(40);
  await main('archive');
  assert.deepEqual(state.writes, []);
  assert.ok(!existsSync(state.daily));
});

test('打包期间再次合入，保留上传记录且不向外测组分发旧包', async t => {
  const state = fixture(t, pr('feature', 'develop', true));
  await archiveForTesting();
  state.develop = 'c'.repeat(40);
  await main('distribute');
  assert.deepEqual(state.writes, ['/v1/ciBuildRuns']);
  assert.ok(existsSync(state.daily));
  assert.match(readFileSync(process.env.GITHUB_STEP_SUMMARY, 'utf8'), /跳过旧提交/);
});

for (const transition of ['advanceBeforeGroup', 'advanceBeforeReview']) {
  test(`外测期间 develop 在 ${transition} 更新，不继续送审`, async t => {
    const state = fixture(t, pr('feature', 'develop', true));
    await archiveForTesting();
    state[transition] = true;
    await main('distribute');
    assert.equal(state.assigned, transition === 'advanceBeforeReview');
    assert.ok(!state.writes.includes('/v1/betaAppReviewSubmissions'));
    assert.match(readFileSync(process.env.GITHUB_STEP_SUMMARY, 'utf8'), /跳过旧包外测/);
  });
}

/** 模拟 App Store 正在等待处理的被拒版本，构建号与日常包、修复包都不同。 */
function rejectedVersion() {
  return {
    id: 'store', attributes: { versionString: version, appVersionState: 'REJECTED', releaseType: 'AFTER_APPROVAL' },
    relationships: { build: { data: { id: 'old' } } },
  };
}

test('Apple 已拒审时，develop 不启动 Cloud，已经上传的包也不分发外测', async t => {
  const state = fixture(t, pr('feature', 'develop', true));
  state.rejected = rejectedVersion();
  await assert.rejects(main('archive'), /暂停 develop/);
  process.env.TESTFLIGHT_BUILD_ID = 'build';
  await assert.rejects(main('distribute'), /暂停 develop/);
  assert.deepEqual(state.writes, []);
  assert.equal(existsSync(state.daily), false);
});

test('Cloud 归档耗时 3 小时仍能成功，每 2 分钟查询同一构建', async t => {
  const state = fixture(t, pr('develop', 'release', true));
  state.progress = 'RUNNING';
  t.mock.timers.enable({ apis: ['Date'] });
  // 用虚拟时间模拟耗时较长的归档，验证超过旧上限后仍能拿到原归档的动作 ID。
  let polls = 0;
  t.mock.method(timers, 'setTimeout', async delay => {
    assert.equal(delay, 120_000);
    t.mock.timers.tick(delay);
    if (++polls === 90) state.progress = 'COMPLETE';
  });
  await waitForBuild('cloud', state.sha);
  assert.equal(polls, 90);
  assert.equal(readFileSync(process.env.GITHUB_OUTPUT, 'utf8'), 'archive_action_id=archive-action\n');
  assert.deepEqual(state.writes, []);
});

test('Cloud 等满 4 小时后最后查询一次，超时不建修复分支', async t => {
  const state = fixture(t, pr('develop', 'release', true));
  state.progress = 'RUNNING';
  t.mock.timers.enable({ apis: ['Date'] });
  // 模拟一个接近截止时刻的响应，最后一次只补足剩余时间。
  const delays = [];
  t.mock.method(timers, 'setTimeout', async delay => {
    delays.push(delay);
    t.mock.timers.tick(delays.length === 1 ? 4 * 3600_000 - 1000 : delay);
  });
  await assert.rejects(waitForBuild('cloud', state.sha), /4 小时/);
  assert.deepEqual(delays, [120_000, 1000]);
  assert.equal(existsSync(process.env.GITHUB_OUTPUT), false);
  assert.deepEqual(state.writes, []);
});

test('恢复只读取原 Cloud 运行，输入错误、标签错误或仍在构建都不会重新打包', async t => {
  const state = fixture(t, pr('develop', 'release', true));
  process.env.GITHUB_EVENT_NAME = 'workflow_dispatch';
  process.env.GITHUB_REF = 'refs/heads/release';
  const target = { sha: state.sha, version, tag: `ios-release-pr-42-${version}-94`, cloudRunId: 'cloud', cloudBuild: '77' };
  state.tag = `refs/tags/${target.tag}`;
  await assert.rejects(archiveRelease({ ...target, cloudRunId: '' }), /原归档/);
  await assert.rejects(archiveRelease({ ...target, tag: 'other' }), /标签/);
  await assert.rejects(archiveRelease({ ...target, cloudBuild: '78' }), /构建号/);
  await assert.rejects(archiveRelease({ ...target, sha: 'wrong' }), /目标提交/);
  state.progress = 'RUNNING';
  await assert.rejects(archiveRelease(target), /等原 Cloud/);
  state.progress = 'COMPLETE';
  await archiveRelease(target);
  const output = readFileSync(process.env.GITHUB_OUTPUT, 'utf8');
  assert.match(output, /archive_action_id=archive-action/);
  const candidate = JSON.parse(output.split('candidate=')[1]);
  assert.equal(candidate.buildId, 'build');
  assert.equal(candidate.buildNumber, '77');
  assert.deepEqual(state.writes, []);
});

test('Cloud 明确失败才通知建分支，取消构建不触发', async t => {
  const state = fixture(t, pr('develop', 'release', true));
  const target = { sha: state.sha, tag: `ios-release-pr-42-${version}-94`, version };
  state.tag = `refs/tags/${target.tag}`;
  state.completion = 'CANCELED';
  await assert.rejects(archiveRelease(target), /CANCELED/);
  assert.equal(readFileSync(process.env.GITHUB_OUTPUT, 'utf8'), 'cloud_build=77\n');
  writeFileSync(process.env.GITHUB_OUTPUT, '');
  state.completion = 'FAILED';
  await assert.rejects(archiveRelease(target), /FAILED/);
  assert.equal(readFileSync(process.env.GITHUB_OUTPUT, 'utf8'), 'cloud_build=77\ncloud_failed=true\n');
});

test('仅为原被拒版本从固定标签归档修复包，不写入 develop 记录', async t => {
  const state = fixture(t, pr('ios-fix/pr42_7.0.0_94', 'release', true));
  state.tag = `refs/tags/ios-fix-pr-43-${version}-94`;
  state.rejected = rejectedVersion();
  const fix = { sha: state.sha, tag: `ios-fix-pr-43-${version}-94`, versionId: 'store', buildId: 'old', version, appId: 'app' };
  await assert.rejects(archiveRelease({ ...fix, fix: { ...fix, buildId: 'other' } }), /停止补发/);
  assert.deepEqual(state.writes, []);
  await archiveRelease({ ...fix, fix });
  assert.deepEqual(state.writes, ['/v1/ciBuildRuns']);
  const output = readFileSync(process.env.GITHUB_OUTPUT, 'utf8');
  assert.ok(output.startsWith('cloud_build=77\narchive_action_id=archive-action\ncandidate='));
  assert.equal(JSON.parse(output.split('candidate=')[1]).sourceSha, fix.sha);
  assert.equal(existsSync(state.daily), false);
});

test('仅替换原被拒条目并重新提交，不触碰混有其他项目的审核记录', async t => {
  const state = fixture(t, pr('ios-fix/pr42_7.0.0_94', 'release', true));
  const app = { id: 'app', attributes: { primaryLocale: 'zh-Hans' } };
  const retry = (original = 'old') => resubmitFix(rejectedVersion(), app, '文案', { buildId: 'build' }, { buildId: original });
  await assert.rejects(retry('unknown'), /已变化/);
  state.extraItem = true;
  await assert.rejects(retry(), /其他项目/);
  assert.deepEqual(state.writes, []);
  state.extraItem = false;
  await retry();
  assert.deepEqual(state.writes, [
    '/v1/appStoreVersions/store/relationships/build', '/v1/reviewSubmissionItems/item', '/v1/reviewSubmissions/submission',
  ]);
});

test('重跑只更新未编辑的旧版外测评论，不覆盖已有勾选', async () => {
  const body = '<!-- cyxbs-testflight-request -->\n- [ ] 发起 TestFlight 外测';
  const comment = { id: 42, user: { login: 'github-actions[bot]' }, body, created_at: 'a', updated_at: 'b' };
  const updates = [];
  const client = {
    context: { repo: {}, payload: { pull_request: { number: 1 } } },
    github: { paginate: async () => [comment], rest: { issues: {
      listComments() {}, updateComment: async params => updates.push(params),
    } } },
  };
  await postRequest(client);
  comment.updated_at = comment.created_at;
  comment.body = body.replace('[ ]', '[x]');
  await postRequest(client);
  assert.equal(updates.length, 0);
  comment.body = body;
  await postRequest(client);
  assert.equal(updates.length, 1);
  assert.equal(updates[0].comment_id, 42);
  assert.match(updates[0].body, /发起 TestFlight 内测/);
});

test('日常 PR 可单选或双选内外测，只接受合入前有写权限的编辑人，不采纳仿冒评论', async () => {
  const pull = { ...pr('feature', 'develop', true), merged_at: '2026-01-02T10:00:00Z' };
  const context = { repo: { owner: 'owner', repo: 'app' }, payload: { pull_request: pull } };
  const comments = [];
  let permission = 'write';
  const node = { editor: { login: 'member' }, lastEditedAt: '2026-01-02T09:30:00Z' };
  const github = {
    paginate: async () => comments,
    graphql: async () => ({ node: { ...node, body: comments[0].body } }),
    rest: {
      issues: { listComments() {}, createComment: async ({ body }) => {
        comments.push({ node_id: 'id', user: { login: 'github-actions[bot]' }, body });
      } },
      repos: { getCollaboratorPermissionLevel: async ({ username }) => {
        assert.equal(username, 'member');
        return { data: { permission } };
      } },
    },
  };
  const client = { github, context };
  assert.deepEqual(await approvedTargets(client), []);
  await postRequest(client);
  const original = comments[0].body;
  assert.match(original, /发起 TestFlight 外测[\s\S]+外测邀请链接，可自行加入外测组。\n\nhttps:\/\/testflight\.apple\.com\/join\/[A-Za-z0-9]+$/);
  assert.match(original, /成功提交 App Store 审核后，才能勾选外测/);
  assert.match(comments[0].body, /无法并行送审，延误发版/);
  assert.deepEqual(await approvedTargets(client), []);
  comments[0].body = original.replace('[ ] 发起 TestFlight 外测', '[x] 发起 TestFlight 外测');
  assert.deepEqual(await approvedTargets(client), ['external']);
  comments[0].body = original.replace('[ ] 发起 TestFlight 内测', '[x] 发起 TestFlight 内测');
  assert.deepEqual(await approvedTargets(client), ['internal']);
  comments[0].body = original.replaceAll('[ ]', '[x]');
  await postRequest(client);
  assert.equal(comments.length, 1);
  assert.deepEqual(await approvedTargets(client), ['internal', 'external']);
  permission = 'read';
  assert.deepEqual(await approvedTargets(client), []);
  permission = 'write';
  node.lastEditedAt = '2026-01-02T10:00:05Z';
  assert.deepEqual(await approvedTargets(client), []);
  node.lastEditedAt = '2026-01-02T09:30:00Z';
  comments[0].user.login = 'member';
  assert.deepEqual(await approvedTargets(client), []);
});

test('版本不同不等待外测，同版本没有包则重打，有包复用且拒绝提交错配', async () => {
  const pull = pr('develop', 'release');
  const plan = { tag: pull.title, version, ios: '更新说明' };
  const select = (source, load) => selectCandidate(pull, plan, source, '456', load);
  const changed = await select('0.0.0', () => assert.fail('不应查询其他版本的日常包'));
  assert.equal(changed.rebuild, true);
  assert.equal(changed.version, version);
  assert.equal(changed.sourceSha, pull.head.sha);
  assert.equal((await select(version, () => undefined)).rebuild, true);
  const daily = { version, sourceSha: pull.head.sha, dailyRunId: '123', cloudRunId: 'cloud', buildId: 'b', buildNumber: '4' };
  const load = () => ({ daily, dailyRunId: '123' });
  assert.equal(resolveBuild(await select(version, load)).buildId, 'b');
  daily.expirationDate = '2099-01-01T00:00:00Z';
  assert.equal(resolveBuild(await select(version, load)).buildId, 'b');
  daily.expirationDate = '2001-01-01T00:00:00Z';
  assert.equal((await select(version, load)).rebuild, true);
  daily.sourceSha = 'd'.repeat(40);
  await assert.rejects(select(version, load), /不符/);
});

test('正式重打固定已测提交，重跑不移动标签，只上传可提审构建，不加外测组', async t => {
  const pull = pr('develop', 'release', true);
  const state = fixture(t, pull);
  state.sha = pull.head.sha;
  const plan = { tag: pull.title, version, ios: '正式说明' };
  const refs = [];
  const client = { context: { repo: {} }, github: { rest: { git: {
    listMatchingRefs: async () => ({ data: refs }),
    createRef: async ({ ref, sha }) => refs.push({ ref, object: { sha } }),
  } } } };
  const target = await pinRelease(client, pull, plan);
  // 单端后缀只影响 GitHub Release，不能改变用于 Cloud 版本注入的内部标签。
  assert.deepEqual(await pinRelease(client, pull, { ...plan, tag: plan.tag + '-ios' }), target);
  assert.deepEqual(await pinRelease(client, pull, plan), target);
  assert.equal(refs.length, 1);
  assert.equal(refs[0].object.sha, pull.head.sha);
  state.tag = refs[0].ref;
  assert.equal(state.tag, `refs/tags/ios-release-pr-42-${version}-94`);
  refs[0].object.sha = 'd'.repeat(40);
  await assert.rejects(pinRelease(client, pull, plan), /其他提交/);
  state.rejected = rejectedVersion();
  await assert.rejects(archiveRelease(target), /暂停 develop/);
  state.rejected = undefined;
  await archiveRelease(target);
  assert.deepEqual(state.writes, ['/v1/ciBuildRuns']);
  const candidate = await selectCandidate(pull, plan, '0.0.0', '456');
  const output = readFileSync(process.env.GITHUB_OUTPUT, 'utf8');
  process.env.IOS_ARCHIVE_CANDIDATE = output.split('candidate=')[1].trim();
  assert.equal(resolveBuild(candidate).buildId, 'build');
  assert.throws(() => resolveBuild({ ...candidate, version: '0.0.0' }), /不符/);
  assert.throws(() => resolveBuild({ ...candidate, sourceSha: pull.merge_commit_sha }), /不符/);
});

test('合入时日常包已过期，用原已测提交重打并将新 Build 交给提审', async t => {
  const pull = pr('develop', 'release', true);
  fixture(t, pull);
  const plan = { tag: pull.title, version, ios: '正式说明' };
  const candidate = { sourceSha: pull.head.sha, version, buildId: 'daily', expirationDate: '2099-01-01T00:00:00Z' };
  const refs = [];
  const client = { context: { repo: {} }, github: { rest: { git: {
    listMatchingRefs: async () => ({ data: refs }),
    createRef: async ({ ref, sha }) => refs.push({ ref, object: { sha } }),
  } } } };
  assert.equal(await planReleaseArchive(client, pull, plan, candidate), undefined);
  assert.equal(refs.length, 0);

  // 模拟在 PR 检查完成后才到期，候选清单仍记录为复用日常包。
  candidate.expirationDate = '2000-01-01T00:00:00Z';
  const archive = await planReleaseArchive(client, pull, plan, candidate);
  assert.equal(archive.sha, pull.head.sha);
  assert.equal(refs.length, 1);
  const rebuilt = { sourceSha: archive.sha, version: archive.version, cloudRunId: 'rebuild', buildId: 'fresh', buildNumber: '5' };
  process.env.IOS_ARCHIVE_CANDIDATE = JSON.stringify(rebuilt);
  assert.deepEqual(resolveBuild(candidate), rebuilt);
  process.env.IOS_ARCHIVE_CANDIDATE = JSON.stringify({ ...rebuilt, sourceSha: pull.merge_commit_sha });
  assert.throws(() => resolveBuild(candidate), /不符/);
});

/** 模拟 develop 默认分支收到的一次机器人评论勾选，PR 和评论都可在测试中继续变化。 */
function internalRequest() {
  const pull = pr('develop', 'release');
  pull.title += '-ios';
  pull.body = '## iOS\n' + '本次改进课表展示。'.repeat(5);
  const before = internal.requestBody(pull);
  const comment = { id: 1, user: { login: 'github-actions[bot]' }, body: before.replace('[ ]', '[x]'), updated_at: 'a' };
  const context = { repo: { owner: 'RedrockMobile', repo: 'CyxbsMobile' }, sha: pull.head.sha,
    payload: { issue: { number: 42, pull_request: {} }, repository: { full_name: repo }, sender: { login: 'member' },
      comment, changes: { body: { from: before } }, workflow_run: { path: '.github/workflows/release-candidate.yml',
        display_title: 'release #42 · ' + pull.title, head_sha: pull.head.sha } } };
  const edits = [];
  const tags = [];
  const latest = { ...comment };
  const github = {
    paginate: async () => [latest],
    rest: {
      issues: { getComment: async () => ({ data: latest }), listComments() {}, updateComment: async value => edits.push(value) },
      pulls: { get: async () => ({ data: pull }) },
      repos: { getCollaboratorPermissionLevel: async () => ({ data: { permission: 'write' } }) },
      git: { listMatchingRefs: async () => ({ data: [] }), createRef: async ref => tags.push(ref) },
      actions: { listArtifactsForRepo: async () => ({ data: { artifacts: [] } }) },
    },
  };
  return { github, context, pull, latest, edits, tags, core: { info() {}, setOutput() {} } };
}

test('发版内测拒绝冒充机器人、额外编辑、只读成员及失效的勾选', async () => {
  for (const change of [
    c => c.context.payload.comment.user.login = 'member',
    c => c.context.payload.changes.body.from += '额外编辑',
    c => c.latest.updated_at = 'b',
    c => c.pull.head.sha = 'c'.repeat(40),
    c => c.pull.title = 'v9.1.0-100-ios',
    c => c.pull.state = 'closed',
    c => c.pull.draft = true,
    c => c.pull.head.repo.full_name = 'fork/app',
    c => c.pull.head.ref = 'release-test',
    c => c.pull.head.ref = 'ios-fix/pr42_7.1.0_94',
    c => c.pull.base.ref = 'develop',
  ]) {
    const client = internalRequest();
    change(client);
    assert.equal(await internal.prepareInternal(client, () => assert.fail('不应读取候选')), undefined);
    assert.deepEqual(client.tags, []);
  }
  const client = internalRequest();
  client.github.rest.repos.getCollaboratorPermissionLevel = async () => ({ data: { permission: 'read' } });
  await assert.rejects(internal.prepareInternal(client), /写权限/);
  assert.deepEqual(client.tags, []);
});

test('发版内测保留同一提交和版本的勾选，代码或版本变化时重置，纯 Android 不显示', async () => {
  const client = internalRequest();
  const { pull, context, edits } = client;
  pull.body += '新文案';
  await internal.postRequest(client);
  assert.equal(edits.length, 0);
  pull.title = 'v9.0.0-121-ios';
  context.payload.workflow_run.display_title = 'release #42 · ' + pull.title;
  await internal.postRequest(client);
  assert.match(edits[0].body, /\[ \] 发起本次发版/);
  pull.head.sha = 'c'.repeat(40);
  await internal.postRequest(client);
  assert.equal(edits.length, 1);
  context.payload.workflow_run.head_sha = pull.head.sha;
  await internal.postRequest(client);
  assert.ok(edits[1].body.includes(pull.head.sha));
  pull.title = 'v9.0.0-121-android';
  context.payload.workflow_run.display_title = 'release #42 · ' + pull.title;
  await internal.postRequest(client);
  assert.equal(edits.length, 2);
});

test('有同版日常包时发版内测不打包，不加外部组，关闭 PR 后不再分发', async t => {
  const client = internalRequest();
  const state = fixture(t, client.pull);
  const record = { sourceSha: state.sha, version, cloudRunId: 'cloud', buildId: 'build', buildNumber: '77' };
  const target = await internal.prepareInternal(client, () => record);
  assert.deepEqual(client.tags, []);
  const build = await internal.buildInternal(client, await internal.selectInternalBuild(client, target));
  await internal.distributeInternal(client, build);
  assert.deepEqual(state.writes, ['/v1/betaBuildLocalizations', '/v1/betaGroups/internal/relationships/builds']);
  client.pull.state = 'closed';
  state.internalAssigned = false;
  await internal.distributeInternal(client, build);
  assert.equal(state.internalAssigned, false);
});

test('缺少日常包时用独立标签归档，合入后复用内测包并输出原归档动作', async t => {
  const client = internalRequest();
  const state = fixture(t, client.pull);
  const target = await internal.prepareInternal(client, () => ({ rebuild: true }));
  state.tag = client.tags[0].ref;
  assert.equal(state.tag, 'refs/tags/' + internalTag(client.pull));
  const record = await internal.buildInternal(client, await internal.selectInternalBuild(client, target));
  assert.deepEqual(state.writes, ['/v1/ciBuildRuns']);
  assert.deepEqual(JSON.parse(readFileSync(join(process.env.RUNNER_TEMP, 'internal-build.json'))), record);
  const run = { id: 42, path: '.github/workflows/ios-release-internal.yml', event: 'issue_comment',
    head_repository: { full_name: repo }, head_branch: 'develop', head_sha: state.sha };
  client.github.rest.actions.listArtifactsForRepo = async () => ({ data: { artifacts: [{ name: target.tag, workflow_run: run }] } });
  client.github.rest.actions.getWorkflowRun = async () => ({ data: run });
  const read = () => readInternalBuild(client, client.pull, version, () => record);
  const internalBuild = await read();
  assert.deepEqual(internalBuild, record);
  writeFileSync(process.env.GITHUB_OUTPUT, '');
  await archiveRelease({ sha: state.sha, version, internalBuild });
  const output = readFileSync(process.env.GITHUB_OUTPUT, 'utf8');
  assert.match(output, /archive_action_id=archive-action/);
  assert.equal(JSON.parse(output.split('candidate=')[1]).buildId, 'build');
  assert.deepEqual(state.writes, ['/v1/ciBuildRuns']);
  run.event = 'pull_request';
  assert.equal(await read(), undefined);
  run.event = 'issue_comment';
  record.expirationDate = '2001-01-01T00:00:00Z';
  assert.equal(await read(), undefined);
});

test('Cloud 编译和 Apple 处理阶段发现旧请求都停止轮询', async () => {
  assert.equal(await waitForBuild('old', 'old', async () => false), false);
  assert.equal(await waitForUploadedBuild('old', version, 'app', async () => false), undefined);
});

test('发版模拟器、Cloud 正式重打和补发标签都只修改临时检出中的项目版本', t => {
  const cwd = mkdtempSync(join(tmpdir(), 'ios-release-'));
  t.after(() => rmSync(cwd, { recursive: true, force: true }));
  const script = join(__dirname, '../release/version.py');
  for (const tag of ['v7.1.0-96', 'v7.1.0-96-ios', 'ios-release-pr-42-7.1.0-96', 'ios-fix-pr-43-7.1.0-96',
    `ios-release-pr-42-internal-${'a'.repeat(40)}-7.1.0-96`]) {
    const path = join(cwd, 'gradle.properties');
    writeFileSync(path, 'other=keep\ncyxbs.versionName=7.0.1-alpha\ncyxbs.versionCode=95\n');
    execFileSync('python3', [script, 'ios', '--release-tag', tag], { cwd });
    assert.equal(archiveVersion(cwd), '7.1.0');
    assert.equal(readFileSync(path, 'utf8'), 'other=keep\ncyxbs.versionName=7.1.0\ncyxbs.versionCode=96\n');
  }
});
