const { sign } = require('node:crypto');
const { appendFileSync } = require('node:fs');
const { setTimeout: sleep } = require('node:timers/promises');

const apiOrigin = 'https://api.appstoreconnect.apple.com';
const scheme = 'CyxbsMockTests';

/** 读取必填的 GitHub Actions 变量，缺少配置时只显示变量名。 */
function required(name) {
  const value = process.env[name];
  if (!value) throw new Error(`缺少 ${name}，请检查 iOS 测试的 GitHub 配置。`);
  return value;
}

/** 为每次 Apple API 请求签一个短期令牌，长时间轮询时也不会用到过期令牌。 */
function token() {
  const encode = value => Buffer.from(JSON.stringify(value)).toString('base64url');
  const iat = Math.floor(Date.now() / 1000);
  const header = encode({ alg: 'ES256', kid: required('XCODE_CLOUD_KEY_ID'), typ: 'JWT' });
  const claims = encode({
    iss: required('XCODE_CLOUD_ISSUER_ID'), iat, exp: iat + 600, aud: 'appstoreconnect-v1',
  });
  const data = `${header}.${claims}`;
  const signature = sign('sha256', Buffer.from(data), {
    key: required('XCODE_CLOUD_PRIVATE_KEY'),
    dsaEncoding: 'ieee-p1363',
  });
  return `${data}.${signature.toString('base64url')}`;
}

/** 向 Apple 读取或创建资源；限制凭据只发送给 App Store Connect API。 */
async function request(path, body) {
  const url = new URL(path, apiOrigin);
  if (url.origin !== apiOrigin) throw new Error('Xcode Cloud 返回了非预期的 API 地址。');
  const method = body ? 'POST' : 'GET';
  const response = await fetch(url, {
    method,
    headers: { Authorization: `Bearer ${token()}`, 'Content-Type': 'application/json' },
    body: body && JSON.stringify(body),
    redirect: 'error',
    signal: AbortSignal.timeout(30_000),
  });
  if (!response.ok) {
    const { errors } = await response.json().catch(() => ({}));
    const detail = errors?.map(error => error.detail || error.title).filter(Boolean).join(' / ');
    throw new Error(`${method} ${url.pathname} 返回 HTTP ${response.status}${detail ? `：${detail}` : ''}`);
  }
  return response.json();
}

/** Cloud 按分支创建构建，必须用 Apple 返回的提交号证明构建属于本次 PR。 */
function verifyCommit(attributes, expectedSha, requiredOnCompletion = false) {
  const sha = attributes.sourceCommit?.commitSha;
  if ((sha || requiredOnCompletion) && sha !== expectedSha) {
    throw new Error(`Cloud 构建提交 ${sha || '未返回'} 与 PR 提交 ${expectedSha} 不一致。`);
  }
}

/** 找到 Cloud 仓库中未删除的 PR 来源分支，分支数多时沿 Apple 分页查找。 */
async function findBranch(repositoryId, branch) {
  let page = `/v1/scmRepositories/${encodeURIComponent(repositoryId)}/gitReferences?limit=200`;
  while (page) {
    const result = await request(page);
    const match = result.data.find(({ attributes }) =>
      !attributes.isDeleted && attributes.canonicalName === `refs/heads/${branch}`);
    if (match) return match;
    page = result.links?.next;
  }
  throw new Error(`Xcode Cloud 连接的仓库找不到分支 ${branch}。`);
}

/** 仅启动使用 Release UI 测试 scheme 的 Cloud workflow，并传递本次构建 ID。 */
async function startBuild(expectedSha) {
  const workflowId = required('XCODE_CLOUD_WORKFLOW_ID');
  const { data: workflow, included } = await request(
    `/v1/ciWorkflows/${encodeURIComponent(workflowId)}?include=repository`,
  );
  const { actions, isEnabled } = workflow.attributes;
  // Android 失败时会直接丢弃 Cloud 结果，因此提前确认该 workflow 只有测试动作。
  if (!isEnabled || !actions?.length
      || !actions.every(action => action.actionType === 'TEST' && action.scheme === scheme)) {
    throw new Error(`Xcode Cloud workflow 必须已启用，并且只包含 ${scheme} 的 Test action。`);
  }
  const repository = included?.find(item =>
    item.type === 'scmRepositories' && item.id === workflow.relationships.repository.data.id);
  const repoName = repository && `${repository.attributes.ownerName}/${repository.attributes.repositoryName}`;
  if (repoName?.toLowerCase() !== required('GITHUB_REPOSITORY').toLowerCase()) {
    throw new Error('Xcode Cloud workflow 连接的仓库与发版 PR 不一致。');
  }
  const branch = await findBranch(repository.id, required('PR_HEAD_REF'));
  // 创建请求只发一次。超时后由 GitHub Actions 显示失败，避免自动重试创建重复构建。
  const { data: run } = await request('/v1/ciBuildRuns', {
    data: {
      type: 'ciBuildRuns',
      relationships: {
        workflow: { data: { type: 'ciWorkflows', id: workflowId } },
        sourceBranchOrTag: { data: { type: 'scmGitReferences', id: branch.id } },
      },
    },
  });
  verifyCommit(run.attributes, expectedSha);
  appendFileSync(required('GITHUB_OUTPUT'), `run_id=${run.id}\n`);
  console.log(`Xcode Cloud 已接受构建 #${run.attributes.number}（${run.id}）。`);
}

/** Android 检查通过后等待指定 Cloud 构建，只有同一提交的 Test action 成功才放行。 */
async function waitForBuild(expectedSha) {
  const runId = required('XCODE_CLOUD_RUN_ID');
  const path = `/v1/ciBuildRuns/${encodeURIComponent(runId)}`;
  const deadline = Date.now() + 90 * 60_000;
  while (Date.now() < deadline) {
    const { data: run } = await request(path);
    const { attributes } = run;
    const label = `Xcode Cloud #${attributes.number}（${runId}）`;
    verifyCommit(attributes, expectedSha, attributes.executionProgress === 'COMPLETE');
    if (attributes.executionProgress === 'COMPLETE') {
      if (attributes.completionStatus !== 'SUCCEEDED') {
        throw new Error(`${label} 未成功，状态为 ${attributes.completionStatus}。`);
      }
      const { data: actions } = await request(`${path}/actions?limit=200`);
      if (!actions.length || !actions.every(({ attributes: action }) =>
        action.actionType === 'TEST' && action.completionStatus === 'SUCCEEDED')) {
        throw new Error(`${label} 的 Test action 未全部成功。`);
      }
      const message = `${label} 的 iOS Release UI 测试已通过。`;
      console.log(message);
      appendFileSync(required('GITHUB_STEP_SUMMARY'),
        `## iOS 检查通过\n\n${message}\n\n提交 \`${expectedSha}\` · [App Store Connect](https://appstoreconnect.apple.com/apps)\n`);
      return;
    }
    console.log(`${label} 当前状态为 ${attributes.executionProgress}，30 秒后复查。`);
    await sleep(30_000);
  }
  throw new Error(`等待 Xcode Cloud 构建 ${runId} 超过 90 分钟。`);
}

/** 按 CI job 执行提交构建或等待结果。 */
async function main() {
  const sha = required('PR_HEAD_SHA');
  if (!/^[0-9a-f]{40}$/.test(sha)) throw new Error('PR 来源提交 SHA 无效。');
  const command = process.argv[2];
  if (command === 'start') await startBuild(sha);
  else if (command === 'wait') await waitForBuild(sha);
  else throw new Error('请指定 start 或 wait。');
}

main().catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});
