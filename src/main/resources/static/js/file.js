import { api } from './api.js';
import { initShell } from './shell.js';
import { KINDS, alertBox, confirmDialog, fileIcon, formatBytes, formatDateTime, h, icon, kindOf, messageOf, skeletonRows, stateBlock, toast } from './ui.js';

const main = document.getElementById('main');
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function notFound(text) {
  main.replaceChildren(h('div', { class: 'card' }, stateBlock({
    iconName: 'search', title: 'File not found', text,
    actions: [h('a', { class: 'btn btn-primary', href: 'files.html' }, 'Back to my files')],
  })));
}

async function copyText(text, button) {
  try {
    await navigator.clipboard.writeText(text);
    toast('Copied to clipboard');
  } catch {
    // Clipboard access can be blocked (for example on plain http). Select the text so Ctrl+C works.
    const code = button.closest('.hash').querySelector('code');
    const range = document.createRange();
    range.selectNodeContents(code);
    const selection = getSelection();
    selection.removeAllRanges();
    selection.addRange(range);
    toast('Press Ctrl+C to copy the selected text');
  }
}

function render(file, copies, shell) {
  const kind = kindOf(file.contentType);
  const copyButton = h('button', { class: 'btn btn-sm', type: 'button' }, icon('copy'), 'Copy');
  copyButton.addEventListener('click', () => copyText(file.sha256, copyButton));
  const del = h('button', { class: 'btn btn-danger-ghost', type: 'button' }, icon('trash'), 'Delete');
  del.addEventListener('click', async () => {
    const ok = await confirmDialog({
      title: 'Delete this file?', message: `"${file.originalFilename}" will be permanently deleted. This cannot be undone.`,
      confirmLabel: 'Delete file', danger: true,
    });
    if (!ok) return;
    del.disabled = true;
    try {
      await api.deleteFile(file.id);
      location.replace('files.html');
    } catch (e) {
      del.disabled = false;
      if (e.status === 404) location.replace('files.html');
      else toast(messageOf(e), 'error');
    }
  });

  const preview = kind === 'image'
    ? h('div', { class: 'preview' }, h('img', { src: api.downloadUrl(file.id), alt: `Preview of ${file.originalFilename}` }))
    : null;

  const copiesBox = copies.length
    ? alertBox('warn', `You have ${copies.length} other ${copies.length === 1 ? 'copy' : 'copies'} of this file with identical content.`)
    : null;
  if (copiesBox) {
    copiesBox.querySelector('.alert-body').append(h('ul', {}, copies.map((c) =>
      h('li', {}, h('a', { href: `file.html?id=${encodeURIComponent(c.id)}` }, c.originalFilename), ` (${formatBytes(c.sizeBytes)})`))));
  }

  main.replaceChildren(
    h('nav', { class: 'breadcrumb', 'aria-label': 'Breadcrumb' }, h('a', { href: 'files.html' }, 'My files'), h('span', { 'aria-hidden': 'true' }, '/'),
      h('span', { class: 'breadcrumb-current', 'aria-current': 'page' }, file.originalFilename)),
    h('div', { class: 'detail-head' }, fileIcon(file.contentType, true),
      h('div', { class: 'detail-title' }, h('h1', {}, file.originalFilename), h('p', { class: 'page-sub' }, `${KINDS[kind].singular}, ${formatBytes(file.sizeBytes)}`)),
      h('div', { class: 'page-actions' },
        h('a', { class: 'btn btn-primary', href: api.downloadUrl(file.id) }, icon('download'), 'Download'), del)),
    copiesBox,
    h('section', { class: 'card', 'aria-labelledby': 'details-title' }, preview,
      h('div', { class: 'card-head' }, h('h2', { id: 'details-title' }, 'File details')),
      h('dl', { class: 'dl card-pad' },
        h('dt', {}, 'File name'), h('dd', {}, file.originalFilename),
        h('dt', {}, 'Type'), h('dd', {}, file.contentType),
        h('dt', {}, 'Size'), h('dd', {}, `${formatBytes(file.sizeBytes)} (${Number(file.sizeBytes).toLocaleString()} bytes)`),
        h('dt', {}, 'Uploaded'), h('dd', {}, formatDateTime(file.uploadedAt)),
        h('dt', {}, 'SHA-256'), h('dd', {}, h('div', { class: 'hash' }, h('code', {}, file.sha256), copyButton)),
        h('dt', {}, 'File ID'), h('dd', {}, h('code', {}, file.id)))));
  document.title = `${file.originalFilename} - CloudSync`;
  main.setAttribute('aria-busy', 'false');
}

const shell = await initShell('files.html');
if (shell) {
  const id = new URLSearchParams(location.search).get('id') || '';
  if (!UUID.test(id)) {
    notFound('This link does not point to a file.');
  } else {
    main.replaceChildren(h('div', { class: 'card' }, skeletonRows(4)));
    try {
      const [file, groups] = await Promise.all([api.getFile(id), api.duplicates().catch(() => [])]);
      const group = groups.find((g) => (g.files || []).some((f) => f.id === file.id));
      render(file, group ? group.files.filter((f) => f.id !== file.id) : [], shell);
    } catch (e) {
      if (e.status === 404) notFound('It may have been deleted, or it belongs to another account.');
      else if (e.status !== 401) {
        main.replaceChildren(h('div', { class: 'card' }, stateBlock({
          iconName: 'alert', error: true, title: 'Cannot load this file', text: messageOf(e),
          actions: [h('button', { class: 'btn btn-primary', type: 'button', onclick: () => location.reload() }, 'Try again')] })));
      }
    }
  }
}
