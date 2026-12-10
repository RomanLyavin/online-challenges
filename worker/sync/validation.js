// Проверка путей и тела запросов Worker'а синхронизации.

export const MAX_BYTES = 50 * 1024 * 1024;

const JSON_PATHS = [
  /^data\/catalog\.json$/,
  /^data\/challenges\.json$/,
  /^data\/profiles\.json$/,
  /^data\/checkins\.json$/,
  /^data\/confirmations\.json$/,
  /^data\/standings\.json$/,
  /^data\/v2\/index\.json$/,
  /^data\/v2\/(challenges|profiles|checkIns|confirmations)\/[A-Za-z0-9._-]+\.json$/
];

const PRIVATE_PATH = /^data\/private\/[A-Za-z0-9._-]+\.enc$/;
const MEDIA_PATH =
  /^(confirmations|avatars|catalog\/icons)\/[A-Za-z0-9._/-]+\.(jpe?g|png|webp|mp4)$/;

export class HttpError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

export function isJsonPath(path) {
  return JSON_PATHS.some((pattern) => pattern.test(path));
}

export function isPrivatePath(path) {
  return PRIVATE_PATH.test(path);
}

export function isMediaPath(path) {
  return MEDIA_PATH.test(path);
}

export function validatePath(value, method = 'GET') {
  const path = String(value || '').trim();
  if (!path || path.length > 400) throw new HttpError(400, 'Invalid path');
  if (/[\u0000-\u001f\u007f\\]/.test(path)) throw new HttpError(400, 'Invalid path');
  if (path.startsWith('/') || path.includes('//')) throw new HttpError(400, 'Invalid path');
  if (path.split('/').some((part) => part === '..' || part === '.')) {
    throw new HttpError(400, 'Invalid path');
  }
  if (method === 'DELETE') {
    if (!isPrivatePath(path)) throw new HttpError(400, 'Only private bundles can be deleted');
    return path;
  }
  if (!isJsonPath(path) && !isPrivatePath(path) && !isMediaPath(path)) {
    throw new HttpError(400, 'Path is not allowed');
  }
  return path;
}

export function sanitizeMessage(value) {
  const text = String(value || '')
    .replace(/[\u0000-\u001f\u007f]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
  return (text || 'Sync from app').slice(0, 200);
}

function decodeBase64(value) {
  const text = String(value || '');
  if (!text) throw new HttpError(400, 'contentBase64 is required');
  if (text.length > Math.ceil((MAX_BYTES * 4) / 3) + 8) {
    throw new HttpError(413, 'File is too large');
  }
  try {
    const binary = atob(text);
    return Uint8Array.from(binary, (char) => char.charCodeAt(0));
  } catch {
    throw new HttpError(400, 'contentBase64 is not valid base64');
  }
}

function extension(path) {
  const index = path.lastIndexOf('.');
  return index < 0 ? '' : path.slice(index + 1).toLowerCase();
}

function startsWith(bytes, signature) {
  if (bytes.length < signature.length) return false;
  return signature.every((value, index) => bytes[index] === value);
}

function hasAscii(bytes, offset, text) {
  if (bytes.length < offset + text.length) return false;
  for (let index = 0; index < text.length; index += 1) {
    if (bytes[offset + index] !== text.charCodeAt(index)) return false;
  }
  return true;
}

function validateMediaBytes(path, bytes) {
  const ext = extension(path);
  if (ext === 'jpg' || ext === 'jpeg') {
    if (!startsWith(bytes, [0xff, 0xd8, 0xff])) {
      throw new HttpError(400, 'File content does not match .jpg');
    }
    return;
  }
  if (ext === 'png') {
    if (!startsWith(bytes, [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])) {
      throw new HttpError(400, 'File content does not match .png');
    }
    return;
  }
  if (ext === 'webp') {
    if (!hasAscii(bytes, 0, 'RIFF') || !hasAscii(bytes, 8, 'WEBP')) {
      throw new HttpError(400, 'File content does not match .webp');
    }
    return;
  }
  if (ext === 'mp4') {
    if (!hasAscii(bytes, 4, 'ftyp')) {
      throw new HttpError(400, 'File content does not match .mp4');
    }
    return;
  }
  throw new HttpError(400, 'Unsupported media type');
}

export function validatePutBody(body) {
  if (!body || typeof body !== 'object' || Array.isArray(body)) {
    throw new HttpError(400, 'JSON body is required');
  }
  const path = validatePath(body.path, 'PUT');
  const bytes = decodeBase64(body.contentBase64);
  if (bytes.length === 0) throw new HttpError(400, 'File is empty');
  if (bytes.length > MAX_BYTES) throw new HttpError(413, 'File is too large');

  if (isJsonPath(path)) {
    let parsed;
    try {
      parsed = JSON.parse(new TextDecoder().decode(bytes));
    } catch {
      throw new HttpError(400, 'File must contain valid JSON');
    }
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      throw new HttpError(400, 'JSON root must be an object');
    }
  } else if (isMediaPath(path)) {
    validateMediaBytes(path, bytes);
  } else if (bytes.length < 16) {
    throw new HttpError(400, 'Encrypted bundle is too small');
  }

  const sha = body.sha == null ? '' : String(body.sha).trim();
  if (sha && !/^[0-9a-f]{40}$|^[0-9a-f]{64}$/i.test(sha)) throw new HttpError(400, 'Invalid sha');

  return {
    path,
    bytes,
    sha: sha.toLowerCase(),
    message: sanitizeMessage(body.message)
  };
}

export function validateDeleteBody(body) {
  if (!body || typeof body !== 'object' || Array.isArray(body)) {
    throw new HttpError(400, 'JSON body is required');
  }
  return {
    path: validatePath(body.path, 'DELETE'),
    message: sanitizeMessage(body.message)
  };
}
