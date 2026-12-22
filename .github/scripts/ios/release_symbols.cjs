const { createHash } = require('node:crypto');

/** 使用符号暂存时的北京时间。同一 Build 补传时，文件名不随审核查询时间变化。 */
function symbolName(tag, buildNumber, createdAt) {
  const time = new Date(Date.parse(createdAt) + 8 * 3600_000).toISOString();
  const stamp = time.slice(0, 10).replaceAll('-', '') + '-' + time.slice(11, 16).replace(':', '');
  return `iOS-dSYM-${tag.replace(/-ios$/, '')}-Build${buildNumber}-${stamp}.zip`;
}

/** 只从已登记的日常或正式归档运行中读取同一 Apple Build 的主应用符号。 */
async function findSymbols({ github, context }, review) {
  const { symbolsRunId, sourceSha, buildId, buildNumber, title } = review;
  const params = { ...context.repo, run_id: Number(symbolsRunId) };
  const { data: run } = await github.rest.actions.getWorkflowRun(params);
  // 复用的是 develop 合入提交，正式重打和补发则由 release 的合入提交启动。
  const daily = !review.recoverySha && run.event === 'push' && run.path === '.github/workflows/ios-daily.yml'
    && run.head_branch === 'develop' && run.head_sha === sourceSha;
  // 恢复任务沿用原 Build，但其符号保存在手动运行中，必须同时匹配登记的事件和 SHA。
  const release = run.path === '.github/workflows/release-publish.yml' && run.head_branch === 'release'
    && (review.recoverySha ? run.event === 'workflow_dispatch' && run.head_sha === review.recoverySha
      : run.event === 'push' && run.head_sha === review.mergeSha);
  if (run.head_repository?.full_name !== `${params.owner}/${params.repo}`
      || !(daily || release)) throw new Error('符号来源与本次归档不匹配。');
  const version = title.slice(1).split('-')[0];
  const name = `ios-dsym-${buildId}-${version}-${buildNumber}`;
  const { data } = await github.rest.actions.listWorkflowRunArtifacts({ ...params, name });
  const matches = data.artifacts.filter(item => item.name === name && !item.expired);
  if (matches.length !== 1 || !matches[0].digest) throw new Error(`未找到唯一可校验的符号附件 ${name}。`);
  return matches[0];
}

/** 双端追加到 Android 创建的 Release。单端独立发布，Android 客户端会跳过仅含符号的版本。 */
async function releaseForBuild({ github, context }, review) {
  const { releaseTag: tag, sourceSha } = review;
  const repo = context.repo;
  const iosOnly = tag.endsWith('-ios');
  // 标签可能已存在但没有对应的 Release。此时创建 Release 不会移动标签，须先核对实际提交。
  if (iosOnly) {
    const ref = `tags/${tag}`;
    const { data } = await github.rest.git.listMatchingRefs({ ...repo, ref });
    const existing = data.find(item => item.ref === `refs/${ref}`);
    if (existing && existing.object.sha !== sourceSha) throw new Error(`iOS 标签 ${tag} 已指向其他提交。`);
  }
  let release;
  try {
    ({ data: release } = await github.rest.repos.getReleaseByTag({ ...repo, tag }));
  } catch (error) {
    if (error.status !== 404 || !iosOnly) throw error;
    return;
  }
  if (release.draft || release.prerelease || release.tag_name !== tag || release.name !== tag
      || (iosOnly ? release.target_commitish !== sourceSha
        : !release.assets.some(item => item.name === 'cyxbsAppUpdate.json' && item.state === 'uploaded'))) {
    throw new Error(`GitHub Release ${tag} 尚未就绪或来源不匹配。`);
  }
  return release;
}

/** 审核通过才发布当前 Build 的文案和符号。重试时复用已校验的附件，保留 Android 原文。 */
async function publishSymbols(client, review) {
  const { github, context } = client;
  const { releaseTag: tag, sourceSha, githubNotes } = review;
  if (!githubNotes) throw new Error('提审记录缺少 iOS 发版文案。');
  const artifact = await findSymbols(client, review);
  const name = symbolName(review.releaseTag, review.buildNumber, artifact.created_at);
  let release = await releaseForBuild(client, review);
  // 双端只追加一次。若有人手动编辑过 iOS 段，停止并提示核对，不覆盖已有内容。
  const body = release?.body?.replaceAll('\r\n', '\n').trim() || '';
  const dual = !tag.endsWith('-ios');
  if (dual && !body.startsWith('## Android\n')) throw new Error('目标 Release 缺少 Android 文案。');
  const currentNotes = body.match(/^## iOS(?:\n[\s\S]*)?$/m)?.[0];
  const append = dual && !currentNotes;
  if (release && !append && currentNotes !== githubNotes) {
    throw new Error('已有 iOS 文案与本次提审记录不一致。');
  }
  // 重跑归档附件步骤可能改变时间戳。按完整 Build 前缀查重，避免上传第二份同构建附件。
  const prefix = name.replace(/\d{8}-\d{4}\.zip$/, '');
  let asset = release?.assets.find(item => item.name.startsWith(prefix) && item.name.endsWith('.zip'));
  if (!asset) {
    const { data } = await github.rest.actions.downloadArtifact({
      ...context.repo, artifact_id: artifact.id, archive_format: 'zip',
    });
    const zip = Buffer.from(data);
    if (`sha256:${createHash('sha256').update(zip).digest('hex')}` !== artifact.digest) {
      throw new Error('下载的 dSYM 与归档时的摘要不符。');
    }
    // 独立发版先验证 ZIP 再创建标签，避免错误的下载留下空 Release。
    if (!release) {
      ({ data: release } = await github.rest.repos.createRelease({
        ...context.repo, tag_name: tag, name: tag, target_commitish: sourceSha,
        body: githubNotes,
      }));
    }
    ({ data: asset } = await github.rest.repos.uploadReleaseAsset({
      ...context.repo, release_id: release.id, name, data: zip,
      headers: { 'content-type': 'application/zip', 'content-length': zip.length },
    }));
  }
  if (asset.state !== 'uploaded' || asset.digest !== artifact.digest) throw new Error(`${name} 的上传结果不匹配。`);
  // 先核验 dSYM 再更新正文。若正文更新失败，下次只需补写文案。
  if (append) {
    await github.rest.repos.updateRelease({
      ...context.repo, release_id: release.id, body: `${body}\n\n${githubNotes}`,
    });
  }
  return asset.browser_download_url;
}

module.exports = { publishSymbols };
