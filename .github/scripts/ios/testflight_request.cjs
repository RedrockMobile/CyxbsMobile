const marker = '<!-- cyxbs-testflight-request -->';
const checkboxes = {
  internal: '- [ ] 发起 TestFlight 内测',
  external: '- [ ] 发起 TestFlight 外测',
};
// 同一外测组的各个构建共用公开邀请链接，单独一行方便复制。
const publicLink = 'https://testflight.apple.com/join/2H9yMzxe';

/** 只查当前 PR 中机器人创建的专用评论，普通成员复制的内容不能作为授权。 */
async function requestComment({ github, context }) {
  const comments = await github.paginate(github.rest.issues.listComments, {
    ...context.repo, issue_number: context.payload.pull_request.number, per_page: 100,
  });
  return comments.find(c => c.user.login === 'github-actions[bot]' && c.body.startsWith(marker));
}

/** 仅升级从未编辑的旧评论。机器人改写已勾选的评论会覆盖授权人的身份和编辑时间。 */
async function postRequest(client) {
  const comment = await requestComment(client);
  const { github, context } = client;
  const body = [marker, '### iOS 真机测试', '',
    '有写权限的成员可在合入 `develop` 前勾选，合入后打包分发。两项都选只打一次包，都不选就不打包。', '',
    checkboxes.internal, '  分发给 App Store Connect 内部测试组。', '',
    checkboxes.external, '  **临近发版时，必须等 `release` 发版 PR 合入并成功提交 App Store 审核后，才能勾选外测。**',
    '  提前申请外测可能导致正式版无法并行送审，延误发版。', '',
    'TestFlight 外测邀请链接，可自行加入外测组。', '', publicLink].join('\n');
  if (!comment) {
    await github.rest.issues.createComment({
      ...context.repo, issue_number: context.payload.pull_request.number, body,
    });
  } else if (comment.created_at === comment.updated_at && comment.body.includes(checkboxes.external)
      && !comment.body.includes('发起 TestFlight 内测')) {
    await github.rest.issues.updateComment({ ...context.repo, comment_id: comment.id, body });
  }
}

/** 只返回合入前有写权限的编辑人勾选的分发范围，评论不能指定组 ID、提交或 Build。 */
async function approvedTargets(client) {
  const comment = await requestComment(client);
  if (!comment) return [];
  const lines = comment.body.split(/\r?\n/);
  const targets = Object.keys(checkboxes).filter(key => lines.includes(checkboxes[key].replace('[ ]', '[x]')));
  if (!targets.length) return [];
  const { github, context } = client;
  const { node } = await github.graphql(`query($id: ID!) {
    node(id: $id) { ... on IssueComment { body editor { login } lastEditedAt } }
  }`, { id: comment.node_id });
  if (!node?.editor || node.body !== comment.body || !node.lastEditedAt
      || !(Date.parse(node.lastEditedAt) <= Date.parse(context.payload.pull_request.merged_at))) return [];
  const { data } = await github.rest.repos.getCollaboratorPermissionLevel({
    ...context.repo, username: node.editor.login,
  });
  return ['admin', 'maintain', 'write'].includes(data.permission) ? targets : [];
}

module.exports = { postRequest, approvedTargets };
