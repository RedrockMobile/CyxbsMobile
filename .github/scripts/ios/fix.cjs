const { execFileSync } = require('node:child_process');
const { appendFileSync } = require('node:fs');
const { readReview, reviewSource, createFixLabel, fixBranchName, fixSourceNumber } = require('./review.cjs');
const { archiveVersion, startBuild, waitForBuild, waitForUploadedBuild } = require('./xcode_cloud_candidate.cjs');
const { required } = require('./app_store_connect.cjs');

/** 把修复范围限制在被拒提交之后的独立提交，排除从新版 develop 切出或合并的分支。 */
function verifyHistory(base, head, cwd = process.cwd(), pinned = false) {
  const git = (...args) => execFileSync('git', args, { cwd, encoding: 'utf8' }).trim();
  const range = `${base}..${head}`;
  if (base === head || git('merge-base', base, head) !== base || git('rev-list', '--merges', range)) {
    throw new Error('请从被拒 PR 的原始 head SHA 切出修复分支，只追加修复提交。');
  }
  const common = git('merge-base', 'origin/develop', head);
  // 同步成功后，重跑时 develop 已经包含修复提交。只为原任务固定过的同一 SHA 放行。
  if (!(pinned && common === head) && git('merge-base', base, common) !== common) {
    throw new Error('修复分支包含被拒版本之后的 develop 提交，禁止补发。');
  }
  // Android 可能已在 release 预增版本。补发保留原包版本，也不允许借修复改变发布流程。
  if (git('diff', '--name-only', base, head, '--', 'gradle.properties', '.github/workflows', '.github/scripts')) {
    throw new Error('iOS 补发不能修改 Gradle 版本文件或 CI 发布脚本。');
  }
}

/** 从已合入的原 PR 和机器人记录找回被拒包，不能由评论者自行指定分支基点。 */
async function rejectedReview({ github, context }, number) {
  const repo = context.repo;
  const fullName = `${repo.owner}/${repo.repo}`;
  const { data: original } = await github.rest.pulls.get({ ...repo, pull_number: number });
  if (!original.merged || original.base.ref !== 'release' || original.head.repo?.full_name !== fullName) {
    throw new Error(`#${number} 不是本仓库已合入 release 的发版 PR。`);
  }
  const record = await readReview({ github, context }, original);
  if (!record?.result?.includes('<!-- cyxbs-ios-rejected -->')
      || record.review.sourceSha !== await reviewSource({ github, context }, original)) {
    throw new Error(`#${number} 尚无对应构建的拒审记录。`);
  }
  return record.review;
}

/** 只创建缺失的分支，重跑工作流时保留开发者已推送的提交。 */
async function ensureBranch({ github, context }, name, sha) {
  const ref = `heads/${name}`;
  const { data } = await github.rest.git.listMatchingRefs({ ...context.repo, ref });
  if (!data.some(item => item.ref === `refs/${ref}`)) {
    await github.rest.git.createRef({ ...context.repo, ref: `refs/${ref}`, sha });
  }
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
  const { sourceSha, title } = await rejectedReview({ github, context }, issue.number);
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

/** PR 检查和合入后都验证原 PR、机器人拒审记录及源码祖先。校验期间不读取 Apple 密钥。 */
async function verifyFix({ github, context }, cwd = process.cwd(), pinnedSha) {
  const pr = context.payload.pull_request;
  const number = fixSourceNumber(pr);
  if (!number || pr.head.repo?.full_name !== `${context.repo.owner}/${context.repo.repo}` || pr.base.ref !== 'release') {
    throw new Error('请从本仓库的 ios-fix/pr原PR号_版本号_构建号 向 release 补发，补发标题须与分支版本一致并以 -ios 结尾。');
  }
  const { sourceSha, versionId, buildId, appId, title } = await rejectedReview({ github, context }, number);
  const retryTitle = title.endsWith('-ios') ? title : `${title}-ios`;
  if (pr.title !== retryTitle) throw new Error(`补发标题必须为 ${retryTitle}。`);
  const sha = archiveSource(pr, cwd);
  if (pinnedSha && pinnedSha !== sha) throw new Error('修复标签已指向其他提交。');
  verifyHistory(sourceSha, sha, cwd, pinnedSha === sha);
  // PR 检查和合入后固定标签时都读取修复提交，避免 release 上的新版本干扰旧版补发。
  const version = archiveVersion(sha, cwd);
  if (version !== title.slice(1).split('-')[0]) throw new Error('修复包必须沿用原 iOS 版本号。');
  return { versionId, buildId, appId, version, sha, tag: fixTag(pr) };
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
  // 普通 iOS 单端发版只补齐合并历史，不允许顺带写入版本号或其他未测试的内容。
  if (!isFix) {
    const { data } = await github.rest.repos.getCommit({ ...context.repo, ref: merge });
    const { data: source } = await github.rest.repos.getCommit({ ...context.repo, ref: head.sha });
    if (data.parents[1]?.sha !== head.sha || data.commit.tree.sha !== source.commit.tree.sha) {
      throw new Error('iOS 发版合入内容与 develop 不一致，停止同步。');
    }
  }
  try {
    await github.rest.repos.merge({
      ...context.repo, base: 'develop', head: merge,
      commit_message: [
        `:twisted_rightwards_arrows: 同步 iOS 发版 #${number} 到 develop`, '',
        `- 同步 release 合并提交 ${merge}，满足下一次发版的分支检查。`,
        '- 保留 develop 的开发版本配置，不重复预增构建号。',
        '- 发版 PR 已通过模拟器检查，归档与提审独立执行。',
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
      '用 **Create a merge commit** 合入后，只重跑 `sync_release`。',
    ].join('\n'),
  });
}

/** 只从已合入的修复标签归档。新 Build 留给正式提审，不加入日常外测组。 */
async function archiveFix(fix) {
  const { cloudRunId, appId } = await startBuild({ sha: fix.sha, fix });
  await waitForBuild(cloudRunId, fix.sha);
  const build = await waitForUploadedBuild(cloudRunId, fix.version, appId);
  const candidate = {
    sourceSha: fix.sha, version: fix.version, cloudRunId,
    buildId: build.id, buildNumber: build.attributes.version,
  };
  appendFileSync(required('GITHUB_OUTPUT'), `candidate=${JSON.stringify(candidate)}\n`);
}

if (require.main === module) archiveFix(JSON.parse(required('IOS_FIX'))).catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});

module.exports = { verifyHistory, verifyFix, pinFix, syncRelease, notifySyncConflict, archiveFix, createFixBranch };
