// Общий код GitHub App: JWT и разбор приватного ключа.
// Используется Worker'ами bug-report и sync.

export function bytesToBase64(bytes) {
  const chunkSize = 0x8000;
  let binary = '';
  for (let index = 0; index < bytes.length; index += chunkSize) {
    binary += String.fromCharCode(...bytes.subarray(index, index + chunkSize));
  }
  return btoa(binary);
}

// JWT signature is raw bytes: TextEncoder-based encoding turns it into "12,34,...".
export function bytesToBase64Url(bytes) {
  return bytesToBase64(bytes)
    .replace(/\+/g, '-')
    .replace(/\//g, '_')
    .replace(/=+$/, '');
}

export function base64UrlEncode(input) {
  return bytesToBase64Url(new TextEncoder().encode(input));
}

export function privateKeyDer(env) {
  let pem = String(env.GITHUB_PRIVATE_KEY || '').replace(/\\n/g, '\n').trim();
  if ((pem.startsWith('"') && pem.endsWith('"')) || (pem.startsWith("'") && pem.endsWith("'"))) {
    pem = pem.slice(1, -1).trim();
  }
  if (!pem.includes('BEGIN PRIVATE KEY')) {
    throw new Error('GITHUB_PRIVATE_KEY must be an unencrypted PKCS8 PEM');
  }
  const base64 = pem
    .replace(/-----BEGIN PRIVATE KEY-----/g, '')
    .replace(/-----END PRIVATE KEY-----/g, '')
    .replace(/\s/g, '');
  const binary = atob(base64);
  return Uint8Array.from(binary, (char) => char.charCodeAt(0));
}

function jwtIssuer(env) {
  return String(env.GITHUB_CLIENT_ID || env.GITHUB_APP_ID || '').trim();
}

export async function appJwt(env, nowMs = Date.now()) {
  const issuer = jwtIssuer(env);
  if (!issuer) {
    throw new Error('GITHUB_CLIENT_ID or GITHUB_APP_ID is not configured');
  }
  const key = await crypto.subtle.importKey(
    'pkcs8',
    privateKeyDer(env),
    { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' },
    false,
    ['sign']
  );
  const seconds = Math.floor(nowMs / 1000);
  const header = base64UrlEncode(JSON.stringify({ alg: 'RS256', typ: 'JWT' }));
  const payload = base64UrlEncode(JSON.stringify({
    iat: seconds - 60,
    exp: seconds + 600,
    iss: issuer
  }));
  const unsigned = `${header}.${payload}`;
  const signature = await crypto.subtle.sign(
    'RSASSA-PKCS1-v1_5',
    key,
    new TextEncoder().encode(unsigned)
  );
  return `${unsigned}.${bytesToBase64Url(new Uint8Array(signature))}`;
}

export function githubError(status, body) {
  const error = new Error(`GitHub API ${status}: ${String(body || '').slice(0, 300)}`);
  error.status = status;
  return error;
}

/** Запрос к GitHub API от имени GitHub App (JWT на уровне приложения). */
export async function githubAppFetch(path, jwt, init = {}) {
  const response = await fetch(`https://api.github.com${path}`, {
    ...init,
    headers: {
      Authorization: `Bearer ${jwt}`,
      Accept: 'application/vnd.github+json',
      'X-GitHub-Api-Version': '2022-11-28',
      'User-Agent': 'OnlineChallenges-Worker',
      ...(init.headers || {})
    }
  });
  return response;
}

let cachedInstallation = null;

/** Installation token кэшируется в памяти изолята; GitHub выдаёт его на час. */
export async function installationToken(env, nowMs = Date.now()) {
  if (
    cachedInstallation &&
    cachedInstallation.appId === String(env.GITHUB_APP_ID || env.GITHUB_CLIENT_ID || '') &&
    cachedInstallation.expiresAt > nowMs + 60_000
  ) {
    return cachedInstallation.token;
  }
  const jwt = await appJwt(env, nowMs);
  let id = String(env.GITHUB_INSTALLATION_ID || '').trim();
  if (!id) {
    const response = await githubAppFetch('/app/installations', jwt);
    if (!response.ok) throw githubError(response.status, await response.text());
    const installations = await response.json();
    if (!Array.isArray(installations) || installations.length !== 1) {
      throw new Error('Set GITHUB_INSTALLATION_ID when several installations exist');
    }
    id = String(installations[0].id);
  }
  const response = await githubAppFetch(
    `/app/installations/${encodeURIComponent(id)}/access_tokens`,
    jwt,
    { method: 'POST', body: '{}' }
  );
  if (!response.ok) throw githubError(response.status, await response.text());
  const data = await response.json();
  if (!data.token) throw new Error('GitHub did not return an installation token');
  cachedInstallation = {
    token: data.token,
    appId: String(env.GITHUB_APP_ID || env.GITHUB_CLIENT_ID || ''),
    expiresAt: Date.parse(data.expires_at || '') || nowMs + 50 * 60_000
  };
  return data.token;
}

export function clearInstallationTokenCache() {
  cachedInstallation = null;
}
