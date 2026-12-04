import { api } from './api.js';
import { initShell } from './shell.js';
import { KINDS, formatBytes, formatDate, h, icon, messageOf, skeletonRows, stateBlock } from './ui.js';
import { compositionBar, groupByKind, percentOf } from './usage.js';

const main = document.getElementById('main');

function storageCard(usage) {
  const groups = groupByKind(usage.byContentType);
  const used = usage.usedBytes + usage.reservedBytes;
  return h('section', { class: 'card', 'aria-labelledby': 'storage-title' },
    h('div', { class: 'card-head' }, h('h2', { id: 'storage-title' }, 'Storage')),
    h('div', { class: 'card-pad' },
      h('p', {}, h('strong', {}, formatBytes(used)), ` of ${formatBytes(usage.quotaBytes)} used (${percentOf(used, usage.quotaBytes).toFixed(1)}%)`),
      h('p', { class: 'hint' }, `${usage.fileCount} ${usage.fileCount === 1 ? 'file' : 'files'}, ${formatBytes(usage.availableBytes)} free`),
      h('div', { class: 'storage-spacer' }, compositionBar(usage, groups)),
      groups.length ? h('ul', { class: 'legend', 'aria-label': 'Storage by file type' }, groups.map((g) =>
        h('li', {}, h('div', { class: 'legend-item' }, h('span', { class: `swatch k-${g.kind}` }),
          h('span', { class: 'legend-text' }, h('span', { class: 'legend-name' }, KINDS[g.kind].label), h('br'),
            h('span', { class: 'legend-sub' }, `${g.count} ${g.count === 1 ? 'file' : 'files'}, ${formatBytes(g.bytes)}`)))))) : null));
}

const shell = await initShell('profile.html');
if (shell) {
  const { user } = shell;
  main.replaceChildren(
    h('div', { class: 'page-head' }, h('div', {}, h('h1', {}, 'Profile'), h('p', { class: 'page-sub' }, 'Your account and storage.'))),
    h('div', { class: 'grid-2' },
      h('section', { class: 'card', 'aria-labelledby': 'account-title' },
        h('div', { class: 'card-head' }, h('h2', { id: 'account-title' }, 'Account')),
        h('dl', { class: 'dl card-pad' },
          h('dt', {}, 'Name'), h('dd', {}, user.name),
          h('dt', {}, 'Email'), h('dd', {}, user.email),
          h('dt', {}, 'Member since'), h('dd', {}, formatDate(user.createdAt)),
          h('dt', {}, 'Account ID'), h('dd', {}, h('code', {}, user.id)))),
      h('div', { id: 'storage-slot', class: 'card' }, skeletonRows(3))),
    h('section', { class: 'card', 'aria-labelledby': 'session-title' },
      h('div', { class: 'card-head' }, h('h2', { id: 'session-title' }, 'Session')),
      h('div', { class: 'card-pad' },
        h('p', { class: 'muted' }, 'You stay signed in for a limited time. Sign out when you use a shared computer.'),
        h('p', {}, h('button', { class: 'btn', id: 'sign-out', type: 'button' }, icon('logout'), 'Sign out')))));
  document.title = 'Profile - CloudSync';
  main.setAttribute('aria-busy', 'false');
  document.getElementById('sign-out').addEventListener('click', async (e) => {
    e.currentTarget.disabled = true;
    try { await api.logout(); } catch { /* leave anyway */ }
    location.replace('login.html');
  });
  const slot = document.getElementById('storage-slot');
  try {
    slot.replaceWith(storageCard(await api.usage()));
  } catch (e) {
    if (e.status !== 401) slot.replaceChildren(stateBlock({ iconName: 'alert', error: true, title: 'Cannot load storage usage', text: messageOf(e),
      actions: [h('button', { class: 'btn btn-primary', type: 'button', onclick: () => location.reload() }, 'Try again')] }));
  }
}
