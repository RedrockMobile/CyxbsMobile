const { sign } = require('node:crypto');

const apiOrigin = 'https://api.appstoreconnect.apple.com';
const bundleId = 'com.mredrock.cyxbs';

/** 读取必填的 GitHub Actions 变量，缺少配置时只显示变量名。 */
function required(name) {
  const value = process.env[name];
  if (!value) throw new Error(`缺少 ${name}，请检查 iOS 发版的 GitHub 配置。`);
  return value;
}

/** 每次请求签发短期令牌，长时间轮询时也能使用有效令牌。 */
function token() {
  const encode = value => Buffer.from(JSON.stringify(value)).toString('base64url');
  const iat = Math.floor(Date.now() / 1000);
  const header = encode({ alg: 'ES256', kid: required('ASC_KEY_ID'), typ: 'JWT' });
  // Apple 要求个人密钥使用固定的 sub，不附带团队密钥的 iss。
  const claims = encode({ sub: 'user', iat, exp: iat + 600, aud: 'appstoreconnect-v1' });
  const data = `${header}.${claims}`;
  const signature = sign('sha256', Buffer.from(data), {
    key: required('ASC_PRIVATE_KEY'),
    dsaEncoding: 'ieee-p1363',
  });
  return `${data}.${signature.toString('base64url')}`;
}

/** 将 Apple 错误及其关联原因整理为单行日志，只保留错误码、字段位置和说明。 */
function describeError(error) {
  const field = error.source?.pointer || error.source?.parameter;
  const summary = [error.code, field, error.detail || error.title].filter(Boolean).join(' ');
  // 提审 409 的外层往往只有笼统提示，具体缺失字段在按资源路径分组的关联错误中。
  const related = Object.values(error.meta?.associatedErrors ?? {}).flat();
  return [summary, ...related.map(describeError)].filter(Boolean).join(' / ');
}

/** 调用 App Store Connect API，支持分页 URL，凭据只发送给 Apple API。 */
async function request(path, body, method = body ? 'POST' : 'GET') {
  const url = new URL(path, apiOrigin);
  if (url.origin !== apiOrigin) throw new Error('App Store Connect 返回了非预期的 API 地址。');
  const response = await fetch(url, {
    method,
    headers: { Authorization: `Bearer ${token()}`, 'Content-Type': 'application/json' },
    body: body && JSON.stringify(body),
    redirect: 'error',
    signal: AbortSignal.timeout(30_000),
  });
  if (!response.ok) {
    const { errors } = await response.json().catch(() => ({}));
    // 避免 Apple 返回的多行文案被 GitHub Actions 当成独立的工作流指令。
    const detail = errors?.map(describeError).filter(Boolean).join(' / ').replace(/[\r\n]+/g, ' ');
    throw new Error(`${method} ${url.pathname} 返回 HTTP ${response.status}${detail ? `：${detail}` : ''}`);
  }
  // 添加测试组构建或绑定正式版本时，Apple 可以成功返回空响应。
  if (response.status === 204) return;
  return response.json();
}

module.exports = { bundleId, request, required };
