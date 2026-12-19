/** 按隐藏标记更新当前 PR 的机器人评论，重复推送和重跑都沿用同一条。 */
async function updateComment({ github, context }, marker, body) {
  const issue = { ...context.repo, issue_number: context.payload.pull_request.number };
  const comments = await github.paginate(github.rest.issues.listComments, { ...issue, per_page: 100 });
  const previous = comments.find(comment => comment.user?.login === 'github-actions[bot]'
    && comment.body?.startsWith(marker));
  if (previous) {
    await github.rest.issues.updateComment({ ...context.repo, comment_id: previous.id, body });
  } else {
    await github.rest.issues.createComment({ ...issue, body });
  }
}

/** 日常和发版 PR 共用产物表。仅供模拟器测试的临时包只展示大小。 */
function artifactTable(entries) {
  return [
    '### 构建产物', '',
    '| 产物 | 原文件大小 | 下载地址 |', '| --- | ---: | --- |',
    ...entries.map(([label, size, name, url]) => {
      const download = url ? `[下载 ${name}](${url})` : '—';
      return `| ${label} | ${size || '—'} | ${download} |`;
    }),
  ].join('\n');
}

/** 汇总日常构建产物，仅在同仓库 develop PR 的最新提交下更新下载链接。 */
async function reportDailyArtifacts({ github, context, core }, results) {
  const download = results.build_android_download.outputs;
  const table = artifactTable([
    ['Android test 真机下载包', download.app_size, download.apk_name, download.apk_url],
    ['Android pro ARM64 自动化测试包', results.build_android_pro.outputs.app_size],
    ['iOS Release 模拟器应用（含 Widget）', results.ios_test.outputs.app_size],
  ]);
  await core.summary.addRaw(table).write();
  const pr = context.payload.pull_request;
  if (pr?.base.ref !== 'develop' || pr.head.repo?.full_name !== context.payload.repository.full_name) return;
  const { data: current } = await github.rest.pulls.get({ ...context.repo, pull_number: pr.number });
  if (current.state !== 'open' || current.head.sha !== pr.head.sha || current.base.ref !== 'develop') return;
  const marker = '<!-- cyxbs-daily-sizes -->';
  const run = `${context.serverUrl}/${context.payload.repository.full_name}/actions/runs/${context.runId}`;
  await updateComment({ github, context }, marker,
    `${marker}\n${table}\n\n[查看 CI 运行记录](${run}) · 提交 \`${pr.head.sha.slice(0, 12)}\``);
}

module.exports = { updateComment, artifactTable, reportDailyArtifacts };
