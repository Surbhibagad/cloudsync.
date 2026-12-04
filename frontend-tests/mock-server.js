// A small in-memory STAND-IN for the CloudSync backend, used only to test the frontend in a real browser
// without PostgreSQL, MinIO or Maven. It imitates the documented API (paths, JSON shapes, status codes,
// the HttpOnly cookie, the CSRF header rule, the CSP header). It is NOT the real backend: passing these tests
// proves the pages behave correctly against the API contract, not that the Spring code matches it.
// Run:  node frontend-tests/mock-server.js [port]
const http = require('http');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

const STATIC = path.join(__dirname, '..', 'src', 'main', 'resources', 'static');
const PORT = Number(process.argv[2] || 8099);
const COOKIE = 'cloudsync_session';
const DEFAULT_QUOTA = 1024 ** 3;
const ALLOWED = { txt: 'text/plain', md: 'text/markdown', csv: 'text/csv', json: 'application/json', pdf: 'application/pdf',
  png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', gif: 'image/gif', webp: 'image/webp', zip: 'application/zip',
  docx: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  xlsx: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  pptx: 'application/vnd.openxmlformats-officedocument.presentationml.presentation' };
const MIME = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8', '.svg': 'image/svg+xml' };
const CSP = "default-src 'self'; img-src 'self' data:; object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'";

const users = new Map();       // email -> user
const sessions = new Map();    // token -> userId
const files = new Map();       // id -> {meta, bytes, ownerId}
const log = [];                // [{method, path}] so tests can see which endpoints were used

function send(res, status, body, headers = {}) {
  const isJson = body !== null && typeof body === 'object' && !Buffer.isBuffer(body);
  const payload = body === null ? '' : isJson ? JSON.stringify(body) : body;
  res.writeHead(status, { 'Cache-Control': 'no-store', 'Content-Security-Policy': CSP, 'X-Content-Type-Options': 'nosniff',
    ...(isJson ? { 'Content-Type': 'application/json' } : {}), ...headers });
  res.end(payload);
}
const error = (res, status, code, message, details = []) =>
  send(res, status, { success: false, error: { code, message, details }, timestamp: new Date().toISOString() });

function readBody(req) {
  return new Promise((resolve) => { const chunks = []; req.on('data', (c) => chunks.push(c)); req.on('end', () => resolve(Buffer.concat(chunks))); });
}
function cookieOf(req) {
  const m = new RegExp(`(?:^|; )${COOKIE}=([^;]*)`).exec(req.headers.cookie || '');
  return m ? m[1] : null;
}
function parseMultipart(buffer, contentType) {
  const boundary = '--' + /boundary=(.+)$/.exec(contentType)[1];
  const text = buffer.toString('latin1');
  const start = text.indexOf('\r\n\r\n', text.indexOf(boundary)) + 4;
  const end = text.lastIndexOf('\r\n' + boundary);
  const head = text.slice(text.indexOf(boundary), start);
  const filename = /filename="([^"]*)"/.exec(head);
  return { filename: filename ? Buffer.from(filename[1], 'latin1').toString('utf8') : null, bytes: buffer.subarray(start, end) };
}
const ext = (name) => (name.includes('.') ? name.split('.').pop().toLowerCase() : '');
const view = (f) => f.meta;

async function api(req, res, url) {
  const p = url.pathname.replace('/api/v1', '');
  log.push({ method: req.method, path: p });
  const unsafe = !['GET', 'HEAD', 'OPTIONS'].includes(req.method);
  const token = cookieOf(req);
  if (unsafe && token && req.headers['x-requested-with'] !== 'CloudSync') return error(res, 403, 'CSRF_REJECTED', 'Missing X-Requested-With header');

  if (req.method === 'POST' && p === '/auth/register') {
    const b = JSON.parse((await readBody(req)).toString() || '{}');
    const details = [];
    if (!b.name || !b.name.trim()) details.push('name: must not be blank');
    if (!b.email || !/^[^@\s]+@[^@\s]+$/.test(b.email)) details.push('email: must be a valid email address');
    if (!b.password || b.password.length < 10 || b.password.length > 72) details.push('password: must be between 10 and 72 characters');
    if (details.length) return error(res, 400, 'VALIDATION_ERROR', 'Validation failed', details);
    const email = b.email.toLowerCase();
    if (users.has(email)) return error(res, 409, 'EMAIL_ALREADY_REGISTERED', 'An account with this email already exists');
    const user = { id: crypto.randomUUID(), name: b.name.trim(), email, password: b.password, createdAt: new Date().toISOString(), quota: DEFAULT_QUOTA };
    users.set(email, user);
    return send(res, 201, { id: user.id, name: user.name, email: user.email, createdAt: user.createdAt });
  }
  if (req.method === 'POST' && p === '/auth/login') {
    const b = JSON.parse((await readBody(req)).toString() || '{}');
    const user = users.get(String(b.email || '').toLowerCase());
    if (!user || user.password !== b.password) return error(res, 401, 'AUTHENTICATION_FAILED', 'Invalid email or password');
    const t = crypto.randomBytes(24).toString('hex');
    sessions.set(t, user.id);
    return send(res, 200, { accessToken: t, tokenType: 'Bearer', expiresInSeconds: 3600 },
      { 'Set-Cookie': `${COOKIE}=${t}; Max-Age=3600; Path=/api; HttpOnly; SameSite=Strict` });
  }
  if (req.method === 'POST' && p === '/auth/logout') {
    if (token) sessions.delete(token);
    return send(res, 204, null, { 'Set-Cookie': `${COOKIE}=; Max-Age=0; Path=/api; HttpOnly; SameSite=Strict` });
  }

  const uid = token && sessions.get(token);
  const user = uid && [...users.values()].find((u) => u.id === uid);
  if (!user) return error(res, 401, 'UNAUTHORIZED', 'Authentication is required or the token is invalid or expired');

  if (p === '/__quota' && req.method === 'POST') { user.quota = Number(url.searchParams.get('bytes')); return send(res, 204, null); }
  const mine = () => [...files.values()].filter((f) => f.ownerId === user.id);
  if (req.method === 'GET' && p === '/auth/me') return send(res, 200, { id: user.id, name: user.name, email: user.email, createdAt: user.createdAt });

  if (req.method === 'GET' && p === '/usage') {
    const used = mine().reduce((s, f) => s + f.meta.sizeBytes, 0);
    const by = new Map();
    mine().forEach((f) => { const r = by.get(f.meta.contentType) || { contentType: f.meta.contentType, fileCount: 0, bytes: 0 }; r.fileCount++; r.bytes += f.meta.sizeBytes; by.set(f.meta.contentType, r); });
    return send(res, 200, { usedBytes: used, reservedBytes: 0, quotaBytes: user.quota, availableBytes: Math.max(0, user.quota - used),
      fileCount: mine().length, percentUsed: user.quota ? Math.round((used * 1000) / user.quota) / 10 : 0,
      byContentType: [...by.values()].sort((a, b) => b.bytes - a.bytes) });
  }

  if (req.method === 'GET' && p === '/files/duplicates') {
    const groups = new Map();
    mine().forEach((f) => groups.set(f.meta.sha256, [...(groups.get(f.meta.sha256) || []), f]));
    return send(res, 200, [...groups.values()].filter((g) => g.length > 1).map((g) => ({
      sha256: g[0].meta.sha256, sizeBytes: g[0].meta.sizeBytes, fileCount: g.length, wastedBytes: g[0].meta.sizeBytes * (g.length - 1), files: g.map(view) })));
  }

  if (req.method === 'GET' && p === '/files') {
    const q = (url.searchParams.get('q') || '').toLowerCase();
    const ct = url.searchParams.get('contentType');
    const [field, dir] = (url.searchParams.get('sort') || 'uploadedAt,desc').split(',');
    const size = Number(url.searchParams.get('size') || 20); const page = Number(url.searchParams.get('page') || 0);
    let list = mine().map(view).filter((m) => m.originalFilename.toLowerCase().includes(q))
      .filter((m) => !ct || (ct.endsWith('/*') ? m.contentType.startsWith(ct.slice(0, -1)) : m.contentType === ct));
    list.sort((a, b) => (a[field] < b[field] ? -1 : a[field] > b[field] ? 1 : 0) * (dir === 'asc' ? 1 : -1));
    return send(res, 200, { content: list.slice(page * size, page * size + size), page, size, totalElements: list.length, totalPages: Math.ceil(list.length / size) });
  }

  const m = /^\/files\/([^/]+)(\/download)?$/.exec(p);
  if (m && ['GET', 'DELETE'].includes(req.method)) {
    const f = files.get(m[1]);
    if (!f || f.ownerId !== user.id) return error(res, 404, 'NOT_FOUND', 'File not found');
    if (req.method === 'DELETE') { files.delete(m[1]); return send(res, 204, null); }
    if (m[2]) return send(res, 200, f.bytes, { 'Content-Type': f.meta.contentType, 'Content-Disposition': `attachment; filename*=UTF-8''${encodeURIComponent(f.meta.originalFilename)}` });
    return send(res, 200, f.meta);
  }

  if (req.method === 'POST' && (p === '/files' || p === '/files/stream')) {
    const raw = await readBody(req);
    let name; let bytes;
    if (p === '/files') { const part = parseMultipart(raw, req.headers['content-type']); name = part.filename; bytes = part.bytes; }
    else { if (req.headers['content-type'] !== 'application/octet-stream') return error(res, 415, 'UNSUPPORTED_MEDIA_TYPE', 'Use application/octet-stream'); name = url.searchParams.get('filename'); bytes = raw; }
    if (!name) return error(res, 400, 'INVALID_REQUEST', 'The file name is missing');
    if (!ALLOWED[ext(name)]) return error(res, 415, 'UNSUPPORTED_FILE_TYPE', 'This file type is not allowed. Allowed extensions: ' + Object.keys(ALLOWED).join(', '));
    if (bytes.length === 0) return error(res, 400, 'INVALID_REQUEST', 'The file is empty');
    if (p === '/files' && bytes.length > 100 * 1024 * 1024) return error(res, 413, 'FILE_TOO_LARGE', 'The file is larger than the maximum');
    const used = mine().reduce((s, f) => s + f.meta.sizeBytes, 0);
    if (used + bytes.length > user.quota) return error(res, 422, 'QUOTA_EXCEEDED', `Storage quota exceeded: the file is ${bytes.length} bytes but only ${Math.max(0, user.quota - used)} bytes are available`);
    const sha256 = crypto.createHash('sha256').update(bytes).digest('hex');
    const dup = mine().filter((f) => f.meta.sha256 === sha256).sort((a, b) => (a.meta.uploadedAt < b.meta.uploadedAt ? -1 : 1))[0];
    const meta = { id: crypto.randomUUID(), originalFilename: name, contentType: ALLOWED[ext(name)], sizeBytes: bytes.length, sha256, uploadedAt: new Date().toISOString() };
    files.set(meta.id, { meta, bytes, ownerId: user.id });
    return send(res, 201, { ...meta, duplicate: Boolean(dup), duplicateOf: dup ? dup.meta.id : null }, { Location: `/api/v1/files/${meta.id}` });
  }
  return error(res, 404, 'NOT_FOUND', 'Not found');
}

http.createServer(async (req, res) => {
  const url = new URL(req.url, 'http://localhost');
  try {
    if (url.pathname === '/__log') return send(res, 200, log);
    if (url.pathname.startsWith('/api/v1/')) return await api(req, res, url);
    const name = url.pathname === '/' ? 'index.html' : url.pathname.slice(1);
    const file = path.join(STATIC, name);
    if (!file.startsWith(STATIC) || !fs.existsSync(file) || fs.statSync(file).isDirectory()) return error(res, 404, 'NOT_FOUND', 'Not found');
    return send(res, 200, fs.readFileSync(file), { 'Content-Type': MIME[path.extname(file)] || 'application/octet-stream' });
  } catch (e) { return error(res, 500, 'INTERNAL_ERROR', 'Unexpected error'); }
}).listen(PORT, () => console.log('mock backend on http://localhost:' + PORT));
