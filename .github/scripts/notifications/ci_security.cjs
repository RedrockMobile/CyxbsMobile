const { readdirSync, readFileSync } = require('node:fs');
const { join } = require('node:path');
const { updateComment } = require('./pr_comment.cjs');
const { ciChanges, protectedTarget, reportStatus, requiredApprovals } = require('./ci_approval.cjs');

const label = 'CI 安全审查';
const marker = '<!-- cyxbs-ci-security-review -->';

/** 只识别公开代码里的变量名。动态下标、整组传递等无法从文本确定范围的写法交给人工检查。 */
function references(line) {
  const names = [];
  const literal = /\bsecrets\s*(?:\.\s*([a-z_][a-z0-9_]{0,255})\b|\[\s*['"]([a-z_][a-z0-9_]{0,255})['"]\s*\])/gi;
  const rest = line.replace(literal, (_, dot, bracket) => {
    names.push((dot || bracket).toUpperCase());
    return '';
  });
  if (/\bgithub\.token\b/i.test(line)) names.push('GITHUB_TOKEN');
  return { names, dynamic: /\bsecrets\s*(?:\.|\[|:\s*inherit\b|\)|}})/i.test(rest) };
}

/** 读取受信工作流原有的引用和名称映射。例如脚本使用 RELEASE_TOKEN 时，列出 ANDROID_RELEASE_TOKEN。 */
function workflowReferences() {
  const directory = join(__dirname, '../../workflows');
  const aliases = new Map();
  const workflows = new Map();
  for (const file of readdirSync(directory).filter(name => /\.ya?ml$/.test(name))) {
    const names = new Set();
    workflows.set(`.github/workflows/${file}`, names);
    for (const line of readFileSync(join(directory, file), 'utf8').split('\n')) {
      const alias = line.match(/^\s*([A-Z_][A-Z0-9_]*)\s*:/)?.[1];
      for (const name of references(line).names) {
        names.add(name);
        for (const key of [name, alias].filter(Boolean)) {
          if (!aliases.has(key)) aliases.set(key, new Set());
          aliases.get(key).add(name);
        }
      }
    }
  }
  return { aliases, workflows };
}

/** 仅显示匹配的标识符。限制评论长度，超出时引导审查人查看差异。 */
function keyList(names) {
  const sorted = [...names].sort();
  return sorted.slice(0, 50).map(name => `\`${name}\``).join('、')
    + (sorted.length > 50 ? '（仅列出前 50 项，请查看完整差异）' : '');
}

/** 重命名同时看新旧路径。工作流原有的引用单独列出，以免被误解成本次新增授权。 */
function reviewBody(files, pr) {
  const { changes, required } = ciChanges(files, pr);
  if (!required) return;
  const { aliases, workflows } = workflowReferences();
  const names = new Set();
  const existing = new Set();
  let manual = files.length < pr.changed_files;
  for (const file of changes) {
    for (const name of workflows.get(file.previous_filename || file.filename) || []) existing.add(name);
    let changedLines = 0;
    for (const line of (file.patch || '').split('\n')) {
      if (!/^[+-]/.test(line)) continue;
      changedLines++;
      const refs = references(line);
      manual ||= refs.dynamic;
      for (const name of refs.names) names.add(name);
      for (const key of line.match(/\b[A-Z_][A-Z0-9_]*\b/g) || []) {
        for (const name of aliases.get(key) || []) names.add(name);
      }
    }
    if (changedLines < file.changes || (!file.patch && file.changes !== 0)) manual = true;
  }
  // 不输出文件内容、表达式或请求参数，避免将代码中的敏感字面量复制到公开评论。
  for (const name of names) existing.delete(name);
  return [
    marker, '> [!WARNING]', '> **CI 安全审查 · 请在合入前严格检查，防止密钥泄漏。**',
    '> 同仓库 PR 的检查可能已使用仓库密钥。合入后，受保护分支也可能用这些脚本签名或发布。', '',
    ...(protectedTarget(pr) ? [`**非 \`multiplatform\` 团队成员提交的 CI 改动，需至少 ${requiredApprovals} 名不同的团队成员批准当前提交。追加提交后请重新审批。**`, ''] : []),
    `[查看改动](${pr.html_url}/files) · 提交 \`${pr.head.sha.slice(0, 12)}\` · 识别到 ${changes.length} 个 CI 文件`, '',
    names.size ? `改动行涉及的 Secret 名称（含可能的环境变量映射）\n\n${keyList(names)}`
      : '改动行未识别出明确的 Secret 名称。脚本仍可能读取上游传入的凭据。',
    ...(existing.size ? ['', '这些工作流原有的其他凭据引用', '', keyList(existing)] : []),
    ...(manual ? ['', '**有动态引用、批量传递或缺失的差异内容，请人工核对完整权限范围。**'] : []),
    '', '请检查密钥是否会进入日志、PR 评论、缓存、构建附件或外部请求，以及带密钥的任务是否执行了未经审查的代码。',
    '', '本提示只分析代码中的名称，不读取密钥值，也不代表已通过安全审查。',
  ].join('\n');
}

/** 仓库首次使用时创建红色标签，多个 PR 同时首次触发时允许另一条运行先创建。 */
async function ensureLabel({ github, context }) {
  const issues = github.rest.issues;
  try {
    await issues.getLabel({ ...context.repo, name: label });
  } catch (error) {
    if (error.status !== 404) throw error;
    try {
      await issues.createLabel({ ...context.repo, name: label, color: 'B60205', description: '合入前重点检查 CI 密钥和权限变更' });
    } catch (createError) {
      if (!createError.response?.data?.errors?.some(item => item.code === 'already_exists')) throw createError;
    }
  }
}

/** 评审事件只是复核信号，只取编号。实际状态和文件始终从 GitHub 读取，不信任上游传来的审批结果。 */
async function reviewCI(client) {
  const { github, context } = client;
  const source = context.payload.pull_request;
  const number = source?.number ?? context.payload.workflow_run?.display_title;
  if (!/^[1-9]\d*$/.test(number)) return;
  const params = { ...context.repo, pull_number: Number(number) };
  const { data: before } = await github.rest.pulls.get(params);
  if (before.state !== 'open' || (source && (before.head.sha !== source.head.sha || before.base.ref !== source.base.ref))) return;
  const files = await github.paginate(github.rest.pulls.listFiles, { ...params, per_page: 100 });
  const { data: pr } = await github.rest.pulls.get(params);
  if (pr.state !== 'open' || pr.head.sha !== before.head.sha || pr.base.ref !== before.base.ref) return;
  const body = reviewBody(files, pr);
  if (protectedTarget(pr)) {
    // 先撤下旧放行状态。即使团队查询失败，也不能把撤销审批当成继续放行。
    if (body) await reportStatus(client, pr, 'pending', '正在复核 CI 改动的团队审批');
    else await reportStatus(client, pr, 'success', '未改动 CI 文件，无需额外审批');
  }
  try {
    // 先发布提醒，首次上线时即使 release 尚未同步核验工作流，作者也能看到风险。
    if (source) await updateReminder(client, pr, body);
  } finally {
    // 标签或评论接口失败也要继续核验，评审事件则只刷新状态。
    if (body && protectedTarget(pr)) {
      await github.rest.actions.createWorkflowDispatch({
        ...context.repo, workflow_id: 'ci-team-approval.yml', ref: 'release', inputs: { pr_number: String(pr.number) },
      });
    }
  }
}

/** 按当前差异维护专用标签和同一条提醒，保留其他标签。 */
async function updateReminder(client, pr, body) {
  const { github, context } = client;
  const labeled = pr.labels.some(item => item.name === label);
  const issue = { ...context.repo, issue_number: pr.number };
  if (body) {
    if (!labeled) {
      await ensureLabel(client);
      await github.rest.issues.addLabels({ ...issue, labels: [label] });
    }
    await updateComment(client, marker, body);
  } else if (labeled) {
    await updateComment(client, marker, `${marker}\n当前 PR 已撤回 CI 文件改动，已解除本次提醒。`);
    await github.rest.issues.removeLabel({ ...issue, name: label });
  }
}

module.exports = { reviewBody, reviewCI };
