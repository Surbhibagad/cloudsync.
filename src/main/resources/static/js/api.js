// Talks to the CloudSync REST API.
//
// Authentication: the browser keeps the session in an HttpOnly cookie that the server sets at login.
// JavaScript can neither read nor store it, so there is deliberately NO token handling in this file:
// no localStorage, no sessionStorage, no Authorization header. Same-origin requests carry the cookie
// by themselves. Every request adds "X-Requested-With: CloudSync", which the server requires on
// state-changing cookie requests (protection against cross-site request forgery).

const BASE = '/api/v1';
const CSRF_HEADER = { 'X-Requested-With': 'CloudSync' };

/** Limits that mirror the server defaults. The server stays the authority; these only give early feedback. */
export const LIMITS = {
  formUpload: 100 * 1024 * 1024,        // POST /files (multipart)
  streamUpload: 1024 * 1024 * 1024,     // POST /files/stream (raw body)
  allowedExtensions: ['txt', 'md', 'csv', 'json', 'pdf', 'png', 'jpg', 'jpeg', 'gif', 'webp', 'zip', 'docx', 'xlsx', 'pptx'],
};

export class ApiError extends Error {
  constructor(status, code, message, details = []) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
    this.details = details;
  }
}

const NETWORK_MESSAGE = 'Cannot reach the server. Check your connection and try again.';

function toApiError(status, text) {
  let body = null;
  try { body = JSON.parse(text); } catch { /* not JSON */ }
  const e = body && body.error;
  if (e) return new ApiError(status, e.code || 'ERROR', e.message || 'Something went wrong.', e.details || []);
  return new ApiError(status, 'ERROR', status >= 500 ? 'The server had a problem. Try again in a moment.' : 'The request failed.');
}

function sessionExpired() {
  const here = location.pathname.split('/').pop() + location.search;
  location.replace('login.html?expired=1&next=' + encodeURIComponent(here));
}

/**
 * @param {string} path  path below /api/v1
 * @param {object} options  method, json (object to send), signal, redirectOn401 (default true)
 */
async function request(path, { method = 'GET', json, signal, redirectOn401 = true } = {}) {
  const headers = { ...CSRF_HEADER, Accept: 'application/json' };
  let body;
  if (json !== undefined) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(json);
  }
  let response;
  try {
    response = await fetch(BASE + path, { method, headers, body, signal, credentials: 'same-origin', cache: 'no-store' });
  } catch (e) {
    if (e.name === 'AbortError') throw e;
    throw new ApiError(0, 'NETWORK', NETWORK_MESSAGE);
  }
  if (response.status === 204) return null;
  const text = await response.text();
  if (!response.ok) {
    const error = toApiError(response.status, text);
    if (response.status === 401 && redirectOn401) sessionExpired();
    throw error;
  }
  return text ? JSON.parse(text) : null;
}

function query(params) {
  const q = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) {
    if (v !== undefined && v !== null && v !== '') q.set(k, v);
  }
  const s = q.toString();
  return s ? '?' + s : '';
}

/**
 * Uploads one file with progress. Files up to 100 MB use the multipart form endpoint; larger ones use the
 * streaming endpoint (raw body). fetch() cannot report upload progress, so XMLHttpRequest is used here.
 * @returns {{promise: Promise<object>, abort: function}}
 */
function upload(file, onProgress) {
  const xhr = new XMLHttpRequest();
  const promise = new Promise((resolve, reject) => {
    const streaming = file.size > LIMITS.formUpload;
    const url = streaming ? `${BASE}/files/stream?filename=${encodeURIComponent(file.name)}` : `${BASE}/files`;
    xhr.open('POST', url);
    xhr.withCredentials = true;
    xhr.setRequestHeader('X-Requested-With', 'CloudSync');
    xhr.setRequestHeader('Accept', 'application/json');
    let payload;
    if (streaming) {
      xhr.setRequestHeader('Content-Type', 'application/octet-stream');
      payload = file;                    // the browser sets Content-Length from the file size
    } else {
      payload = new FormData();
      payload.append('file', file, file.name);
    }
    xhr.upload.onprogress = (e) => { if (e.lengthComputable && onProgress) onProgress(e.loaded / e.total); };
    xhr.onload = () => {
      if (xhr.status >= 200 && xhr.status < 300) {
        try { resolve(JSON.parse(xhr.responseText)); } catch { reject(new ApiError(xhr.status, 'ERROR', 'Unexpected response from the server.')); }
        return;
      }
      if (xhr.status === 401) sessionExpired();
      reject(toApiError(xhr.status, xhr.responseText));
    };
    xhr.onerror = () => reject(new ApiError(0, 'NETWORK', NETWORK_MESSAGE));
    xhr.onabort = () => reject(new ApiError(0, 'ABORTED', 'Upload cancelled.'));
    xhr.send(payload);
  });
  return { promise, abort: () => xhr.abort() };
}

export const api = {
  register: (name, email, password) => request('/auth/register', { method: 'POST', json: { name, email, password }, redirectOn401: false }),
  login: (email, password) => request('/auth/login', { method: 'POST', json: { email, password }, redirectOn401: false }),
  logout: () => request('/auth/logout', { method: 'POST', redirectOn401: false }),
  /** @param {boolean} redirect  false: just report 401 (used by the sign-in page to detect an existing session) */
  me: (redirect = true) => request('/auth/me', { redirectOn401: redirect }),
  usage: () => request('/usage'),
  listFiles: (params, signal) => request('/files' + query(params), { signal }),
  getFile: (id) => request('/files/' + encodeURIComponent(id)),
  deleteFile: (id) => request('/files/' + encodeURIComponent(id), { method: 'DELETE' }),
  duplicates: () => request('/files/duplicates'),
  /** A plain link: the browser attaches the cookie and the server answers with an attachment. */
  downloadUrl: (id) => `${BASE}/files/${encodeURIComponent(id)}/download`,
  upload,
};
