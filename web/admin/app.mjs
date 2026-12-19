import {createRenderer, esc, points} from '/shared/exam-render.mjs';
import {AdminApiError, connect} from './api.mjs';
import {audioOccurrences, diff, filterQuery, formatMs, keyAnswers, keyText, markerSymbols, markers, pageImage, pageOfTarget, patchOperations,
  splitTarget, targetOfPath, targetsOf} from './review.mjs';

const root = document.getElementById('app');
const kinds = {question: {symbol: '?', title: 'Вопрос'}, info: {symbol: 'i', title: 'Информация'}, issue: {symbol: '!', title: 'Проблема'}};
const severities = {blocker: 'Блокер', warning: 'Предупреждение', info: 'Информация'};
const audioStatuses = {requires_listening_review: 'Нужна проверка слухом', human_reviewed: 'Проверено слухом'};
const assetLifetimeMs = 10 * 60 * 1000;
let session = null;
let view = null;

const $ = selector => root.querySelector(selector);
const date = value => value ? new Date(value).toLocaleString('ru-RU', {dateStyle: 'short', timeStyle: 'short'}) : '';
const shortRev = value => value ? String(value).slice(0, 10) : '—';

function toast(text, error = false) {
  const element = document.getElementById('toast');
  element.textContent = text;
  element.className = `toast${error ? ' error' : ''}`;
  element.hidden = false;
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => { element.hidden = true; }, 4000);
}

function describeError(error) {
  if (!(error instanceof AdminApiError)) return error?.message ?? String(error);
  const known = {
    DRAFT_VERSION_CONFLICT: 'Черновик изменился в другой вкладке. Обновите страницу.',
    DRAFT_PATH_NOT_FOUND: 'Элемент не найден в черновике.',
    DRAFT_INVALID: 'В черновике есть ошибки валидации.',
    DRAFT_UNCHANGED: 'Черновик не отличается от основы.',
    EXAM_ID_RETIRED: 'Этот id уже использовался и был удалён; выберите другой.',
    EXAM_IMPORT_DIGEST_CONFLICT: 'Пакет изменился после проверки. Повторите dry-run.',
  };
  return known[error.code] ?? error.message;
}

async function guard(action) {
  try { return await action(); }
  catch (error) { console.error(error); toast(describeError(error), true); return undefined; }
}

// ---------- routing ----------

function navigate(url, replace = false) {
  history[replace ? 'replaceState' : 'pushState'](null, '', url);
  route();
}

document.addEventListener('click', event => {
  const link = event.target.closest('a[data-link]');
  if (!link || event.metaKey || event.ctrlKey || event.shiftKey || event.button !== 0) return;
  event.preventDefault();
  navigate(link.getAttribute('href'));
});
window.addEventListener('popstate', () => route());

async function route() {
  const match = location.pathname.match(/^\/admin\/exams\/([^/]+)\/?$/u);
  document.getElementById('admin-audio')?.pause();
  try {
    if (match) await examView(decodeURIComponent(match[1]));
    else await dashboard();
  } catch (error) {
    console.error(error);
    root.innerHTML = `<section class="notice error"><h2>Не удалось открыть страницу</h2><p>${esc(describeError(error))}</p><p><a href="/admin/" data-link>К списку экзаменов</a></p></section>`;
  }
}

// ---------- dashboard ----------

const filterNames = ['q', 'level', 'audience', 'has_questions', 'ready', 'published', 'deferred'];

async function dashboard() {
  view = null;
  document.title = 'Экзамены — админка';
  const params = new URLSearchParams(location.search);
  const filters = Object.fromEntries(filterNames.map(name => [name, params.get(name) ?? '']));
  root.innerHTML = '<p class="loading">Загружаю индекс…</p>';
  const [index, all] = await Promise.all([session.api.index(filterQuery(filters)), session.api.index('')]);
  const levels = [...new Set(all.exams.map(exam => exam.level).filter(Boolean))].sort();
  const audiences = [...new Set(all.exams.map(exam => exam.audience).filter(Boolean))].sort();
  const select = (name, label, options) => `<label>${label}<select name="${name}"><option value="">все</option>${options.map(([value, text]) => `<option value="${esc(value)}" ${filters[name] === value ? 'selected' : ''}>${esc(text)}</option>`).join('')}</select></label>`;
  const yesNo = [['true', 'да'], ['false', 'нет']];
  root.innerHTML = `
    <header class="page-head"><div><div class="eyebrow">АДМИНКА ЭКЗАМЕНОВ</div><h1>Экзамены</h1>
      <p class="muted">${index.exams.length} из ${index.total}. Основной вариант — самый свежий пакет, если не закреплён вручную.</p></div></header>
    <form class="filters" id="filters">
      <label class="grow">Поиск<input name="q" type="search" value="${esc(filters.q)}" placeholder="id, название, сессия"></label>
      ${select('level', 'Уровень', levels.map(value => [value, value]))}
      ${select('audience', 'Аудитория', audiences.map(value => [value, value]))}
      ${select('has_questions', 'Есть вопросы', yesNo)}
      ${select('ready', 'Готов к импорту', yesNo)}
      ${select('published', 'Опубликован', yesNo)}
      ${select('deferred', 'Отложен', yesNo)}
    </form>
    <div class="table-wrap"><table class="index-table"><thead><tr>
      <th>Экзамен</th><th>Основной вариант</th><th>Состояние ревью</th><th title="Системные блокеры / предупреждения">Флаги</th>
      <th title="Открытые пометки: вопросы, информация, проблемы">Пометки</th><th>Публикация</th></tr></thead>
      <tbody>${index.exams.map(row).join('') || '<tr><td colspan="6" class="muted">Нет экзаменов под эти фильтры.</td></tr>'}</tbody></table></div>`;
  const form = $('#filters');
  const apply = () => {
    const values = Object.fromEntries(filterNames.map(name => [name, form.elements[name].value.trim()]));
    navigate(`/admin/${filterQuery(values) ? `?${filterQuery(values)}` : ''}`, true);
  };
  form.addEventListener('change', apply);
  form.addEventListener('submit', event => { event.preventDefault(); apply(); });
}

function row(exam) {
  const canonical = exam.canonical ?? {};
  const counts = exam.counts ?? {};
  const published = exam.published_revision;
  const receipt = exam.receipt_revision
    ? `<div class="small muted">квитанция AWS: ${exam.receipt_revision === canonical.revision ? 'основной вариант' : esc(shortRev(exam.receipt_revision))}</div>` : '';
  const publishedState = (!published ? '<span class="badge muted">не опубликован</span>'
    : published === canonical.revision ? '<span class="badge ok">основной опубликован</span>'
    : `<span class="badge warn">опубликован ${esc(exam.published_variant ?? shortRev(published))}</span>`) + receipt;
  return `<tr>
    <td><a href="/admin/exams/${encodeURIComponent(exam.exam_id)}" data-link class="exam-link">${esc(exam.title ?? exam.exam_id)}</a>
      <div class="muted small">${esc(exam.exam_id)} · ${esc(exam.level ?? '')} · ${esc(exam.audience ?? '')} · ${esc(exam.session?.label ?? '')}</div>
      ${exam.deferred ? '<span class="badge warn">отложен</span>' : ''}${exam.progress_divergence ? '<span class="badge warn" title="Самый свежий вариант — промежуточный native-progress">прогресс ≠ опубликованному</span>' : ''}</td>
    <td><strong>${esc(canonical.variant ?? '—')}</strong> ${canonical.mode === 'pinned' ? `<span class="badge" title="Закрепил ${esc(canonical.pinned_by ?? '')}">закреплён</span>` : ''}
      ${canonical.stale_pin ? '<span class="badge warn">закреплённый вариант пропал</span>' : ''}
      ${canonical.newer ? `<div class="small warn-text">есть новее: ${esc(canonical.newer.variant ?? canonical.newer)}</div>` : ''}
      <div class="muted small">${(exam.variants ?? []).length} вар.${exam.open_drafts ? ` · черновиков: ${exam.open_drafts}` : ''}</div></td>
    <td>${esc(exam.review?.state_title ?? exam.review?.state ?? '—')}${exam.review?.ready_for_import ? ' <span class="badge ok">готов</span>' : ''}</td>
    <td>${counts.system_blockers ? `<span class="badge bad">${counts.system_blockers} блок.</span>` : ''} ${counts.system_warnings ? `<span class="badge warn">${counts.system_warnings} пред.</span>` : ''}${!counts.system_blockers && !counts.system_warnings ? '<span class="muted">—</span>' : ''}</td>
    <td>${['open_questions', 'open_info', 'open_issues'].map((key, n) => counts[key] ? `<span class="marker ${['question', 'info', 'issue'][n]}">${['?', 'i', '!'][n]}<b>${counts[key]}</b></span>` : '').join('') || '<span class="muted">—</span>'}</td>
    <td>${publishedState}</td></tr>`;
}

// ---------- exam view ----------

function resolver(examId) {
  const cache = new Map();
  return {
    async url(revision, path) {
      const key = `${revision}\n${path}`;
      const cached = cache.get(key);
      if (cached && Date.now() - cached.at < assetLifetimeMs) return cached.promise;
      const promise = session.api.asset(examId, revision, path).then(result => result.url).catch(() => null);
      cache.set(key, {at: Date.now(), promise});
      return promise;
    },
  };
}

async function examView(examId) {
  const params = new URLSearchParams(location.search);
  root.innerHTML = '<p class="loading">Загружаю экзамен…</p>';
  const entry = await session.api.entry(examId);
  const revision = params.get('rev') ?? entry.canonical?.revision;
  const draftId = params.get('draft');
  const student = params.get('view') === 'student';
  const draft = draftId ? await session.api.draft(examId, draftId) : null;
  const baseRevision = draft?.base_revision ?? revision;
  const [pkg, notes, drafts] = await Promise.all([
    session.api.package(examId, baseRevision), session.api.notes(examId), session.api.drafts(examId)]);
  const projection = student ? await session.api.student(examId, baseRevision) : null;
  const previous = view?.examId === examId ? view : null;
  view = {
    examId, entry, revision: baseRevision, pkg, notes: notes.notes ?? [], drafts: drafts.drafts ?? [], draft, student,
    document: draft ? draft.content : student ? projection : {exam: pkg.exam, audio: pkg.audio},
    selected: previous?.selected ?? null, tab: previous?.tab ?? (draft ? 'edit' : 'notes'),
    assets: previous?.assets ?? resolver(examId), page: null, audit: null,
  };
  view.targets = targetsOf(view.document.exam, view.document.audio);
  if (view.selected && !view.targets.has(view.selected)) view.selected = null;
  document.title = `${entry.title ?? examId} — админка`;
  await renderExam();
}

const sectionsOf = exam => [...(exam.sections ?? [])].sort((a, b) => (a.position ?? 0) - (b.position ?? 0));

async function renderExam() {
  const {entry, pkg, draft, student, document: doc} = view;
  const exam = doc.exam;
  const imagePaths = new Set();
  for (const section of exam.sections ?? []) for (const task of section.tasks ?? []) for (const block of task.blocks ?? []) {
    const path = block.path ?? block.asset_path;
    if (block.type === 'image' && path) imagePaths.add(path);
  }
  const urls = new Map(await Promise.all([...imagePaths].map(async path => [path, await view.assets.url(view.revision, path)])));
  const audioSource = (Array.isArray(exam.sources) ? exam.sources : []).find(source => source.id === 'audio');
  const renderer = createRenderer({
    answers: student ? {} : keyAnswers(exam), disabled: !student, submitted: !student,
    feedback: (item, task, compact) => student ? '' : keyFeedback(item, task, compact),
    assetUrl: path => urls.get(path) ?? '',
    sourceLink: refs => {
      const page = pageImage(refs);
      return page && !student ? `<button type="button" class="source-link link-button" data-page="${page.page}">Оригинал · с. ${page.page}</button>` : '';
    },
    taskAudio: task => taskAudio(task, doc.audio),
  });
  const variants = entry.variants ?? [];
  const canonical = entry.canonical ?? {};
  const isCanonical = canonical.revision === view.revision;
  const marks = markers(view.notes, student ? [] : pkg.system_notes ?? []);
  view.marks = marks;
  const draftErrors = draft?.validation?.errors ?? [];
  root.innerHTML = `
    <header class="exam-head">
      <a href="/admin/" data-link class="back">← Все экзамены</a>
      <div class="exam-title-row">
        <div><div class="eyebrow">${esc(exam.level ?? entry.level ?? '')} · ${esc(exam.session?.label ?? entry.session?.label ?? '')}</div>
          <h1 data-target="exam">${esc(exam.title ?? entry.title ?? view.examId)}</h1>
          <div class="muted small">${esc(view.examId)} · revision ${esc(shortRev(view.revision))} · ${esc(pkg.origin ?? '')}${pkg.based_on ? ` · основан на ${esc(shortRev(pkg.based_on))}` : ''}</div></div>
        <div class="head-actions">
          <label class="variant-select">Вариант<select id="variant">${variants.map(variant => `<option value="${esc(variant.revision)}" ${variant.revision === view.revision ? 'selected' : ''}>${esc(variant.variant)}${variant.revision === canonical.revision ? ' — основной' : ''}${variant.published ? ' — опубликован' : ''}${variant.date ? ` (${esc(variant.date)})` : ''}</option>`).join('')}</select></label>
          ${!draft ? `${canonical.mode === 'pinned' && isCanonical ? '<button class="button secondary" id="unpin">Снять закрепление</button>' : !isCanonical || canonical.mode !== 'pinned' ? '<button class="button secondary" id="pin">Закрепить как основной</button>' : ''}
          <a class="button secondary" href="${studentLink(!student)}" data-link>${student ? 'Режим ревью' : 'Как увидит студент'}</a>
          <button class="button secondary" id="export">Экспорт</button>
          ${!student ? `<button class="button primary" id="new-draft">Править</button>` : ''}` : ''}
        </div>
      </div>
      ${canonical.newer && isCanonical && !draft ? `<div class="banner warn">Есть более свежий вариант <strong>${esc(canonical.newer.variant ?? '')}</strong>. <a href="/admin/exams/${encodeURIComponent(view.examId)}?rev=${encodeURIComponent(canonical.newer.revision ?? '')}" data-link>Открыть</a></div>` : ''}
      ${!draft && view.drafts.filter(value => value.state === 'open').length ? `<div class="banner">Открытые черновики: ${view.drafts.filter(value => value.state === 'open').map(value => `<a href="/admin/exams/${encodeURIComponent(view.examId)}?draft=${encodeURIComponent(value.id)}" data-link>${esc(value.created_by ?? '')} · ${esc(date(value.updated_at))} · основа ${esc(shortRev(value.base_revision))}</a>`).join(', ')}</div>` : ''}
      ${student ? '<div class="banner">Так экзамен увидит студент: без ключей и служебных полей. Ответы здесь никуда не сохраняются.</div>' : ''}
      ${draft ? `<div class="banner draft">Черновик · версия ${draft.version} · основа ${esc(shortRev(draft.base_revision))} · ${draft.state !== 'open' ? `<strong>${esc(draft.state)}</strong>` : draftErrors.length ? `<strong class="bad-text">${draftErrors.length} ошибок валидации</strong>` : '<strong class="ok-text">без ошибок</strong>'}
        <span class="draft-actions">${draft.state === 'open' ? '<button class="button small secondary" id="show-diff">Изменения</button><button class="button small primary" id="publish">Опубликовать…</button><button class="button small secondary" id="discard">Удалить черновик</button>' : ''}<a class="button small secondary" href="/admin/exams/${encodeURIComponent(view.examId)}?rev=${encodeURIComponent(draft.published_revision ?? draft.base_revision)}" data-link>Закрыть</a></span></div>` : ''}
      <div class="summary-row">${summaryChips()}</div>
    </header>
    <div class="exam-layout ${student ? 'student' : ''}">
      <main class="paper" id="paper">
        ${sectionsOf(exam).map(section => `<section class="exam-section">
          <h2 class="section-title" data-target="section:${esc(section.id)}">${esc(section.title ?? section.id)}
            <span class="muted small">${(section.tasks ?? []).length} зад. · ${points(section.max_score_units)} пкт${section.time_limit_seconds ? ` · ${Math.round(section.time_limit_seconds / 60)} мин` : ''}</span></h2>
          ${[...(section.tasks ?? [])].sort((a, b) => (a.position ?? 0) - (b.position ?? 0)).map(task => renderer.renderTask(task)).join('')}
        </section>`).join('')}
      </main>
      ${student ? '' : '<aside class="side" id="side"></aside>'}
    </div>
    <dialog class="action-dialog wide" id="dialog"></dialog>`;
  bindHead();
  if (!student) {
    decorate();
    renderSide();
  }
  const audio = document.getElementById('admin-audio');
  if (audioSource && audio.dataset.revision !== view.revision) {
    audio.dataset.revision = view.revision;
    audio.removeAttribute('src');
  }
  view.audioPath = audioSource?.path ?? null;
}

const gradingModes = {exact: 'точное совпадение', token_membership: 'набор слов', ai_stub: 'оценка ИИ', ai: 'оценка ИИ', manual: 'вручную'};
function keyFeedback(item, task, compact) {
  const grading = item.grading ?? {};
  const key = keyText(item, task);
  const mode = gradingModes[grading.mode] ?? grading.mode ?? '';
  return `<div class="feedback key ${compact ? 'compact-feedback' : ''}"><strong>Ключ:</strong> ${key ? esc(key) : '<span class="muted">нет</span>'}${mode ? ` <span class="muted">· ${esc(mode)}</span>` : ''}${item.max_score_units !== undefined ? ` <span class="muted">· ${points(item.max_score_units)} пкт</span>` : ''}</div>`;
}

const studentLink = on => {
  const params = new URLSearchParams(location.search);
  params.set('rev', view.revision);
  params.delete('draft');
  if (on) params.set('view', 'student'); else params.delete('view');
  return `/admin/exams/${encodeURIComponent(view.examId)}?${params}`;
};

function summaryChips() {
  const summary = view.pkg.summary ?? {};
  const review = summary.review ?? view.entry.review ?? {};
  const counts = view.entry.counts ?? {};
  const chips = [
    `<span class="chip">${esc(review.state_title ?? review.state ?? 'состояние неизвестно')}</span>`,
    review.ready_for_import ? '<span class="chip ok">готов к импорту</span>' : '<span class="chip warn">не готов к импорту</span>',
    counts.system_blockers ? `<span class="chip bad">${counts.system_blockers} блокеров</span>` : '',
    counts.system_warnings ? `<span class="chip warn">${counts.system_warnings} предупреждений</span>` : '',
    counts.items ? `<span class="chip">${counts.items} вопросов · ${counts.manual ?? 0} ручн. · ${counts.ai ?? 0} ИИ</span>` : '',
    view.entry.audio?.review_status ? `<span class="chip">${esc(audioStatuses[view.entry.audio.review_status] ?? view.entry.audio.review_status)}</span>` : '',
  ];
  return chips.join('');
}

function taskAudio(task, audio) {
  // Audio task labels repeat the listening task labels only; other sections reuse the same labels.
  const listening = (view.document.exam.sections ?? []).find(section => section.id === 'listening');
  if (!(listening?.tasks ?? []).some(value => value.id === task.id)) return '';
  const occurrences = audioOccurrences(audio, task.label);
  if (!occurrences.length) return '';
  const status = audio?.tasks?.find(value => String(value.task_label) === String(task.label))?.review_status
    ?? occurrences.find(value => value.review_status)?.review_status ?? audio?.review_status;
  return `<div class="admin-player" data-target="audio:${esc(task.label)}">
    <span class="eyebrow">АУДИО ${esc(task.label)}</span>
    ${occurrences.map((occurrence, n) => `<button type="button" class="button small secondary" data-play="${occurrence.start_ms}" data-play-end="${occurrence.end_ms}">▶ ${n ? 'Повтор' : 'Фрагмент'} ${formatMs(occurrence.start_ms)}–${formatMs(occurrence.end_ms)}</button>`).join('')}
    ${status && !view.student ? `<span class="badge ${status === 'human_reviewed' ? 'ok' : 'warn'}">${esc(audioStatuses[status] ?? status)}</span>` : ''}</div>`;
}

async function play(start, end) {
  if (!view.audioPath) return;
  const audio = document.getElementById('admin-audio');
  const url = await view.assets.url(view.revision, view.audioPath);
  if (!url) { toast('Аудио недоступно', true); return; }
  if (audio.src !== url) { audio.src = url; audio.load(); }
  audio.dataset.end = String(end / 1000);
  const seek = () => { audio.currentTime = start / 1000; };
  if (audio.readyState >= 1) seek(); else audio.addEventListener('loadedmetadata', seek, {once: true});
  audio.play().catch(() => toast('Нажмите ещё раз, чтобы запустить звук'));
  document.getElementById('player-bar').hidden = false;
}

function bindHead() {
  $('#variant')?.addEventListener('change', event => navigate(`/admin/exams/${encodeURIComponent(view.examId)}?rev=${encodeURIComponent(event.target.value)}`));
  $('#pin')?.addEventListener('click', () => guard(async () => { await session.api.pin(view.examId, view.revision); toast('Вариант закреплён как основной'); await route(); }));
  $('#unpin')?.addEventListener('click', () => guard(async () => { await session.api.unpin(view.examId); toast('Вернулся автоматический выбор: самый свежий вариант'); await route(); }));
  $('#export')?.addEventListener('click', () => guard(async () => {
    const data = await session.api.exportPackage(view.examId, view.revision);
    const url = URL.createObjectURL(new Blob([JSON.stringify(data, null, 2)], {type: 'application/json'}));
    const link = document.createElement('a');
    link.href = url; link.download = `${view.examId}-${shortRev(view.revision)}.json`; link.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }));
  $('#new-draft')?.addEventListener('click', () => guard(async () => {
    const open = view.drafts.find(value => value.state === 'open' && value.base_revision === view.revision);
    const draft = open ?? await session.api.createDraft(view.examId, view.revision);
    view.tab = 'edit';
    navigate(`/admin/exams/${encodeURIComponent(view.examId)}?draft=${encodeURIComponent(draft.id)}`);
  }));
  $('#show-diff')?.addEventListener('click', showDiff);
  $('#publish')?.addEventListener('click', publish);
  $('#discard')?.addEventListener('click', () => guard(async () => {
    if (!confirm('Удалить черновик? Изменения пропадут.')) return;
    await session.api.discardDraft(view.examId, view.draft.id);
    navigate(`/admin/exams/${encodeURIComponent(view.examId)}?rev=${encodeURIComponent(view.draft.base_revision)}`);
  }));
  const paper = $('#paper');
  paper.addEventListener('click', event => {
    const playButton = event.target.closest('[data-play]');
    if (playButton) { play(Number(playButton.dataset.play), Number(playButton.dataset.playEnd)); return; }
    const pageButton = event.target.closest('[data-page]');
    if (pageButton) { view.tab = 'page'; view.page = Number(pageButton.dataset.page); select(pageButton.closest('[data-target]')?.dataset.target ?? view.selected, false); return; }
    if (view.student) return;
    const markerButton = event.target.closest('.markers');
    const element = event.target.closest('[data-target]');
    if (!element) return;
    if (markerButton) view.tab = 'notes';
    select(element.dataset.target, false);
  });
}

/** Attaches ?/i/! markers and an add-note handle to every element with a target. */
function decorate() {
  for (const element of root.querySelectorAll('#paper [data-target], .exam-head [data-target]')) {
    const target = element.dataset.target;
    const symbols = markerSymbols(view.marks.get(target));
    const holder = element.tagName === 'TR' ? element.firstElementChild : element;
    if (!holder) continue;
    const span = document.createElement('span');
    span.className = 'markers';
    span.innerHTML = symbols.map(m => `<span class="marker ${m.kind} ${m.system ? 'system' : ''}" title="${m.system ? 'Системный флаг' : kinds[m.kind]?.title ?? ''}">${m.symbol}${m.count > 1 ? `<b>${m.count}</b>` : ''}</span>`).join('')
      + '<span class="marker add" title="Добавить пометку">+</span>';
    if (['INPUT', 'IMG'].includes(holder.tagName)) holder.after(span);
    else if (['DIV', 'ARTICLE', 'FIGURE', 'SECTION', 'P'].includes(holder.tagName)) { span.classList.add('float'); holder.prepend(span); }
    else holder.prepend(span);
    element.classList.toggle('selected-target', target === view.selected);
    element.classList.toggle('has-markers', symbols.length > 0);
  }
}

function select(target, scroll = true) {
  view.selected = target;
  for (const element of root.querySelectorAll('[data-target]')) element.classList.toggle('selected-target', element.dataset.target === target);
  if (scroll && target) root.querySelector(`[data-target="${CSS.escape(target)}"]`)?.scrollIntoView({behavior: 'smooth', block: 'center'});
  renderSide();
}

// ---------- side panel ----------

function renderSide() {
  const side = $('#side');
  if (!side) return;
  const tabs = [['notes', 'Пометки'], ['edit', 'Правка'], ['page', 'Оригинал'], ['history', 'История']];
  const info = view.selected ? view.targets.get(view.selected) : null;
  side.innerHTML = `<nav class="tabs">${tabs.map(([key, label]) => `<button type="button" data-tab="${key}" class="${view.tab === key ? 'active' : ''}">${label}</button>`).join('')}</nav>
    <div class="side-target">${info ? `<strong>${esc(info.title)}</strong><code>${esc(view.selected)}</code><button type="button" class="link-button" id="clear-target">все пометки</button>` : '<strong>Весь экзамен</strong><span class="muted small">Нажмите на элемент слева, чтобы выбрать его.</span>'}</div>
    <div class="side-body" id="side-body"></div>`;
  side.querySelectorAll('[data-tab]').forEach(button => button.addEventListener('click', () => { view.tab = button.dataset.tab; renderSide(); }));
  side.querySelector('#clear-target')?.addEventListener('click', () => select(null, false));
  const body = side.querySelector('#side-body');
  if (view.tab === 'notes') notesPanel(body);
  else if (view.tab === 'edit') editPanel(body);
  else if (view.tab === 'page') pagePanel(body);
  else historyPanel(body);
}

function noteTargetTitle(target) {
  const {target: element, field} = splitTarget(target);
  const info = view.targets.get(element);
  return `${info ? info.title : `${element} (элемента нет)`}${field ? ` · ${field}` : ''}`;
}

function notesPanel(body) {
  const selected = view.selected;
  const matches = note => !selected || splitTarget(note.target).target === selected;
  const system = (view.pkg.system_notes ?? []).filter(matches);
  const human = view.notes.filter(matches).sort((a, b) => (a.status === 'resolved') - (b.status === 'resolved') || String(b.created_at).localeCompare(String(a.created_at)));
  const fields = selected ? Object.keys(view.targets.get(selected)?.node ?? {}).filter(key => typeof view.targets.get(selected).node[key] !== 'object') : [];
  body.innerHTML = `
    <form class="note-form" id="note-form">
      <div class="kind-picker">${Object.entries(kinds).map(([kind, value], n) => `<label class="marker ${kind}"><input type="radio" name="kind" value="${kind}" ${n === 0 ? 'checked' : ''}>${value.symbol} ${value.title}</label>`).join('')}</div>
      ${selected ? `<label class="small">Поле<select name="field"><option value="">весь элемент</option>${fields.map(field => `<option>${esc(field)}</option>`).join('')}</select></label>` : ''}
      <textarea name="text" rows="3" required maxlength="4000" placeholder="${selected ? 'Пометка к выбранному элементу' : 'Пометка ко всему экзамену'}"></textarea>
      <button class="button small primary">Добавить пометку</button>
    </form>
    <h3>Пометки людей <span class="muted small">${human.filter(note => note.status !== 'resolved').length} открыто</span></h3>
    <ul class="note-list">${human.map(note => `<li class="note ${note.status}">
      <span class="marker ${esc(note.kind)}">${kinds[note.kind]?.symbol ?? '?'}</span>
      <div><div class="note-text">${esc(note.text)}</div>
        <div class="muted small">${esc(note.author ?? '')} · ${esc(date(note.created_at))}${note.revision !== view.revision ? ` · к revision ${esc(shortRev(note.revision))}` : ''}${selected ? '' : ` · <button type="button" class="link-button" data-goto="${esc(splitTarget(note.target).target)}">${esc(noteTargetTitle(note.target))}</button>`}</div></div>
      <button type="button" class="link-button" data-toggle="${esc(note.id)}">${note.status === 'resolved' ? 'Открыть снова' : 'Решено'}</button></li>`).join('') || '<li class="muted small">Нет пометок.</li>'}</ul>
    <h3>Системные флаги <span class="muted small">${system.length}</span></h3>
    <ul class="note-list">${system.map(note => `<li class="note system ${esc(note.severity)}">
      <span class="marker ${esc(note.severity)} system">${note.severity === 'info' ? 'i' : '!'}</span>
      <div><div class="note-text"><strong>${esc(note.title ?? note.code)}</strong> <span class="muted small">${esc(severities[note.severity] ?? note.severity)}</span></div>
        ${note.description ? `<div class="small">${esc(note.description)}</div>` : ''}
        <div class="muted small"><code>${esc(note.code ?? '')}</code> · ${esc(note.source ?? '')}${selected ? '' : ` · <button type="button" class="link-button" data-goto="${esc(splitTarget(note.target).target)}">${esc(noteTargetTitle(note.target))}</button>`}</div></div></li>`).join('') || '<li class="muted small">Нет флагов.</li>'}</ul>`;
  body.querySelector('#note-form').addEventListener('submit', event => guard(async () => {
    event.preventDefault();
    const form = event.target;
    const field = form.elements.field?.value;
    const target = `${selected ?? 'exam'}${field ? `#${field}` : ''}`;
    const note = await session.api.createNote(view.examId, {revision: view.revision, target, kind: form.elements.kind.value, text: form.elements.text.value});
    view.notes.push(note);
    refreshMarkers();
  }));
  body.querySelectorAll('[data-toggle]').forEach(button => button.addEventListener('click', () => guard(async () => {
    const note = view.notes.find(value => value.id === button.dataset.toggle);
    const updated = await session.api.updateNote(view.examId, note.id, {status: note.status === 'resolved' ? 'open' : 'resolved'});
    Object.assign(note, updated);
    refreshMarkers();
  })));
  body.querySelectorAll('[data-goto]').forEach(button => button.addEventListener('click', () => select(button.dataset.goto)));
}

function refreshMarkers() {
  view.marks = markers(view.notes, view.pkg.system_notes ?? []);
  root.querySelectorAll('.markers').forEach(element => element.remove());
  decorate();
  renderSide();
}

// Exam and section JSON is edited without its children: tasks and items have their own targets.
const childKey = {exam: 'sections', section: 'tasks'};
function editable(info) {
  const value = structuredClone(info.node);
  if (childKey[info.kind]) delete value[childKey[info.kind]];
  if (info.kind === 'exam') { delete value.revision; delete value.ai_assessment; }
  if (info.kind === 'task') delete value.ai_assessment;
  return value;
}

function editPanel(body) {
  if (!view.draft) {
    body.innerHTML = `<p class="small">Правка идёт в черновике: исходный пакет не меняется, а публикация создаёт новую revision.</p>
      ${view.student ? '' : '<button class="button small primary" id="side-new-draft">Создать черновик из этого варианта</button>'}`;
    body.querySelector('#side-new-draft')?.addEventListener('click', () => $('#new-draft')?.click());
    return;
  }
  const errors = view.draft.validation?.errors ?? [];
  const info = view.targets.get(view.selected ?? 'exam');
  const readOnly = view.draft.state !== 'open';
  const value = editable(info);
  body.innerHTML = `
    ${errors.length ? `<div class="errors"><strong>Ошибки валидации (${errors.length})</strong><ul>${errors.slice(0, 50).map(error => `<li><button type="button" class="link-button" data-goto="${esc(targetOfPath(error.path, view.document.exam))}">${esc(error.path)}</button> ${esc(error.message)}</li>`).join('')}</ul></div>` : ''}
    ${info.kind === 'block' && info.node.type === 'image' ? '<div id="region-editor"></div>' : ''}
    ${info.kind === 'audio' ? '<div id="audio-editor"></div>' : ''}
    <label class="small">JSON элемента <code>${esc(info.path)}</code>${childKey[info.kind] ? ` (без <code>${childKey[info.kind]}</code>)` : ''}</label>
    <textarea class="json-editor" id="json-editor" spellcheck="false" ${readOnly ? 'readonly' : ''}>${esc(JSON.stringify(value, null, 2))}</textarea>
    ${readOnly ? '' : '<div class="row"><button class="button small primary" id="apply-json">Сохранить в черновик</button><span class="muted small">id элементов менять нельзя без нужды: пометки держатся за id.</span></div>'}`;
  body.querySelectorAll('[data-goto]').forEach(button => button.addEventListener('click', () => select(button.dataset.goto)));
  body.querySelector('#apply-json')?.addEventListener('click', () => guard(async () => {
    let parsed;
    try { parsed = JSON.parse(body.querySelector('#json-editor').value); }
    catch (error) { toast(`JSON не разобран: ${error.message}`, true); return; }
    await saveOperations(patchOperations(info.path, value, parsed));
  }));
  if (info.kind === 'block' && info.node.type === 'image') regionEditor(body.querySelector('#region-editor'), info, readOnly);
  if (info.kind === 'audio') audioEditor(body.querySelector('#audio-editor'), info, readOnly);
}

async function saveOperations(operations) {
  if (!operations.length) { toast('Изменений нет'); return; }
  const updated = await session.api.updateDraft(view.examId, view.draft.id, view.draft.version, operations);
  view.draft = updated;
  view.document = updated.content;
  view.targets = targetsOf(view.document.exam, view.document.audio);
  if (view.selected && !view.targets.has(view.selected)) view.selected = null;
  const errors = updated.validation?.errors?.length ?? 0;
  toast(errors ? `Сохранено. Ошибок валидации: ${errors}` : 'Сохранено в черновик');
  const scroll = window.scrollY;
  await renderExam();
  window.scrollTo({top: scroll});
}

function regionEditor(container, info, readOnly) {
  const block = info.node;
  const size = block.image_page_size;
  const region = Array.isArray(block.image_region) ? [...block.image_region] : [0.1, 0.1, 0.3, 0.2];
  container.innerHTML = `<div class="region-frame"><img id="region-page" alt="Страница оригинала"><div class="region-box" id="region-box"></div></div>
    <div class="region-inputs">${['x', 'y', 'ширина', 'высота'].map((label, n) => `<label>${label}<input type="number" step="0.001" min="0" max="1" data-region="${n}" value="${region[n].toFixed(4)}" ${readOnly ? 'readonly' : ''}></label>`).join('')}</div>
    ${readOnly ? '' : '<p class="muted small">Обведите рисунок мышью на странице или поправьте числа (доли страницы).</p><button class="button small primary" id="apply-region">Сохранить рамку</button>'}`;
  const image = container.querySelector('#region-page'), box = container.querySelector('#region-box');
  const draw = () => {
    box.style.left = `${region[0] * 100}%`; box.style.top = `${region[1] * 100}%`;
    box.style.width = `${region[2] * 100}%`; box.style.height = `${region[3] * 100}%`;
    container.querySelectorAll('[data-region]').forEach(input => { if (document.activeElement !== input) input.value = region[Number(input.dataset.region)].toFixed(4); });
  };
  view.assets.url(view.revision, block.path ?? block.asset_path).then(url => { if (url) image.src = url; });
  draw();
  container.querySelectorAll('[data-region]').forEach(input => input.addEventListener('input', () => { region[Number(input.dataset.region)] = Number(input.value); draw(); }));
  if (!readOnly) {
    const frame = container.querySelector('.region-frame');
    let start = null;
    const point = event => { const rect = frame.getBoundingClientRect(); return [Math.min(1, Math.max(0, (event.clientX - rect.left) / rect.width)), Math.min(1, Math.max(0, (event.clientY - rect.top) / rect.height))]; };
    frame.addEventListener('pointerdown', event => { start = point(event); frame.setPointerCapture(event.pointerId); event.preventDefault(); });
    frame.addEventListener('pointermove', event => {
      if (!start) return;
      const [x, y] = point(event);
      region.splice(0, 4, Math.min(start[0], x), Math.min(start[1], y), Math.abs(x - start[0]), Math.abs(y - start[1]));
      draw();
    });
    frame.addEventListener('pointerup', () => { start = null; });
    container.querySelector('#apply-region').addEventListener('click', () => guard(async () => {
      const rounded = region.map(value => Math.round(value * 1e6) / 1e6);
      if (!(rounded[2] > 0 && rounded[3] > 0 && rounded[0] + rounded[2] <= 1 && rounded[1] + rounded[3] <= 1)) { toast('Рамка выходит за страницу', true); return; }
      const operations = [{op: block.image_region ? 'replace' : 'add', path: `${info.path}/image_region`, value: rounded}];
      if (!Array.isArray(size) && image.naturalWidth) operations.push({op: 'add', path: `${info.path}/image_page_size`, value: [image.naturalWidth, image.naturalHeight]});
      await saveOperations(operations);
    }));
  }
}

function audioEditor(container, info, readOnly) {
  const task = info.node;
  const occurrences = task.occurrences ?? [];
  container.innerHTML = `<table class="mini-table"><thead><tr><th></th><th>Начало, мс</th><th>Конец, мс</th><th>Статус</th></tr></thead><tbody>
    ${occurrences.map((occurrence, n) => `<tr><td><button type="button" class="button small secondary" data-try="${n}">▶</button></td>
      <td><input type="number" step="10" data-field="start_ms" data-index="${n}" value="${occurrence.start_ms}" ${readOnly ? 'readonly' : ''}></td>
      <td><input type="number" step="10" data-field="end_ms" data-index="${n}" value="${occurrence.end_ms}" ${readOnly ? 'readonly' : ''}></td>
      <td><select data-field="review_status" data-index="${n}" ${readOnly ? 'disabled' : ''}>${Object.entries(audioStatuses).map(([value, label]) => `<option value="${value}" ${occurrence.review_status === value ? 'selected' : ''}>${label}</option>`).join('')}</select></td></tr>`).join('')}
    </tbody></table>${readOnly ? '' : '<button class="button small primary" id="apply-audio">Сохранить границы</button>'}`;
  const edited = () => {
    const next = structuredClone(task);
    container.querySelectorAll('[data-field]').forEach(input => {
      const occurrence = next.occurrences[Number(input.dataset.index)];
      occurrence[input.dataset.field] = input.dataset.field === 'review_status' ? input.value : Number(input.value);
    });
    return next;
  };
  container.querySelectorAll('[data-try]').forEach(button => button.addEventListener('click', () => {
    const occurrence = edited().occurrences[Number(button.dataset.try)];
    play(occurrence.start_ms, occurrence.end_ms);
  }));
  container.querySelector('#apply-audio')?.addEventListener('click', () => guard(() => saveOperations(patchOperations(info.path, task, edited()))));
}

async function pagePanel(body) {
  const fromTarget = view.selected ? pageOfTarget(view.targets, view.selected) : null;
  const pageCount = (view.document.exam.sources ?? []).find(source => source.id === 'paper')?.page_count ?? null;
  view.page ??= fromTarget?.page ?? 1;
  if (fromTarget && view.pageTarget !== view.selected) { view.page = fromTarget.page; }
  view.pageTarget = view.selected;
  const page = pageImage([{source_id: 'paper', page: view.page}]);
  const paper = (view.document.exam.sources ?? []).find(source => source.id === 'paper');
  body.innerHTML = `<div class="row"><button class="button small secondary" id="page-prev" ${view.page <= 1 ? 'disabled' : ''}>←</button>
    <strong>Страница ${view.page}${pageCount ? ` из ${pageCount}` : ''}</strong>
    <button class="button small secondary" id="page-next" ${pageCount && view.page >= pageCount ? 'disabled' : ''}>→</button>
    ${paper ? '<button class="link-button" id="open-pdf">PDF ↗</button>' : ''}</div>
    <div class="page-view"><img id="page-image" alt="Страница ${view.page} оригинала"></div>`;
  body.querySelector('#page-prev').addEventListener('click', () => { view.page--; renderSide(); });
  body.querySelector('#page-next').addEventListener('click', () => { view.page++; renderSide(); });
  body.querySelector('#open-pdf')?.addEventListener('click', () => guard(async () => {
    const url = await view.assets.url(view.revision, paper.path);
    if (url) window.open(`${url}#page=${view.page}`, '_blank', 'noopener');
  }));
  const url = await view.assets.url(view.revision, page.path);
  const image = body.querySelector('#page-image');
  if (!image) return;
  if (url) image.src = url; else image.replaceWith(Object.assign(document.createElement('p'), {className: 'muted small', textContent: 'Изображения этой страницы нет в пакете.'}));
}

async function historyPanel(body) {
  body.innerHTML = '<p class="muted small">Загружаю…</p>';
  const audit = await guard(() => session.api.audit(view.examId));
  if (!audit || !body.isConnected) return;
  body.innerHTML = `<ul class="audit">${(audit.events ?? []).map(event => `<li><div><strong>${esc(event.action)}</strong> ${event.target ? `<code>${esc(event.target)}</code>` : ''}</div>
    <div class="muted small">${esc(event.actor ?? '')} · ${esc(date(event.at))}</div></li>`).join('') || '<li class="muted small">Действий ещё не было.</li>'}</ul>`;
}

// ---------- draft diff and publication ----------

function showDiff() {
  const base = {exam: view.pkg.exam, audio: view.pkg.audio};
  const changes = diff(base, view.draft.content).filter(change => !/^\/exam\/(revision|ai_assessment)|\/ai_assessment(\/|$)|\/position$/u.test(change.path));
  const brief = value => value === undefined ? '—' : esc(JSON.stringify(value)?.slice(0, 300) ?? '');
  const labels = {add: 'добавлено', remove: 'удалено', replace: 'изменено', reorder: 'порядок'};
  dialog(`<h2>Изменения черновика</h2><p class="muted small">Относительно revision ${esc(shortRev(view.draft.base_revision))}. Производные поля (revision, ai_assessment, позиции) не показаны.</p>
    <div class="diff-list">${changes.map(change => `<div class="diff ${change.op}"><div><span class="badge">${labels[change.op]}</span>
      <button type="button" class="link-button" data-goto="${esc(targetOfPath(change.path, view.draft.content.exam))}">${esc(change.path)}</button></div>
      <div class="diff-values"><del>${brief(change.before)}</del><ins>${brief(change.after)}</ins></div></div>`).join('') || '<p>Изменений нет.</p>'}</div>
    <div class="dialog-actions"><button class="button secondary" value="close">Закрыть</button></div>`);
  $('#dialog').querySelectorAll('[data-goto]').forEach(button => button.addEventListener('click', () => { $('#dialog').close(); select(button.dataset.goto); }));
}

function dialog(content) {
  const element = $('#dialog');
  element.innerHTML = `<form method="dialog">${content}</form>`;
  if (!element.open) element.showModal();
  return element;
}

async function publish() {
  dialog('<h2>Публикация</h2><p>Проверяю пакет (dry-run)…</p>');
  const report = await guard(() => session.api.publish(view.examId, view.draft.id));
  if (!report) { $('#dialog').close(); return; }
  const summary = report.summary ?? {};
  dialog(`<h2>Публикация новой revision</h2>
    <p>Будет создана revision <code>${esc(shortRev(report.revision))}</code> на основе <code>${esc(shortRev(report.base_revision ?? view.draft.base_revision))}</code>.
      Прежние revision остаются доступными: начатые попытки студентов не меняются.</p>
    <dl class="report"><dt>Действие</dt><dd>${esc(report.action)}</dd><dt>Манифест</dt><dd><code>${esc(shortRev(report.manifest_digest))}</code></dd>
      ${Object.entries(summary).filter(([, value]) => typeof value !== 'object').map(([key, value]) => `<dt>${esc(key)}</dt><dd>${esc(value)}</dd>`).join('')}</dl>
    ${(report.warnings ?? []).length ? `<ul class="small">${report.warnings.map(warning => `<li>${esc(warning)}</li>`).join('')}</ul>` : ''}
    <div class="dialog-actions"><button class="button secondary" value="cancel">Отмена</button><button class="button primary" type="button" id="commit">Опубликовать</button></div>`);
  $('#dialog #commit').addEventListener('click', () => guard(async () => {
    $('#dialog #commit').disabled = true;
    const result = await session.api.publish(view.examId, view.draft.id, {import_id: report.import_id, manifest_digest: report.manifest_digest, transaction_id: crypto.randomUUID()});
    $('#dialog').close();
    toast(`Опубликовано как ${result.variant}`);
    navigate(`/admin/exams/${encodeURIComponent(view.examId)}?rev=${encodeURIComponent(result.revision)}`);
  }));
}

// ---------- start ----------

const audio = document.getElementById('admin-audio');
audio.addEventListener('timeupdate', () => {
  const end = Number(audio.dataset.end);
  if (end && audio.currentTime >= end) { audio.pause(); audio.dataset.end = ''; }
  document.getElementById('player-time').textContent = `${formatMs(audio.currentTime * 1000)}${end ? ` → ${formatMs(end * 1000)}` : ''}`;
});
document.getElementById('player-stop').addEventListener('click', () => { audio.pause(); document.getElementById('player-bar').hidden = true; });

async function start() {
  try {
    const connected = await connect();
    if (connected.redirecting) return;
    session = connected;
    document.getElementById('user').textContent = session.user ?? '';
    document.getElementById('sign-out').hidden = session.mode !== 'cloud';
    document.getElementById('sign-out').addEventListener('click', () => session.signOut());
    await route();
  } catch (error) {
    if (error instanceof AdminApiError && error.code === 'EXAM_ADMIN_REQUIRED')
      root.innerHTML = '<section class="notice"><h2>Экзамены скоро будут доступны</h2><p>Мы готовим материалы. Загляните позже.</p></section>';
    else if (error instanceof AdminApiError && (error.code === 'LOCAL_TOKEN_REQUIRED' || error.status === 401))
      root.innerHTML = '<section class="notice"><h2>Нужна ссылка с токеном</h2><p>Откройте ссылку <code>…/admin/#token=…</code>, которую печатает <code>Exams.Admin local … serve</code>.</p></section>';
    else root.innerHTML = `<section class="notice error"><h2>Админка не запустилась</h2><p>${esc(describeError(error))}</p></section>`;
  }
}

start();
