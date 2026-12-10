import test from 'node:test';
import assert from 'node:assert/strict';
import { generateKeyPairSync } from 'node:crypto';
import worker, { constantTimeEqual } from '../index.js';
import { clearInstallationTokenCache } from '../../shared/github-app.js';
import {
  HttpError,
  MAX_BYTES,
  sanitizeMessage,
  validateDeleteBody,
  validatePath,
  validatePutBody
} from '../validation.js';

const { privateKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });
const privatePem = privateKey.export({ type: 'pkcs8', format: 'pem' });

const baseEnv = {
  SYNC_KEY: 'test-sync-key-0123456789abcdef',
  GITHUB_APP_ID: '123456',
  GITHUB_PRIVATE_KEY: privatePem,
  GITHUB_INSTALLATION_ID: '99',
  GITHUB_OWNER: 'RomanLyavin',
  GITHUB_REPO: 'online-challenges',
  SYNC_BRANCH: 'main'
};

const EMPTY_SHA = 'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855';

function b64(text) {
  return Buffer.from(text, 'utf8').toString('base64');
}

function request(path, init = {}, key = baseEnv.SYNC_KEY) {
  const headers = new Headers(init.headers || {});
  if (key !== null) headers.set('X-Sync-Key', key);
  if (init.body) headers.set('Content-Type', 'application/json');
  return new Request(`https://sync.test${path}`, { ...init, headers });
}

/** Подменяет GitHub: installation token и Contents API. */
function mockGithub(handler) {
  const calls = [];
  const original = globalThis.fetch;
  globalThis.fetch = async (url, init = {}) => {
    const href = String(url);
    const call = { url: href, method: init.method || 'GET', body: init.body };
    calls.push(call);
    if (href.endsWith('/access_tokens')) {
      return Response.json({
        token: 'ghs_test',
        expires_at: new Date(Date.now() + 3600_000).toISOString()
      });
    }
    const result = handler(call);
    if (result instanceof Response) return result;
    return Response.json(result ?? {}, { status: 200 });
  };
  return { calls, restore: () => { globalThis.fetch = original; } };
}

test.beforeEach(() => clearInstallationTokenCache());

test('health is public and does not need a key', async () => {
  const response = await worker.fetch(request('/health', {}, null), baseEnv);
  assert.equal(response.status, 200);
  assert.deepEqual(await response.json(), { ok: true, version: 1 });
});

test('requests without a valid key are rejected before GitHub', async () => {
  const { calls, restore } = mockGithub(() => ({}));
  try {
    const missing = await worker.fetch(request('/v1/file?path=data/catalog.json', {}, null), baseEnv);
    assert.equal(missing.status, 401);
    const wrong = await worker.fetch(request('/v1/file?path=data/catalog.json', {}, 'nope'), baseEnv);
    assert.equal(wrong.status, 401);
    assert.equal(calls.length, 0);
  } finally {
    restore();
  }
});

test('constant time compare checks length and content', () => {
  assert.equal(constantTimeEqual('abc', 'abc'), true);
  assert.equal(constantTimeEqual('abc', 'abd'), false);
  assert.equal(constantTimeEqual('abc', 'abcd'), false);
  assert.equal(constantTimeEqual('', ''), false);
});

test('path traversal and unknown paths are rejected', () => {
  assert.throws(() => validatePath('data/../../secrets.json'), HttpError);
  assert.throws(() => validatePath('/data/catalog.json'), HttpError);
  assert.throws(() => validatePath('data\\catalog.json'), HttpError);
  assert.throws(() => validatePath('src/Main.kt'), HttpError);
  assert.throws(() => validatePath('data/v2/challenges/2026-12-09.json/../x.json'), HttpError);
  assert.equal(validatePath('data/v2/index.json'), 'data/v2/index.json');
  assert.equal(validatePath('data/v2/challenges/2026-12-09.json'), 'data/v2/challenges/2026-12-09.json');
  assert.equal(validatePath('data/private/abc.enc'), 'data/private/abc.enc');
  assert.equal(validatePath('confirmations/u1/c1/photo.png'), 'confirmations/u1/c1/photo.png');
});

test('DELETE is limited to encrypted private bundles', () => {
  assert.throws(() => validateDeleteBody({ path: 'data/catalog.json' }), HttpError);
  assert.equal(validateDeleteBody({ path: 'data/private/abc.enc' }).path, 'data/private/abc.enc');
});

test('commit messages are sanitized and capped', () => {
  assert.equal(sanitizeMessage(' Sync\nfrom\u0000app '), 'Sync from app');
  assert.equal(sanitizeMessage(''), 'Sync from app');
  assert.equal(sanitizeMessage('x'.repeat(500)).length, 200);
});

test('PUT validates JSON root and media signatures', () => {
  assert.throws(
    () => validatePutBody({ path: 'data/catalog.json', contentBase64: b64('[]') }),
    /JSON root must be an object/
  );
  assert.throws(
    () => validatePutBody({ path: 'data/catalog.json', contentBase64: b64('not json') }),
    /valid JSON/
  );
  assert.throws(
    () => validatePutBody({
      path: 'confirmations/a/b/photo.png',
      contentBase64: b64('plain text')
    }),
    /does not match .png/
  );
  const png = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3, 4]);
  const parsed = validatePutBody({
    path: 'confirmations/a/b/photo.png',
    contentBase64: png.toString('base64')
  });
  assert.equal(parsed.path, 'confirmations/a/b/photo.png');
  assert.equal(parsed.bytes.length, png.length);
  assert.equal(MAX_BYTES, 50 * 1024 * 1024);
});

test('GET returns base64 content and sha from GitHub', async () => {
  const { restore } = mockGithub(() => ({
    type: 'file',
    sha: 'abc123',
    content: b64('{"items":[]}')
  }));
  try {
    const response = await worker.fetch(
      request('/v1/file?path=data/catalog.json'),
      baseEnv
    );
    assert.equal(response.status, 200);
    const body = await response.json();
    assert.equal(body.sha, 'abc123');
    assert.equal(Buffer.from(body.contentBase64, 'base64').toString(), '{"items":[]}');
  } finally {
    restore();
  }
});

test('GET returns 404 when GitHub has no such file', async () => {
  const { restore } = mockGithub(() => new Response('{"message":"Not Found"}', { status: 404 }));
  try {
    const response = await worker.fetch(request('/v1/file?path=data/standings.json'), baseEnv);
    assert.equal(response.status, 404);
  } finally {
    restore();
  }
});

test('PUT forwards content, branch and sha, then returns the new sha', async () => {
  const { calls, restore } = mockGithub((call) => {
    assert.equal(call.method, 'PUT');
    const payload = JSON.parse(call.body);
    assert.equal(payload.message, 'Sync catalog');
    assert.equal(payload.branch, 'main');
    assert.equal(payload.sha, 'b'.repeat(40));
    assert.equal(Buffer.from(payload.content, 'base64').toString(), '{"a":1}');
    return { content: { sha: 'new-sha' } };
  });
  try {
    const response = await worker.fetch(
      request('/v1/file', {
        method: 'PUT',
        body: JSON.stringify({
          path: 'data/catalog.json',
          contentBase64: b64('{"a":1}'),
          message: 'Sync catalog',
          sha: 'b'.repeat(40)
        })
      }),
      baseEnv
    );
    assert.equal(response.status, 200);
    assert.deepEqual(await response.json(), { sha: 'new-sha' });
    assert.equal(calls.filter((call) => call.method === 'PUT').length, 1);
  } finally {
    restore();
  }
});

test('PUT maps a GitHub conflict to 409 so the app can refresh', async () => {
  const { restore } = mockGithub(() =>
    new Response('{"message":"sha does not match"}', { status: 409 })
  );
  try {
    const response = await worker.fetch(
      request('/v1/file', {
        method: 'PUT',
        body: JSON.stringify({
          path: 'data/catalog.json',
          contentBase64: b64('{"a":2}'),
          sha: 'c'.repeat(40)
        })
      }),
      baseEnv
    );
    assert.equal(response.status, 409);
    assert.match((await response.json()).error, /changed on the server/);
  } finally {
    restore();
  }
});

test('DELETE asks GitHub for the current sha and reports missing files', async () => {
  let deleted = false;
  const { restore } = mockGithub((call) => {
    if (call.method === 'GET') {
      return { type: 'file', sha: 'cur', content: b64('x'.repeat(32)) };
    }
    const payload = JSON.parse(call.body);
    assert.equal(payload.sha, 'cur');
    deleted = true;
    return { content: null };
  });
  try {
    const response = await worker.fetch(
      request('/v1/file', {
        method: 'DELETE',
        body: JSON.stringify({ path: 'data/private/abc.enc' })
      }),
      baseEnv
    );
    assert.equal(response.status, 200);
    assert.deepEqual(await response.json(), { deleted: true });
    assert.equal(deleted, true);
  } finally {
    restore();
  }
});

test('rate limiter rejects with 429 when the binding says no', async () => {
  const { calls, restore } = mockGithub(() => ({ type: 'file', sha: 'a', content: b64('{}') }));
  const env = {
    ...baseEnv,
    SYNC_RATE_LIMITER: { limit: async () => ({ success: false }) }
  };
  try {
    const response = await worker.fetch(request('/v1/file?path=data/catalog.json'), env);
    assert.equal(response.status, 429);
    assert.equal(calls.length, 0);
  } finally {
    restore();
  }
});

test('CORS is echoed only for allowed origins', async () => {
  const allowed = await worker.fetch(
    new Request('https://sync.test/health', { headers: { Origin: 'http://localhost:5173' } }),
    baseEnv
  );
  assert.equal(allowed.headers.get('Access-Control-Allow-Origin'), 'http://localhost:5173');

  const denied = await worker.fetch(
    new Request('https://sync.test/health', { headers: { Origin: 'https://evil.example' } }),
    baseEnv
  );
  assert.equal(denied.headers.get('Access-Control-Allow-Origin'), null);
});
