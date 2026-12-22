const { test } = require('node:test');
const assert = require('node:assert/strict');
const { generateKeyPairSync } = require('node:crypto');
const { request } = require('./app_store_connect.cjs');

/** 在进程内模拟 Apple 返回失败，使用临时密钥，禁止发出真实提审请求。 */
function mockFailure(t, response) {
  const { privateKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
  const env = process.env;
  t.after(() => { process.env = env; });
  process.env = { ASC_KEY_ID: 'test', ASC_PRIVATE_KEY: privateKey.export({ type: 'pkcs8', format: 'pem' }) };
  t.mock.method(global, 'fetch', async () => response);
}

test('提审 409 显示年龄分级缺失字段及其他关联错误，不输出请求和无关元数据', async t => {
  mockFailure(t, Response.json({ errors: [{
    detail: 'This resource cannot be reviewed, please check associated errors to see why.',
    meta: {
      unrelated: 'private-metadata',
      associatedErrors: {
        '/v1/ageRatingDeclarations/rating': [{
          code: 'ENTITY_ERROR.ATTRIBUTE.REQUIRED',
          detail: "You must provide a value for the attribute 'socialMedia' with this request",
          source: { pointer: '/data/attributes/socialMedia' },
        }],
        '/v1/appStoreVersions/version': [{ title: 'Missing version information' }],
      },
    },
  }] }, { status: 409 }));

  await assert.rejects(request('/v1/reviewSubmissionItems', { data: 'private-body' }), error => {
    assert.match(error.message, /^POST \/v1\/reviewSubmissionItems 返回 HTTP 409：This resource cannot be reviewed/);
    assert.ok(error.message.includes('ENTITY_ERROR.ATTRIBUTE.REQUIRED'));
    assert.ok(error.message.includes('/data/attributes/socialMedia'));
    assert.ok(error.message.includes("You must provide a value for the attribute 'socialMedia'"));
    assert.ok(error.message.includes('Missing version information'));
    assert.doesNotMatch(error.message, /private-body|private-metadata|Bearer/);
    return true;
  });
});

test('普通错误合并换行并保留多条原因，缺少详情时回退到标题', async t => {
  mockFailure(t, Response.json({ errors: [
    { detail: '外测额度已用完\r\n请稍后再试' }, { title: '无法分发' },
  ] }, { status: 409 }));
  await assert.rejects(request('/v1/builds'), { message: 'GET /v1/builds 返回 HTTP 409：外测额度已用完 请稍后再试 / 无法分发' });
});

test('非 JSON 响应只记录请求路径和状态码', async t => {
  mockFailure(t, new Response('Gateway failure', { status: 502 }));
  await assert.rejects(request('/v1/builds?filter=private'), { message: 'GET /v1/builds 返回 HTTP 502' });
});
