// @ts-nocheck
// Supabase Edge Function для баг-репортов (замена Cloudflare Worker,
// который недоступен из России). Секреты GitHub App хранятся в Supabase Secrets:
// GITHUB_APP_ID (или GITHUB_CLIENT_ID), GITHUB_INSTALLATION_ID, GITHUB_PRIVATE_KEY,
// опционально GITHUB_OWNER, GITHUB_REPO, BUG_REPORT_BRANCH, ALLOWED_ORIGIN.

const MAX_TOTAL_BYTES = 10 * 1024 * 1024
const MAX_FILES = 10
const ALLOWED_EXTENSIONS = new Set(['png', 'jpg', 'jpeg', 'webp', 'txt', 'log', 'json'])
const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/

class HttpError extends Error {
  constructor(status, message) {
    super(message)
    this.status = status
  }
}

function env(name, fallback = '') {
  return String(Deno.env.get(name) || fallback).trim()
}

function fileExtension(name) {
  const value = String(name || '')
  const index = value.lastIndexOf('.')
  return index < 0 ? '' : value.slice(index + 1).toLowerCase()
}

function safeFileName(name, index) {
  const cleaned = String(name || '')
    .replace(/\\/g, '/')
    .split('/')
    .pop()
    .replace(/[\u0000-\u001f<>:"|?*`]/g, '_')
    .replace(/\s+/g, '_')
    .slice(0, 100)
  const extension = fileExtension(cleaned)
  const fallback = ALLOWED_EXTENSIONS.has(extension) ? `attachment.${extension}` : 'attachment.txt'
  return `${String(index + 1).padStart(2, '0')}-${cleaned || fallback}`
}

function startsWith(bytes, signature) {
  if (bytes.length < signature.length) return false
  return signature.every((value, index) => bytes[index] === value)
}

function validateSignature(name, bytes) {
  const ext = fileExtension(name)
  if (ext === 'jpg' || ext === 'jpeg') {
    if (!startsWith(bytes, [0xff, 0xd8, 0xff])) throw new HttpError(400, 'File content does not match .jpg')
  } else if (ext === 'png') {
    if (!startsWith(bytes, [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])) {
      throw new HttpError(400, 'File content does not match .png')
    }
  } else if (ext === 'webp') {
    const hasAscii = (offset, text) => {
      if (bytes.length < offset + text.length) return false
      for (let i = 0; i < text.length; i += 1) if (bytes[offset + i] !== text.charCodeAt(i)) return false
      return true
    }
    if (!hasAscii(0, 'RIFF') || !hasAscii(8, 'WEBP')) throw new HttpError(400, 'File content does not match .webp')
  }
}

function allowedOrigin(request) {
  const origin = request.headers.get('Origin') || ''
  const configured = env('ALLOWED_ORIGIN', 'https://romanlyavin.github.io').replace(/\/$/, '')
  if (!origin) return null // Android и другие не-браузерные клиенты
  const normalized = origin.replace(/\/$/, '')
  if (normalized === configured) return origin
  if (/^https?:\/\/(localhost|127\.0\.0\.1)(:\d+)?$/.test(normalized)) return origin
  throw new HttpError(403, 'Origin is not allowed')
}

function corsHeaders(origin) {
  const headers = {
    'Access-Control-Allow-Methods': 'POST, OPTIONS',
    'Access-Control-Allow-Headers': 'Content-Type, apikey, authorization, x-client-info',
    Vary: 'Origin'
  }
  if (origin) headers['Access-Control-Allow-Origin'] = origin
  return headers
}

function json(body, status, origin) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json; charset=utf-8', ...corsHeaders(origin) }
  })
}

function codeFence(text) {
  const value = String(text || '').replace(/\r\n/g, '\n')
  let longest = 0
  for (const match of value.matchAll(/`+/g)) longest = Math.max(longest, match[0].length)
  const fence = '`'.repeat(Math.max(3, longest + 1))
  return `${fence}\n${value}\n${fence}`
}

function issueTitle(report) {
  const firstLine = report.comment.split(/\r?\n/).find((line) => line.trim()) || 'Онлайн челленджи'
  return `Сообщение об ошибке Онлайн челленджи: ${firstLine.replace(/[`@#<>]/g, ' ').trim().slice(0, 80)}`
}

function buildIssueBody(report, links = []) {
  const lines = [
    'Комментарий:',
    codeFence(report.comment),
    '',
    `Email для ответа: ${codeFence(report.email).replace(/\n/g, ' ')}`,
    `Клиент: ${report.client}`,
    `Версия: ${report.version}`,
    `Режим: ${report.mode}`,
    `Настройки: ${codeFence(JSON.stringify(report.settings))}`,
    '',
    'Внимание: этот issue публичный — комментарий, email и вложения видны всем.',
    '',
    'Файлы:'
  ]
  if (links.length) {
    links.forEach((link) => lines.push(`- ${link.url} (${link.bytes} bytes)`))
    lines.push('', 'Файлы хранятся в ветке bug-reports.')
  } else {
    lines.push('-')
  }
  return lines.join('\n')
}

async function parseReport(request) {
  const contentType = (request.headers.get('content-type') || '').toLowerCase()
  if (!contentType.includes('multipart/form-data')) throw new HttpError(415, 'multipart/form-data is required')
  const declared = Number(request.headers.get('content-length') || 0)
  if (declared > MAX_TOTAL_BYTES + 1024 * 1024) throw new HttpError(413, 'Attachments exceed 10 MB')
  let form
  try {
    form = await request.formData()
  } catch {
    throw new HttpError(400, 'Invalid form data')
  }
  const rawFiles = form.getAll('files')
  if (rawFiles.length > MAX_FILES) throw new HttpError(400, `No more than ${MAX_FILES} files are allowed`)
  const files = []
  let total = 0
  for (const raw of rawFiles) {
    if (!raw || typeof raw.arrayBuffer !== 'function') continue
    const name = String(raw.name || '')
    if (!ALLOWED_EXTENSIONS.has(fileExtension(name))) {
      throw new HttpError(400, 'Only .png, .jpg, .jpeg, .webp, .txt, .log and .json files are allowed')
    }
    const bytes = new Uint8Array(await raw.arrayBuffer())
    total += bytes.byteLength
    if (total > MAX_TOTAL_BYTES) throw new HttpError(413, 'Attachments exceed 10 MB')
    if (['png', 'jpg', 'jpeg', 'webp'].includes(fileExtension(name))) validateSignature(name, bytes)
    files.push({ name, bytes })
  }
  const comment = String(form.get('comment') || '').trim()
  if (!comment) throw new HttpError(400, 'Comment is required')
  if (comment.length > 20000) throw new HttpError(400, 'Comment is too long')
  const email = String(form.get('email') || '').trim()
  if (email.length > 254 || !EMAIL_PATTERN.test(email)) throw new HttpError(400, 'Valid reply email is required')
  if (!files.length) throw new HttpError(400, 'At least one screenshot or log file is required')
  let settings = {}
  const rawSettings = String(form.get('settings') || '{}')
  if (rawSettings.length > 4096) throw new HttpError(400, 'Settings payload is too large')
  try {
    const parsed = JSON.parse(rawSettings)
    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) settings = parsed
  } catch {
    settings = {}
  }
  return {
    comment,
    email,
    client: String(form.get('client') || 'unknown').slice(0, 40),
    version: String(form.get('version') || 'unknown').slice(0, 40),
    mode: String(form.get('mode') || 'unknown').slice(0, 40),
    settings,
    files
  }
}

function base64UrlEncode(input) {
  const bytes = typeof input === 'string' ? new TextEncoder().encode(input) : input
  let binary = ''
  for (const byte of bytes) binary += String.fromCharCode(byte)
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
}

function privateKeyDer() {
  let pem = env('GITHUB_PRIVATE_KEY').replace(/\\n/g, '\n').trim()
  if ((pem.startsWith('"') && pem.endsWith('"')) || (pem.startsWith("'") && pem.endsWith("'"))) {
    pem = pem.slice(1, -1).trim()
  }
  if (!pem.includes('BEGIN PRIVATE KEY')) throw new Error('GITHUB_PRIVATE_KEY must be PKCS8 PEM')
  const base64 = pem
    .replace(/-----BEGIN PRIVATE KEY-----/g, '')
    .replace(/-----END PRIVATE KEY-----/g, '')
    .replace(/\s/g, '')
  const binary = atob(base64)
  return Uint8Array.from(binary, (char) => char.charCodeAt(0))
}

async function appJwt() {
  const issuer = env('GITHUB_CLIENT_ID') || env('GITHUB_APP_ID')
  if (!issuer) throw new Error('GITHUB_APP_ID is not configured')
  const key = await crypto.subtle.importKey(
    'pkcs8',
    privateKeyDer(),
    { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' },
    false,
    ['sign']
  )
  const seconds = Math.floor(Date.now() / 1000)
  const header = base64UrlEncode(JSON.stringify({ alg: 'RS256', typ: 'JWT' }))
  const payload = base64UrlEncode(JSON.stringify({ iat: seconds - 60, exp: seconds + 600, iss: issuer }))
  const unsigned = `${header}.${payload}`
  const signature = await crypto.subtle.sign('RSASSA-PKCS1-v1_5', key, new TextEncoder().encode(unsigned))
  return `${unsigned}.${base64UrlEncode(new Uint8Array(signature))}`
}

let cachedToken = null

async function installationToken() {
  if (cachedToken && cachedToken.expiresAt > Date.now() + 60000) return cachedToken.token
  const jwt = await appJwt()
  let id = env('GITHUB_INSTALLATION_ID')
  if (!id) {
    const installations = await githubFetch('/app/installations', jwt)
    if (!Array.isArray(installations) || installations.length !== 1) {
      throw new Error('Set GITHUB_INSTALLATION_ID when several installations exist')
    }
    id = String(installations[0].id)
  }
  const response = await fetch(`https://api.github.com/app/installations/${encodeURIComponent(id)}/access_tokens`, {
    method: 'POST',
    headers: githubHeaders(jwt, { 'Content-Type': 'application/json' }),
    body: '{}'
  })
  if (!response.ok) throw new Error(`GitHub installation token failed (${response.status})`)
  const data = await response.json()
  cachedToken = { token: data.token, expiresAt: Date.parse(data.expires_at || '') || Date.now() + 50 * 60_000 }
  return data.token
}

function githubHeaders(token, extra = {}) {
  return {
    Authorization: `Bearer ${token}`,
    Accept: 'application/vnd.github+json',
    'X-GitHub-Api-Version': '2022-11-28',
    'User-Agent': 'OnlineChallenges-Bug-Report-Function',
    ...extra
  }
}

async function githubFetch(path, token, init = {}, allowNotFound = false) {
  const response = await fetch(`https://api.github.com${path}`, {
    ...init,
    headers: githubHeaders(token, init.headers || {})
  })
  if (allowNotFound && response.status === 404) return null
  if (!response.ok) {
    const detail = (await response.text()).slice(0, 200)
    console.error('GitHub API error', { status: response.status, path, detail })
    throw new HttpError(502, 'GitHub API request failed')
  }
  return response.json()
}

function repoMeta() {
  return {
    owner: env('GITHUB_OWNER', 'RomanLyavin'),
    repo: env('GITHUB_REPO', 'online-challenges'),
    branch: env('BUG_REPORT_BRANCH', 'bug-reports')
  }
}

async function createIssue(token, envOwner, envRepo, title, body) {
  const issue = await githubFetch(`/repos/${encodeURIComponent(envOwner)}/${encodeURIComponent(envRepo)}/issues`, token, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ title, body })
  })
  return { number: issue.number, html_url: issue.html_url }
}

async function updateIssueBody(token, owner, repo, number, body) {
  await githubFetch(`/repos/${encodeURIComponent(owner)}/${encodeURIComponent(repo)}/issues/${number}`, token, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ body })
  })
}

function bytesToBase64(bytes) {
  let binary = ''
  const chunk = 0x8000
  for (let i = 0; i < bytes.length; i += chunk) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunk))
  }
  return btoa(binary)
}

async function commitAttachments(token, owner, repo, branch, issueNumber, files) {
  const base = `/repos/${encodeURIComponent(owner)}/${encodeURIComponent(repo)}`
  let ref = await githubFetch(`${base}/git/ref/heads/${encodeURIComponent(branch)}`, token, {}, true)
  if (!ref) {
    const info = await githubFetch(base, token)
    const defaultRef = await githubFetch(`${base}/git/ref/heads/${encodeURIComponent(info.default_branch)}`, token)
    ref = await githubFetch(`${base}/git/refs`, token, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ ref: `refs/heads/${branch}`, sha: defaultRef.object.sha })
    })
  }
  const commit = await githubFetch(`${base}/git/commits/${ref.object.sha}`, token)
  const tree = []
  const links = []
  for (let index = 0; index < files.length; index += 1) {
    const file = files[index]
    const path = `reports/${issueNumber}/${safeFileName(file.name, index)}`
    const blob = await githubFetch(`${base}/git/blobs`, token, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ content: bytesToBase64(file.bytes), encoding: 'base64' })
    })
    tree.push({ path, mode: '100644', type: 'blob', sha: blob.sha })
    const encodedPath = path.split('/').map(encodeURIComponent).join('/')
    links.push({ url: `https://github.com/${owner}/${repo}/blob/${encodeURIComponent(branch)}/${encodedPath}`, bytes: file.bytes.byteLength })
  }
  const createdTree = await githubFetch(`${base}/git/trees`, token, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ base_tree: commit.tree.sha, tree })
  })
  const newCommit = await githubFetch(`${base}/git/commits`, token, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ message: `Bug report #${issueNumber}: attachments`, tree: createdTree.sha, parents: [ref.object.sha] })
  })
  await githubFetch(`${base}/git/refs/heads/${encodeURIComponent(branch)}`, token, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ sha: newCommit.sha, force: false })
  })
  return links
}

Deno.serve(async (request) => {
  let origin = null
  try {
    origin = allowedOrigin(request)
  } catch (error) {
    return json({ ok: false, error: error.message }, error.status || 403, null)
  }
  if (request.method === 'OPTIONS') {
    return new Response(null, { status: 204, headers: corsHeaders(origin) })
  }
  if (request.method !== 'POST') {
    return json({ ok: false, error: 'POST is required' }, 405, origin)
  }
  try {
    const report = await parseReport(request)
    const token = await installationToken()
    const { owner, repo, branch } = repoMeta()
    const issue = await createIssue(token, owner, repo, issueTitle(report), buildIssueBody(report))
    let links = []
    try {
      links = await commitAttachments(token, owner, repo, branch, issue.number, report.files)
    } catch (error) {
      console.error('Bug report attachments failed', { name: error?.name })
      await updateIssueBody(token, owner, repo, issue.number, buildIssueBody(report) + '\n\nВложения не загрузились.')
      return json({ ok: true, issueNumber: issue.number, issueUrl: issue.html_url, warning: 'attachments_failed' }, 201, origin)
    }
    await updateIssueBody(token, owner, repo, issue.number, buildIssueBody(report, links))
    return json({ ok: true, issueNumber: issue.number, issueUrl: issue.html_url }, 201, origin)
  } catch (error) {
    console.error('Bug report failed', { name: error?.name, message: error?.message })
    const known = error instanceof HttpError
    const status = known ? error.status : 500
    const message = known ? error.message : 'Internal bug-report error'
    return json({ ok: false, error: message }, status, origin)
  }
})
