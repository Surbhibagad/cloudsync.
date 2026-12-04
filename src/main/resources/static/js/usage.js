// Helpers for showing storage usage (used by the sidebar, the dashboard and the profile page).
import { h, kindOf, KINDS, formatBytes } from './ui.js';

/** Sums the per-content-type rows into the few kinds the interface shows, biggest first. */
export function groupByKind(byContentType = []) {
  const groups = new Map();
  for (const row of byContentType) {
    const kind = kindOf(row.contentType);
    const g = groups.get(kind) || { kind, count: 0, bytes: 0 };
    g.count += Number(row.fileCount);
    g.bytes += Number(row.bytes);
    groups.set(kind, g);
  }
  return [...groups.values()].sort((a, b) => b.bytes - a.bytes);
}

export function percentOf(part, whole) {
  return whole > 0 ? Math.min(100, (part / whole) * 100) : 0;
}

/** Colour level of the plain meter: normal, amber from 80 percent, red from 95 percent. */
export function levelClass(percent) {
  return percent >= 95 ? ' meter-fill-danger' : percent >= 80 ? ' meter-fill-warn' : '';
}

/** A single-colour meter. The accessible name and values are on the element with role="progressbar". */
export function plainMeter(usage, label = 'Storage used') {
  const percent = percentOf(usage.usedBytes + usage.reservedBytes, usage.quotaBytes);
  const fill = h('div', { class: 'meter-fill' + levelClass(percent) });
  fill.style.width = percent.toFixed(1) + '%';
  return h('div', {
    class: 'meter-track', role: 'progressbar', 'aria-label': label,
    'aria-valuemin': 0, 'aria-valuemax': 100, 'aria-valuenow': Math.round(percent),
    'aria-valuetext': `${formatBytes(usage.usedBytes)} of ${formatBytes(usage.quotaBytes)} used`,
  }, fill);
}

/** The storage bar split by file kind, plus a striped segment for space held by uploads in progress. */
export function compositionBar(usage, groups) {
  const total = usage.quotaBytes;
  const track = h('div', {
    class: 'meter-track', role: 'progressbar', 'aria-label': 'Storage used by file type',
    'aria-valuemin': 0, 'aria-valuemax': 100,
    'aria-valuenow': Math.round(percentOf(usage.usedBytes + usage.reservedBytes, total)),
    'aria-valuetext': `${formatBytes(usage.usedBytes)} of ${formatBytes(total)} used`,
  });
  for (const g of groups) {
    const seg = h('div', { class: `meter-seg k-${g.kind}`, title: `${KINDS[g.kind].label}: ${formatBytes(g.bytes)}` });
    seg.style.width = percentOf(g.bytes, total).toFixed(2) + '%';
    track.append(seg);
  }
  if (usage.reservedBytes > 0) {
    const seg = h('div', { class: 'meter-seg meter-seg-reserved', title: `Uploading: ${formatBytes(usage.reservedBytes)}` });
    seg.style.width = percentOf(usage.reservedBytes, total).toFixed(2) + '%';
    track.append(seg);
  }
  return track;
}
