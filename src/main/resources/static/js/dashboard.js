import { api } from './api.js';
import { initShell } from './shell.js';
import { KINDS, alertBox, fileIcon, formatBytes, h, icon, messageOf, skeletonRows, stateBlock, timeAgo, formatDateTime } from './ui.js';
import { compositionBar, groupByKind, percentOf } from './usage.js';

const main = document.getElementById('main');

function storageCard(usage, groups, duplicates) {
  const used = usage.usedBytes + usage.reservedBytes;
  const percent = percentOf(used, usage.quotaBytes);
  const wasted = duplicates ? duplicates.reduce((sum, g) => sum + Number(g.wastedBytes), 0) : null;

  const legend = groups.length
    ? h('ul', { class: 'legend', 'aria-label': 'Browse files by type' }, groups.map((g) => {
        const k = KINDS[g.kind];
        const text = h('span', { class: 'legend-text' },
          h('span', { class: 'legend-name' }, k.label), h('br'),
          h('span', { class: 'legend-sub' }, `${g.count} ${g.count === 1 ? 'file' : 'files'}, ${formatBytes(g.bytes)}`));
        const swatch = h('span', { class: `swatch k-${g.kind}` });
        return h('li', {}, k.filter
          ? h('a', { class: 'legend-item', href: `files.html?type=${g.kind}` }, swatch, text)
          : h('div', { class: 'legend-item' }, swatch, text));
      }))
    : null;

  return h('section', { class: 'card storage-hero', 'aria-labelledby': 'storage-title' },
    h('div', { class: 'storage-figures' },
      h('div', {}, h('h2', { id: 'storage-title', class: 'visually-hidden' }, 'Storage'),
        h('div', { class: 'storage-used' }, formatBytes(used), ' ', h('span', { class: 'storage-of' }, `of ${formatBytes(usage.quotaBytes)}`))),
      h('div', { class: 'storage-meta' }, `${percent < 10 ? percent.toFixed(1) : Math.round(percent)}% used`)),
    compositionBar(usage, groups),
    legend,
    h('div', { class: 'storage-stats' },
      h('div', {}, h('div', { class: 'stat-label' }, 'Total files'), h('div', { class: 'stat-value', id: 'stat-files' }, String(usage.fileCount))),
      h('div', {}, h('div', { class: 'stat-label' }, 'Free space'), h('div', { class: 'stat-value' }, formatBytes(usage.availableBytes))),
      h('div', {}, h('div', { class: 'stat-label' }, 'Space used by duplicate copies'),
        h('div', { class: 'stat-value' }, wasted === null ? '-' : wasted === 0 ? 'None' : formatBytes(wasted)))));
}

function recentCard(page) {
  const files = page.content;
  const head = h('div', { class: 'card-head' }, h('h2', {}, 'Recent uploads'),
    h('a', { class: 'btn btn-ghost btn-sm', href: 'files.html' }, 'View all files'));
  if (files.length === 0) {
    return h('section', { class: 'card', 'aria-labelledby': 'recent-title' }, head,
      stateBlock({ iconName: 'upload', title: 'No files yet', text: 'Upload your first file and it will show up here.',
        actions: [h('a', { class: 'btn btn-primary', href: 'upload.html' }, 'Upload a file')] }));
  }
  const rows = files.map((f) => h('tr', {},
    h('td', { class: 'cell-name' }, h('div', { class: 'file-cell' }, fileIcon(f.contentType),
      h('a', { class: 'file-name', href: `file.html?id=${encodeURIComponent(f.id)}` }, f.originalFilename))),
    h('td', { class: 'num', 'data-label': 'Size' }, formatBytes(f.sizeBytes)),
    h('td', { class: 'nowrap', 'data-label': 'Uploaded' }, h('time', { datetime: f.uploadedAt, title: formatDateTime(f.uploadedAt) }, timeAgo(f.uploadedAt))),
    h('td', { class: 'actions' }, h('a', { class: 'btn btn-sm', href: api.downloadUrl(f.id), 'aria-label': `Download ${f.originalFilename}` }, icon('download'), 'Download'))));
  const heading = head.querySelector('h2');
  heading.id = 'recent-title';
  return h('section', { class: 'card', 'aria-labelledby': 'recent-title' }, head,
    h('div', { class: 'table-wrap' }, h('table', { class: 'table' },
      h('thead', {}, h('tr', {}, h('th', { scope: 'col' }, 'Name'), h('th', { scope: 'col', class: 'num' }, 'Size'), h('th', { scope: 'col' }, 'Uploaded'), h('th', { scope: 'col' }, h('span', { class: 'visually-hidden' }, 'Actions')))),
      h('tbody', {}, rows))));
}

async function render(user) {
  main.setAttribute('aria-busy', 'true');
  main.replaceChildren(
    h('div', { class: 'page-head' }, h('div', {}, h('h1', {}, `Welcome back, ${user.name.split(' ')[0]}`), h('p', { class: 'page-sub' }, 'Here is what is in your storage.')),
      h('div', { class: 'page-actions' }, h('a', { class: 'btn btn-primary', href: 'upload.html' }, icon('upload'), 'Upload files'))),
    h('div', { class: 'card' }, skeletonRows(3)),
    h('div', { class: 'card' }, skeletonRows(4)));

  const [usageR, recentR, dupR] = await Promise.allSettled([
    api.usage(),
    api.listFiles({ size: 5, sort: 'uploadedAt,desc' }),
    api.duplicates(),
  ]);
  if ([usageR, recentR].some((r) => r.status === 'rejected' && r.reason && r.reason.status === 401)) return;

  const retry = h('button', { class: 'btn btn-primary', type: 'button', onclick: () => render(user) }, 'Try again');
  const failure = (reason, title) => h('div', { class: 'card' }, stateBlock({ iconName: 'alert', error: true, title, text: messageOf(reason), actions: [retry.cloneNode(true)] }));

  const parts = [main.firstElementChild];
  parts.push(usageR.status === 'fulfilled'
    ? storageCard(usageR.value, groupByKind(usageR.value.byContentType), dupR.status === 'fulfilled' ? dupR.value : null)
    : failure(usageR.reason, 'Cannot load your storage usage'));
  parts.push(recentR.status === 'fulfilled' ? recentCard(recentR.value) : failure(recentR.reason, 'Cannot load recent uploads'));
  main.replaceChildren(...parts);
  main.querySelectorAll('.state .btn-primary').forEach((b) => b.addEventListener('click', () => render(user)));
  main.setAttribute('aria-busy', 'false');
}

const shell = await initShell('index.html');
if (shell) {
  document.title = 'Dashboard - CloudSync';
  await render(shell.user);
}
