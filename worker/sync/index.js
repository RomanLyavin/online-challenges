// Worker синхронизации: проксирует GitHub Contents API для Android-приложения.
// Приложение не хранит GitHub-токен: сюда приходит только X-Sync-Key.
import { bytesToBase64, clearInstallationTokenCache, installationToken } from '../shared/github-app.js';
import {
  HttpError,
  validateDeleteBody,
  validatePath,
  validatePutBody
} from './validation.js';

const API_VERSION = '2022-11-28';
const USER_AGENT = 'OnlineChallenges-Sync-Worker';
const LOCAL_ORIGIN = /^https?:\/\/(localhost|127\.0\.0\.1)(:\d+)?$/;

function json(body, status = 200, extra = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': 'no-store',
      ...extra
    }
  });
}

function corsHeaders(request, env) {
  const origin = request.headers.get('Origin') || '';
  const allowed = String(env.ALLOWED_ORIGIN || '').trim();
  if (!origin) return {};
  if ((allowed && origin === allowed) || LOCAL_ORIGIN.test(origin)) {
    return {
      'Access-Control-Allow-Origin': origin,
      'Access-Control-Allow-Methods': 'GET, PUT, DELETE, OPTIONS',
      'Access-Control-Allow-Headers': 'Content-Type, X-Sync-Key',
      'Access-Control-Max-Age': '86400',
      Vary: 'Origin'
    };
  }
  return {};
}

function withCors(response, request, env) {
  const headers = new Headers(response.headers);
  for (const [name, value] of Object.entries(corsHeaders(request, env))) {
    headers.set(name, value);
  }
  return new Response(response.body, { status: response.status, headers });
}

/** Сравнение без раннего выхода: длина ответа не зависит от совпадения. */
export function constantTimeEqual(left, right) {
  const a = new TextEncoder().encode(String(left || ''));
  const b = new TextEncoder().encode(String(right || ''));
  let diff = a.length ^ b.length;
  const size = Math.max(a.length, b.length, 1);
  for (let index = 0; index < size; index += 1) {
    diff |= (a[index] ?? 0) ^ (b[index] ?? 0);
  }
  return diff === 0 && a.length > 0;
}

function authorize(request, env) {
  const expected = String(env.SYNC_KEY || '');
  if (!expected) throw new HttpError(500, 'SYNC_KEY is not configured');
  const provided = request.headers.get('X-Sync-Key') || '';
  if (!constantTimeEqual(provided, expected)) {
    throw new HttpError(401, 'Invalid sync key');
  }
}

async function rateLimit(env, binding, key) {
  const limiter = env[binding];
  if (!limiter || typeof limiter.limit !== 'function') return;
  const result = await limiter.limit({ key });
  if (!result?.success) throw new HttpError(429, 'Too many sync requests');
}

function repository(env) {
  return {
    owner: String(env.GITHUB_OWNER || 'RomanLyavin'),
    repo: String(env.GITHUB_REPO || 'online-challenges'),
    branch: String(env.SYNC_BRANCH || 'main')
  };
}

function contentUrl(meta, path) {
  const encoded = path.split('/').map(encodeURIComponent).join('/');
  return `https://api.github.com/repos/${encodeURIComponent(meta.owner)}/${encodeURIComponent(
    meta.repo
  )}/contents/${encoded}`;
}

async function githubCall(env, meta, path, token, init = {}, query = '') {
  const url = contentUrl(meta, path) + query;
  const send = (bearer) => fetch(url, {
    ...init,
    headers: {
      Authorization: `Bearer ${bearer}`,
      Accept: 'application/vnd.github+json',
      'X-GitHub-Api-Version': API_VERSION,
      'User-Agent': USER_AGENT,
      ...(init.headers || {})
    }
  });
  let response = await send(token);
  if (response.status === 401) {
    // Installation token мог истечь между кэшированием и запросом.
    clearInstallationTokenCache();
    response = await send(await installationToken(env));
  }
  return response;
}

async function readFile(env, meta, token, path) {
  const response = await githubCall(
    env,
    meta,
    path,
    token,
    { method: 'GET' },
    `?ref=${encodeURIComponent(meta.branch)}`
  );
  if (response.status === 404) return null;
  const body = await response.text();
  if (!response.ok) throw new HttpError(502, `GitHub read failed (${response.status})`);
  const data = JSON.parse(body);
  if (data.type !== 'file' || typeof data.content !== 'string') return null;
  return {
    contentBase64: data.content.replace(/\s/g, ''),
    sha: String(data.sha || '')
  };
}

function githubMessage(response, body) {
  try {
    return String(JSON.parse(body)?.message || '');
  } catch {
    return '';
  }
}

async function handleGet(env, meta, token, url) {
  const path = validatePath(url.searchParams.get('path'), 'GET');
  const file = await readFile(env, meta, token, path);
  if (!file) throw new HttpError(404, 'File not found');
  return json(file);
}

async function handlePut(env, meta, token, request) {
  const body = await request.json().catch(() => {
    throw new HttpError(400, 'JSON body is required');
  });
  const parsed = validatePutBody(body);
  const payload = {
    message: parsed.message,
    content: bytesToBase64(parsed.bytes),
    branch: meta.branch
  };
  if (parsed.sha) payload.sha = parsed.sha;

  const response = await githubCall(env, meta, parsed.path, token, {
    method: 'PUT',
    body: JSON.stringify(payload),
    headers: { 'Content-Type': 'application/json; charset=utf-8' }
  });
  const text = await response.text();
  if (response.ok) {
    const data = JSON.parse(text);
    return json({ sha: String(data?.content?.sha || '') });
  }
  if (response.status === 409 || response.status === 422) {
    const detail = githubMessage(response, text);
    if (/sha/i.test(detail)) {
      throw new HttpError(409, 'File changed on the server. Refresh and retry.');
    }
    throw new HttpError(422, 'GitHub rejected the update');
  }
  if (response.status === 404) {
    throw new HttpError(404, 'Repository or branch not found');
  }
  throw new HttpError(502, `GitHub write failed (${response.status})`);
}

async function handleDelete(env, meta, token, request) {
  const body = await request.json().catch(() => {
    throw new HttpError(400, 'JSON body is required');
  });
  const parsed = validateDeleteBody(body);
  const file = await readFile(env, meta, token, parsed.path);
  if (!file) return json({ deleted: false });
  const response = await githubCall(env, meta, parsed.path, token, {
    method: 'DELETE',
    body: JSON.stringify({
      message: parsed.message,
      sha: file.sha,
      branch: meta.branch
    }),
    headers: { 'Content-Type': 'application/json; charset=utf-8' }
  });
  const text = await response.text();
  if (response.ok) return json({ deleted: true });
  if (response.status === 404) return json({ deleted: false });
  throw new HttpError(502, `GitHub delete failed (${response.status})`);
}

export default {
  async fetch(request, env) {
    if (request.method === 'OPTIONS') {
      return withCors(new Response(null, { status: 204 }), request, env);
    }
    const url = new URL(request.url);
    try {
      if (url.pathname === '/health' && request.method === 'GET') {
        return withCors(json({ ok: true, version: 1 }), request, env);
      }
      if (!url.pathname.startsWith('/v1/file')) {
        throw new HttpError(404, 'Not found');
      }
      authorize(request, env);
      const meta = repository(env);
      await rateLimit(env, 'SYNC_RATE_LIMITER', `sync:${meta.branch}`);
      const token = await installationToken(env);

      if (request.method === 'GET') {
        return withCors(await handleGet(env, meta, token, url), request, env);
      }
      if (request.method === 'PUT') {
        return withCors(await handlePut(env, meta, token, request), request, env);
      }
      if (request.method === 'DELETE') {
        await rateLimit(env, 'SYNC_DELETE_LIMITER', `delete:${meta.branch}`);
        return withCors(await handleDelete(env, meta, token, request), request, env);
      }
      throw new HttpError(405, 'Method not allowed');
    } catch (error) {
      const known = error instanceof HttpError;
      const status = known ? error.status : Number(error?.status) || 500;
      // Не логируем тела запросов, ключи и токены.
      console.error('Sync request failed', { status, name: error?.name });
      const message = status >= 500 ? 'Internal sync error' : error.message;
      return withCors(json({ error: message }, status), request, env);
    }
  }
};
