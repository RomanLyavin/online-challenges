import { commitAttachments, createIssue, installationToken, updateIssueBody } from './github.js';
import {
  HttpError,
  buildIssueBody,
  issueTitle,
  parseBugReportRequest
} from './validation.js';

function json(body, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json; charset=utf-8' }
  });
}

function allowedOrigin(request, env) {
  const origin = request.headers.get('Origin') || '';
  const configured = String(env.ALLOWED_ORIGIN || '').trim();
  if (!origin) return configured || '*';
  if (configured && origin === configured) return origin;
  if (/^https?:\/\/(localhost|127\.0\.0\.1)(:\d+)?$/.test(origin)) return origin;
  return configured || 'https://romanlyavin.github.io';
}

function withCors(response, request, env) {
  const headers = new Headers(response.headers);
  headers.set('Access-Control-Allow-Origin', allowedOrigin(request, env));
  headers.set('Access-Control-Allow-Methods', 'POST, OPTIONS');
  headers.set('Access-Control-Allow-Headers', 'Content-Type, X-App-Key');
  headers.set('Vary', 'Origin');
  return new Response(response.body, { status: response.status, headers });
}

function constantTimeEqual(left, right) {
  const a = new TextEncoder().encode(String(left || ''));
  const b = new TextEncoder().encode(String(right || ''));
  let diff = a.length ^ b.length;
  const size = Math.max(a.length, b.length, 1);
  for (let index = 0; index < size; index += 1) diff |= (a[index] ?? 0) ^ (b[index] ?? 0);
  return diff === 0 && a.length > 0;
}

async function rateLimit(env, request) {
  const limiter = env.BUG_REPORT_RATE_LIMITER;
  if (!limiter || typeof limiter.limit !== 'function') return;
  const ip = request.headers.get('CF-Connecting-IP') || 'unknown';
  const result = await limiter.limit({ key: `bug-report:${ip}` });
  if (!result?.success) throw new HttpError(429, 'Too many bug reports');
}

function authorize(request, env) {
  const expected = String(env.BUG_REPORT_KEY || '').trim();
  if (!expected) return;
  const provided = request.headers.get('X-App-Key') || '';
  if (!constantTimeEqual(provided, expected)) {
    throw new HttpError(401, 'Invalid app key');
  }
}

export default {
  async fetch(request, env) {
    if (request.method === 'OPTIONS') {
      return withCors(new Response(null, { status: 204 }), request, env);
    }
    if (request.method !== 'POST') {
      return withCors(json({ ok: false, error: 'POST is required' }, 405), request, env);
    }
    try {
      authorize(request, env);
      await rateLimit(env, request);
      const report = await parseBugReportRequest(request);
      const token = await installationToken(env);
      const issue = await createIssue(
        token,
        env,
        issueTitle(report),
        buildIssueBody(report)
      );
      const links = await commitAttachments(token, env, issue.number, report.files);
      await updateIssueBody(token, env, issue.number, buildIssueBody(report, links));
      return withCors(json({
        ok: true,
        issueNumber: issue.number,
        issueUrl: issue.html_url
      }, 201), request, env);
    } catch (error) {
      // Never log env values, tokens, private keys or user content.
      console.error('Bug report failed', {
        name: error?.name,
        message: error?.message
      });
      const knownError = error instanceof HttpError;
      const status = knownError ? error.status : 500;
      const message = knownError ? error.message : 'Internal bug-report error';
      return withCors(json({ ok: false, error: message }, status), request, env);
    }
  }
};
