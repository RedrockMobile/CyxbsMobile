const { updateComment, artifactTable } = require('./pr_comment.cjs');

/**
 * 更新发版 PR 的汇总评论，接收 GitHub API 客户端、运行上下文和日志工具。
 * 从本次 CI 的环境读取实际发版文案和检查结果，只更新当前 PR 中本机器人的评论。
 */
module.exports = async function postReleaseSummary({ github, context, core }) {
  // 沿用已有 PR 评论的隐藏标记，重跑时原地更新双端汇总。
  const marker = '<!-- cyxbs-android-release-artifacts -->';
  const repo = context.repo;
  const eventPr = context.payload.pull_request;
  const { data: pr } = await github.rest.pulls.get({ ...repo, pull_number: eventPr.number });
  // 旧提交或旧文案的运行不能覆盖当前 PR 的发版确认。
  if (pr.state !== 'open' || pr.head.sha !== eventPr.head.sha
      || pr.title !== eventPr.title || pr.body !== eventPr.body || pr.draft !== eventPr.draft) {
    core.info('PR 已关闭或内容已变化，跳过旧运行的发版确认。');
    return;
  }
  // 改为同步模式时覆盖原有发版评论，避免残留安装包链接造成误发。
  if (process.env.SYNC_ONLY === 'true') {
    const body = [marker, '## 仅同步代码 · sync-release', '',
      '审批通过并合入后，仅同步 develop 与 release 的提交记录。',
      '本次不打包、不发版、不提审，也不修改版本号。'].join('\n');
    return updateComment({ github, context }, marker, body);
  }
  const plan = JSON.parse(process.env.RELEASE_PLAN || 'null');
  const runUrl = `${context.serverUrl}/${repo.owner}/${repo.repo}/actions/runs/${context.runId}`;
  const checks = [];
  const entries = [];
  let hasApkDownload = false;
  if (plan?.android) {
    checks.push(
      ['Android 版本检查', process.env.ANDROID_VERSION_RESULT],
      ['Android ARM64 候选包和 UI 测试 APK 构建', process.env.ANDROID_BUILD_RESULT],
      ['Android ARM64 产物检查', process.env.ANDROID_ARTIFACT_RESULT],
      ['Android 更新、课表与日程测试', process.env.ANDROID_TEST_RESULT],
    );
    const artifacts = await github.paginate(github.rest.actions.listWorkflowRunArtifacts, {
      ...repo, run_id: context.runId, per_page: 100,
    });
    // 构建失败时可能没有大小输出，仍要展示已完成的检查和下载入口。
    const sizes = JSON.parse(process.env.ARTIFACT_SIZES || '{}');
    // 只展示本次运行仍可下载的附件，避免把上一次的结果当作当前候选。
    for (const [label, size, name] of [
      ['**Android ARM64 正式 APK（内部群测试用）**', sizes.apk, process.env.APK_ARTIFACT_NAME],
      ['Android UI 测试 APK（仅自动化测试用，保留一天）', sizes.ui_test, process.env.UI_TEST_ARTIFACT_NAME],
      ['Android ARM64 mapping 混淆文件', sizes.mapping, process.env.MAPPING_ARTIFACT_NAME],
      ['Android 路由表', sizes.app_nav, process.env.APP_NAV_ARTIFACT_NAME],
    ]) {
      const matches = artifacts.filter(item => name && item.name === name && !item.expired);
      const url = matches.length === 1 ? `${runUrl}/artifacts/${matches[0].id}` : null;
      // mapping 和 UI 测试附件可能单独存在，只有正式安装包的链接可用时才引导下载。
      if (name === process.env.APK_ARTIFACT_NAME && url) hasApkDownload = true;
      entries.push([label, size, name, url]);
    }
  }
  if (plan?.ios) {
    entries.push(['iOS Release 模拟器应用（含 Widget）', process.env.IOS_APP_SIZE]);
    checks.push(['iOS 模拟器构建、课表与日程测试', process.env.IOS_TEST_RESULT]);
    if (eventPr.head.ref === 'develop') {
      checks.push(['iOS 构建包复用检查', process.env.IOS_BUILD_REUSE_RESULT]);
    }
  }
  const statusLabels = {
    success: '✅ 通过', failure: '❌ 失败', cancelled: '⏹️ 已取消', skipped: '⏭️ 已跳过',
  };
  const lines = [marker, '## 发版候选确认', ''];
  // 联调 PR 的测试结果用于确认候选包，Check Merge Eligibility 会阻止合入。
  if (eventPr.head.ref === 'release-test') {
    lines.push('**此 PR 仅用于联调，禁止合入 release。**', '');
  }
  if (plan) {
    lines.push(checks.every(([, result]) => result === 'success')
      ? '**所选平台的自动检查已通过。**'
      : '**所选平台的自动检查尚未全部通过，请查看 CI 日志。**');
    lines.push('', `**发版 PR 标题** \`${eventPr.title}\``);
    // 重跑版本检查成功后没有冲突输出，原汇总评论会自动撤下这段提示。
    if (plan.android && process.env.ANDROID_VERSION_CONFLICT) {
      const { website, github: build, tag } = JSON.parse(process.env.ANDROID_VERSION_CONFLICT);
      const root = `${context.serverUrl}/${repo.owner}/${repo.repo}`;
      lines.push('', '### Android 构建号不一致', '',
        `官网当前为 **${website}**，[GitHub Release ${tag}](${root}/releases/tag/${tag}) 的构建号为 **${build}**。本次 Android 打包已停止。`);
      // 先恢复落后的一边。官网领先时，手动补传官网只会重复上传已经上线的包。
      const guide = `${root}/blob/${eventPr.head.sha}/.github/RELEASE_TROUBLESHOOTING.md`;
      if (website < build) {
        lines.push('请在上一版发版 PR 打开原运行并选择 **Re-run failed jobs**，恢复官网更新。',
          `[查看官网手动补传步骤](${guide}#android-官网手动补传)`);
      } else {
        lines.push('请打开对应官网版本的原发版运行，重跑 **Android / Publish Release**，补齐 GitHub Release。',
          `[查看 GitHub Release 恢复步骤](${guide}#github-release-发布中断)`);
      }
      lines.push('两边构建号一致后，重跑本 PR 的 **Android / Check Release Version**。');
    }

    // Android 标题与发布 tag 共用候选元数据，iOS 构建号取自实际分发的 Build。
    const androidTitle = process.env.ANDROID_RELEASE_TITLE
      ? `Android GitHub Release 标题 \`${process.env.ANDROID_RELEASE_TITLE}\``
      : `Android 版本 \`${plan.version}\``;
    const iosVersion = process.env.IOS_BUILD_NUMBER
      ? `${plan.version} (${process.env.IOS_BUILD_NUMBER})`
      : plan.version;
    const platformNotes = [[androidTitle, plan.android], [`iOS App Store 版本 \`${iosVersion}\``, plan.ios]];
    for (const [title, notes] of platformNotes) {
      if (!notes) continue;
      // 原样复述文案。用 Markdown 缩进代码块避免其中的 @ 和 Markdown 改变评论显示。
      lines.push('', `### ${title}`, '', ...notes.split(/\r?\n/).map(line => `    ${line}`));
    }
    // 归档成功只表示 Build 可供提审。外测可能还在申请、等待审核或已跳过。
    if (plan.ios && eventPr.head.ref === 'develop') {
      lines.push('', '### iOS 正式发版能否复用 TestFlight 包？', '');
      if (process.env.IOS_BUILD_REUSE_RESULT === 'success' && process.env.IOS_REBUILD_FROM) {
        const source = process.env.IOS_REBUILD_FROM;
        const reason = source === plan.version ? '当前提交没有可复用的日常包' : `develop 版本 ${source} 与目标版本不同`;
        lines.push(`${reason}。合入 release 后，Xcode Cloud 将按当前提交构建 **${plan.version}**，直接提交 App Store 审核，不申请外测。`);
      } else if (process.env.IOS_BUILD_REUSE_RESULT === 'success') {
        const dailyUrl = `${context.serverUrl}/${repo.owner}/${repo.repo}/actions/runs/${process.env.IOS_DAILY_RUN_ID}`;
        lines.push(`可以复用 **${iosVersion}**。外测开放后，在 **TestFlight → 掌上重邮** 安装，或在「之前的构建版本」中按编号选择。`,
          `暂时找不到这个包时，请查看 [develop 的外测任务](${dailyUrl}) 和 Apple 审核状态。`);
      } else {
        lines.push('尚未确认能否复用 TestFlight 包，请查看 `iOS / Check Release Build Reuse` 日志。');
      }
    } else if (plan.ios && eventPr.head.ref.startsWith('ios-fix/')) {
      lines.push('', '本次只补发 iOS。合入后 Xcode Cloud 按修复提交归档并直接送审，GitHub 同时将修复同步到 develop。审核通过后把 iOS 文案和 dSYM 补到原版本的 GitHub Release。');
    } else if (plan.ios) {
      lines.push('', '联调分支只跑 iOS 模拟器测试，不上传 TestFlight。');
    }
    lines.push('', '### 检查结果', '');
    for (const [label, result] of checks) {
      lines.push(`- ${label} ${statusLabels[result] || '状态未知'}`);
    }
    lines.push('', artifactTable(entries));
    if (plan.android && eventPr.head.ref === 'develop') {
      lines.push('', 'Android 正式版将在此 PR 合入 release 后上传。');
    }
    if (hasApkDownload) {
      lines.push('', '⚠️ **安装包仅供内部群测试，请勿外传，以免影响数据统计。**',
        '请直接下载表中的 ARM64 正式 APK（`.Apk`）。');
    }
  } else {
    lines.push('**发版标题或文案检查未通过，请查看 CI 日志。**');
  }
  lines.push('', `[查看本次 CI 检查和日志](${runUrl}) · 提交 \`${eventPr.head.sha.slice(0, 12)}\` · 第 ${process.env.GITHUB_RUN_ATTEMPT} 次运行`);
  await updateComment({ github, context }, marker, lines.join('\n'));
};
