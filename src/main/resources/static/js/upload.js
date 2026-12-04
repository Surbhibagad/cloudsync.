import { api, LIMITS } from './api.js';
import { initShell } from './shell.js';
import { fileIcon, formatBytes, h, icon, messageOf } from './ui.js';
import { plainMeter } from './usage.js';

const main = document.getElementById('main');
const queue = [];            // {id, file, state, progress, message, result, handle}
let shell = null;
let usage = null;
let running = false;
let nextId = 1;

const input = h('input', { class: 'visually-hidden dropzone-input', id: 'file-input', type: 'file', multiple: true });
const dropzone = h('label', { class: 'dropzone', for: 'file-input' },
  h('span', { class: 'state-icon' }, icon('upload')),
  h('span', { class: 'dropzone-title' }, 'Choose files or drop them here'),
  h('span', { class: 'muted' }, `Up to ${formatBytes(LIMITS.streamUpload)} per file. Allowed: ${LIMITS.allowedExtensions.join(', ')}.`));
const summary = h('p', { class: 'muted', role: 'status', 'aria-live': 'polite' });
const list = h('ul', { class: 'queue', 'aria-label': 'Uploads' });
const queueCard = h('section', { class: 'card', hidden: true, 'aria-labelledby': 'queue-title' },
  h('div', { class: 'card-head' }, h('h2', { id: 'queue-title' }, 'Uploads'), summary), list);
const quotaBox = h('div', { class: 'card card-pad', 'aria-live': 'polite' });

function extensionOf(name) {
  const i = name.lastIndexOf('.');
  return i < 0 ? '' : name.slice(i + 1).toLowerCase();
}

/** Early checks only to save a round trip. The server repeats every check and is the authority. */
function problemWith(file) {
  if (file.size === 0) return 'This file is empty.';
  if (!LIMITS.allowedExtensions.includes(extensionOf(file.name))) return `This file type is not allowed. Allowed: ${LIMITS.allowedExtensions.join(', ')}.`;
  if (file.size > LIMITS.streamUpload) return `This file is larger than ${formatBytes(LIMITS.streamUpload)}.`;
  return null;
}

function renderQuota() {
  if (!usage) { quotaBox.replaceChildren(); quotaBox.hidden = true; return; }
  quotaBox.hidden = false;
  quotaBox.replaceChildren(
    h('p', {}, h('strong', {}, formatBytes(usage.availableBytes)), ` free of ${formatBytes(usage.quotaBytes)}`),
    h('div', { class: 'storage-spacer' }, plainMeter(usage)));
}

async function refreshUsage() {
  try { usage = await api.usage(); } catch { usage = null; }
  renderQuota();
  if (shell) shell.refreshMeter();
}

function statusText(item) {
  switch (item.state) {
    case 'queued': return 'Waiting';
    case 'uploading': return item.progress >= 1 ? 'Finishing' : `Uploading ${Math.round(item.progress * 100)}%`;
    case 'done': return 'Uploaded';
    case 'cancelled': return 'Cancelled';
    default: return item.message;
  }
}

function renderItem(item) {
  const bar = h('div', { class: 'meter-fill' });
  bar.style.width = (item.state === 'done' ? 100 : item.progress * 100).toFixed(1) + '%';
  const track = h('div', {
    class: 'meter-track', role: 'progressbar', 'aria-label': `Upload progress for ${item.file.name}`,
    'aria-valuemin': 0, 'aria-valuemax': 100, 'aria-valuenow': Math.round((item.state === 'done' ? 1 : item.progress) * 100),
  }, bar);

  const statusClass = item.state === 'error' ? ' queue-status-error' : item.state === 'done' ? ' queue-status-ok' : '';
  const extras = [];
  if (item.state === 'done' && item.result) {
    extras.push(h('a', { href: `file.html?id=${encodeURIComponent(item.result.id)}` }, 'View file'));
    if (item.result.duplicate) {
      extras.push(h('span', { class: 'badge badge-warn' }, 'Duplicate'),
        h('a', { href: `file.html?id=${encodeURIComponent(item.result.duplicateOf)}` }, 'See the matching file'));
    }
  }

  let action = null;
  if (item.state === 'queued' || item.state === 'uploading') {
    action = h('button', { class: 'btn btn-sm', type: 'button', 'aria-label': `Cancel upload of ${item.file.name}` }, 'Cancel');
    action.addEventListener('click', () => cancel(item));
  } else {
    action = h('button', { class: 'btn btn-sm btn-ghost', type: 'button', 'aria-label': `Remove ${item.file.name} from the list` }, 'Dismiss');
    action.addEventListener('click', () => { queue.splice(queue.indexOf(item), 1); item.el.remove(); updateSummary(); });
  }

  const el = h('li', { class: 'queue-item', 'data-state': item.state },
    fileIcon(item.file.type || ''),
    h('div', { class: 'queue-body' },
      h('div', { class: 'queue-line' }, h('span', { class: 'file-name' }, item.file.name), h('span', { class: 'file-sub' }, formatBytes(item.file.size))),
      item.state === 'error' || item.state === 'cancelled' ? null : track,
      h('div', { class: 'queue-line' }, h('span', { class: 'queue-status' + statusClass }, statusText(item)), h('span', { class: 'queue-line' }, extras))),
    action);
  if (item.el) item.el.replaceWith(el); else list.append(el);
  item.el = el;
}

/** Progress events fire very often. Only the bar and the text change, so the Cancel button keeps keyboard focus. */
function updateProgress(item) {
  if (!item.el) return;
  const track = item.el.querySelector('.meter-track');
  const percent = Math.round(item.progress * 100);
  item.el.querySelector('.meter-fill').style.width = percent + '%';
  track.setAttribute('aria-valuenow', String(percent));
  item.el.querySelector('.queue-status').textContent = statusText(item);
}

function updateSummary() {
  queueCard.hidden = queue.length === 0;
  const done = queue.filter((i) => i.state === 'done').length;
  const failed = queue.filter((i) => i.state === 'error').length;
  const waiting = queue.filter((i) => i.state === 'queued' || i.state === 'uploading').length;
  summary.textContent = waiting ? `${done} of ${queue.length} uploaded` : `${done} uploaded${failed ? `, ${failed} failed` : ''}`;
}

function cancel(item) {
  if (item.state === 'uploading' && item.handle) item.handle.abort();
  else if (item.state === 'queued') { item.state = 'cancelled'; renderItem(item); updateSummary(); }
}

function add(files) {
  for (const file of files) {
    const item = { id: nextId++, file, state: 'queued', progress: 0, message: '', result: null, handle: null, el: null };
    const problem = problemWith(file);
    if (problem) { item.state = 'error'; item.message = problem; }
    queue.push(item);
    renderItem(item);
  }
  updateSummary();
  run();
}

/** Uploads one file at a time. Several at once would only compete for bandwidth and the user's quota. */
async function run() {
  if (running) return;
  running = true;
  try {
    for (;;) {
      const item = queue.find((i) => i.state === 'queued');
      if (!item) break;
      if (usage && item.file.size > usage.availableBytes) {
        item.state = 'error';
        item.message = `Not enough space: this file is ${formatBytes(item.file.size)} and ${formatBytes(usage.availableBytes)} is free.`;
        renderItem(item); updateSummary();
        continue;
      }
      item.state = 'uploading';
      renderItem(item);
      item.handle = api.upload(item.file, (fraction) => {
        item.progress = fraction;
        updateProgress(item);
      });
      try {
        item.result = await item.handle.promise;
        item.state = 'done';
        await refreshUsage();
      } catch (e) {
        if (e.code === 'ABORTED') item.state = 'cancelled';
        else { item.state = 'error'; item.message = messageOf(e); }
      }
      item.handle = null;
      renderItem(item); updateSummary();
    }
  } finally {
    running = false;
  }
}

// Warn before leaving the page while a file is on its way: leaving would cancel the upload.
window.addEventListener('beforeunload', (e) => {
  if (queue.some((i) => i.state === 'uploading')) { e.preventDefault(); e.returnValue = ''; }
});

shell = await initShell('upload.html');
if (shell) {
  input.addEventListener('change', () => { add([...input.files]); input.value = ''; });
  for (const type of ['dragenter', 'dragover']) dropzone.addEventListener(type, (e) => { e.preventDefault(); dropzone.classList.add('is-over'); });
  for (const type of ['dragleave', 'drop']) dropzone.addEventListener(type, (e) => { e.preventDefault(); dropzone.classList.remove('is-over'); });
  dropzone.addEventListener('drop', (e) => add([...e.dataTransfer.files]));
  // A file dropped beside the zone would make the browser open it; keep the user on the page instead.
  for (const type of ['dragover', 'drop']) window.addEventListener(type, (e) => e.preventDefault());

  main.replaceChildren(
    h('div', { class: 'page-head' }, h('div', {}, h('h1', {}, 'Upload files'),
      h('p', { class: 'page-sub' }, 'Files over 100 MB are streamed to storage, so they are not held in memory.'))),
    input, dropzone, quotaBox, queueCard);
  document.title = 'Upload - CloudSync';
  main.setAttribute('aria-busy', 'false');
  await refreshUsage();
}
