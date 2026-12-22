const { execFileSync } = require('node:child_process');
const { readReview, reviewSource, createFixLabel, fixBranchName, fixSourceNumber } = require('./review.cjs');

/** 只允许从原归档提交追加修复，排除从新版 develop 切出或合并的分支。 */
function verifyHistory(base, head, cwd = process.cwd(), pinned = false) {
  const git = (...args) => execFileSync('git', args, { cwd, encoding: 'utf8' }).trim();
  const range = `${base}..${head}`;
  if (base === head || git('merge-base', base, head) !== base || git('rev-list', '--merges', range)) {
    throw new Error('请从原发版的归档提交切出修复分支，只追加修复提交。');
  }
  const common = git('merge-base', 'origin/develop', head);
  // 同步成功后，重跑时 develop 已经包含修复提交。只为原任务固定过的同一 SHA 放行。
  if (!(pinned && common === head) && git('merge-base', base, common) !== common) {
    throw new Error('修复分支包含原版本之后的 develop 提交，禁止补发。');
  }
  // Android 可能已在 release 预增版本。补发保留原包版本，也不允许借修复改变发布流程。
  if (git('diff', '--name-only', base, head, '--', 'gradle.properties', '.github/workflows', '.github/scripts')) {
    throw new Error('iOS 补发不能修改 Gradle 版本文件或 CI 发布脚本。');
  }
}

/** 未送审时以原版本标签和最后一次发布结果为准，不能只凭缺少审核评论放行。 */
async function failedArchive({ github, context }, original) {
  const { number, head, title, merge_commit_sha: merge } = original;
  const previous = fixSourceNumber(original);
  if (!merge || (head.ref !== 'develop' && (!previous || previous >= number))) {
    throw new Error('只允许从已合入的正式发版或补发 PR 修复归档。');
  }
  fixBranchName(number, title); // 排除 sync-release、Android 单端和非发版标题。
  const repo = context.repo;
  const sourceSha = await reviewSource({ github, context }, original);
  const tag = previous ? fixTag(original) : `ios-release-pr-${number}-${title.slice(1).replace(/-ios$/, '')}`;
  const ref = `tags/${tag}`;
  const { data: refs } = await github.rest.git.listMatchingRefs({ ...repo, ref });
  if (!refs.some(item => item.ref === `refs/${ref}` && item.object.sha === sourceSha)) {
    throw new Error(`#${number} 原归档标签与发版提交不符。`);
  }
  const { data: { workflow_runs: runs } } = await github.rest.actions.listWorkflowRuns({
    ...repo, workflow_id: 'release-publish.yml', event: 'push', branch: 'release', head_sha: merge,
  });
  const [run] = runs;
  if (runs.length !== 1 || run.head_sha !== merge || run.status !== 'completed' || run.conclusion !== 'failure') {
    throw new Error(`#${number} 找不到唯一已结束且失败的发布运行。`);
  }
  // 同一运行可被重跑。仅接受最新尝试，提审失败或已送审时禁止另打新包。
  const { data: { jobs } } = await github.rest.actions.listJobsForWorkflowRun({
    ...repo, run_id: run.id, filter: 'latest', per_page: 100,
  });
  const archiveJob = jobs.find(job => job.name === 'iOS / Archive for App Store');
  const result = name => jobs.find(job => job.name === name)?.conclusion;
  if (result('iOS / Pin Release Source') !== 'success'
      || archiveJob?.conclusion !== 'failure'
      || result('iOS / Submit for App Review') !== 'skipped') {
    throw new Error(`#${number} 仅归档失败且未提审时允许修复归档。`);
  }
  // 两种发版共用同名 Cloud 标签，结合实际发布任务防止修改原 PR 标题改变补传目标。
  const android = result('Android / Publish Release');
  const iosOnly = !android || android === 'skipped';
  if (iosOnly !== title.endsWith('-ios')) {
    throw new Error(`#${number} 原发版范围与标题不符。`);
  }
  // 补发自身归档失败时，基点用本次已测试的修复提交，发布目标和被拒 Build 沿用上次记录。
  if (previous) {
    const origin = await fixOrigin({ github, context }, previous);
    if (title !== retryTitle(origin.title)) throw new Error('两次补发的版本不一致。');
    return { ...origin, sourceSha, title, archiveJobId: archiveJob.id, tag };
  }
  return { sourceSha, title, releaseTag: title, archiveJobId: archiveJob.id, tag };
}

/** 从 GitHub 返回的文本或二进制日志中提取唯一的 Cloud 运行 ID，构建号必须与输入一致。 */
function readCloudRun(data, number) {
  const log = typeof data === 'string' ? data : Buffer.from(data).toString('utf8');
  const runs = [...log.matchAll(/^(?:\S+Z )?Xcode Cloud 已接受构建 #([1-9]\d*)（([\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12})）。\r?$/gmi)];
  if (runs.length !== 1 || runs[0][1] !== number) {
    throw new Error('请从原 PR 最新一次失败的 Archive for App Store 日志核对「Xcode Cloud 已接受构建」编号。');
  }
  return runs[0][2];
}

/** 只读恢复失败的归档。补发保留原 Release 和拒审信息，不创建标签、分支或新构建。 */
async function recoverArchive(client) {
  const { github, context } = client;
  const pr = context.payload.pull_request;
  if (await readReview(client, pr)) throw new Error('该 PR 已有提审记录，请查看原 PR 的审核进度。');
  const origin = await failedArchive(client, pr);
  // 旧日志含终端控制符时 gh 会拒绝输出。直接用工作流的只读 API 在内存中解析，不回显原始日志。
  const { data: log } = await github.request('GET /repos/{owner}/{repo}/actions/jobs/{job_id}/logs', {
    ...context.repo, job_id: origin.archiveJobId,
  });
  const cloudBuild = context.payload.inputs.cloud_build;
  const cloudRunId = readCloudRun(log, cloudBuild);
  const version = pr.title.slice(1).split('-')[0];
  const sha = origin.sourceSha;
  const rejected = origin.rejected && { ...origin.rejected, version };
  return {
    archive: { sha, version, tag: origin.tag, fix: rejected, cloudRunId, cloudBuild },
    fix: fixSourceNumber(pr) ? { sha, version, rejected, releaseTag: origin.releaseTag } : undefined,
  };
}

/** 双端发布补发时只选 iOS，保留原版本和构建号。 */
function retryTitle(title) {
  return title.endsWith('-ios') ? title : `${title}-ios`;
}

/** 有提审记录时只走拒审校验，未送审时核验原归档失败记录。 */
async function fixOrigin({ github, context }, number, { rejectionOnly = false } = {}) {
  const repo = context.repo;
  const fullName = `${repo.owner}/${repo.repo}`;
  const { data: original } = await github.rest.pulls.get({ ...repo, pull_number: number });
  if (!original.merged || original.base.ref !== 'release' || original.head.repo?.full_name !== fullName) {
    throw new Error(`#${number} 不是本仓库已合入 release 的发版 PR。`);
  }
  const record = await readReview({ github, context }, original);
  // 拒审评论中的勾选入口只能验证拒审，不授予该工作流读取 Actions 记录的权限。
  if (!record && !rejectionOnly) return failedArchive({ github, context }, original);
  if (!record?.result?.includes('<!-- cyxbs-ios-rejected -->')
      || record.review.sourceSha !== await reviewSource({ github, context }, original)) {
    throw new Error(`#${number} 尚无对应构建的拒审记录。`);
  }
  const { sourceSha, title, releaseTag, versionId, buildId, appId } = record.review;
  return { sourceSha, title, releaseTag, rejected: { versionId, buildId, appId } };
}

/** 只创建缺失的分支，重跑工作流时保留开发者已推送的提交。 */
async function ensureBranch({ github, context }, name, sha) {
  const ref = `heads/${name}`;
  const { data } = await github.rest.git.listMatchingRefs({ ...context.repo, ref });
  const existing = data.find(item => item.ref === `refs/${ref}`);
  if (existing) return existing;
  await github.rest.git.createRef({ ...context.repo, ref: `refs/${ref}`, sha });
}

/** 只由受保护的发布任务调用。用固定的归档 SHA 建分支，同一次发版重跑更新原通知。 */
async function onArchiveFailure({ github, context }, archive) {
  const pr = context.payload.pull_request;
  const { number, title, user, merged_by: merger } = pr;
  const branch = fixBranchName(number, title);
  const sha = archive.sha;
  const root = `${context.serverUrl}/${context.repo.owner}/${context.repo.repo}`;
  const existing = await ensureBranch({ github, context }, branch, sha);
  let status = '已创建修复分支';
  if (existing) {
    status = '已保留现有修复分支和提交';
    if (existing.object.sha !== sha) {
      const { data } = await github.rest.repos.compareCommitsWithBasehead({
        ...context.repo, basehead: `${sha}...${existing.object.sha}`, per_page: 1,
      });
      if (data.merge_base_commit.sha !== sha) status = '⚠️ 同名分支未包含原归档提交，已保留原样，请先人工核对基点';
    }
  }
  const marker = `<!-- cyxbs-ios-archive-failed ${sha} -->`;
  const mentions = [...new Set([user.login, merger.login])].map(login => `@${login}`).join(' ');
  const body = [
    marker, `${mentions} [Xcode Cloud 归档失败](${root}/actions/runs/${context.runId})，尚未提交审核。`,
    '', `${status} [${branch}](${root}/tree/${branch})，归档基点 [\`${sha.slice(0, 9)}\`](${root}/commit/${sha})。`,
    '', '若是临时网络问题，可重跑失败任务。需要改代码时，仅修复本次 iOS 发版问题，不要带入新需求。',
    `修复后合并最新 \`release\` 到分支，再向 \`release\` 提 PR，标题 \`${retryTitle(title)}\`，正文填写 \`## iOS\`。请勿同时重跑和补发。`,
    `[查看归档失败处理流程](${root}/blob/develop/.github/RELEASE_TROUBLESHOOTING.md#ios-归档失败)`,
  ].join('\n');
  console.log(body);
  const params = { ...context.repo, issue_number: number };
  const comments = await github.paginate(github.rest.issues.listComments, params);
  const comment = comments.find(c => c.user.login === 'github-actions[bot]' && c.body.startsWith(marker));
  if (!comment) await github.rest.issues.createComment({ ...params, body });
  else if (comment.body !== body) await github.rest.issues.updateComment({ ...context.repo, comment_id: comment.id, body });
}

/** 仅接受有写权限的人勾选机器人原评论。创建失败或重复点击时，绝不移动已有修复分支。 */
async function createFixBranch({ github, context }) {
  const { comment, changes, issue, sender } = context.payload;
  const before = changes?.body?.from;
  const box = `- [ ] ${createFixLabel}`;
  if (!issue.pull_request || comment.user.login !== 'github-actions[bot]' || !before?.includes(box)
      || !before.includes('<!-- cyxbs-ios-rejected -->')
      || before.replace(box, `- [x] ${createFixLabel}`) !== comment.body) return;
  const { data } = await github.rest.repos.getCollaboratorPermissionLevel({ ...context.repo, username: sender.login });
  if (!['admin', 'maintain', 'write'].includes(data.permission)) throw new Error('创建修复分支需要仓库写权限。');
  const { sourceSha, title } = await fixOrigin({ github, context }, issue.number, { rejectionOnly: true });
  await ensureBranch({ github, context }, fixBranchName(issue.number, title), sourceSha);
}

/** release 要求源分支包含最新基线。只允许最后一次纯合并，验证合并树后取更新前的修复提交。 */
function archiveSource(pr, cwd) {
  const git = (...args) => execFileSync('git', args, { cwd, encoding: 'utf8' }).trim();
  const head = pr.head.sha;
  // 合入后以实际合并提交的父节点为准，避免重跑时受远端 release 前移影响。
  const release = pr.merged ? git('rev-parse', `${pr.merge_commit_sha}^1`) : pr.base.sha;
  const parents = git('show', '-s', '--format=%P', head).split(' ');
  if (parents.length !== 2 || parents[1] !== release) {
    throw new Error('修复完成后请用 Update branch 合并最新 release，保留更新前的修复提交。');
  }
  const [source] = parents;
  const tree = git('rev-parse', `${head}^{tree}`);
  if (git('merge-tree', '--write-tree', source, release) !== tree) {
    throw new Error('同步 release 时包含额外改动，请把修复放在合并之前。');
  }
  if (pr.merged && (git('rev-parse', `${pr.merge_commit_sha}^2`) !== head
      || git('rev-parse', `${pr.merge_commit_sha}^{tree}`) !== tree)) {
    throw new Error('release 合并提交与已检查的修复 PR 不一致。');
  }
  return source;
}

/** 从补发标题 vX.Y.Z-N-ios 取版本和 Gradle 构建号。Cloud 的构建号在归档之后才产生。 */
function fixTag({ number, title }) {
  return `ios-fix-pr-${number}-${title.slice(1).replace(/-ios$/, '')}`;
}

/** PR 检查和合入后都验证原 PR、失败原因及源码祖先。校验期间不读取 Apple 密钥。 */
async function verifyFix({ github, context }, cwd = process.cwd(), pinnedSha) {
  const pr = context.payload.pull_request;
  const number = fixSourceNumber(pr);
  if (!number || pr.head.repo?.full_name !== `${context.repo.owner}/${context.repo.repo}` || pr.base.ref !== 'release') {
    throw new Error('请从本仓库的 ios-fix/pr原PR号_版本号_构建号 向 release 补发，补发标题须与分支版本一致并以 -ios 结尾。');
  }
  const { sourceSha, rejected, title, releaseTag } = await fixOrigin({ github, context }, number);
  if (pr.title !== retryTitle(title)) throw new Error(`补发标题必须为 ${retryTitle(title)}。`);
  const sha = archiveSource(pr, cwd);
  if (pinnedSha && pinnedSha !== sha) throw new Error('修复标签已指向其他提交。');
  verifyHistory(sourceSha, sha, cwd, pinnedSha === sha);
  // 原版本可能在 Cloud 临时覆盖过。补发标签再次注入核验过的原版本。
  const version = title.slice(1).split('-')[0];
  return { rejected: rejected && { ...rejected, version }, version, sha, tag: fixTag(pr), releaseTag: releaseTag || title };
}

/** 合入会自动删除来源分支，使用轻量标签保留通过测试的修复提交。重跑不移动已有标签。 */
async function pinFix(client, cwd = process.cwd()) {
  const { github, context } = client;
  const pr = context.payload.pull_request;
  if (!pr.merged) throw new Error('修复 PR 尚未合入。');
  const ref = `tags/${fixTag(pr)}`;
  const { data: refs } = await github.rest.git.listMatchingRefs({ ...context.repo, ref });
  const existing = refs.find(item => item.ref === `refs/${ref}`);
  const fix = await verifyFix(client, cwd, existing?.object.sha);
  if (!existing) {
    await github.rest.git.createRef({ ...context.repo, ref: `refs/${ref}`, sha: fix.sha });
  }
  return fix;
}

/** 严格检查要求 develop 包含 release 的合并记录。只同步本次合并 SHA，重跑已同步的提交时 GitHub 返回 204。 */
async function syncRelease({ github, context, core }) {
  const { number, head, merge_commit_sha: merge } = context.payload.pull_request;
  const isFix = head.ref !== 'develop';
  const syncOnly = context.payload.pull_request.title === 'sync-release';
  // develop 合入只补齐合并历史，不允许顺带写入版本号或其他未审查的内容。
  if (!isFix) {
    const { data } = await github.rest.repos.getCommit({ ...context.repo, ref: merge });
    const { data: source } = await github.rest.repos.getCommit({ ...context.repo, ref: head.sha });
    if (data.parents[1]?.sha !== head.sha || data.commit.tree.sha !== source.commit.tree.sha) {
      throw new Error('release 合入内容与 develop 不一致，停止同步。');
    }
  }
  try {
    await github.rest.repos.merge({
      ...context.repo, base: 'develop', head: merge,
      commit_message: [
        `:twisted_rightwards_arrows: 同步 ${syncOnly ? 'release' : 'iOS 发版'} #${number} 到 develop`, '',
        `- 同步 release 合并提交 ${merge}，满足下一次发版的分支检查。`,
        '- 保留 develop 的开发版本配置，不重复预增构建号。',
        syncOnly ? '- 本次只同步代码，不触发移动端发版或提审。' : '- 发版 PR 已通过模拟器检查，归档与提审独立执行。',
      ].join('\n'),
    });
    return true;
  } catch (error) {
    if (!isFix || error.status !== 409) throw error;
    // 开发者的本地修复分支可能已有新提交。用独立分支保留 release 合并历史，避免同名分支分叉。
    try {
      await ensureBranch({ github, context }, `sync/${head.ref}`, merge);
    } catch (branchError) {
      // 创建失败也要通知开发者，评论中保留从本次合并提交手动建分支的命令。
      core.warning(`创建同步分支失败：${branchError.message}`);
    }
    return false;
  }
}

/** 仅在冲突时用 Actions 身份通知修复 PR 的作者和合并人，避免为发布 App 增加评论权限。 */
async function notifySyncConflict({ github, context }) {
  const { number, user, merged_by, head, merge_commit_sha: merge } = context.payload.pull_request;
  const mentions = [...new Set([user.login, merged_by.login])].map(login => `@${login}`).join(' ');
  const branch = `sync/${head.ref}`;
  const root = `${context.serverUrl}/${context.repo.owner}/${context.repo.repo}`;
  const url = `${root}/compare/develop...${branch}?quick_pull=1`;
  const marker = `<!-- cyxbs-ios-sync-conflict ${head.sha} -->`;
  const params = { ...context.repo, issue_number: number };
  const comments = await github.paginate(github.rest.issues.listComments, params);
  if (comments.some(c => c.user.login === 'github-actions[bot]' && c.body.startsWith(marker))) return;
  await github.rest.issues.createComment({
    ...params,
    body: [
      marker, `${mentions} 同步 iOS 修复到 \`develop\` 时发生冲突。自动同步已停止，Cloud 补发独立运行。`,
      '', `[查看同步冲突处理流程图](${root}/blob/develop/.github/RELEASE_TROUBLESHOOTING.md#ios-修复同步冲突) · 补发标签 \`${fixTag(context.payload.pull_request)}\``,
      '', '保存本地改动后，在独立同步分支处理冲突。',
      '', '```sh', 'git fetch origin &&', `git switch ${branch} &&`,
      `git merge-base --is-ancestor ${merge} HEAD &&`, 'git merge origin/develop', '```',
      '', `若 CI 未能创建远端同步分支，拉取后执行 \`git switch -c ${branch} ${merge}\`，再执行 \`git merge origin/develop\`。`,
      '', `解决冲突并提交后，执行 \`git push -u origin ${branch}\`，再[向 develop 发起同步 PR](${url})。`,
      '用 **Create a merge commit** 合入后，只重跑 `iOS / Release History / Sync to Develop`。',
    ].join('\n'),
  });
}

module.exports = { verifyHistory, verifyFix, pinFix, syncRelease, notifySyncConflict, createFixBranch, onArchiveFailure,
  readCloudRun, recoverArchive };
