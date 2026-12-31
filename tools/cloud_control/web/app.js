'use strict';
// Cloud Control dashboard: panel state, operation progress, overview, release workflow and the operation drawer.
// Diagnostics sections (S3, alignment, costs, errors, deployment summary) live in monitor.js.

const $ = id => document.getElementById(id);
const csrf = document.querySelector('meta[name="control-token"]').content;
let state = {jobs: [], tags: [], active: null, configuration: null};
let status = null;
let awsLoginState = null, awsLoginTimer = null;
let initialized = false, statusRequest = null, stateRequest = null, foregroundRequests = 0;
let selectedOperation = null, operationFilter = 'all', currentTab = 'overview';
let previousActive = null, dismissedActivity = null, stateTimer = null;
const loadingButtons = new WeakMap();
const baseTitle = document.title;

// ---------- vocabulary ----------

const labels = {queued: 'В очереди', running: 'Выполняется', ready: 'План готов', consumed: 'Развёрнут', passed: 'Успешно', failed: 'Ошибка',
  warning: 'Требует внимания', interrupted: 'Прервано', skipped: 'Пропущено'};
const actions = {refresh: 'Получение тегов', prepare: 'Подготовка плана', deploy: 'Деплой', tests: 'Проверки API', evals: 'Эвалы'};
const tones = {passed: 'good', ready: 'good', consumed: 'neutral', failed: 'bad', warning: 'warn', interrupted: 'warn', running: 'busy', queued: 'busy'};
const tone = s => tones[s] || 'neutral';
const pages = {overview: 'Обзор', releases: 'Релизы', operations: 'Операции', tests: 'Проверки API', evals: 'Эвалы', errors: 'Ошибки и логи', alignment: 'Alignment', sync: 'Рассинхрон', feedback: 'Отзывы',
  storage: 'Файлы S3', costs: 'Расходы AWS', settings: 'Настройка'};

// Stages written by the server into a record's `phases` (see OperationPhases in ControlOperations.cs). The weight is the share of the
// progress bar a stage takes; it reflects how long the stage usually lasts compared with the others.
const phases = {
  refresh: [{id: 'refresh', name: 'Получение тегов и проверка CI', weight: 1}],
  prepare: [
    {id: 'verify', name: 'Проверка тега и CI', weight: 1},
    {id: 'baseline', name: 'Состояние стеков AWS', weight: 1},
    {id: 'source', name: 'Исходники тега', weight: 1},
    {id: 'worker', name: 'Образ worker', weight: 1},
    {id: 'package', name: 'Сборка Lambda', weight: 4},
    {id: 'synth', name: 'CDK synth', weight: 4},
    {id: 'review', name: 'CDK diff и сводка изменений', weight: 3},
  ],
  deploy: [
    {id: 'verify', name: 'Проверка тега', weight: 1},
    {id: 'baseline', name: 'Сверка AWS с планом', weight: 1},
    {id: 'worker', name: 'Образ worker', weight: 1},
    {id: 'pause', name: 'Пауза обработчика книг', weight: 2},
    {id: 'deploy', name: 'CloudFormation: развёртывание стеков', weight: 14},
    {id: 'checks', name: 'Smoke-проверки и метки версии', weight: 2},
    {id: 'resume', name: 'Возобновление приёма задач', weight: 1},
  ],
  tests: [{id: 'probes', name: 'Запросы к API', weight: 1}],
  evals: [{id: 'evals', name: 'Ответы модели и их оценка', weight: 1}, {id: 'timings', name: 'Тайминги книг', weight: 1}],
};

// ---------- small helpers ----------

function element(tag, text, cls) { const e = document.createElement(tag); if (text != null) e.textContent = text; if (cls) e.className = cls; return e; }
function icon(name, cls) {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg'), use = document.createElementNS('http://www.w3.org/2000/svg', 'use');
  use.setAttribute('href', '#i-' + name); svg.append(use); if (cls) svg.setAttribute('class', cls); return svg;
}
function pill(s, text) { return element('span', text || labels[s] || s, 'pill ' + tone(s)); }
function date(v) { return v ? new Date(v).toLocaleString('ru-RU', {day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit'}) : '—'; }
function clock(seconds) {
  if (seconds == null || !Number.isFinite(seconds)) return '—';
  seconds = Math.max(0, Math.round(seconds));
  const h = Math.floor(seconds / 3600), m = Math.floor(seconds % 3600 / 60), s = seconds % 60;
  return h ? `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}` : `${m}:${String(s).padStart(2, '0')}`;
}
function spoken(seconds) {
  if (seconds == null || !Number.isFinite(seconds)) return '—';
  seconds = Math.max(0, Math.round(seconds));
  if (seconds < 60) return seconds + ' с';
  if (seconds < 3600) return Math.round(seconds / 60) + ' мин';
  return Math.floor(seconds / 3600) + ' ч ' + Math.round(seconds % 3600 / 60) + ' мин';
}
function ago(v) {
  if (!v) return '—';
  const seconds = (Date.now() - new Date(v).getTime()) / 1000;
  if (seconds < 45) return 'только что';
  if (seconds < 3600) return Math.round(seconds / 60) + ' мин назад';
  if (seconds < 86400) return Math.round(seconds / 3600) + ' ч назад';
  return date(v);
}
const seconds = v => v ? new Date(v).getTime() / 1000 : null;
function notice(text) { $('notice-text').textContent = text || ''; $('notice').hidden = !text; }
$('notice-close').onclick = () => notice('');
function button(text, fn, cls = 'text-button') { const b = element('button', text, cls); b.type = 'button'; b.onclick = fn; return b; }
function rows(target, data, render, empty) {
  const box = typeof target === 'string' ? $(target) : target; box.replaceChildren(); box.classList.toggle('empty', !data.length);
  if (!data.length) box.textContent = empty; else data.forEach(x => box.append(render(x)));
}
function row(title, subtitle, right, lead) {
  const r = element('div', null, 'row'), left = element('div', null, 'row-main');
  if (lead) r.append(lead);
  left.append(title instanceof Node ? title : element('div', title, 'row-title'));
  if (subtitle) left.append(subtitle instanceof Node ? subtitle : element('small', subtitle));
  r.append(left); if (right) r.append(right); return r;
}
function copyButton(value) {
  const b = element('button', null, 'icon-button small'); b.type = 'button'; b.title = 'Скопировать'; b.append(icon('copy'));
  b.onclick = async () => { try { await navigator.clipboard.writeText(value); toast('Скопировано', 'good'); } catch { toast('Не удалось скопировать', 'bad'); } };
  return b;
}
function tagNumber(tag) {
  const modern = /^v(\d+)\.(\d+)\.(\d+)-backend\.(\d+)$/.exec(tag || ''), legacy = /^backend-(\d+)-/.exec(tag || '');
  if (modern) return [+modern[1], +modern[2], +modern[3], +modern[4]];
  if (legacy) return [0, 0, 0, +legacy[1]];
  return null;
}
function compareTags(a, b) {
  const x = tagNumber(a), y = tagNumber(b); if (!x || !y) return 0;
  for (let i = 0; i < 4; i++) if (x[i] !== y[i]) return x[i] - y[i];
  return 0;
}

// ---------- loading and requests ----------

function beginLoading(buttons = []) {
  foregroundRequests++; $('request-status').hidden = false;
  const controls = [...new Set(buttons.filter(Boolean))];
  for (const control of controls) {
    const current = loadingButtons.get(control) || {count: 0, disabled: control.disabled};
    current.count++; loadingButtons.set(control, current); control.disabled = true;
    control.classList.add('is-loading'); control.setAttribute('aria-busy', 'true');
  }
  let finished = false;
  return () => {
    if (finished) return; finished = true;
    foregroundRequests--; $('request-status').hidden = foregroundRequests === 0;
    for (const control of controls) {
      const current = loadingButtons.get(control); if (--current.count) continue;
      loadingButtons.delete(control); control.classList.remove('is-loading'); control.removeAttribute('aria-busy');
      control.disabled = control.classList.contains('operation-button') ? operationBlocked(control) : current.disabled;
    }
  };
}
function operationBlocked(control) { return !!state.active || control.dataset.blocked === 'true'; }
/** Calls the panel server. A restarted server (for example from the IDE) cuts open requests short and rejects the old page's
 * CSRF token, so empty, cut-off and non-JSON answers and a lost connection get an explanation instead of a JSON parse error. */
async function api(path, body, {background = false, buttons = []} = {}) {
  const finish = background ? () => {} : beginLoading(buttons);
  const where = path.split('?')[0];
  try {
    let response, text;
    try {
      response = await fetch(path, {method: body ? 'POST' : 'GET', headers: body ? {'Content-Type': 'application/json', 'X-Control-Token': csrf} : {'X-Control-Token': csrf},
        body: body ? JSON.stringify(body) : undefined});
      text = await response.text();
    } catch {
      throw Error(`Нет связи с панелью (${where}): сервер Cloud Control остановлен или перезапускается. Запустите его и обновите страницу.`);
    }
    let data = null;
    try { data = text ? JSON.parse(text) : null; } catch { data = null; }
    if (!data || typeof data !== 'object')
      throw Error(`Панель вернула ${text ? 'неполный или некорректный' : 'пустой'} ответ (HTTP ${response.status}, ${where}). Обычно так бывает, когда сервер перезапускался во время запроса: обновите страницу и повторите.`);
    if (response.status === 403 && body) throw Error((data.error || 'Запрос отклонён.') + ' Если панель перезапускалась, обновите страницу: у неё новый токен.');
    if (!response.ok) throw Error(data.error || `Не удалось выполнить запрос (HTTP ${response.status}, ${where}).`);
    return data;
  } finally { finish(); }
}

// ---------- navigation ----------

function tab(id, {scroll = true} = {}) {
  if (!pages[id]) id = 'overview';
  currentTab = id;
  document.querySelectorAll('.page').forEach(p => p.hidden = p.id !== id);
  document.querySelectorAll('[data-tab]').forEach(b => { if (b.dataset.tab === id) b.setAttribute('aria-current', 'page'); else b.removeAttribute('aria-current'); });
  $('page-title').textContent = pages[id];
  if (location.hash.slice(1) !== id) history.replaceState(null, '', id === 'overview' ? location.pathname : '#' + id);
  if (scroll) window.scrollTo({top: 0, behavior: 'instant'});
  window.dispatchEvent(new CustomEvent('cloud-tab', {detail: id}));
  if (id === 'overview') { refreshStatus(); window.loadOverviewActivity?.(); }
  else if (['releases', 'tests', 'evals', 'settings', 'operations'].includes(id)) refreshState(true);
}
document.querySelectorAll('[data-tab]').forEach(b => b.onclick = () => tab(b.dataset.tab));
document.querySelectorAll('[data-goto]').forEach(b => b.onclick = () => tab(b.dataset.goto));
window.addEventListener('hashchange', () => tab(location.hash.slice(1) || 'overview'));

// ---------- operation progress ----------

/** Typical duration of an action from the last successful runs, used for the remaining-time estimate. */
function typicalDuration(action) {
  const samples = state.jobs.filter(j => j.action === action && ['passed', 'ready', 'consumed'].includes(j.state) && j.started_at && j.ended_at)
    .slice(0, 5).map(j => seconds(j.ended_at) - seconds(j.started_at)).filter(v => v > 0).sort((a, b) => a - b);
  return samples.length ? samples[Math.floor(samples.length / 2)] : null;
}

/** Stack progress of a CDK deployment, read from the streamed CDK output in the log. */
function cdkStacks(log) {
  const result = {total: 0, current: null, done: [], failed: []};
  for (const match of (log || '').matchAll(/^(\S+): deploying\.\.\. \[(\d+)\/(\d+)\]/gm)) { result.current = match[1]; result.total = +match[3]; }
  for (const match of (log || '').matchAll(/^\s*✅\s+(\S+)/gm)) if (!result.done.includes(match[1])) result.done.push(match[1]);
  for (const match of (log || '').matchAll(/^\s*❌\s+(\S+)/gm)) if (!result.failed.includes(match[1])) result.failed.push(match[1]);
  if (result.current && result.done.includes(result.current)) result.current = null;
  return result;
}

/** The stages of an operation with their state and duration, and the overall progress (0..1). */
function progressOf(job) {
  // An evals operation has one stage: either the translations or the books.
  const plan = (phases[job.action] || []).filter(p => job.action !== 'evals' || p.id === (job.eval_set === 'timings' ? 'timings' : 'evals'));
  const marks = job.phases || [];
  const finished = !['queued', 'running'].includes(job.state);
  const failed = ['failed', 'interrupted'].includes(job.state);
  const end = seconds(job.ended_at) || Date.now() / 1000;
  const lastIndex = marks.length - 1;
  const steps = plan.map(step => {
    const index = marks.findIndex(m => m.id === step.id);
    if (index < 0) {
      const after = marks.length && plan.findIndex(p => p.id === marks[lastIndex].id) > plan.indexOf(step);
      return {...step, state: after ? 'skipped' : finished ? (failed ? 'pending' : (marks.length ? 'skipped' : 'done')) : 'pending'};
    }
    const start = seconds(marks[index].at), stop = index < lastIndex ? seconds(marks[index + 1].at) : end;
    const current = index === lastIndex;
    const stepState = !current ? 'done' : !finished ? 'running' : failed ? 'failed' : job.state === 'warning' && step.id !== 'resume' ? 'warning' : 'done';
    return {...step, state: stepState, started: start, elapsed: stop - start};
  });
  const deploying = steps.find(s => s.id === 'deploy' && s.state === 'running');
  const stacks = job.action === 'deploy' ? cdkStacks(job.log) : null;
  if (deploying && stacks?.total) deploying.fraction = Math.min(0.95, (stacks.done.length + (stacks.current ? 0.5 : 0)) / stacks.total);
  const probing = steps.find(s => s.id === 'probes' && s.state === 'running');
  if (probing && job.report?.cases) probing.fraction = Math.min(0.9, job.report.cases.length / 11);
  const counted = steps.find(s => ['evals', 'timings'].includes(s.id) && s.state === 'running');
  if (counted && job.total) counted.fraction = Math.min(0.98, job.done / job.total);
  const total = plan.reduce((sum, s) => sum + s.weight, 0) || 1;
  let done = 0;
  for (const step of steps) {
    if (['done', 'skipped', 'failed', 'warning'].includes(step.state)) done += step.weight;
    else if (step.state === 'running') done += step.weight * (step.fraction ?? Math.min(0.85, (step.elapsed || 0) / Math.max(20, (typicalDuration(job.action) || 120) * step.weight / total)));
  }
  const fraction = finished ? 1 : Math.min(0.98, done / total);
  const elapsed = job.started_at ? end - seconds(job.started_at) : 0;
  const typical = typicalDuration(job.action);
  const remaining = !finished && typical ? Math.max(0, typical - elapsed) : null;
  const running = steps.find(s => s.state === 'running');
  const position = running ? steps.indexOf(running) + 1 : steps.filter(s => s.state === 'done').length;
  return {steps, fraction, elapsed, typical, remaining, running, position, total: steps.length, stacks, recorded: marks.length > 0};
}

function jobTitle(job) { return (actions[job.action] || job.action) + (job.eval_set ? ' · ' + (window.evalName?.(job) || job.eval_set) : '') + (job.tag ? ' · ' + job.tag : ''); }
function stageLine(job, progress) {
  if (job.state === 'queued') return 'Ожидает запуска';
  if (!progress.running) return progress.recorded ? 'Запуск…' : 'Выполняется';
  let text = `Этап ${progress.position} из ${progress.total}: ${progress.running.name}`;
  if (progress.running.id === 'deploy' && progress.stacks?.total) {
    text += ` · стеков ${progress.stacks.done.length}/${progress.stacks.total}`;
    if (progress.stacks.current) text += ` · ${stackName(progress.stacks.current)}`;
  }
  if (job.action === 'evals' && job.total) text += ` · ${job.done} из ${job.total}`;
  if (progress.running.id === 'probes' && job.report?.cases) text += ` · выполнено ${job.report.cases.length}`;
  return text;
}
function outcomeLine(job) {
  if (job.state === 'failed') return job.error || 'Операция завершилась ошибкой. Подробности в журнале.';
  if (job.state === 'interrupted') return job.error || 'Операция прервана.';
  if (job.state === 'warning') return job.warning || 'Операция завершилась с предупреждением.';
  if (job.action === 'prepare' && job.state === 'ready') return 'План готов. Просмотрите изменения и разверните его в течение часа.';
  if (job.action === 'prepare' && job.state === 'consumed') return 'План использован для деплоя.';
  if (job.action === 'deploy') return 'Стеки обновлены, smoke-проверки и метки версии в порядке.';
  if (job.action === 'tests') { const r = job.report; return r ? `Проверок: ${r.cases.length}, ошибок: ${r.cases.filter(c => c.state === 'failed').length}.` : 'Проверки завершены.'; }
  if (job.action === 'evals') return window.evalOutcome?.(job) || 'Эвалы пройдены.';
  if (job.action === 'refresh') return 'Список тегов обновлён.';
  return labels[job.state] || job.state;
}

function stepList(progress) {
  const list = element('ol', null, 'stages');
  for (const step of progress.steps) {
    const item = element('li', null, 'stage ' + step.state);
    const mark = element('span', null, 'stage-mark');
    if (step.state === 'done') mark.textContent = '✓'; else if (step.state === 'failed') mark.textContent = '✕'; else if (step.state === 'warning') mark.textContent = '!';
    else if (step.state === 'skipped') mark.textContent = '–';
    const body = element('div', null, 'stage-body');
    body.append(element('span', step.name, 'stage-name'));
    const meta = step.state === 'running' ? clock(step.elapsed) : step.state === 'skipped' ? 'пропущен' : step.elapsed != null ? spoken(step.elapsed) : '';
    if (meta) body.append(element('span', meta, 'stage-time'));
    item.append(mark, body); list.append(item);
  }
  return list;
}

// ---------- activity bar, title, notifications ----------

/** The running operation: the server's active one, or a record still marked running (its state is the source of truth for display). */
function liveJob() { return (state.active && state.jobs.find(j => j.id === state.active)) || state.jobs.find(j => ['queued', 'running'].includes(j.state)) || null; }
function latestOperation() { return liveJob() || state.jobs[0]; }
function renderActivity() {
  const job = latestOperation(), bar = $('activity');
  const recent = job && job.ended_at && Date.now() - new Date(job.ended_at).getTime() < 15 * 60 * 1000;
  const live = job && ['queued', 'running'].includes(job.state);
  if (!job || (!live && (!recent || dismissedActivity === job.id))) { bar.hidden = true; document.title = baseTitle; return; }
  const progress = progressOf(job);
  bar.hidden = false; bar.className = 'activity ' + (live ? 'busy' : tone(job.state));
  $('activity-icon').replaceChildren(live ? element('span', null, 'request-spinner') : element('span', job.state === 'failed' ? '✕' : job.state === 'passed' || job.state === 'ready' || job.state === 'consumed' ? '✓' : '!'));
  $('activity-title').textContent = jobTitle(job) + (live ? '' : ' — ' + (labels[job.state] || job.state).toLowerCase());
  $('activity-detail').textContent = live ? stageLine(job, progress) : outcomeLine(job);
  $('activity-time').textContent = live
    ? clock(progress.elapsed) + (progress.remaining != null ? ` · осталось ≈ ${spoken(progress.remaining)}` : '')
    : 'за ' + spoken(progress.elapsed) + ' · ' + ago(job.ended_at);
  $('activity-bar').style.width = (progress.fraction * 100).toFixed(1) + '%';
  $('activity-open').onclick = () => showOperation(job.id);
  $('activity-dismiss').hidden = live;
  $('activity-dismiss').onclick = () => { dismissedActivity = job.id; renderActivity(); };
  const next = nextAction(job);
  $('activity-next').hidden = !next || live;
  if (next) { $('activity-next').textContent = next.label; $('activity-next').onclick = next.run; }
  document.title = live ? `▶ ${progress.position}/${progress.total} ${actions[job.action]} · ${baseTitle}` : baseTitle;
}
function nextAction(job) {
  if (job.action === 'prepare' && job.state === 'ready' && !planExpired(job)) return {label: 'Изменения и деплой', run: () => { tab('releases'); showOperation(job.id); }};
  if (job.action === 'refresh' && job.state === 'passed') return {label: 'Выбрать версию', run: () => tab('releases')};
  if (job.action === 'deploy' && job.state !== 'running') return {label: 'Открыть обзор', run: () => tab('overview')};
  if (job.action === 'tests') return {label: 'Отчёт', run: () => tab('tests')};
  if (job.action === 'evals') return {label: 'Отчёт', run: () => tab('evals')};
  return null;
}

const notifySetting = 'cloud-control-notify';
function notificationsOn() { return 'Notification' in window && Notification.permission === 'granted' && localStorage.getItem(notifySetting) === 'on'; }
function renderNotifyToggle() { const on = notificationsOn(); $('notify-toggle').setAttribute('aria-pressed', String(on)); $('notify-toggle').classList.toggle('on', on); $('notify-toggle').title = on ? 'Уведомления о завершении включены' : 'Уведомлять о завершении операций'; }
$('notify-toggle').onclick = async () => {
  if (!('Notification' in window)) return toast('Браузер не поддерживает уведомления', 'warn');
  if (notificationsOn()) { localStorage.setItem(notifySetting, 'off'); renderNotifyToggle(); return toast('Уведомления выключены'); }
  const permission = Notification.permission === 'granted' ? 'granted' : await Notification.requestPermission();
  if (permission === 'granted') { localStorage.setItem(notifySetting, 'on'); toast('Сообщу о завершении операций', 'good'); }
  else toast('Браузер запретил уведомления', 'warn');
  renderNotifyToggle();
};
function announce(job) {
  const kind = job.state === 'failed' || job.state === 'interrupted' ? 'bad' : job.state === 'warning' ? 'warn' : 'good';
  toast(jobTitle(job) + ': ' + (labels[job.state] || job.state).toLowerCase(), kind, outcomeLine(job), () => showOperation(job.id));
  if (notificationsOn() && document.hidden) {
    const n = new Notification('Cloud Control · ' + jobTitle(job), {body: outcomeLine(job), tag: job.id});
    n.onclick = () => { window.focus(); showOperation(job.id); n.close(); };
  }
}
function toast(title, kind = 'neutral', detail, onOpen) {
  const box = element('div', null, 'toast ' + kind), text = element('div', null, 'grow');
  text.append(element('strong', title)); if (detail) text.append(element('span', detail));
  box.append(text);
  if (onOpen) box.append(button('Открыть', () => { onOpen(); box.remove(); }, 'text-button'));
  const close = element('button', null, 'icon-button small'); close.type = 'button'; close.append(icon('close')); close.onclick = () => box.remove(); box.append(close);
  $('toasts').append(box); setTimeout(() => box.remove(), detail ? 12000 : 4000);
}

// ---------- operation drawer ----------

function showOperation(id) {
  selectedOperation = id; $('log-filter').value = ''; $('log-follow').checked = true;
  $('operation-detail').hidden = false; $('drawer-backdrop').hidden = false;
  renderOperation(true);
}
function closeOperation() { $('operation-detail').hidden = true; $('drawer-backdrop').hidden = true; selectedOperation = null; }
$('close-operation').onclick = closeOperation;
$('drawer-backdrop').onclick = closeOperation;
document.addEventListener('keydown', event => { if (event.key === 'Escape' && !$('operation-detail').hidden && !$('confirm-dialog').open) closeOperation(); });
$('log-filter').oninput = () => renderLog();
$('log-follow').onchange = () => renderLog();
$('log-copy').onclick = async () => { const job = state.jobs.find(j => j.id === selectedOperation); try { await navigator.clipboard.writeText(job?.log || ''); toast('Журнал скопирован', 'good'); } catch { toast('Не удалось скопировать', 'bad'); } };

function renderOperation(opening = false) {
  if (!selectedOperation) return;
  const job = state.jobs.find(j => j.id === selectedOperation); if (!job) return;
  const progress = progressOf(job), live = ['queued', 'running'].includes(job.state);
  $('operation-kicker').textContent = actions[job.action] || job.action;
  $('operation-title').textContent = job.tag || actions[job.action] || 'Операция';
  const meta = $('operation-meta'); meta.replaceChildren(pill(job.state));
  meta.append(element('span', 'Начало ' + date(job.started_at || job.created_at)));
  meta.append(element('span', (live ? 'Идёт ' : 'Длительность ') + clock(progress.elapsed)));
  if (live && progress.remaining != null) meta.append(element('span', 'Осталось ≈ ' + spoken(progress.remaining)));
  if (job.account_id) meta.append(element('span', job.account_id));

  const top = $('operation-progress'); top.replaceChildren();
  const bar = element('div', null, 'progress large ' + (live ? 'busy' : tone(job.state))), fill = element('span'); fill.style.width = (progress.fraction * 100).toFixed(1) + '%'; bar.append(fill);
  top.append(bar);
  top.append(element('p', live ? stageLine(job, progress) : outcomeLine(job), 'progress-caption ' + (live ? '' : tone(job.state))));
  if (job.phases?.length || live) top.append(stepList(progress));
  if (!job.phases && !live) top.append(element('p', 'Этапы не записаны: операция выполнена до обновления панели.', 'hint'));
  if (progress.stacks?.total) {
    const stacks = element('div', null, 'stack-progress');
    stacks.append(element('h3', 'Стеки CloudFormation'));
    const names = (job.after || job.before || []).filter(s => s.status !== 'NOT_DEPLOYED').map(s => s.name);
    const all = [...new Set([...progress.stacks.done, ...(progress.stacks.current ? [progress.stacks.current] : []), ...names])];
    for (const name of all) {
      const s = progress.stacks.failed.includes(name) ? 'failed' : progress.stacks.done.includes(name) ? 'passed' : name === progress.stacks.current && live ? 'running' : 'queued';
      stacks.append(row(stackName(name), name, pill(s, {passed: 'Готов', failed: 'Ошибка', running: 'Развёртывается', queued: live ? 'Ожидает' : 'Не изменялся'}[s])));
    }
    top.append(stacks);
  }

  const summary = $('operation-summary'); summary.replaceChildren();
  if (job.error) summary.append(element('div', job.error, 'callout bad'));
  else if (job.warning) summary.append(element('div', job.warning, 'callout warn'));
  if (job.action === 'prepare' && job.state === 'ready') {
    const expired = planExpired(job);
    const actionsBox = element('div', null, 'drawer-actions');
    const deployButton = button(expired ? 'План истёк — подготовьте заново' : 'Развернуть этот план', () => deploy(job), 'primary operation-button');
    deployButton.dataset.blocked = String(expired); deployButton.disabled = operationBlocked(deployButton);
    actionsBox.append(deployButton);
    if (!expired) actionsBox.append(element('span', 'Действует ещё ' + spoken(planRemaining(job)), 'muted'));
    summary.append(actionsBox);
  }
  const links = element('div', null, 'facts');
  if (job.sha) links.append(fact('Ревизия', job.sha.slice(0, 12)));
  if (job.ci_url) { const a = element('a', 'Успешный CI ↗'); a.href = job.ci_url; a.target = '_blank'; a.rel = 'noopener noreferrer'; links.append(fact('CI', a)); }
  if (job.worker_image?.digest) links.append(fact('Образ worker', job.worker_image.digest.slice(0, 19) + '…'));
  if (job.plan_id) links.append(fact('План', button('Открыть план', () => showOperation(job.plan_id))));
  if (links.childElementCount) summary.append(links);
  if (job.report) { const box = element('div', null, 'rows'); summary.append(element('h3', 'Проверки API')); summary.append(reportSummary(job.report)); renderCases(box, job.report); summary.append(box); }
  if ((job.eval || job.timings) && window.renderEvalResult) summary.append(window.renderEvalResult(job));
  if (job.resource_changes && window.renderResourceChanges) summary.append(window.renderResourceChanges(job.resource_changes));
  renderLog(opening);
}
function fact(name, value) { const box = element('div', null, 'fact'); box.append(element('span', name), value instanceof Node ? value : element('strong', value)); return box; }
function renderLog(force = false) {
  const job = state.jobs.find(j => j.id === selectedOperation); if (!job) return;
  const pre = $('operation-log'), filter = $('log-filter').value.trim().toLowerCase();
  const text = job.log || 'Журнал ещё пуст.';
  const shown = filter ? text.split('\n').filter(line => line.toLowerCase().includes(filter)).join('\n') || 'Нет строк с этим текстом.' : text;
  if (pre.textContent !== shown) pre.textContent = shown;
  if ($('log-follow').checked || force) pre.scrollTop = pre.scrollHeight;
}

// ---------- shared renderers ----------

function reportSummary(report) {
  const counts = {passed: 0, failed: 0, skipped: 0, warning: 0};
  for (const c of report.cases) counts[c.state] = (counts[c.state] || 0) + 1;
  const strip = element('div', null, 'summary-strip');
  strip.append(chip('Пройдено', counts.passed, 'good'), chip('Ошибки', counts.failed, counts.failed ? 'bad' : 'neutral'), chip('Пропущено', counts.skipped, counts.skipped ? 'warn' : 'neutral'),
    chip('Охват', report.coverage === 'inference' ? 'сквозной' : report.coverage === 'authenticated' ? 'с авторизацией' : 'без авторизации', 'neutral'));
  return strip;
}
function chip(name, value, kind) { const c = element('div', null, 'chip ' + kind); c.append(element('strong', String(value)), element('span', name)); return c; }
function renderCases(box, report) {
  report.cases.forEach(c => box.append(row(c.name, c.detail || (c.http ? 'HTTP ' + c.http + ' · ' + c.latency_ms + ' мс' : ''), pill(c.state))));
  for (const r of report.requests || []) box.append(row('Ключ запроса · ' + r.kind, r.key + ' · ' + (r.request_id || 'ответ POST не получен'), pill(r.state)));
}
function operationRow(job) {
  const progress = progressOf(job), live = ['queued', 'running'].includes(job.state);
  const right = element('div', null, 'row-actions'); right.append(pill(job.state));
  const sub = live ? stageLine(job, progress) : date(job.created_at) + ' · ' + spoken(progress.elapsed) + (job.error ? ' · ' + job.error : '');
  const r = row(jobTitle(job), sub, right, element('span', null, 'row-dot ' + (live ? 'busy' : tone(job.state))));
  r.classList.add('clickable'); r.tabIndex = 0; r.onclick = () => showOperation(job.id); r.onkeydown = e => { if (e.key === 'Enter') showOperation(job.id); };
  if (live) { const bar = element('div', null, 'progress thin busy'), fill = element('span'); fill.style.width = (progress.fraction * 100) + '%'; bar.append(fill); r.querySelector('.row-main').append(bar); }
  return r;
}
function stackName(name) {
  return ({Operator: 'API и OpenAI', OperatorAlignment: 'Аудио и книги'})[String(name).replace('ForeignLanguageLearner', '').replace('-prod', '')] || name;
}
window.stackName = stackName;

// ---------- release workflow ----------

function planExpired(job) { return !Number.isFinite(job.prepared_at) || Date.now() / 1000 - job.prepared_at > 3600; }
function planRemaining(job) { return Math.max(0, job.prepared_at + 3600 - Date.now() / 1000); }
function compatibleTags() {
  return state.tags.filter(r => r.operator_supported).sort((a, b) => compareTags(b.tag, a.tag) || String(b.created_at).localeCompare(String(a.created_at)));
}
function deployedTags() {
  const installed = (status?.stacks || []).filter(s => s.status !== 'NOT_DEPLOYED');
  return [...new Set(installed.map(s => s.tags.ControlReleaseTag).filter(Boolean))];
}
function deployedTag() { const tags = deployedTags(); return tags.length === 1 ? tags[0] : null; }

/** Where the release workflow stands: the latest operations of each kind for the selected (or newest) tag. */
function workflow() {
  const tags = compatibleTags(), selected = $('release-tag').value || null;
  const newest = tags[0]?.tag || null, current = deployedTag();
  const lastRefresh = state.jobs.find(j => j.action === 'refresh');
  const target = selected || newest;
  const activeJob = liveJob();
  const plan = state.jobs.find(j => j.action === 'prepare' && j.tag === target && j.state === 'ready' && j.account_id === state.configuration?.account_id);
  const preparing = state.jobs.find(j => j.action === 'prepare' && j.tag === target && ['queued', 'running'].includes(j.state));
  const failedPlan = state.jobs.find(j => j.action === 'prepare' && j.tag === target);
  const deployJob = state.jobs.find(j => j.action === 'deploy' && j.tag === target);
  return {tags, selected, newest, current, target, lastRefresh, activeJob, plan, preparing, lastPrepare: failedPlan, deployJob,
    upToDate: current && target && current === target, newer: current && newest && compareTags(newest, current) > 0};
}

function pipelineSteps(w) {
  const live = j => j && ['queued', 'running'].includes(j.state);
  const tagStep = live(w.lastRefresh) ? 'running' : w.tags.length ? 'done' : 'todo';
  const versionStep = w.target ? 'done' : w.tags.length ? 'current' : 'todo';
  const planUsed = w.deployJob && (!w.lastPrepare || w.deployJob.created_at >= w.lastPrepare.created_at);
  const planStep = live(w.preparing) ? 'running' : (w.plan && !planExpired(w.plan)) || planUsed ? 'done'
    : w.lastPrepare && ['failed', 'interrupted'].includes(w.lastPrepare.state) && !(w.deployJob && w.deployJob.created_at > w.lastPrepare.created_at) ? 'failed'
    : w.upToDate ? 'done' : w.target ? 'current' : 'todo';
  const deployLive = live(w.deployJob);
  const deployStep = deployLive ? 'running' : w.deployJob && (!w.plan || w.deployJob.created_at > w.plan.created_at)
    ? (w.deployJob.state === 'passed' ? 'done' : w.deployJob.state === 'warning' ? 'warning' : 'failed')
    : w.upToDate ? 'done' : w.plan && !planExpired(w.plan) ? 'current' : 'todo';
  const report = w.deployJob?.report;
  const checkStep = deployLive ? 'todo' : report ? (report.state === 'passed' ? 'done' : report.state === 'failed' ? 'failed' : 'warning') : w.upToDate ? 'done' : 'todo';
  return [
    {name: 'Теги', detail: w.tags.length ? `${w.tags.length} доступно` : 'Не получены', state: tagStep},
    {name: 'Версия', detail: w.target || 'Не выбрана', state: versionStep},
    {name: 'План', detail: live(w.preparing) ? 'Готовится…' : planUsed && !w.plan ? 'Использован' : w.plan && !planExpired(w.plan) ? `Действует ${spoken(planRemaining(w.plan))}` : planStep === 'failed' ? 'Ошибка подготовки' : w.upToDate ? 'Не нужен' : 'Не подготовлен', state: planStep},
    {name: 'Деплой', detail: deployLive ? 'Идёт…' : w.upToDate ? 'Развёрнуто' : deployStep === 'done' ? 'Выполнен' : deployStep === 'failed' ? 'Ошибка' : 'Ожидает', state: deployStep},
    {name: 'Проверки', detail: report ? (labels[report.state] || report.state) : w.upToDate ? 'После деплоя' : '—', state: checkStep},
  ];
}
function renderPipeline(target, w, compact = false) {
  const box = $(target); box.replaceChildren();
  pipelineSteps(w).forEach((step, i) => {
    const item = element('div', null, 'pipe-step ' + step.state);
    const mark = element('span', null, 'pipe-mark');
    if (step.state === 'running') mark.append(element('span', null, 'request-spinner'));
    else mark.textContent = step.state === 'done' ? '✓' : step.state === 'failed' ? '✕' : step.state === 'warning' ? '!' : String(i + 1);
    const text = element('div', null, 'pipe-text'); text.append(element('strong', step.name), element('span', step.detail));
    item.append(mark, text); box.append(item);
  });
  box.classList.toggle('compact', compact);
}

function renderReleases() {
  const w = workflow();
  renderPipeline('release-pipeline', w);
  const last = w.lastRefresh;
  $('tags-summary').textContent = (w.tags.length ? `Совместимых тегов: ${w.tags.length}, новейший ${w.newest}` : 'Тегов нет — получите их из origin')
    + (last ? ` · обновлено ${ago(last.ended_at || last.created_at)}` : '');

  const compare = $('release-compare'); compare.replaceChildren();
  if (w.target) {
    if (!w.current) compare.append(element('span', deployedTags().length > 1 ? 'В продакшене разные ревизии — деплой выровняет их.' : 'Версия в продакшене неизвестна.', 'compare-note warn'));
    else if (w.current === w.target) compare.append(element('span', 'Эта версия уже развёрнута.', 'compare-note good'));
    else if (compareTags(w.target, w.current) > 0) compare.append(element('span', `Обновление: ${w.current} → ${w.target}`, 'compare-note busy'));
    else compare.append(element('span', `Откат: ${w.current} → ${w.target}. Данные и резервные копии не откатываются.`, 'compare-note warn'));
  }

  const planBox = $('plan-status'); planBox.replaceChildren();
  $('prepare').dataset.blocked = String(!w.target);
  $('prepare').textContent = w.plan && !planExpired(w.plan) ? 'Подготовить заново' : 'Подготовить план';
  if (w.preparing) planBox.append(liveCard(w.preparing));
  else if (w.plan) planBox.append(planCard(w.plan));
  else if (w.lastPrepare && ['failed', 'interrupted'].includes(w.lastPrepare.state)) planBox.append(resultCard(w.lastPrepare));
  else planBox.append(element('p', w.target ? 'Плана для этой версии нет. Подготовка займёт ' + (typicalDuration('prepare') ? '≈ ' + spoken(typicalDuration('prepare')) : 'несколько минут') + '.' : 'Сначала выберите версию.', 'hint'));

  const deployBox = $('deploy-status'); deployBox.replaceChildren();
  if (w.deployJob && ['queued', 'running'].includes(w.deployJob.state)) deployBox.append(liveCard(w.deployJob));
  else if (w.plan && !planExpired(w.plan)) {
    const ready = element('div', null, 'ready-card');
    ready.append(element('div', `План ${w.plan.tag} готов к деплою` + (typicalDuration('deploy') ? ` · обычно ≈ ${spoken(typicalDuration('deploy'))}` : ''), 'grow'));
    const b = button('Развернуть', () => deploy(w.plan), 'primary operation-button'); b.dataset.blocked = 'false'; b.disabled = operationBlocked(b);
    ready.append(b); deployBox.append(ready);
    if (w.deployJob && w.deployJob.created_at < w.plan.created_at) deployBox.append(resultCard(w.deployJob, 'Предыдущий деплой этой версии'));
  } else if (w.deployJob) deployBox.append(resultCard(w.deployJob));
  else deployBox.append(element('p', w.upToDate ? 'Версия развёрнута ранее, запись деплоя не найдена в истории.' : 'Подготовьте план, чтобы развернуть версию.', 'hint'));

  const picker = $('release-tag'), selected = picker.value;
  const placeholder = element('option', w.tags.length ? 'Выберите версию бэкенда' : 'Нет тегов — нажмите «Получить теги»'); placeholder.value = '';
  picker.replaceChildren(placeholder, ...w.tags.map(r => {
    const suffix = r.tag === w.current ? ' · в продакшене' : r.tag === w.newest ? ' · новейший' : '';
    const o = element('option', r.tag + suffix); o.value = r.tag; return o;
  }));
  picker.value = w.tags.some(r => r.tag === selected) ? selected : picker.dataset.touched ? '' : w.newest || '';
  if (!selected && picker.value) { renderReleases(); window.dispatchEvent(new CustomEvent('release-tag-default')); return; }
  $('release-count').textContent = `Совместимых тегов: ${w.tags.length}`;
  const badge = $('nav-release-badge'); badge.hidden = !w.newer; badge.textContent = 'новая';
}
function liveCard(job) {
  const progress = progressOf(job), box = element('div', null, 'live-card');
  const head = element('div', null, 'live-head'); head.append(element('span', null, 'request-spinner'), element('strong', stageLine(job, progress), 'grow'),
    element('span', clock(progress.elapsed) + (progress.remaining != null ? ' · ≈ ' + spoken(progress.remaining) : ''), 'muted'));
  const bar = element('div', null, 'progress busy'), fill = element('span'); fill.style.width = (progress.fraction * 100) + '%'; bar.append(fill);
  box.append(head, bar, stepList(progress), button('Открыть журнал →', () => showOperation(job.id)));
  return box;
}
function planCard(job) {
  const expired = planExpired(job), box = element('div', null, 'result-card ' + (expired ? 'warn' : 'good'));
  const counts = {add: 0, modify: 0, remove: 0};
  for (const c of job.resource_changes || []) counts[c.action] = (counts[c.action] || 0) + 1;
  const head = element('div', null, 'result-head');
  head.append(element('strong', expired ? 'План истёк — подготовьте заново' : 'План готов', 'grow'), element('span', expired ? 'подготовлен ' + ago(job.ended_at) : 'действует ещё ' + spoken(planRemaining(job)), 'muted'));
  const strip = element('div', null, 'summary-strip');
  strip.append(chip('Добавить', counts.add, counts.add ? 'good' : 'neutral'), chip('Изменить', counts.modify, counts.modify ? 'busy' : 'neutral'), chip('Удалить', counts.remove, counts.remove ? 'bad' : 'neutral'));
  box.append(head, strip, button('Просмотреть изменения и журнал →', () => showOperation(job.id)));
  return box;
}
function resultCard(job, title) {
  const box = element('div', null, 'result-card ' + tone(job.state)), head = element('div', null, 'result-head');
  head.append(element('strong', title || jobTitle(job), 'grow'), pill(job.state));
  box.append(head, element('p', outcomeLine(job) + ' · ' + ago(job.ended_at || job.created_at)));
  if (job.report) box.append(reportSummary(job.report));
  box.append(button('Подробности →', () => showOperation(job.id)));
  return box;
}

// ---------- state ----------

function renderState() {
  renderReleases();
  renderOperations();
  rows('recent-operations', state.jobs.slice(0, 5), operationRow, 'Операций ещё не было');
  renderTests();
  renderOverviewPipeline();
  const live = liveJob();
  $('nav-operation-badge').hidden = !live; $('nav-operation-badge').textContent = live ? progressOf(live).position + '/' + progressOf(live).total : '';
  document.querySelectorAll('.operation-button').forEach(b => { if (!loadingButtons.has(b)) b.disabled = operationBlocked(b); });
  renderActivity();
  renderOperation();
  renderIdentity();
  if (!initialized) { fillConfig(state.configuration); initialized = true; }
  const liveId = liveJob()?.id || null;
  if (previousActive && previousActive !== liveId) {
    const finished = state.jobs.find(j => j.id === previousActive);
    if (finished) { announce(finished); if (finished.action === 'deploy') refreshStatus(false, true); }
  }
  previousActive = liveId;
  window.dispatchEvent(new CustomEvent('cloud-state'));
}
function renderOperations() {
  const filtered = state.jobs.filter(j => operationFilter === 'all' ? true : operationFilter === 'problems' ? ['failed', 'warning', 'interrupted'].includes(j.state)
    : operationFilter === 'tests' ? j.action === 'tests' : j.action === operationFilter);
  const box = $('operations'); box.replaceChildren(); box.classList.toggle('empty', !filtered.length);
  if (!filtered.length) { box.textContent = 'Нет операций по этому фильтру.'; return; }
  const table = element('table', null, 'data-table clickable-rows'), head = element('tr');
  ['', 'Операция', 'Версия', 'Начало', 'Длительность', 'Итог'].forEach(h => head.append(element('th', h)));
  const thead = element('thead'); thead.append(head); table.append(thead);
  const body = element('tbody');
  for (const job of filtered) {
    const progress = progressOf(job), live = ['queued', 'running'].includes(job.state), tr = element('tr');
    tr.tabIndex = 0; tr.onclick = () => showOperation(job.id); tr.onkeydown = e => { if (e.key === 'Enter') showOperation(job.id); };
    const dot = element('td'); dot.append(element('span', null, 'row-dot ' + (live ? 'busy' : tone(job.state))));
    const what = element('td'); what.append(element('strong', actions[job.action] || job.action), element('small', live ? stageLine(job, progress) : (job.error || job.warning || outcomeLine(job))));
    const result = element('td'); result.append(pill(job.state));
    tr.append(dot, what, element('td', job.tag || '—', 'mono'), element('td', date(job.created_at)), element('td', live ? clock(progress.elapsed) : spoken(progress.elapsed)), result);
    body.append(tr);
  }
  table.append(body); box.append(table);
}
document.querySelectorAll('[data-filter]').forEach(b => b.onclick = () => {
  operationFilter = b.dataset.filter;
  document.querySelectorAll('[data-filter]').forEach(x => x.setAttribute('aria-pressed', String(x === b)));
  renderOperations();
});
function renderTests() {
  const reportJob = state.jobs.find(j => j.report && j.account_id === state.configuration?.account_id);
  if (!reportJob) {
    $('api-status').textContent = 'Не запускались'; $('api-detail').textContent = 'Для текущего аккаунта нет отчёта';
    $('test-report').textContent = 'Для текущего аккаунта проверок ещё не было.'; $('test-report').className = 'rows empty'; $('test-report-time').textContent = '—'; $('test-summary').hidden = true;
    return;
  }
  const r = reportJob.report, box = $('test-report'); box.className = 'rows'; box.replaceChildren(); renderCases(box, r);
  $('test-summary').hidden = false; $('test-summary').replaceWith(Object.assign(reportSummary(r), {id: 'test-summary'}));
  $('test-report-time').textContent = (reportJob.action === 'deploy' ? 'После деплоя · ' : '') + date(reportJob.created_at);
  const failed = r.cases.filter(c => c.state === 'failed').length, skipped = r.cases.filter(c => c.state === 'skipped').length;
  const stale = Date.now() - new Date(reportJob.created_at).getTime() > 24 * 3600 * 1000;
  $('api-status').textContent = ['queued', 'running'].includes(reportJob.state) ? 'Проверяются' : failed ? 'Есть ошибки' : r.state === 'passed' ? 'Пройдены' : r.state === 'warning' ? 'Частично' : labels[r.state] || r.state;
  $('api-status').className = failed ? 'bad-text' : r.state === 'passed' && !stale ? 'good-text' : '';
  $('api-detail').textContent = `${r.cases.length - failed - skipped}/${r.cases.length} · ${ago(reportJob.created_at)}` + (stale ? ' · стоит повторить' : '') + (skipped ? ' · есть пропуски' : '');
}
async function refreshState(visible = false) {
  const finish = visible ? beginLoading() : () => {};
  try {
    if (!stateRequest) stateRequest = (async () => { state = await api('/api/state', undefined, {background: true}); renderState(); })().finally(() => { stateRequest = null; });
    await stateRequest;
  } catch (e) { notice(e.message); } finally { finish(); scheduleState(); }
}
function scheduleState() { clearTimeout(stateTimer); stateTimer = setTimeout(() => refreshState(), liveJob() ? 1500 : 4000); }

// ---------- overview ----------

const healthy = ['CREATE_COMPLETE', 'UPDATE_COMPLETE', 'IMPORT_COMPLETE'];
async function refreshStatus(visible = true, force = false) {
  const finish = visible ? beginLoading([$('refresh-status')]) : () => {};
  try {
    if (force && statusRequest) await statusRequest;
    if (!statusRequest) statusRequest = (async () => { status = await api('/api/status', undefined, {background: true}); renderStatus(); })().finally(() => { statusRequest = null; });
    await statusRequest;
  } catch (e) { notice(e.message); } finally { finish(); }
}
function renderStatus() {
  const result = status || {};
  renderIdentity();
  if (!result.stacks) {
    setVerdict('neutral', result.configured ? 'Нет доступа к AWS' : 'AWS не подключён', result.error || 'Откройте «Настройка» и укажите аккаунт и профиль.');
    $('infra-status').textContent = result.configured ? 'Нет доступа' : 'Не подключено'; $('infra-detail').textContent = 'Проверьте вход в профиль';
    $('release-status').textContent = '—'; $('alarm-status').textContent = '—'; $('alarm-detail').textContent = 'Нет данных';
    rows('client-outputs', [], () => {}, 'Нет актуальных реквизитов из AWS');
    rows('stacks', [], () => {}, 'Нет актуального состояния из AWS'); rows('alarms', [], () => {}, 'Нет актуальных данных из AWS'); $('checked-at').textContent = '—';
    renderOverviewPipeline(); return;
  }
  const stacks = result.stacks, installed = stacks.filter(s => s.status !== 'NOT_DEPLOYED');
  const bad = installed.filter(s => !healthy.includes(s.status));
  $('infra-status').textContent = !installed.length ? 'Не развёрнуто' : bad.length ? `${installed.length - bad.length}/${installed.length} в норме` : `${installed.length}/${installed.length} в норме`;
  $('infra-status').className = bad.length ? 'warn-text' : installed.length ? 'good-text' : '';
  $('infra-detail').textContent = bad.length ? bad.map(s => stackName(s.name) + ': ' + s.status).join(', ') : `Аккаунт ${result.account_id}`;
  const tags = deployedTags(), newest = compatibleTags()[0]?.tag;
  $('release-status').textContent = tags.length === 1 ? tags[0] : tags.length > 1 ? 'Разные ревизии' : '—';
  $('release-detail').textContent = tags.length > 1 ? 'Проверьте метки каждого компонента' : newest && tags[0] && compareTags(newest, tags[0]) > 0 ? `Доступна ${newest}` : tags[0] ? 'Новейшая из доступных' : 'По меткам CloudFormation';
  $('release-detail').className = newest && tags.length === 1 && compareTags(newest, tags[0]) > 0 ? 'busy-text' : 'muted';
  const alarms = result.alarms || [], firing = alarms.filter(a => a.state === 'ALARM'), insufficient = alarms.filter(a => a.state !== 'OK' && a.state !== 'ALARM');
  $('alarm-status').textContent = !alarms.length ? 'Нет сигналов' : firing.length ? `Тревога: ${firing.length}` : 'Всё в норме';
  $('alarm-status').className = firing.length ? 'bad-text' : alarms.length ? 'good-text' : '';
  $('alarm-detail').textContent = alarms.length ? `${alarms.length} сигналов` + (insufficient.length ? ` · мало данных: ${insufficient.length}` : '') : 'Не подтверждает исправность API';
  $('checked-at').textContent = 'Проверено ' + date(result.checked_at);

  const outputs = stacks.find(s => s.name === 'ForeignLanguageLearnerOperator-prod')?.outputs || {};
  const outputNames = {ApiUrl: 'Адрес API', UserPoolId: 'Cognito User Pool', ClientId: 'Cognito Client ID', LoginUrl: 'Вход оператора (Google)', OperatorGroupName: 'Группа оператора в Cognito', OpenAIModelId: 'Модель OpenAI', BedrockModelId: 'Модель Bedrock (предыдущий деплой)', AlarmTopicArn: 'Тема оповещений SNS'};
  rows('client-outputs', Object.entries(outputs).filter(([key]) => outputNames[key]), ([key, value]) => {
    const right = element('div', null, 'row-actions'); right.append(copyButton(value));
    return row(outputNames[key], element('code', value), right);
  }, 'Реквизиты появятся после деплоя.');
  rows('stacks', stacks, s => {
    const ok = healthy.includes(s.status), missing = s.status === 'NOT_DEPLOYED';
    const tagText = s.tags.ControlReleaseTag || 'без метки версии';
    return row(stackName(s.name), missing ? s.name : tagText + ' · ' + s.status,
      pill(missing ? 'skipped' : ok ? 'passed' : 'warning', missing ? 'Не развёрнут' : s.status === 'UPDATE_ROLLBACK_COMPLETE' ? 'Изменения отменены' : ok ? 'В норме' : 'Проверить'),
      element('span', null, 'row-dot ' + (missing ? 'neutral' : ok ? 'good' : 'warn')));
  }, 'Стеков нет');
  rows('alarms', alarms.slice().sort((a, b) => (b.state === 'ALARM') - (a.state === 'ALARM')), a => row(a.name, null,
    pill(a.state === 'OK' ? 'passed' : a.state === 'ALARM' ? 'failed' : 'warning', a.state === 'OK' ? 'В норме' : a.state === 'ALARM' ? 'Тревога' : 'Мало данных'),
    element('span', null, 'row-dot ' + (a.state === 'OK' ? 'good' : a.state === 'ALARM' ? 'bad' : 'warn'))), 'Нет зарегистрированных сигналов. Это не подтверждение исправности API.');

  if (!installed.length) setVerdict('neutral', 'Продакшен не развёрнут', 'Подготовьте и разверните первый релиз в разделе «Релизы».');
  else if (firing.length || bad.length) setVerdict('bad', 'Требует внимания', [bad.length ? `стеки: ${bad.map(s => stackName(s.name)).join(', ')}` : '', firing.length ? `тревоги: ${firing.map(a => a.name).join(', ')}` : ''].filter(Boolean).join(' · '));
  else if (tags.length > 1) setVerdict('warn', 'Компоненты на разных версиях', 'Разверните одну версию на все стеки.');
  else setVerdict('good', 'Продакшен работает штатно', `Версия ${tags[0] || '—'} · стеков ${installed.length} · тревог нет`);
  renderOverviewPipeline();
  renderReleases();
}
function setVerdict(kind, title, detail) {
  const live = liveJob();
  if (live) { kind = 'busy'; detail = jobTitle(live) + ' — ' + stageLine(live, progressOf(live)) + '. ' + title + '.'; title = 'Идёт операция'; }
  $('verdict').className = 'verdict ' + kind; $('verdict-title').textContent = title; $('verdict-detail').textContent = detail;
}
function renderOverviewPipeline() {
  if (!$('overview-pipeline')) return;
  const w = workflow(); renderPipeline('overview-pipeline', w, true);
  const box = $('overview-next'); box.replaceChildren();
  const add = (text, label, run, primary = true) => { box.append(element('p', text)); if (label) box.append(button(label, run, primary ? 'primary' : 'secondary')); };
  const live = w.activeJob;
  if (live) add(jobTitle(live) + ': ' + stageLine(live, progressOf(live)), 'Следить за прогрессом', () => showOperation(live.id), false);
  else if (!state.configuration) add('Укажите аккаунт и профиль AWS.', 'Открыть настройки', () => tab('settings'));
  else if (awsLoginState?.state === 'running') add('Идёт вход в AWS: подтвердите его в открывшемся браузере.');
  else if (status && !status.stacks && status.configured) add(`Нет доступа к AWS. Войдите в профиль ${state.configuration.profile}: панель запустит AWS CLI и откроет страницу входа.`, 'Войти в AWS', event => awsLogin(event.currentTarget));
  else if (!w.tags.length) add('Получите проверенные теги main, чтобы выбрать версию.', 'Получить теги', () => { tab('releases'); $('refresh-tags').click(); });
  else if (w.plan && !planExpired(w.plan)) add(`План ${w.plan.tag} готов. Действует ещё ${spoken(planRemaining(w.plan))}.`, 'Развернуть', () => deploy(w.plan));
  else if (w.newer) add(`Доступна новая версия ${w.newest} (в продакшене ${w.current}).`, 'Подготовить план', () => { tab('releases'); $('release-tag').value = w.newest; $('release-tag').dispatchEvent(new Event('change')); });
  else if (w.current) add(`В продакшене новейшая версия ${w.current}.`, 'Запустить проверки API', () => { tab('tests'); }, false);
  else add('Выберите версию и подготовьте план.', 'К релизам', () => tab('releases'));
}
function renderIdentity() {
  const c = state.configuration;
  $('identity-account').textContent = c?.account_id ? 'AWS ' + c.account_id : 'AWS не подключён';
  $('identity-profile').textContent = c?.profile ? 'Профиль ' + c.profile : 'Профиль не указан';
  $('identity-dot').className = 'dot ' + (status?.stacks ? 'good' : status && c ? 'bad' : 'neutral');
  const running = awsLoginState?.state === 'running', box = $('aws-login-state');
  $('aws-login').hidden = !c || running || !status || !!status.stacks;
  box.hidden = !running; box.replaceChildren();
  if (running) {
    box.append('Подтвердите вход в браузере…');
    if (awsLoginState.url) { const a = element('a', ' Открыть страницу входа'); a.href = awsLoginState.url; a.target = '_blank'; a.rel = 'noopener noreferrer'; box.append(a); }
  }
}

// ---------- AWS sign-in ----------

async function awsLogin(trigger) {
  try {
    notice('');
    awsLoginState = await api('/api/aws-login', {}, {buttons: trigger ? [trigger] : []});
    renderIdentity(); renderOverviewPipeline();
    toast('Вход в AWS', 'neutral', 'AWS CLI открывает страницу входа в браузере. Подтвердите вход там.');
    watchAwsLogin();
  } catch (e) { notice(e.message); }
}
function watchAwsLogin() {
  clearTimeout(awsLoginTimer);
  awsLoginTimer = setTimeout(async () => {
    try {
      awsLoginState = await api('/api/aws-login', undefined, {background: true});
      renderIdentity(); renderOverviewPipeline();
      if (awsLoginState.state === 'running') return watchAwsLogin();
      if (awsLoginState.state === 'passed') { toast('Вход в AWS выполнен', 'good', awsLoginState.message); await refreshStatus(true, true); }
      else if (awsLoginState.state === 'failed') notice('Вход в AWS не удался. ' + awsLoginState.message);
    } catch (e) { notice(e.message); }
  }, 2000);
}
$('aws-login').onclick = event => awsLogin(event.currentTarget);
api('/api/aws-login', undefined, {background: true}).then(s => { awsLoginState = s; renderIdentity(); if (s.state === 'running') watchAwsLogin(); }).catch(() => {});

// ---------- actions ----------

async function start(path, body, trigger) {
  try { notice(''); dismissedActivity = null; const job = await api(path, body, {buttons: [trigger]}); await refreshState(true); showOperation(job.id); }
  catch (e) { notice(e.message); }
}
$('refresh-status').onclick = () => { refreshStatus(true, true); window.loadOverviewActivity?.(true); };
$('refresh-tags').onclick = event => start('/api/refresh', {}, event.currentTarget);
$('prepare').onclick = event => {
  const tag = $('release-tag').value.trim(); if (!tag) return notice('Выберите проверенную версию из списка.');
  start('/api/prepare', {tag}, event.currentTarget);
};
$('smoke-tests').onclick = event => start('/api/tests', {mode: 'smoke'}, event.currentTarget);
$('release-tag').addEventListener('change', () => { $('release-tag').dataset.touched = 'true'; renderReleases(); renderOverviewPipeline(); });
function confirm(title, description, expected, action, facts = []) {
  const dialog = $('confirm-dialog'); $('confirm-title').textContent = title; $('confirm-description').textContent = description;
  $('confirm-facts').replaceChildren(...facts.map(([k, v]) => fact(k, v)));
  $('confirm-input').value = ''; $('confirm-expected').textContent = 'Введите: ' + expected; $('confirm-action').disabled = true;
  $('confirm-input').oninput = () => { $('confirm-action').disabled = $('confirm-input').value !== expected; };
  dialog.onclose = () => { if (dialog.returnValue === 'confirm' && $('confirm-input').value === expected) action(expected); };
  dialog.returnValue = 'cancel'; dialog.showModal(); $('confirm-input').focus();
}
function deploy(plan) {
  const counts = {add: 0, modify: 0, remove: 0};
  for (const c of plan.resource_changes || []) counts[c.action] = (counts[c.action] || 0) + 1;
  const current = deployedTag();
  confirm('Развернуть ' + plan.tag + '?', 'Изменится prod. Проверьте изменения, особенно права IAM, замену и удаление ресурсов. Откат к старому тегу не восстанавливает данные.',
    plan.account_id + '/' + plan.tag, value => start('/api/deploy', {plan_id: plan.id, confirm: value}),
    [['Аккаунт', plan.account_id], ['Сейчас', current || '—'], ['Станет', plan.tag], ['Ресурсы', `+${counts.add} ~${counts.modify} −${counts.remove}`],
      ['Обычно занимает', typicalDuration('deploy') ? spoken(typicalDuration('deploy')) : '—']]);
}
$('inference-tests').onclick = () => confirm('Запустить сквозной тест?', 'Будут созданы до двух новых запросов к платной модели для тестового пользователя. Прерванная операция не запускается повторно автоматически.',
  '2', value => start('/api/tests', {mode: 'inference', confirm: value}));
$('check-readiness').onclick = async event => {
  try {
    const r = await api('/api/readiness', undefined, {buttons: [event.currentTarget]});
    $('readiness-panel').hidden = false; $('release-readiness').textContent = r.note || '';
    rows('readiness-cases', r.cases, c => row(c.name, c.detail, pill(c.state)), 'Нет проверок');
  } catch (e) { notice(e.message); }
};

// ---------- settings ----------

function fillConfig(c) {
  c = c || {account_id: '', profile: 'fll-prod', region: 'eu-north-1', context: {}};
  const ctx = c.context || {};
  $('openai-secret-arn').value = ctx.openaiSecretArn || '';
  $('google-client-id').value = ctx.googleClientId || ''; $('google-secret-arn').value = ctx.googleClientSecretArn || ''; $('daily-model-limit').value = ctx.dailyModelLimit || '50';
  $('operator-alignment').value = ctx.operatorAlignment || 'true'; $('worker-repository').value = ctx.workerRepositoryName || '';
  $('worker-digest').value = ctx.workerImageDigest || '';
  $('account-id').value = c.account_id; $('profile').value = c.profile; $('access-token-file').value = c.access_token_file || '';
}
$('config-form').onsubmit = async event => {
  event.preventDefault(); const finish = beginLoading([event.currentTarget.querySelector('button[type="submit"]')]);
  try {
    const c = {account_id: $('account-id').value.trim(), profile: $('profile').value.trim(), region: $('region').value};
    // Settings the form does not show (Apple, Google Play, limits) stay as saved: losing one would remove it at the next deployment.
    const shown = ['workerRepositoryName', 'workerImageDigest'];
    const kept = Object.fromEntries(Object.entries(state.configuration?.context || {}).filter(([key]) => !shown.includes(key)));
    c.context = {...kept, openaiSecretArn: $('openai-secret-arn').value.trim(), googleClientId: $('google-client-id').value.trim(), googleClientSecretArn: $('google-secret-arn').value.trim(), dailyModelLimit: $('daily-model-limit').value, operatorAlignment: $('operator-alignment').value};
    if ($('worker-repository').value.trim()) c.context.workerRepositoryName = $('worker-repository').value.trim();
    if ($('worker-digest').value.trim()) c.context.workerImageDigest = $('worker-digest').value.trim();
    if ($('access-token-file').value.trim()) c.access_token_file = $('access-token-file').value.trim();
    await api('/api/config', c); toast('Настройки сохранены', 'good', 'Проверяю подключение к AWS.'); await refreshState(true); await refreshStatus(true, true);
  } catch (e) { notice(e.message); } finally { finish(); }
};

// ---------- start ----------

api('/api/profiles').then(d => $('profiles').replaceChildren(...d.profiles.map(p => { const o = element('option'); o.value = p; return o; }))).catch(() => {});
renderNotifyToggle();
tab(location.hash.slice(1) || 'overview', {scroll: false});
refreshState(true);
setInterval(() => refreshStatus(false), 30000);
setInterval(() => { if (liveJob()) { renderActivity(); renderOperation(); } }, 1000);
