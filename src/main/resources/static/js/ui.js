// Small helpers shared by every page: building DOM safely, formatting, toasts, the confirm dialog.
//
// Safety rule: text that comes from the server or the user (file names, emails, error messages) is ONLY ever
// inserted with textContent / createTextNode (via h()), never with innerHTML. innerHTML is used solely for
// the fixed icon strings below, which are constants written in this file.

const SVG_NS = 'http://www.w3.org/2000/svg';

/** Icon paths (24x24 grid, stroke style). */
const ICONS = {
  logo: '<path d="M7 18a4 4 0 0 1-.5-7.97A6 6 0 0 1 18 9a4.5 4.5 0 0 1-.5 9z"/><path d="M12 17v-6m0 0-2.5 2.5M12 11l2.5 2.5"/>',
  home: '<path d="M4 11.5 12 5l8 6.5V19a1 1 0 0 1-1 1h-4v-5H9v5H5a1 1 0 0 1-1-1z"/>',
  files: '<path d="M4 6a2 2 0 0 1 2-2h4l2 2h6a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2z"/>',
  upload: '<path d="M12 16V5m0 0L8 9m4-4 4 4"/><path d="M5 15v3a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-3"/>',
  user: '<circle cx="12" cy="8" r="4"/><path d="M4 20c0-3.5 3.6-6 8-6s8 2.5 8 6"/>',
  search: '<circle cx="11" cy="11" r="6"/><path d="m16 16 4 4"/>',
  menu: '<path d="M4 7h16M4 12h16M4 17h16"/>',
  download: '<path d="M12 4v11m0 0-4-4m4 4 4-4"/><path d="M5 19h14"/>',
  trash: '<path d="M5 7h14M10 7V5h4v2M7 7l1 12h8l1-12"/>',
  info: '<circle cx="12" cy="12" r="9"/><path d="M12 11v5M12 8h.01"/>',
  alert: '<path d="M12 4 3 20h18z"/><path d="M12 10v4M12 17h.01"/>',
  check: '<path d="m5 12 4.5 4.5L19 7"/>',
  x: '<path d="m6 6 12 12M18 6 6 18"/>',
  copy: '<rect x="8" y="8" width="11" height="11" rx="2"/><path d="M5 15V6a1 1 0 0 1 1-1h9"/>',
  logout: '<path d="M10 5H6a1 1 0 0 0-1 1v12a1 1 0 0 0 1 1h4"/><path d="M15 8l4 4-4 4M19 12H9"/>',
  image: '<rect x="4" y="5" width="16" height="14" rx="2"/><circle cx="9" cy="10" r="1.5"/><path d="m5 17 5-4 3 3 3-2 3 3"/>',
  pdf: '<path d="M7 4h7l4 4v11a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z"/><path d="M14 4v4h4M9 14h6M9 17h4"/>',
  document: '<path d="M7 4h7l4 4v11a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z"/><path d="M14 4v4h4M9 12h6M9 15h6"/>',
  text: '<path d="M5 6h14M5 10h14M5 14h9M5 18h6"/>',
  archive: '<rect x="4" y="5" width="16" height="4" rx="1"/><path d="M5 9v9a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1V9M10 13h4"/>',
  other: '<path d="M7 4h7l4 4v11a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z"/><path d="M14 4v4h4"/>',
  cloud: '<path d="M7 18a4 4 0 0 1-.5-7.97A6 6 0 0 1 18 9a4.5 4.5 0 0 1-.5 9z"/>',
};

/** Creates an <svg> icon element. The path markup comes from the constants above only. */
export function icon(name, extraClass = '') {
  const svg = document.createElementNS(SVG_NS, 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('aria-hidden', 'true');
  svg.setAttribute('focusable', 'false');
  svg.setAttribute('class', ('icon ' + extraClass).trim());
  svg.innerHTML = ICONS[name] || ICONS.other;
  return svg;
}

/**
 * Builds an element: h('a', {href: '...', class: 'x'}, 'text', childElement).
 * Strings become text nodes (never parsed as HTML). Attributes set to null/undefined/false are skipped.
 */
export function h(tag, attrs = {}, ...children) {
  const el = document.createElement(tag);
  for (const [key, value] of Object.entries(attrs || {})) {
    if (value === null || value === undefined || value === false) continue;
    if (key === 'class') el.className = value;
    else if (key.startsWith('on') && typeof value === 'function') el.addEventListener(key.slice(2), value);
    else el.setAttribute(key, value === true ? '' : String(value));
  }
  for (const child of children.flat()) {
    if (child === null || child === undefined || child === false) continue;
    el.append(child instanceof Node ? child : document.createTextNode(String(child)));
  }
  return el;
}

export function clear(el) { el.replaceChildren(); return el; }

export function formatBytes(bytes) {
  if (bytes === null || bytes === undefined || Number.isNaN(Number(bytes))) return '-';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  let value = Number(bytes);
  let unit = 0;
  while (value >= 1024 && unit < units.length - 1) { value /= 1024; unit++; }
  const digits = unit === 0 || value >= 100 ? 0 : value >= 10 ? 1 : 2;
  // 1023.99 MB would round to "1024 MB": show it as "1.00 GB" instead.
  if (unit > 0 && unit < units.length - 1 && Number(value.toFixed(digits)) >= 1024) { value /= 1024; unit++; }
  return `${value.toFixed(unit === 0 || value >= 100 ? 0 : value >= 10 ? 1 : 2)} ${units[unit]}`;
}

const dateFormat = new Intl.DateTimeFormat(undefined, { year: 'numeric', month: 'short', day: 'numeric' });
const dateTimeFormat = new Intl.DateTimeFormat(undefined, { year: 'numeric', month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' });
export const formatDate = (iso) => (iso ? dateFormat.format(new Date(iso)) : '-');
export const formatDateTime = (iso) => (iso ? dateTimeFormat.format(new Date(iso)) : '-');

export function timeAgo(iso) {
  const seconds = Math.round((Date.now() - new Date(iso).getTime()) / 1000);
  if (seconds < 45) return 'just now';
  const rtf = new Intl.RelativeTimeFormat(undefined, { numeric: 'auto' });
  const steps = [['minute', 60], ['hour', 3600], ['day', 86400], ['week', 604800], ['month', 2592000]];
  for (let i = steps.length - 1; i >= 0; i--) {
    const [unit, size] = steps[i];
    if (seconds >= size) return rtf.format(-Math.floor(seconds / size), unit);
  }
  return rtf.format(-Math.max(1, Math.round(seconds / 60)), 'minute');
}

/** Groups content types into the few kinds the interface shows. */
export const KINDS = {
  image: { label: 'Images', singular: 'Image', filter: 'image/*' },
  pdf: { label: 'PDFs', singular: 'PDF', filter: 'application/pdf' },
  document: { label: 'Office documents', singular: 'Office document', filter: null },
  text: { label: 'Text and data', singular: 'Text', filter: 'text/*' },
  archive: { label: 'Archives', singular: 'Archive', filter: 'application/zip' },
  other: { label: 'Other', singular: 'File', filter: null },
};

export function kindOf(contentType = '') {
  const t = contentType.toLowerCase();
  if (t.startsWith('image/')) return 'image';
  if (t === 'application/pdf') return 'pdf';
  if (t.startsWith('application/vnd.openxmlformats')) return 'document';
  if (t.startsWith('text/') || t === 'application/json') return 'text';
  if (t === 'application/zip') return 'archive';
  return 'other';
}

export function fileIcon(contentType, large = false) {
  const kind = kindOf(contentType);
  return h('span', { class: `file-icon k-${kind}${large ? ' file-icon-lg' : ''}` }, icon(kind));
}

export function debounce(fn, ms) {
  let timer;
  return (...args) => { clearTimeout(timer); timer = setTimeout(() => fn(...args), ms); };
}

// ------------------------------------------------------------------ toasts

function toastRegion() {
  let region = document.getElementById('toasts');
  if (!region) {
    region = h('div', { id: 'toasts', class: 'toasts', role: 'status', 'aria-live': 'polite' });
    document.body.append(region);
  }
  return region;
}

export function toast(message, kind = 'info') {
  const el = h('div', { class: 'toast' + (kind === 'error' ? ' toast-error' : '') }, message);
  toastRegion().append(el);
  setTimeout(() => el.remove(), kind === 'error' ? 7000 : 4000);
}

// ------------------------------------------------------------------ confirmation dialog

/**
 * Asks the user to confirm. Uses the native <dialog> element: it traps focus, closes on Escape and
 * is announced by screen readers. Resolves true only when the confirm button is pressed.
 */
export function confirmDialog({ title, message, confirmLabel = 'Confirm', danger = false }) {
  return new Promise((resolve) => {
    const confirm = h('button', { class: 'btn ' + (danger ? 'btn-danger' : 'btn-primary'), type: 'button', 'data-role': 'confirm' }, confirmLabel);
    const cancel = h('button', { class: 'btn', type: 'button', 'data-role': 'cancel', autofocus: true }, 'Cancel');
    const dialog = h('dialog', { class: 'dialog', 'aria-labelledby': 'dlg-title', 'aria-describedby': 'dlg-msg' },
      h('div', { class: 'dialog-body' }, h('h2', { id: 'dlg-title' }, title), h('p', { id: 'dlg-msg' }, message)),
      h('div', { class: 'dialog-foot' }, cancel, confirm));
    let result = false;
    confirm.addEventListener('click', () => { result = true; dialog.close(); });
    cancel.addEventListener('click', () => dialog.close());
    dialog.addEventListener('close', () => { dialog.remove(); resolve(result); });
    document.body.append(dialog);
    dialog.showModal();
    cancel.focus();   // the safe choice has focus, so pressing Enter by accident does not delete anything
  });
}

// ------------------------------------------------------------------ buttons, errors, states

/** Shows a spinner and disables the button while an action runs. */
export function setBusy(button, busy, busyLabel) {
  if (busy) {
    button.dataset.label = button.textContent;
    button.disabled = true;
    button.setAttribute('aria-busy', 'true');
    button.replaceChildren(h('span', { class: 'spinner', 'aria-hidden': 'true' }), busyLabel || button.dataset.label);
  } else {
    button.disabled = false;
    button.removeAttribute('aria-busy');
    button.replaceChildren(button.dataset.label || '');
  }
}

export function alertBox(kind, message, details = []) {
  const iconName = { error: 'alert', info: 'info', warn: 'alert', ok: 'check' }[kind];
  const body = h('div', { class: 'alert-body' }, message);
  if (details.length) body.append(h('ul', {}, details.map((d) => h('li', {}, d))));
  return h('div', { class: `alert alert-${kind}`, role: kind === 'error' ? 'alert' : 'status' }, icon(iconName), body);
}

export function stateBlock({ iconName = 'info', error = false, title, text, actions = [] }) {
  return h('div', { class: 'state' },
    h('span', { class: 'state-icon' + (error ? ' state-icon-error' : '') }, icon(iconName)),
    h('h2', {}, title),
    text ? h('p', {}, text) : null,
    actions.length ? h('div', { class: 'page-actions' }, actions) : null);
}

export function skeletonRows(count = 5) {
  return h('div', { 'aria-hidden': 'true' }, Array.from({ length: count }, () =>
    h('div', { class: 'skeleton-row' },
      h('div', { class: 'skeleton skeleton-box' }),
      h('div', { class: 'skeleton skeleton-line', 'data-w': 'long' }))));
}

/** The error of an API call as a short sentence for toasts and inline messages. */
export function messageOf(error) {
  return error && error.message ? error.message : 'Something went wrong. Try again.';
}

/** Only same-site page names are accepted as a post-login destination (prevents open redirects). */
export function safeNext(value) {
  return typeof value === 'string' && /^[a-z]+\.html(\?[A-Za-z0-9=&%_.,*-]*)?$/.test(value) ? value : 'index.html';
}
