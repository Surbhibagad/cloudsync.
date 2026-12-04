// The frame shared by every signed-in page: sidebar, top bar with search, mobile menu.
// Pages call initShell() first. It checks the session (GET /auth/me). If the cookie is missing or expired,
// api.js sends the browser to the sign-in page and initShell resolves to null, so the page stops.
import { api } from './api.js';
import { h, icon, formatBytes, stateBlock, toast, messageOf } from './ui.js';
import { plainMeter } from './usage.js';

const NAV = [
  ['index.html', 'Dashboard', 'home'],
  ['files.html', 'My files', 'files'],
  ['upload.html', 'Upload', 'upload'],
  ['profile.html', 'Profile', 'user'],
];

function initials(name) {
  const parts = String(name || '?').trim().split(/\s+/);
  return ((parts[0] || '?')[0] + (parts.length > 1 ? parts[parts.length - 1][0] : '')).toUpperCase();
}

export async function initShell(active) {
  const main = document.getElementById('main');
  let user;
  try {
    user = await api.me();
  } catch (e) {
    if (e.status === 401) return null;       // api.js is already redirecting to the sign-in page
    main.replaceChildren(stateBlock({
      iconName: 'alert', error: true, title: 'Cannot load your account', text: messageOf(e),
      actions: [h('button', { class: 'btn btn-primary', type: 'button', onclick: () => location.reload() }, 'Try again')],
    }));
    return null;
  }

  const app = document.getElementById('app');
  const sidebar = document.getElementById('sidebar');
  const topbar = document.getElementById('topbar');

  // ---- sidebar
  const meterBox = h('div', { class: 'side-meter' }, h('div', { class: 'side-meter-text' }, 'Storage'));
  const nav = h('ul', { class: 'nav' }, NAV.map(([href, label, iconName]) =>
    h('li', {}, h('a', { class: 'nav-link', href, 'aria-current': href === active ? 'page' : null }, icon(iconName), label))));
  const signOut = h('button', { class: 'btn btn-ghost btn-sm btn-icon', type: 'button', title: 'Sign out', 'aria-label': 'Sign out' }, icon('logout'));
  signOut.addEventListener('click', async () => {
    signOut.disabled = true;
    try { await api.logout(); } catch { /* the cookie may already be gone: leave anyway */ }
    location.replace('login.html');
  });
  sidebar.append(
    h('a', { class: 'brand', href: 'index.html' }, icon('logo', 'brand-mark'), 'CloudSync'),
    h('nav', { 'aria-label': 'Main' }, nav),
    h('div', { class: 'side-foot' }, meterBox,
      h('div', { class: 'user-chip' },
        h('span', { class: 'avatar', 'aria-hidden': 'true' }, initials(user.name)),
        h('div', { class: 'user-chip-text' }, h('div', { class: 'user-chip-name' }, user.name), h('div', { class: 'user-chip-email' }, user.email)),
        signOut)));

  // ---- top bar: menu button (small screens) and file search
  const menuButton = h('button', { class: 'btn btn-icon menu-button', type: 'button', 'aria-label': 'Open menu', 'aria-expanded': 'false', 'aria-controls': 'sidebar' }, icon('menu'));
  const queryNow = new URLSearchParams(location.search).get('q') || '';
  const search = h('form', { class: 'search', action: 'files.html', method: 'get', role: 'search' },
    h('label', { class: 'visually-hidden', for: 'global-search' }, 'Search files by name'),
    icon('search'),
    h('input', { class: 'input', id: 'global-search', type: 'search', name: 'q', maxlength: '100', placeholder: 'Search files by name', autocomplete: 'off', value: active === 'files.html' ? null : queryNow || null }));
  topbar.append(menuButton, search,
    h('div', { class: 'topbar-actions' }, h('a', { class: 'btn btn-primary', href: 'upload.html' }, icon('upload'), 'Upload')));
  // On the files page the page's own search box is used, so the top-bar one is hidden there.
  if (active === 'files.html') search.hidden = true;

  // ---- mobile menu
  let scrim = null;
  const setOpen = (open) => {
    app.classList.toggle('nav-open', open);
    menuButton.setAttribute('aria-expanded', String(open));
    menuButton.setAttribute('aria-label', open ? 'Close menu' : 'Open menu');
    if (open && !scrim) {
      scrim = h('div', { class: 'scrim', onclick: () => setOpen(false) });
      app.append(scrim);
    } else if (!open && scrim) { scrim.remove(); scrim = null; }
    if (open) sidebar.querySelector('.nav-link').focus(); else if (document.activeElement && sidebar.contains(document.activeElement)) menuButton.focus();
  };
  menuButton.addEventListener('click', () => setOpen(!app.classList.contains('nav-open')));
  document.addEventListener('keydown', (e) => { if (e.key === 'Escape' && app.classList.contains('nav-open')) setOpen(false); });

  // ---- sidebar meter (loaded after the page frame is on screen)
  async function refreshMeter() {
    try {
      const usage = await api.usage();
      meterBox.replaceChildren(
        h('div', { class: 'side-meter-text' }, h('span', {}, 'Storage'),
          h('span', { class: 'side-meter-strong' }, `${formatBytes(usage.usedBytes + usage.reservedBytes)} of ${formatBytes(usage.quotaBytes)}`)),
        plainMeter(usage));
      return usage;
    } catch (e) {
      if (e.status !== 401) meterBox.replaceChildren(h('div', { class: 'side-meter-text' }, 'Storage usage unavailable'));
      return null;
    }
  }
  refreshMeter();

  return { user, refreshMeter };
}

export { toast };
