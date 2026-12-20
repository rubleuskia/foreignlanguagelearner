'use strict';
// "Out of sync here" reports from the book player: read-only list from DynamoDB, a detail drawer and local triage.
const syncState = {data: null, filter: 'open', selected: null, sequence: 0};
const syncKinds = {early: 'Подсветка раньше звука', late: 'Подсветка отстаёт', wrong_text: 'Не тот текст', stuck: 'Застряла / пропала', other: 'Другое'};
const syncStatuses = {new: 'Новый', investigating: 'В работе', fixed: 'Исправлен', wontfix: 'Не исправляем'};
const syncTones = {new: 'failed', investigating: 'running', fixed: 'passed', wontfix: 'consumed'};

function syncTime(seconds) {
  if (seconds == null || !isFinite(seconds)) return '—';
  const total = Math.max(0, seconds), h = Math.floor(total / 3600), m = Math.floor(total % 3600 / 60), s = (total % 60).toFixed(1).padStart(4, '0');
  return (h ? h + ':' + String(m).padStart(2, '0') : m) + ':' + s;
}
function syncStatus(row) { return row.triage?.status || 'new'; }
function syncOpen(row) { return ['new', 'investigating'].includes(syncStatus(row)); }
function syncActive(report) { return report.segments.find(s => s.active) || [...report.segments].reverse().find(s => s.start != null && s.start <= report.playback.position); }

async function loadSync(button) {
  const sequence = ++syncState.sequence;
  $('sync-note').textContent = 'Загрузка…';
  try {
    const data = await api('/api/sync-reports?days=' + encodeURIComponent($('sync-days').value), undefined, {background: !button, buttons: button ? [button] : []});
    if (sequence !== syncState.sequence) return;
    if (data.available === false) throw Error(data.error || data.message || 'Данные недоступны.');
    syncState.data = data; renderSync();
  } catch (error) {
    if (sequence !== syncState.sequence) return;
    $('sync-note').textContent = error.message;
    $('sync-metrics').replaceChildren(monitorCard('Отчёты', '—', 'Проверьте профиль и права DynamoDB'));
  }
}

function renderSync() {
  const data = syncState.data; if (!data) return;
  const reports = data.reports, open = reports.filter(syncOpen);
  const kinds = Object.entries(reports.reduce((all, row) => (all[row.report.kind] = (all[row.report.kind] || 0) + 1, all), {})).sort((a, b) => b[1] - a[1]);
  const places = reports.reduce((all, row) => { const key = row.report.book.title + ' · ' + row.report.track.title; all[key] = (all[key] || 0) + 1; return all; }, {});
  const hottest = Object.entries(places).sort((a, b) => b[1] - a[1])[0];
  $('sync-metrics').replaceChildren(
    monitorCard('Отчёты', reports.length, 'за ' + data.days + ' дней'),
    monitorCard('Не разобраны', open.length, open.length ? 'новые и в работе' : 'всё разобрано', open.length ? 'bad' : null),
    monitorCard('Частая проблема', kinds.length ? syncKinds[kinds[0][0]] || kinds[0][0] : '—', kinds.length ? kinds[0][1] + ' отч.' : ''),
    monitorCard('Чаще всего', hottest ? hottest[1] + ' отч.' : '—', hottest ? hottest[0] : 'нет отчётов'));
  const badge = $('nav-sync-badge'); badge.hidden = !open.length; badge.textContent = open.length;
  $('sync-time').textContent = date(data.checked_at);
  $('sync-note').textContent = (!data.complete ? 'Список неполный. ' : '') + data.scope + (monitorWarnings(data) ? ' · ' + monitorWarnings(data) : '');
  const query = $('sync-search').value.trim().toLowerCase();
  const rows = reports.filter(row => syncState.filter === 'all' || (syncState.filter === 'open' ? syncOpen(row) : syncStatus(row) === 'fixed'))
    .filter(row => !query || [row.report.book.title, row.report.track.title, row.report.comment, syncActive(row.report)?.text, row.triage?.note]
      .some(text => (text || '').toLowerCase().includes(query)));
  const box = $('sync-reports'); box.classList.toggle('empty', !rows.length);
  if (!rows.length) { box.replaceChildren(element('p', reports.length ? 'Нет отчётов под этот фильтр.' : 'Отчётов за период нет.', 'empty')); return; }
  const table = element('table', null, 'data-table clickable-rows'), head = element('tr');
  ['Получен', 'Книга / глава', 'Позиция', 'Проблема', 'Реплика', 'Статус'].forEach(h => head.append(element('th', h)));
  const thead = element('thead'); thead.append(head); table.append(thead);
  const body = element('tbody');
  for (const row of rows) {
    const r = row.report, line = element('tr'); line.tabIndex = 0;
    const place = element('td'); place.append(element('strong', r.book.title), element('div', `${r.track.index + 1}/${r.book.track_count} · ${r.track.title}`, 'muted'));
    const kind = element('td', syncKinds[r.kind] || r.kind); if (r.comment) { kind.append(element('div', r.comment, 'muted clamp')); }
    const status = element('td'); status.append(pill(syncTones[syncStatus(row)], syncStatuses[syncStatus(row)]));
    line.append(element('td', date(row.received_at * 1000)), place, element('td', syncTime(r.playback.position)), kind, element('td', syncActive(r)?.text || '—', 'clamp'), status);
    line.onclick = () => showSync(row.id);
    line.onkeydown = event => { if (event.key === 'Enter') showSync(row.id); };
    body.append(line);
  }
  table.append(body); box.replaceChildren(table);
}

function showSync(id) {
  const row = syncState.data?.reports.find(item => item.id === id); if (!row) return;
  syncState.selected = id;
  const r = row.report, position = r.playback.position;
  $('sync-title').textContent = r.book.title + ' · ' + r.track.title;
  $('sync-meta').replaceChildren(pill(syncTones[syncStatus(row)], syncStatuses[syncStatus(row)]), element('span', syncKinds[r.kind] || r.kind),
    element('span', 'Позиция ' + syncTime(position)), element('span', 'Получен ' + date(row.received_at * 1000)));
  const fact = (label, value) => { const box = element('div', null, 'fact'); box.append(element('span', label), element('strong', value == null || value === '' ? '—' : String(value))); return box; };
  $('sync-facts').replaceChildren(
    fact('Книга в каталоге', r.book.library_id || 'Импортирована пользователем'), fact('Язык', r.book.language), fact('Ревизия ресурсов', r.book.resource_revision),
    fact('Глава', `${r.track.index + 1} из ${r.book.track_count} · ${r.track.id}`), fact('Длительность главы', syncTime(r.track.duration)),
    fact('Статус выравнивания', r.track.alignment_status), fact('Тайминги слов', r.track.has_word_timings ? 'есть' : 'нет'),
    fact('Скорость / играло', `${r.playback.rate}× · ${r.playback.playing ? 'да' : 'на паузе'}`), fact('Приложение', r.client.app_version),
    fact('Устройство', `${r.client.device} · ${r.client.os}`), fact('Локаль', r.client.locale), fact('Отправлен с устройства', date(r.reported_at)));
  $('sync-comment').hidden = !r.comment; $('sync-comment').textContent = r.comment ? '«' + r.comment + '»' : '';
  const timeline = $('sync-timeline'); timeline.replaceChildren();
  let marked = false;
  for (const segment of r.segments) {
    if (!marked && segment.start != null && segment.start > position) { timeline.append(syncMarker(position)); marked = true; }
    const line = element('div', null, 'sync-cue' + (segment.active ? ' active' : '') + (segment.start == null ? ' untimed' : ''));
    const range = segment.start == null ? 'без времени' : `${syncTime(segment.start)} – ${syncTime(segment.end)}`;
    line.append(element('span', '#' + segment.index + ' · ' + range, 'sync-cue-time'), element('span', segment.text));
    timeline.append(line);
    if (segment.active) { timeline.append(syncMarker(position, segment)); marked = true; }
  }
  if (!marked) timeline.append(syncMarker(position));
  if (!r.segments.length) timeline.append(element('p', 'Реплик нет.', 'empty-inline'));
  const words = $('sync-words'); words.replaceChildren();
  const nearest = r.words.reduce((best, word, index) => best == null || Math.abs(word.start - position) < Math.abs(r.words[best].start - position) ? index : best, null);
  r.words.forEach((word, index) => {
    const zero = word.end <= word.start;
    const chip = element('span', null, 'sync-word' + (zero ? ' zero' : '') + (index === nearest ? ' near' : '') + (word.spoken ? '' : ' silent'));
    chip.title = zero ? 'Слово без тайминга (начало = конец)' : `${syncTime(word.start)} – ${syncTime(word.end)}`;
    chip.append(element('b', word.text || '·'), element('small', syncTime(word.start)));
    words.append(chip);
  });
  if (!r.words.length) words.append(element('p', r.track.has_word_timings ? 'Тайминги слов не попали в отчёт.' : 'У главы нет таймингов слов.', 'empty-inline'));
  $('sync-status').value = syncStatus(row); $('sync-triage-note').value = row.triage?.note || '';
  $('sync-detail').hidden = false; $('drawer-backdrop').hidden = false;
}

function syncMarker(position, segment) {
  const inside = segment && segment.start != null && position >= segment.start && position < segment.end;
  return element('div', `▶ ${syncTime(position)} — момент нажатия${segment ? (inside ? ', внутри подсвеченной реплики' : '') : ', между репликами'}`, 'sync-marker');
}

function closeSync() { $('sync-detail').hidden = true; if ($('operation-detail').hidden) $('drawer-backdrop').hidden = true; syncState.selected = null; }

$('close-sync').onclick = closeSync;
$('drawer-backdrop').addEventListener('click', closeSync);
document.addEventListener('keydown', event => { if (event.key === 'Escape' && !$('sync-detail').hidden) closeSync(); });
$('sync-copy').onclick = async () => {
  const row = syncState.data?.reports.find(item => item.id === syncState.selected); if (!row) return;
  await navigator.clipboard.writeText(JSON.stringify({id: row.id, received_at: row.received_at, ...row.report}, null, 2));
  toast('JSON отчёта скопирован', 'good');
};
$('sync-triage').onsubmit = async event => {
  event.preventDefault();
  const id = syncState.selected; if (!id) return;
  try {
    const mark = await api('/api/sync-report-triage', {id, status: $('sync-status').value, note: $('sync-triage-note').value}, {buttons: [$('sync-save')]});
    const row = syncState.data.reports.find(item => item.id === id); row.triage = mark;
    renderSync(); showSync(id); toast('Разбор сохранён: ' + syncStatuses[mark.status], 'good');
  } catch (error) { toast('Не удалось сохранить разбор', 'bad', error.message); }
};
document.querySelectorAll('[data-sync-filter]').forEach(button => button.onclick = () => {
  syncState.filter = button.dataset.syncFilter;
  document.querySelectorAll('[data-sync-filter]').forEach(b => b.setAttribute('aria-pressed', String(b === button)));
  renderSync();
});
$('sync-search').oninput = renderSync;
$('sync-days').onchange = () => loadSync();
$('refresh-sync').onclick = event => loadSync(event.currentTarget);
window.addEventListener('cloud-tab', event => { if (event.detail === 'sync') loadSync(); });
if (location.hash === '#sync') loadSync();
