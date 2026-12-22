const marker = '<!-- cyxbs-testflight-request -->';
const checkbox = '- [ ] 发起 TestFlight 外测';
// 同一外测组的各个构建共用公开邀请链接，单独一行方便复制。
const publicLink = 'https://testflight.apple.com/join/2H9yMzxe';

/** 只查当前 PR 中机器人创建的专用评论，普通成员复制的内容不能作为授权。 */
async function requestComment({ github, context }) {
  const comments = await github.paginate(github.rest.issues.listComments, {
    ...context.repo, issue_number: context.payload.pull_request.number, per_page: 100,
  });
  return comments.find(c => c.user.login === 'github-actions[bot]' && c.body.startsWith(marker));
}

/** 首次发评论时展示外测组的公开邀请地址。重跑不改已有评论，保留勾选人和编辑时间。 */
async function postRequest(client) {
  if (await requestComment(client)) return;
  const { github, context } = client;
  await github.rest.issues.createComment({
    ...context.repo, issue_number: context.payload.pull_request.number,
    body: [marker, '### iOS 真机测试', '', publicLink, '', checkbox, '',
      '有写权限的成员可在合入前勾选。合入 develop 后才会启动 Xcode Cloud 打包、上传并申请外测。未勾选不打包，不影响正式发版。',
      '', '**如果临近发版，必须等 `release` 发版 PR 合入并成功提交 App Store 审核后，才能勾选。**',
      '提前申请 TestFlight 外测可能导致正式版无法并行送审，延误发版。本 PR 若已合入，请在后续 PR 中勾选。'].join('\n'),
  });
}

/** 合入后核对实际编辑人和编辑时间，评论仅表达是否发外测，不能指定提交、版本或 Build。 */
async function approved(client) {
  const comment = await requestComment(client);
  if (!comment?.body.split(/\r?\n/).includes(checkbox.replace('[ ]', '[x]'))) return false;
  const { github, context } = client;
  const { node } = await github.graphql(`query($id: ID!) {
    node(id: $id) { ... on IssueComment { body editor { login } lastEditedAt } }
  }`, { id: comment.node_id });
  if (!node?.editor || node.body !== comment.body || !node.lastEditedAt
      || Date.parse(node.lastEditedAt) > Date.parse(context.payload.pull_request.merged_at)) return false;
  const { data } = await github.rest.repos.getCollaboratorPermissionLevel({
    ...context.repo, username: node.editor.login,
  });
  return ['admin', 'maintain', 'write'].includes(data.permission);
}

module.exports = { postRequest, approved };
