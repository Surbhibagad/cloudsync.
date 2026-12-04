import { api } from './api.js';
import { initShell } from './shell.js';
import { KINDS, confirmDialog, debounce, fileIcon, formatBytes, formatDateTime, h, icon, kindOf, messageOf, skeletonRows, stateBlock, timeAgo, toast } from './ui.js';

const PAGE_SIZE = 20;
const main = document.getElementById('main');

const TYPES = [['', 'All files'], ['image', 'Images'], ['pdf', 'PDFs'], ['text', 'Text and data'], ['archive', 'Archives']];
const SORTS = [
  ['uploadedAt,desc', 'Newest first'], ['uploadedAt,asc', 'Oldest first'],
  ['originalFilename,asc', 'Name A to Z'], ['originalFilename,desc', 'Name Z to A'],
  ['sizeBytes,desc', 'Largest first'], ['sizeBytes,asc', 'Smallest first'],
];

// The state of the page lives in the address bar, so a filtered list can be bookmarked, shared and survives reload.
const params = new URLSearchParams(location.search);
const state = {
  q: (params.get('q') || '').slice(0, 100),
  type: TYPES.some(([k]) => k === params.get('type')) ? params.get('type') : '',
  sort: SORTS.some(([k]) => k === params.get('sort')) ? params.get('sort') : 'uploadedAt,desc',
  page: Math.max(0, parseInt(params.get('page') || '0', 10) || 0),
};

let shell = null;
let sequence = 0;            // identifies the newest request, so a slow old answer never overwrites a newer one
let controller = null;

const results = h('div', { 'aria-live': 'off' });
const count = h('p', { class: 'muted', role: 'status', 'aria-live': 'polite' });
const searchInput = h('input', { class: 'input', id: 'file-search', type: 'search', maxlength: '100', placeholder: 'Search by file name', autocomplete: 'off', value: state.q || null });
const sortSelect = h('select', { class: 'select', id: 'sort' }, SORTS.map(([value, label]) => h('option', { value, selected: value === state.sort }, label)));
const chipBox = h('div', { class: 'chips', role: 'group', 'aria-label': 'Filter by file type' });

function syncUrl() {
  const p = new URLSearchParams();
  if (state.q) p.set('q', state.q);
  if (state.type) p.set('type', state.type);
  if (state.sort !== 'uploadedAt,desc') p.set('sort', state.sort);
  if (state.page) p.set('page', String(state.page));
  history.replaceState(null, '', p.toString() ? `?${p}` : location.pathname);
}

function renderChips() {
  chipBox.replaceChildren(...TYPES.map(([key, label]) =>
    h('button', { class: 'chip', type: 'button', 'aria-pressed': String(state.type === key), onclick: () => { state.type = key; state.page = 0; renderChips(); load(); } }, label)));
}

function row(file) {
  const link = h('a', { class: 'file-name', href: `file.html?id=${encodeURIComponent(file.id)}` }, file.originalFilename);
  const del = h('button', { class: 'btn btn-sm btn-icon btn-danger-ghost', type: 'button', title: 'Delete', 'aria-label': `Delete ${file.originalFilename}` }, icon('trash'));
  del.addEventListener('click', () => deleteFile(file));
  return h('tr', {},
    h('td', { class: 'cell-name' }, h('div', { class: 'file-cell' }, fileIcon(file.contentType), link)),
    h('td', { 'data-label': 'Type' }, KINDS[kindOf(file.contentType)].singular),
    h('td', { class: 'num', 'data-label': 'Size' }, formatBytes(file.sizeBytes)),
    h('td', { class: 'nowrap', 'data-label': 'Uploaded' }, h('time', { datetime: file.uploadedAt, title: formatDateTime(file.uploadedAt) }, timeAgo(file.uploadedAt))),
    h('td', { class: 'actions' }, h('div', { class: 'row-actions' },
      h('a', { class: 'btn btn-sm btn-icon', href: api.downloadUrl(file.id), title: 'Download', 'aria-label': `Download ${file.originalFilename}` }, icon('download')),
      del)));
}

function table(files) {
  return h('div', { class: 'table-wrap' }, h('table', { class: 'table' },
    h('caption', { class: 'visually-hidden' }, 'Your files'),
    h('thead', {}, h('tr', {},
      h('th', { scope: 'col' }, 'Name'), h('th', { scope: 'col' }, 'Type'), h('th', { scope: 'col', class: 'num' }, 'Size'),
      h('th', { scope: 'col' }, 'Uploaded'), h('th', { scope: 'col' }, h('span', { class: 'visually-hidden' }, 'Actions')))),
    h('tbody', {}, files.map(row))));
}

function pager(page) {
  if (page.totalPages <= 1) return null;
  const from = page.page * page.size + 1;
  const to = Math.min(page.totalElements, from + page.content.length - 1);
  const go = (n) => { state.page = n; load(); window.scrollTo({ top: 0 }); };
  return h('div', { class: 'pager' },
    h('span', { class: 'muted' }, `Showing ${from} to ${to} of ${page.totalElements}`),
    h('div', { class: 'pager-buttons' },
      h('button', { class: 'btn btn-sm', type: 'button', disabled: page.page === 0, onclick: () => go(page.page - 1) }, 'Previous'),
      h('button', { class: 'btn btn-sm', type: 'button', disabled: page.page >= page.totalPages - 1, onclick: () => go(page.page + 1) }, 'Next')));
}

function emptyState() {
  const filtered = state.q || state.type;
  return filtered
    ? stateBlock({ iconName: 'search', title: 'No files match', text: 'Try a different name or type, or clear the filters.',
        actions: [h('button', { class: 'btn', type: 'button', onclick: clearFilters }, 'Clear filters')] })
    : stateBlock({ iconName: 'upload', title: 'No files yet', text: 'Upload your first file and it will show up here.',
        actions: [h('a', { class: 'btn btn-primary', href: 'upload.html' }, 'Upload a file')] });
}

function clearFilters() {
  state.q = ''; state.type = ''; state.page = 0; searchInput.value = '';
  renderChips(); load();
}

async function load() {
  const mine = ++sequence;
  if (controller) controller.abort();
  controller = new AbortController();
  syncUrl();
  results.setAttribute('aria-busy', 'true');
  results.replaceChildren(skeletonRows(6));
  try {
    const page = await api.listFiles({
      q: state.q, contentType: state.type ? KINDS[state.type].filter : '', sort: state.sort, page: state.page, size: PAGE_SIZE,
    }, controller.signal);
    if (mine !== sequence) return;
    if (page.content.length === 0 && page.page > 0) { state.page = Math.max(0, page.totalPages - 1); return load(); }
    results.replaceChildren(...(page.content.length ? [table(page.content), pager(page)] : [emptyState()]).filter(Boolean));
    count.textContent = page.totalElements === 0 ? 'No files found.' : `${page.totalElements} ${page.totalElements === 1 ? 'file' : 'files'} found.`;
  } catch (e) {
    if (e.name === 'AbortError' || mine !== sequence) return;
    if (e.status === 401) return;
    count.textContent = '';
    results.replaceChildren(stateBlock({ iconName: 'alert', error: true, title: 'Cannot load your files', text: messageOf(e),
      actions: [h('button', { class: 'btn btn-primary', type: 'button', onclick: load }, 'Try again')] }));
  } finally {
    if (mine === sequence) results.setAttribute('aria-busy', 'false');
  }
}

async function deleteFile(file) {
  const ok = await confirmDialog({
    title: 'Delete this file?',
    message: `"${file.originalFilename}" will be permanently deleted. This cannot be undone.`,
    confirmLabel: 'Delete file', danger: true,
  });
  if (!ok) return;
  try {
    await api.deleteFile(file.id);
    toast('File deleted');
    shell.refreshMeter();
    load();
  } catch (e) {
    if (e.status === 404) { toast('That file was already deleted.'); load(); }
    else toast(messageOf(e), 'error');
  }
}

shell = await initShell('files.html');
if (shell) {
  searchInput.addEventListener('input', debounce(() => {
    const value = searchInput.value.trim();
    if (value === state.q) return;
    state.q = value; state.page = 0; load();
  }, 300));
  sortSelect.addEventListener('change', () => { state.sort = sortSelect.value; state.page = 0; load(); });

  main.replaceChildren(
    h('div', { class: 'page-head' },
      h('div', {}, h('h1', {}, 'My files'), h('p', { class: 'page-sub' }, 'Search, filter and manage everything you have uploaded.')),
      h('div', { class: 'page-actions' }, h('a', { class: 'btn btn-primary', href: 'upload.html' }, icon('upload'), 'Upload files'))),
    h('section', { class: 'card', 'aria-label': 'Files' },
      h('div', { class: 'toolbar' },
        h('div', { class: 'search' },
          h('label', { class: 'visually-hidden', for: 'file-search' }, 'Search files by name'), icon('search'), searchInput),
        h('div', { class: 'toolbar-sort' }, h('label', { class: 'label', for: 'sort' }, 'Sort by'), sortSelect)),
      h('div', { class: 'toolbar' }, chipBox, count),
      results));
  document.title = 'My files - CloudSync';
  renderChips();
  main.setAttribute('aria-busy', 'false');
  await load();
}
