import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash, generateKeyPairSync, verify } from 'node:crypto';
import worker from '../index.js';
import { appJwt, publicKeyFingerprintBase64 } from '../github.js';
import {
  ALLOWED_EXTENSIONS,
  HttpError,
  MAX_TOTAL_BYTES,
  buildIssueBody,
  issueTitle,
  parseBugReportRequest,
  safeFileName,
  validateReport
} from '../validation.js';
import { ISSUE_TEXTS } from '../texts.js';

const { privateKey, publicKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });
const privatePem = privateKey.export({ type: 'pkcs8', format: 'pem' });

function report(overrides = {}) {
  return {
    comment: 'Шаги не посчитались после полуночи',
    email: 'user@example.com',
    client: 'android',
    version: '1.6.7',
    mode: 'challenge',
    settings: { theme: 'dark', signedIn: true },
    files: [{ name: 'screen.png', bytes: new Uint8Array([1, 2, 3]) }],
    ...overrides
  };
}

function multipart(overrides = {}) {
  const form = new FormData();
  form.append('comment', overrides.comment ?? 'Шаги не посчитались');
  form.append('email', overrides.email ?? 'user@example.com');
  form.append('client', overrides.client ?? 'web');
  form.append('version', overrides.version ?? '1.6.7');
  form.append('mode', overrides.mode ?? 'about');
  form.append('settings', JSON.stringify(overrides.settings ?? { theme: 'light' }));
  const files = overrides.files ?? [{ name: 'screen.png', bytes: new Uint8Array([1, 2]) }];
  files.forEach((file) => {
    form.append('files', new File([file.bytes], file.name));
  });
  return new Request('https://example.test/', { method: 'POST', body: form });
}

test('issue labels contain only allowed characters and warn about publicity', () => {
  for (const [key, value] of Object.entries(ISSUE_TEXTS)) {
    for (const char of value) {
      const code = char.codePointAt(0);
      const allowed = code === 0x20 || code === 0x2c || code === 0x2d || code === 0x2e ||
        code === 0x3a || code === 0x5f ||
        (code >= 0x30 && code <= 0x39) ||
        (code >= 0x41 && code <= 0x5a) || (code >= 0x61 && code <= 0x7a) ||
        (code >= 0x0400 && code <= 0x04ff);
      assert.ok(allowed, `${key}: unexpected code point 0x${code.toString(16)}`);
    }
  }
  assert.match(ISSUE_TEXTS.publicNotice, /публичном issue/);
});

test('valid report produces an issue with metadata, warning and attachment link', () => {
  validateReport(report());
  const body = buildIssueBody(report(), [
    {
      url: 'https://github.com/RomanLyavin/online-challenges/blob/bug-reports/reports/7/01-screen.png',
      bytes: 3
    }
  ]);
  assert.ok(body.includes('Шаги не посчитались после полуночи'));
  assert.ok(body.includes('user@example.com'));
  assert.ok(body.includes('1.6.7'));
  assert.ok(body.includes('"signedIn":true'));
  assert.ok(body.includes(ISSUE_TEXTS.publicNotice));
  assert.ok(body.includes('01-screen.png'));
  assert.ok(body.includes(ISSUE_TEXTS.fileStorage));
  assert.ok(issueTitle(report()).startsWith(ISSUE_TEXTS.title));
});

test('wrong extension, invalid email and missing files are rejected', () => {
  assert.throws(
    () => validateReport(report({ files: [{ name: 'notes.pdf', bytes: new Uint8Array(1) }] })),
    (error) => error instanceof HttpError && error.status === 400
  );
  assert.throws(
    () => validateReport(report({ email: 'not-an-email' })),
    (error) => error instanceof HttpError && error.status === 400
  );
  assert.throws(
    () => validateReport(report({ files: [] })),
    (error) => error instanceof HttpError && error.status === 400
  );
});

test('exactly 10 MB passes and one byte more is rejected', () => {
  validateReport(report({
    files: [{ name: 'big.log', bytes: { byteLength: MAX_TOTAL_BYTES } }]
  }));
  assert.throws(
    () => validateReport(report({
      files: [{ name: 'big.log', bytes: { byteLength: MAX_TOTAL_BYTES + 1 } }]
    })),
    (error) => error instanceof HttpError && error.status === 413
  );
  assert.equal(ALLOWED_EXTENSIONS.has('webp'), true);
  assert.equal(ALLOWED_EXTENSIONS.has('gpx'), false);
});

test('file names are sanitized before being committed', () => {
  assert.equal(safeFileName('C:\\fake\\screen.png', 0), '01-screen.png');
  assert.equal(safeFileName('../bad name.txt', 9), '10-bad_name.txt');
});

test('multipart parser reads fields and files', async () => {
  const parsed = await parseBugReportRequest(multipart());
  assert.equal(parsed.comment, 'Шаги не посчитались');
  assert.equal(parsed.email, 'user@example.com');
  assert.equal(parsed.files.length, 1);
  assert.equal(parsed.files[0].name, 'screen.png');
  assert.equal(parsed.files[0].bytes.byteLength, 2);
});

test('JWT is RS256, prefers client ID and signature verifies with the public key', async () => {
  const env = {
    GITHUB_CLIENT_ID: 'Iv1.abc123',
    GITHUB_APP_ID: '123456',
    GITHUB_PRIVATE_KEY: privatePem
  };
  const jwt = await appJwt(env, Date.UTC(2026, 10, 29, 12, 0, 0));
  const [header, payload, signature] = jwt.split('.');
  assert.equal(JSON.parse(Buffer.from(header, 'base64url').toString()).alg, 'RS256');
  assert.equal(JSON.parse(Buffer.from(payload, 'base64url').toString()).iss, 'Iv1.abc123');
  assert.equal(verify(
    'RSA-SHA256',
    Buffer.from(`${header}.${payload}`),
    publicKey,
    Buffer.from(signature, 'base64url')
  ), true);
});

test('JWT accepts a quoted one-line key and fingerprint matches GitHub SPKI', async () => {
  const oneLine = `"${privatePem.replace(/\r?\n/g, '\\n')}"`;
  const jwt = await appJwt({ GITHUB_APP_ID: '123456', GITHUB_PRIVATE_KEY: oneLine });
  assert.equal(jwt.split('.').length, 3);
  const expected = createHash('sha256')
    .update(publicKey.export({ type: 'spki', format: 'der' }))
    .digest('base64');
  assert.equal(await publicKeyFingerprintBase64({ GITHUB_PRIVATE_KEY: privatePem }), expected);
});

test('OPTIONS and invalid POST requests answer without calling GitHub', async () => {
  const options = await worker.fetch(new Request('https://example.test/', { method: 'OPTIONS' }), {});
  assert.equal(options.status, 204);
  assert.equal(options.headers.get('Access-Control-Allow-Origin'), '*');

  const noFiles = await worker.fetch(multipart({ files: [] }), {});
  assert.equal(noFiles.status, 400);
  assert.match((await noFiles.json()).error, /screenshot or log file/);

  const badType = await worker.fetch(
    new Request('https://example.test/', { method: 'POST', body: 'comment=test' }),
    {}
  );
  assert.equal(badType.status, 415);
});

test('full flow creates issue, commits attachment and links it in the issue', async () => {
  const calls = [];
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async (url, init) => {
    const path = String(url).replace('https://api.github.com', '');
    const method = init?.method || 'GET';
    calls.push({ path, method });
    const reply = (body, status = 200) => new Response(JSON.stringify(body), {
      status,
      headers: { 'Content-Type': 'application/json' }
    });
    if (method === 'POST' && path === '/app/installations/42/access_tokens') {
      return reply({ token: 'test-token' });
    }
    if (method === 'POST' && path === '/repos/RomanLyavin/online-challenges/issues') {
      return reply({
        number: 7,
        html_url: 'https://github.com/RomanLyavin/online-challenges/issues/7'
      }, 201);
    }
    if (method === 'GET' && path.endsWith('/git/ref/heads/bug-reports')) {
      return reply({ object: { sha: 'base-commit' } });
    }
    if (method === 'GET' && path.endsWith('/git/commits/base-commit')) {
      return reply({ tree: { sha: 'base-tree' } });
    }
    if (method === 'POST' && path.endsWith('/git/blobs')) return reply({ sha: 'blob-sha' }, 201);
    if (method === 'POST' && path.endsWith('/git/trees')) return reply({ sha: 'new-tree' }, 201);
    if (method === 'POST' && path.endsWith('/git/commits')) return reply({ sha: 'new-commit' }, 201);
    if (method === 'PATCH' && path.endsWith('/git/refs/heads/bug-reports')) {
      return reply({ object: { sha: 'new-commit' } });
    }
    if (method === 'PATCH' && path.endsWith('/issues/7')) return reply({ number: 7 });
    throw new Error(`Unexpected GitHub call: ${method} ${path}`);
  };
  try {
    const env = {
      GITHUB_CLIENT_ID: 'Iv1.abc123',
      GITHUB_APP_ID: '123456',
      GITHUB_INSTALLATION_ID: '42',
      GITHUB_PRIVATE_KEY: privatePem
    };
    const response = await worker.fetch(multipart(), env);
    assert.equal(response.status, 201);
    const payload = await response.json();
    assert.equal(payload.issueNumber, 7);
    assert.equal(payload.issueUrl, 'https://github.com/RomanLyavin/online-challenges/issues/7');
    assert.ok(calls.some((call) => call.path.endsWith('/git/blobs')));
    const patch = calls.find((call) => call.path.endsWith('/issues/7'));
    assert.equal(patch.method, 'PATCH');
  } finally {
    globalThis.fetch = originalFetch;
  }
});
